package com.nimbus.ai.runtime

import android.app.Application
import android.app.DownloadManager
import android.net.Uri
import android.os.Process
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.util.UUID

data class RuntimeUiState(
    val installed: List<InstalledModel> = emptyList(),
    /** The default model: it answers whenever no model is loaded. */
    val active: InstalledModel? = null,
    /** The model in memory, or null. Only one model is ever loaded. */
    val loadedId: String? = null,
    /** True while a Load button is loading a model. */
    val loading: Boolean = false,
    val download: DownloadState? = null,
    val settings: RuntimeSettings = RuntimeSettings(),
    val messages: List<ChatMessage> = emptyList(),
    val attachments: List<ChatAttachment> = emptyList(),
    val partialText: String = "",
    val generating: Boolean = false,
    val working: Boolean = false,
    val notice: String? = null,
    val freeBytes: Long = 0
) {
    /** The model that answers every request now: the loaded model, or the default model. */
    val serving: InstalledModel? = servingModel(loadedId, active, installed)
}

class RuntimeViewModel(application: Application) : AndroidViewModel(application) {
    private val store = RuntimeModelStore(application)
    private val settingsStore = RuntimeSettingsStore(application)
    private val coordinator = RuntimeCoordinator.get(application)
    private val _state = MutableStateFlow(RuntimeUiState(settings = settingsStore.load()))
    val state: StateFlow<RuntimeUiState> = _state.asStateFlow()
    val metrics: StateFlow<RuntimeMetrics> = coordinator.engine.metrics
    private var generationJob: Job? = null
    private var generationId: String? = null
    private var chatSessionId: String? = null
    private val chatOwnerUid = Process.myUid()

    init {
        refresh()
        viewModelScope.launch {
            coordinator.engine.metrics.map { it.loadedModelId }.distinctUntilChanged().collect { _state.value = _state.value.copy(loadedId = it) }
        }
        viewModelScope.launch { pollDownloads() }
        // Model files moved back after a reinstall are listed again once their checksums match.
        viewModelScope.launch {
            val adopted = withContext(Dispatchers.IO) { runCatching { store.adoptVerifiedFiles() }.getOrDefault(emptyList()) }
            if (adopted.isNotEmpty()) { refresh(); notice("Found ${adopted.size} model${if (adopted.size == 1) "" else "s"} already on this phone") }
        }
    }

    /** The catalog model that suits this phone's memory. */
    val recommendedModelId: String get() = store.recommendedId

    fun refresh() { _state.value = _state.value.copy(installed = store.installed(), active = store.active(), download = store.pending(), freeBytes = store.usableBytes) }
    fun notice(text: String?) { _state.value = _state.value.copy(notice = text) }

    fun importModel(uri: Uri) = viewModelScope.launch {
        _state.value = _state.value.copy(working = true)
        store.import(uri).onSuccess { refresh(); notice("${it.name} imported and activated") }
            .onFailure { notice(it.message ?: "The model could not be imported") }
        _state.value = _state.value.copy(working = false)
    }

    fun download(model: CatalogModel) {
        runCatching { store.startDownload(model) }.onSuccess { refresh(); notice("Download started. Android will keep it running in the background.") }
            .onFailure { notice(it.message ?: "Download could not start") }
    }

    fun cancelDownload() { if (store.cancelDownload()) { refresh(); notice("Model download cancelled") } }
    /** Makes [id] the default model. A loaded model keeps answering until it is unloaded. */
    fun activate(id: String) {
        runCatching { store.activate(id) }.onSuccess { model ->
            refresh()
            val loaded = _state.value.installed.firstOrNull { it.id == _state.value.loadedId }
            notice(if (loaded != null && loaded.id != model.id) "${model.name} is the default. ${loaded.name} answers until you unload it" else "${model.name} is the default")
        }.onFailure { notice(it.message) }
    }

    /** Loads [id] in place of any loaded model; it answers every request until it is unloaded. */
    fun load(id: String) = viewModelScope.launch {
        _state.value = _state.value.copy(loading = true)
        runCatching { coordinator.engine.load(id) }
            .onSuccess { notice("${it.name} is loaded and answers every request") }
            .onFailure { notice(it.message ?: "The model could not be loaded") }
        _state.value = _state.value.copy(loading = false)
    }

    /** Frees the loaded model; the default model answers the next request. */
    fun unload() = viewModelScope.launch {
        if (coordinator.engine.unload()) notice("Unloaded. ${_state.value.active?.name ?: "The default model"} answers the next request")
        else notice("Wait for the answer being written, then unload")
    }

    fun delete(id: String) = viewModelScope.launch {
        closeChatSession()
        if (!coordinator.engine.releaseForReconfiguration()) {
            notice("Close connected application sessions before removing a model")
            return@launch
        }
        if (store.delete(id)) { refresh(); notice("Model removed") }
    }

    fun updateSettings(value: RuntimeSettings) = viewModelScope.launch {
        closeChatSession()
        if (!coordinator.engine.releaseForReconfiguration()) {
            notice("Close connected application sessions before changing the runtime profile")
            return@launch
        }
        settingsStore.save(value)
        _state.value = _state.value.copy(settings = value)
    }

