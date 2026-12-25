package com.nimbus.ai.runtime

import android.content.Context
import android.os.Build
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import java.io.File

/**
 * Gemma 4 text on the Snapdragon Hexagon NPU through Nimbus AI's own llama.cpp build (ai-runtime/native).
 *
 * One model serves every session. Each turn sends the session's whole chat; the engine reads only the
 * part that differs from the last one. The model's own template formats the chat, a grammar keeps tool
 * calls and schema replies well formed, and [Gemma4ToolCalls] reads tool calls back.
 */
internal class NpuTextEngine(context: Context, private val draftFile: (InstalledModel) -> File?) : TextEngine {
    private var handle = 0L
    private var identity: String? = null
    private var failedToLoad = false
    private val supported = npuEngineSupported(
        sdk = Build.VERSION.SDK_INT,
        chip = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else "",
        libraries = context.applicationInfo.nativeLibraryDir?.let { File(it).list()?.toSet() }.orEmpty()
    )

    /** False on a phone this engine is not proven on, and after it failed to load in this process. */
    val available: Boolean get() = supported && !failedToLoad

    override val label: String = "NPU"
    override val loaded: Boolean get() = handle != 0L

    override suspend fun generate(request: EngineRequest, events: EngineEvents, onDelta: (String) -> Unit): EngineReply {
        if (supported) NpuLibrary.stop(false)
        ensure(request, events)
        val job = currentCoroutineContext()
        val text = StringBuilder()
        val filter = ToolMarkupFilter(onDelta)
        val stats = NpuLibrary.generate(
            handle = handle,
            chat = npuChatJson(request.systemPrompt, request.turnsWithText(), request.tools).encodeToByteArray(),
            grammar = request.grammar.orEmpty().encodeToByteArray(),
            limit = request.settings.maxOutputTokens,
            temperature = request.settings.temperature.toFloat(),
            topP = request.settings.topP.toFloat(),
            topK = request.settings.topK,
            seed = request.settings.seed,
            sink = { bytes ->
                if (!job.isActive) NpuLibrary.stop(true)
                val piece = bytes.decodeToString()
                text.append(piece)
                filter.accept(piece)
            }
        )
        job.ensureActive()
        filter.finish()
        val (answer, calls) = if (request.tools.isEmpty()) text.toString() to emptyList() else Gemma4ToolCalls.parse(text.toString())
        val (prompt, reused, written, readMs, writeMs) = stats
        return EngineReply(
            text = answer,
            toolCalls = calls,
            backend = label,
            promptTokens = prompt.toInt(),
            reusedPromptTokens = reused.toInt(),
            outputTokens = written.toInt(),
            prefillTokensPerSecond = if (readMs > 0) (prompt - reused) * 1000 / readMs else 0.0,
            decodeTokensPerSecond = if (writeMs > 0) written * 1000 / writeMs else 0.0
        )
    }

    override fun cancel(session: RuntimeSessionKey) {
        if (supported) NpuLibrary.stop(true)
    }

    /** The NPU keeps no state per session: its memory follows whatever chat comes next. */
    override fun forget(session: RuntimeSessionKey) = Unit

    override suspend fun preload(request: EngineRequest, events: EngineEvents) = ensure(request, events)

    override fun release() {
        if (handle != 0L) NpuLibrary.close(handle)
        handle = 0L
        identity = null
    }

    /** Loads the model unless the same file, draft and context are already loaded. */
    private fun ensure(request: EngineRequest, events: EngineEvents) {
        val draft = draftFile(request.model)?.takeIf { it.isFile }
        val wanted = "${request.modelFile.absolutePath}:${request.modelFile.length()}:${draft?.absolutePath}:${request.profile.contextTokens}"
        if (handle != 0L && identity == wanted) return
        release()
        val started = System.currentTimeMillis()
        try {
            handle = NpuLibrary.open(request.modelFile.absolutePath.encodeToByteArray(), draft?.absolutePath.orEmpty().encodeToByteArray(), request.profile.contextTokens)
        } catch (error: Throwable) {
            failedToLoad = true
            throw RuntimeSessionException("NPU_UNAVAILABLE", "The Nimbus NPU engine could not load the model: ${error.message}")
        }
        identity = wanted
        events.loaded(label, System.currentTimeMillis() - started, if (draft != null) "on the Nimbus engine with MTP" else "on the Nimbus engine")
    }
}

/** The native library. Text crosses as UTF-8 bytes. Call [open], [generate] and [close] one at a time; [stop] from any thread. */
internal object NpuLibrary {
    init { System.loadLibrary("nimbus_npu") }

    fun interface Sink { fun accept(utf8: ByteArray) }

    external fun open(model: ByteArray, draft: ByteArray, context: Int): Long

    /** Returns prompt tokens, reused tokens, written tokens, read ms, write ms, guessed tokens, accepted guesses. */
    external fun generate(
        handle: Long, chat: ByteArray, grammar: ByteArray, limit: Int,
        temperature: Float, topP: Float, topK: Int, seed: Int, sink: Sink
    ): DoubleArray

    /** True ends the answer being written, or the next one. False allows answers again. */
    external fun stop(value: Boolean)
    external fun close(handle: Long)
}

/** The library is built for the Snapdragon 8 Elite (Hexagon v79), the only chip it was tested on, and Android 12. */
internal fun npuEngineSupported(sdk: Int, chip: String, libraries: Set<String>): Boolean =
    sdk >= 31 && chip.startsWith("SM8750") && libraries.containsAll(listOf("libnimbus_npu.so", "libnimbus-htp-v79.so"))

/** The chat with its newest turn, which starts with the text of the attached text files. */
internal fun EngineRequest.turnsWithText(): List<RuntimeHistoryMessage> = history + turn.copy(
    content = attachments.filter { it.capability == ModelCapability.TEXT }
        .joinToString("") { File(it.path).readText().take(settings.maxTextAttachmentCharacters) + "\n\n" } + turn.content
)

/** The chat and its tools in OpenAI form, which llama.cpp formats with the model's template. */
internal fun npuChatJson(systemPrompt: String, turns: List<RuntimeHistoryMessage>, tools: List<ToolSpec>): String {
    val system = if (systemPrompt.isBlank()) emptyList() else listOf(mapOf("role" to "system", "content" to systemPrompt))
    val messages = system + turns.map { item ->
        when {
            item.role == RUNTIME_HISTORY_MODEL_ROLE -> buildMap<String, Any> {
                put("role", "assistant")
                put("content", item.content)
                if (item.toolCalls.isNotEmpty()) put("tool_calls", item.toolCalls.map {
                    mapOf("id" to it.id, "type" to "function", "function" to mapOf("name" to it.name, "arguments" to it.argumentsJson))
                })
            }
            item.isNativeToolResult -> mapOf("role" to "tool", "content" to item.content, "tool_call_id" to item.toolCallId.orEmpty(), "name" to item.toolName.orEmpty())
            else -> mapOf("role" to "user", "content" to item.content)
        }
    }
    return "{\"messages\":${writeJson(messages)}" + (if (tools.isEmpty()) "" else ",\"tools\":${openAiToolsJson(tools)}") + "}"
}
