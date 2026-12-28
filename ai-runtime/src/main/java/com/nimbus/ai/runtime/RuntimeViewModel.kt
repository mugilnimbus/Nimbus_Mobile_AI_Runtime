package com.nimbus.ai.runtime

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.control.ControlAction
import com.nimbus.ai.runtime.control.ServerSettings
import com.nimbus.ai.runtime.control.ServerState
import com.nimbus.ai.runtime.models.CatalogModel
import com.nimbus.ai.runtime.models.ChatMessage
import com.nimbus.ai.runtime.models.InstalledModel
import com.nimbus.ai.sdk.Attachment
import com.nimbus.ai.sdk.FinishReason
import com.nimbus.ai.sdk.NimbusClient
import com.nimbus.ai.sdk.NimbusError
import com.nimbus.ai.sdk.NimbusEvent
import com.nimbus.ai.sdk.NimbusRequest
import com.nimbus.ai.sdk.NimbusTarget
import com.nimbus.ai.sdk.Turn
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class RuntimeUiState(
    /** False until the server process has sent its first state. */
    val connected: Boolean = false,
    val server: ServerState = ServerState(),
    val messages: List<ChatMessage> = emptyList(),
    /** The first of [messages], which the model no longer reads. */
    val leftOut: Int = 0,
    val partialText: String = "",
    val partialReasoning: String = "",
    /** Pictures that go with the next message, as JPEG files. */
    val attached: List<ByteArray> = emptyList(),
    val thinkFirst: Boolean = false,
    /** The tokens that the last answer left in the context, as the engine counted them. */
    val usedTokens: Int? = null,
    val contextTokens: Int? = null,
    val generating: Boolean = false,
    /** What happens before the first word of the answer. */
    val waitingFor: String = "",
    val notice: String? = null,
    val freeBytes: Long = 0
) {
    val installed: List<InstalledModel> get() = server.models
    /** The model that answers the next request. */
    val serving: InstalledModel? = server.serving
    val loadedId: String? get() = server.engine.loadedId
    val loading: Boolean get() = server.engine.loadingName != null
    val answering: Boolean get() = server.running != null && !loading
    val busy: Boolean get() = loading || server.running != null
}

internal class RuntimeViewModel(application: Application) : AndroidViewModel(application) {
    private val link = ServerLink(application)
    private val _state = MutableStateFlow(RuntimeUiState())
    val state: StateFlow<RuntimeUiState> = _state.asStateFlow()
    private var answer: Job? = null
    private var chatKey = UUID.randomUUID().toString()
    private var shownProblem: Int? = null

    init {
        viewModelScope.launch {
            link.state.filterNotNull().collect { server ->
                val first = !_state.value.connected
                val free = withContext(Dispatchers.IO) { getApplication<Application>().getExternalFilesDir(null)?.usableSpace ?: 0 }
                _state.update { it.copy(connected = true, server = server, freeBytes = free) }
                val problem = server.problem
                if (problem != null && problem.id != shownProblem && !first) notice(problem.message)
                shownProblem = problem?.id
            }
        }
    }

    /** The server counts an open screen as a connected app, so the screen connects only while a person can see it. */
    fun screenVisible(visible: Boolean) = if (visible) link.open() else link.close()

    fun notice(text: String?) = _state.update { it.copy(notice = text) }

    fun load(id: String) = command(ControlAction.LOAD_MODEL, "model_id" to id)
    fun unload() = command(ControlAction.UNLOAD_MODEL)
    fun unloadSearch() = command(ControlAction.UNLOAD_SEARCH)
    fun activate(id: String) = command(ControlAction.SET_DEFAULT_MODEL, "model_id" to id)
    fun delete(id: String) = command(ControlAction.DELETE_MODEL, "model_id" to id)
    fun download(model: CatalogModel) = command(ControlAction.DOWNLOAD_MODEL, "model_id" to model.id)
    fun cancelDownload() = command(ControlAction.CANCEL_DOWNLOAD)
    fun removeApp(packageName: String) = command(ControlAction.REVOKE, "package" to packageName)
    fun retryGpu() = command(ControlAction.RETRY_GPU)

    fun updateSettings(wanted: ServerSettings) {
        val now = _state.value.server.settings.toMap()
        wanted.toMap().filter { (key, value) -> now[key] != value }.forEach { (key, value) -> command(ControlAction.SET_SETTING, "key" to key, "value" to value) }
    }

    fun importModel(uri: Uri) = viewModelScope.launch {
        val resolver = getApplication<Application>().contentResolver
        val opened = withContext(Dispatchers.IO) {
            runCatching {
                val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                resolver.openFileDescriptor(uri, "r")?.let { (name ?: "imported.litertlm") to it }
            }.getOrNull()
        }
        if (opened == null) notice("The selected model could not be opened")
        else if (!link.send(ControlAction.IMPORT_MODEL, "name" to opened.first, file = opened.second)) notice(STARTING)
    }

    private fun command(action: String, vararg fields: Pair<String, Any>) {
        if (!link.send(action, *fields)) notice(STARTING)
    }