    fun addAttachment(uri: Uri, capability: ModelCapability) = viewModelScope.launch {
        runCatching {
            val resolver = getApplication<Application>().contentResolver
            val extension = if (capability == ModelCapability.VISION) ".image" else ".audio"
            val file = File(getApplication<Application>().cacheDir, "chat-${UUID.randomUUID()}$extension")
            resolver.openInputStream(uri)?.use { input -> file.outputStream().use(input::copyTo) } ?: error("The selected file could not be opened")
            require(file.length() <= _state.value.settings.maxAttachmentMegabytes * 1024L * 1024L) {
                "Attachments are limited to ${_state.value.settings.maxAttachmentMegabytes} MB"
            }
            val attachment = ChatAttachment(file.absolutePath, uri.lastPathSegment?.substringAfterLast('/') ?: "Attachment", capability)
            _state.value = _state.value.copy(attachments = _state.value.attachments + attachment)
        }.onFailure { notice(it.message ?: "Attachment could not be added") }
    }

    fun removeAttachment(path: String) { File(path).delete(); _state.value = _state.value.copy(attachments = _state.value.attachments.filterNot { it.path == path }) }

    fun send(prompt: String) {
        if (_state.value.generating) return
        val snapshot = _state.value
        val serving = snapshot.serving ?: run { notice("Choose a default model first"); return }
        val generation = UUID.randomUUID().toString()
        val sessionId = chatSessionId ?: UUID.randomUUID().toString().also { chatSessionId = it }
        val user = ChatMessage(UUID.randomUUID().toString(), true, prompt.trim(), snapshot.attachments)
        _state.value = snapshot.copy(messages = snapshot.messages + user, attachments = emptyList(), partialText = "", generating = true)
        generationId = generation
        generationJob = viewModelScope.launch {
            try {
                coordinator.engine.openSession(
                    RuntimeSessionConfig(
                        key = RuntimeSessionKey(chatOwnerUid, sessionId),
                        clientName = "Nimbus AI Chat",
                        capabilities = serving.capabilities,
                        systemPrompt = snapshot.settings.systemPrompt,
                        contextLimit = snapshot.settings.contextTokens,
                        settings = snapshot.settings
                    )
                )
                coordinator.engine.sendSessionMessage(
                    RuntimeSessionKey(chatOwnerUid, sessionId),
                    RuntimeSessionMessage(
                        requestId = generation,
                        role = com.nimbus.ai.contract.InferenceProtocol.ROLE_USER,
                        content = user.text,
                        attachments = user.attachments
                    )
                ) { delta ->
                    if (generationId == generation && _state.value.generating) {
                        _state.value = _state.value.copy(partialText = _state.value.partialText + delta)
                    }
                }.let { result ->
                    if (generationId == generation) {
                        val content = finalChatMessage(result.text)
                        _state.value = _state.value.copy(
                            messages = _state.value.messages + ChatMessage(
                                id = UUID.randomUUID().toString(),
                                fromUser = false,
                                text = content.answer,
                                reasoning = content.reasoning
                            ),
                            partialText = "",
                            generating = false
                        )
                        generationId = null
                    }
                }
            } catch (_: CancellationException) {
                // Stop is a normal user action; it must not become an error or a late reply.
            } catch (error: Throwable) {
                if (generationId == generation) {
                    _state.value = _state.value.copy(partialText = "", generating = false)
                    generationId = null
                    notice(error.message ?: "Inference failed")
                }
            } finally {
                if (generationId == null || generationId == generation) generationJob = null
            }
        }
    }

    fun stop() {
        val requestId = generationId
        val sessionId = chatSessionId
        if (requestId != null && sessionId != null) {
            coordinator.engine.cancelSessionRequest(RuntimeSessionKey(chatOwnerUid, sessionId), requestId)
        }
        generationId = null
        generationJob?.cancel()
        generationJob = null
        _state.value = _state.value.copy(generating = false, partialText = "")
        viewModelScope.launch { closeChatSession() }
    }

    fun clearChat() {
        if (_state.value.generating) stop()
        _state.value.attachments.forEach { File(it.path).delete() }
        _state.value = _state.value.copy(messages = emptyList(), attachments = emptyList(), partialText = "")
        viewModelScope.launch { closeChatSession() }
    }

    private suspend fun closeChatSession() {
        val sessionId = chatSessionId ?: return
        chatSessionId = null
        coordinator.engine.closeSession(RuntimeSessionKey(chatOwnerUid, sessionId))
    }

    private suspend fun pollDownloads() {
        while (true) {
            val pending = store.pending()
            if (pending != null && pending.status == DownloadManager.STATUS_SUCCESSFUL) {
                _state.value = _state.value.copy(working = true, notice = "Verifying the downloaded model…")
                store.finishDownload(pending).onSuccess { refresh(); notice(when { it.isEmbedding -> "${it.name} verified and ready for apps"; it.id == store.active()?.id -> "${it.name} verified. It is now the default model"; else -> "${it.name} verified. ${store.active()?.name} stays the default model" }) }
                    .onFailure {
                        refresh()
                        if (it is DownloadStillFinalizingException) {
                            notice("Android is finalizing the downloaded model. Verification will retry automatically.")
                            delay(5_000)
                        } else {
                            val detail = it.message ?: "Downloaded model could not be installed"
                            notice("$detail. The invalid file was removed; tap Download and install to retry.")
                        }
                    }
                _state.value = _state.value.copy(working = false)
            } else if (pending != null && pending.status == DownloadManager.STATUS_FAILED) {
                store.finishDownload(pending); refresh(); notice("Model download failed (reason ${pending.reason})")
            } else refresh()
            delay(1000)
        }
    }
}
