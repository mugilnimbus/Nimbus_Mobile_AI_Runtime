package com.nimbus.ai.runtime

import android.content.Context
import com.geniex.sdk.GenieXSdk
import com.geniex.sdk.LlmWrapper
import com.geniex.sdk.bean.ChatMessage as GenieMessage
import com.geniex.sdk.bean.GenerationConfig
import com.geniex.sdk.bean.LlmCreateInput
import com.geniex.sdk.bean.LlmStreamResult
import com.geniex.sdk.bean.ModelConfig
import com.geniex.sdk.bean.SamplerConfig
import com.geniex.sdk.bean.ToolCall as GenieToolCall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * Gemma 4 text on the Snapdragon Hexagon NPU through Qualcomm GenieX (llama.cpp Hexagon kernels).
 *
 * One model serves every session. Each turn sends the session's whole chat again; GenieX keeps
 * its KV cache and reads only the part that differs. Tools go through the model's chat template,
 * a lazy grammar keeps tool calls well formed, and [Gemma4ToolCalls] reads them back.
 */
internal class GenieXTextEngine(private val context: Context, private val draftFile: (InstalledModel) -> File?) : TextEngine {
    private var llm: LlmWrapper? = null
    private var identity: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val label: String = "NPU"
    override val loaded: Boolean get() = llm != null

    override suspend fun generate(request: EngineRequest, events: EngineEvents, onDelta: (String) -> Unit): EngineReply {
        val model = ensure(request, events)
        val turns = request.history + request.turn.copy(
            content = request.attachments.filter { it.capability == ModelCapability.TEXT }
                .joinToString("") { File(it.path).readText().take(request.settings.maxTextAttachmentCharacters) + "\n\n" } + request.turn.content
        )
        val template = model.applyChatTemplate(
            genieMessages(request.systemPrompt, turns),
            request.tools.takeIf { it.isNotEmpty() }?.let(::openAiToolsJson),
            false
        ).getOrThrow()
        // With tools the template's lazy grammar shapes tool calls; otherwise a reply schema becomes a grammar.
        val toolGrammar = template.chatTemplateGrammar?.takeIf { request.tools.isNotEmpty() }
        val text = StringBuilder()
        val filter = ToolMarkupFilter(onDelta)
        var stats: NpuAnswerStats? = null
        var failure: Throwable? = null
        model.generateStreamFlow(
            prompt = template.formattedText,
            config = GenerationConfig(
                maxTokens = request.settings.maxOutputTokens,
                samplerConfig = SamplerConfig(
                    temperature = request.settings.temperature.toFloat(),
                    topP = request.settings.topP.toFloat(),
                    topK = request.settings.topK,
                    seed = request.settings.seed.takeIf { it != 0 },
                    grammarString = if (toolGrammar == null) request.grammar else null,
                    chatTemplateGrammar = toolGrammar
                )
            )
        ).collect { event ->
            when (event) {
                is LlmStreamResult.Token -> if (event.text.isNotEmpty()) { text.append(event.text); filter.accept(event.text) }
                is LlmStreamResult.Completed -> event.profile.let { p ->
                    stats = NpuAnswerStats(
                        promptTokens = p.promptTokens.toInt(),
                        reusedPromptTokens = (p.totalPromptTokens - p.promptTokens).toInt().coerceAtLeast(0),
                        outputTokens = p.generatedTokens.toInt(),
                        prefillTokensPerSecond = p.prefillSpeed,
                        decodeTokensPerSecond = p.decodingSpeed
                    )
                }
                is LlmStreamResult.Error -> failure = event.throwable
            }
        }
        failure?.let { throw it }
        filter.finish()
        val counted = stats ?: throw RuntimeSessionException("EMPTY_RESPONSE", "The NPU engine finished without a result")
        val (answer, calls) = if (request.tools.isEmpty()) text.toString() to emptyList() else Gemma4ToolCalls.parse(text.toString())
        return EngineReply(
            text = answer,
            toolCalls = calls,
            backend = label,
            promptTokens = counted.promptTokens + counted.reusedPromptTokens,
            reusedPromptTokens = counted.reusedPromptTokens,
            outputTokens = counted.outputTokens,
            prefillTokensPerSecond = counted.prefillTokensPerSecond,
            decodeTokensPerSecond = counted.decodeTokensPerSecond
        )
    }