    /** Sends the conversation through the client contract, like any other app. */
    fun send(prompt: String) {
        if (_state.value.generating) return
        _state.update {
            val asked = ChatMessage(UUID.randomUUID().toString(), true, prompt.trim(), pictures = it.attached)
            it.copy(messages = it.messages + asked, attached = emptyList(), partialText = "", partialReasoning = "", generating = true, waitingFor = PREPARING)
        }
        val now = _state.value
        val request = NimbusRequest(
            conversation = conversation(now.messages),
            instructions = now.server.settings.tryItInstructions.takeIf { it.isNotBlank() },
            maxOutputTokens = MAX_ANSWER_TOKENS, reasoningTokens = if (now.thinkFirst) REASONING_TOKENS else 0, conversationKey = chatKey
        )
        answer = viewModelScope.launch {
            val app = getApplication<Application>()
            NimbusClient(app, NimbusTarget.own(app)).use { client ->
                client.respond(request).collect { event ->
                    when (event) {
                        is NimbusEvent.Queued -> _state.update { it.copy(waitingFor = "Waiting for another answer to finish…") }
                        is NimbusEvent.Loading -> _state.update { it.copy(waitingFor = "Loading ${event.modelName}…") }
                        NimbusEvent.Started -> _state.update { it.copy(waitingFor = PREPARING) }
                        is NimbusEvent.TextDelta -> _state.update { it.copy(partialText = it.partialText + event.text) }
                        is NimbusEvent.ReasoningDelta -> _state.update { it.copy(partialReasoning = it.partialReasoning + event.text) }
                        is NimbusEvent.Completed -> {
                            if (_state.value.partialText.isBlank()) notice("The model gave no answer. Ask in another way")
                            endAnswer()
                            // One message is one turn, so the counts are the same.
                            _state.update { it.copy(usedTokens = event.usage.contextUsedTokens, contextTokens = event.usage.contextTokens, leftOut = event.usage.leftOutTurns) }
                            if (event.finishReason == FinishReason.LENGTH) notice("The answer reached its length limit, so it is not complete")
                        }
                        is NimbusEvent.Failed -> { endAnswer(); notice(explain(event.error)) }
                        NimbusEvent.Cancelled -> endAnswer()
                        else -> Unit
                    }
                }
            }
        }
    }

    /** What was written stays on the screen, so the next message still knows it. */
    private fun endAnswer() = _state.update {
        it.copy(messages = it.messages + writtenMessage(it.partialText, it.partialReasoning), partialText = "", partialReasoning = "", generating = false)
    }

    private fun explain(error: NimbusError): String = when (error.code) {
        NimbusErrorCode.CONTEXT_EXCEEDED -> "${error.requiredTokens ?: "Too many"} of ${error.contextTokens} tokens: " +
            if (_state.value.server.settings.rolling) "the message and the chat instruction are too long together. Shorten one of them" else "this chat is full. Start a new chat, or turn on Long chats go on in Settings"
        else -> error.message
    }

    /** One request can hold four pictures, so the model sees the newest ones. */
    private fun conversation(messages: List<ChatMessage>): List<Turn> {
        val dropped = (messages.sumOf { it.pictures.size } - MAX_PICTURES).coerceAtLeast(0)
        var seen = 0
        return messages.map { message ->
            if (!message.fromUser) Turn.Assistant(message.written)
            else Turn.User(message.text, message.pictures.filter { seen++ >= dropped }.map(Attachment::image))
        }
    }

    fun attach(uris: List<Uri>) = viewModelScope.launch {
        val pictures = withContext(Dispatchers.IO) { uris.map { uri -> runCatching { jpeg(uri) }.getOrNull() } }
        if (null in pictures) notice("A picture could not be opened")
        _state.update { it.copy(attached = (it.attached + pictures.filterNotNull()).take(MAX_PICTURES)) }
    }

    fun detach(index: Int) = _state.update { it.copy(attached = it.attached.filterIndexed { at, _ -> at != index }) }
    fun thinkFirst(on: Boolean) = _state.update { it.copy(thinkFirst = on) }

    /** The phone's camera can save HEIC, which the contract does not take. */
    private fun jpeg(uri: Uri): ByteArray {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(getApplication<Application>().contentResolver, uri)) { decoder, info, _ ->
            val scale = minOf(1f, MAX_SIDE / maxOf(info.size.width, info.size.height))
            decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
    }

    fun stop() {
        answer?.cancel()
        answer = null
        if (_state.value.generating) endAnswer()
    }

    fun clearChat() {
        stop()
        chatKey = UUID.randomUUID().toString()
        _state.update { it.copy(messages = emptyList(), leftOut = 0, partialText = "", attached = emptyList(), usedTokens = null) }
    }

    override fun onCleared() = link.close()

    private companion object {
        const val STARTING = "Nimbus AI is starting. Try again in a moment"
        const val PREPARING = "Preparing your answer…"
        const val MAX_ANSWER_TOKENS = 2_048
        const val REASONING_TOKENS = 1_024
        const val MAX_PICTURES = 4
        const val MAX_SIDE = 2_560f
    }
}