    override fun cancel(session: RuntimeSessionKey) {
        val model = llm ?: return
        scope.launch { model.stopStream() }
    }

    /** The NPU keeps no state per session: its KV cache follows whatever chat comes next. */
    override fun forget(session: RuntimeSessionKey) = Unit

    override suspend fun preload(request: EngineRequest, events: EngineEvents) {
        ensure(request, events)
    }

    override fun release() {
        runCatching { llm?.close() }
        llm = null
        identity = null
    }

    /** Loads the model unless the same file, draft and context are already loaded. */
    private suspend fun ensure(request: EngineRequest, events: EngineEvents): LlmWrapper {
        val draft = draftFile(request.model)?.takeIf { it.isFile }
        val wanted = "${request.modelFile.absolutePath}:${request.modelFile.length()}:${draft?.absolutePath}:${request.profile.contextTokens}"
        llm?.takeIf { identity == wanted }?.let { return it }
        release()
        initialiseSdk(context)
        val started = System.currentTimeMillis()
        val created = LlmWrapper.builder().llmCreateInput(
            LlmCreateInput(
                model_path = request.modelFile.absolutePath,
                config = ModelConfig(
                    nCtx = request.profile.contextTokens,
                    // Gemma 4's multi-token-prediction draft: 30 to 46 tok/s on the reference phone (.spikes/genie).
                    spec_type = if (draft != null) "draft-mtp" else "",
                    spec_draft_model = draft?.absolutePath ?: "",
                    spec_n_max = if (draft != null) 3 else 0
                ),
                runtime_id = "llama_cpp",
                compute_unit = "npu"
            )
        ).build().getOrThrow()
        llm = created
        identity = wanted
        events.loaded(label, System.currentTimeMillis() - started, if (draft != null) "with MTP" else "")
        return created
    }

    private class NpuAnswerStats(
        val promptTokens: Int,
        val reusedPromptTokens: Int,
        val outputTokens: Int,
        val prefillTokensPerSecond: Double,
        val decodeTokensPerSecond: Double
    )

    private companion object {
        @Volatile var sdkReady = false

        @Synchronized fun initialiseSdk(context: Context) {
            if (sdkReady) return
            var error: String? = null
            GenieXSdk.getInstance().init(context.applicationContext, object : GenieXSdk.InitCallback {
                override fun onSuccess() = Unit
                override fun onFailure(reason: String) { error = reason }
            })
            error?.let { throw RuntimeSessionException("NPU_UNAVAILABLE", "The NPU runtime could not start: $it") }
            sdkReady = true
        }
    }
}

/**
 * The chat GenieX formats with the model's template. Model turns become "assistant" with their
 * tool calls, native tool results become "tool", and older text-only tool results stay "user".
 */
internal fun genieMessages(systemPrompt: String, turns: List<RuntimeHistoryMessage>): Array<GenieMessage> =
    (listOf(GenieMessage(role = "system", content = systemPrompt)) + turns.map { item ->
        when {
            item.role == RUNTIME_HISTORY_MODEL_ROLE -> GenieMessage(
                role = "assistant",
                content = item.content,
                toolCalls = item.toolCalls.map { GenieToolCall(it.id, it.name, it.argumentsJson) }
            )
            item.isNativeToolResult -> GenieMessage(role = "tool", content = item.content, toolCallId = item.toolCallId, toolName = item.toolName)
            else -> GenieMessage(role = "user", content = item.content)
        }
    }).toTypedArray()

/** Tools in OpenAI function-tool form, which the llama.cpp chat template reads. */
internal fun openAiToolsJson(tools: List<ToolSpec>): String = tools.joinToString(",", "[", "]") { spec ->
    "{\"type\":\"function\",\"function\":{\"name\":${writeJson(spec.name)},\"description\":${writeJson(spec.description)},\"parameters\":${spec.parametersJson}}}"
}
