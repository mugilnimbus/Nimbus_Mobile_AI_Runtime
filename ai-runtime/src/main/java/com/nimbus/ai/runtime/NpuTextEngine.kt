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
import com.nimbus.ai.contract.InferenceProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.File

/** What one NPU answer cost, from GenieX's own counters. */
internal data class NpuAnswerStats(
    val promptTokens: Int,
    val reusedPromptTokens: Int,
    val outputTokens: Int,
    val firstTokenMilliseconds: Double,
    val prefillTokensPerSecond: Double,
    val decodeTokensPerSecond: Double
)

/**
 * Gemma 4 text on the Snapdragon Hexagon NPU through Qualcomm GenieX (llama.cpp Hexagon kernels).
 *
 * One model serves every session. Each turn sends the session's whole chat again; GenieX keeps
 * its KV cache and processes only the part that differs, so a follow-up reads just the new text.
 * Call every method while holding the runtime's engine lock, except [stop].
 */
internal class NpuTextEngine(private val context: Context) : Closeable {
    private var llm: LlmWrapper? = null
    private var identity: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val loaded: Boolean get() = llm != null

    /** Loads the model unless the same file, draft and context are already loaded. Returns true when it loaded now. */
    suspend fun ensure(modelFile: File, draftFile: File?, contextTokens: Int): Boolean {
        val draft = draftFile?.takeIf { it.isFile }
        val wanted = "${modelFile.absolutePath}:${modelFile.length()}:${draft?.absolutePath}:$contextTokens"
        if (llm != null && identity == wanted) return false
        close()
        initialiseSdk(context)
        llm = LlmWrapper.builder().llmCreateInput(
            LlmCreateInput(
                model_path = modelFile.absolutePath,
                config = ModelConfig(
                    nCtx = contextTokens,
                    // Gemma 4's multi-token-prediction draft: 30 to 46 tok/s on the reference phone (.spikes/genie).
                    spec_type = if (draft != null) "draft-mtp" else "",
                    spec_draft_model = draft?.absolutePath ?: "",
                    spec_n_max = if (draft != null) 3 else 0
                ),
                runtime_id = "llama_cpp",
                compute_unit = "npu"
            )
        ).build().getOrThrow()
        identity = wanted
        return true
    }

    suspend fun generate(
        systemPrompt: String,
        history: List<RuntimeHistoryMessage>,
        userText: String,
        settings: RuntimeSettings,
        grammar: String?,
        onDelta: (String) -> Unit
    ): NpuAnswerStats {
        val model = llm ?: throw RuntimeSessionException("MODEL_NOT_READY", "The NPU model is not loaded")
        val prompt = model.applyChatTemplate(npuChatMessages(systemPrompt, history, userText), null, false).getOrThrow().formattedText
        var stats: NpuAnswerStats? = null
        var failure: Throwable? = null
        model.generateStreamFlow(
            prompt = prompt,
            config = GenerationConfig(
                maxTokens = settings.maxOutputTokens,
                samplerConfig = SamplerConfig(
                    temperature = settings.temperature.toFloat(),
                    topP = settings.topP.toFloat(),
                    topK = settings.topK,
                    seed = settings.seed.takeIf { it != 0 },
                    grammarString = grammar
                )
            )
        ).collect { event ->
            when (event) {
                is LlmStreamResult.Token -> if (event.text.isNotEmpty()) onDelta(event.text)
                is LlmStreamResult.Completed -> event.profile.let { p ->
                    stats = NpuAnswerStats(
                        promptTokens = p.promptTokens.toInt(),
                        reusedPromptTokens = (p.totalPromptTokens - p.promptTokens).toInt().coerceAtLeast(0),
                        outputTokens = p.generatedTokens.toInt(),
                        firstTokenMilliseconds = p.ttftMs,
                        prefillTokensPerSecond = p.prefillSpeed,
                        decodeTokensPerSecond = p.decodingSpeed
                    )
                }
                is LlmStreamResult.Error -> failure = event.throwable
            }
        }
        failure?.let { throw it }
        return stats ?: throw RuntimeSessionException("EMPTY_RESPONSE", "The NPU engine finished without a result")
    }

    /** Stops the answer being written. Safe from any thread. */
    fun stop() {
        val model = llm ?: return
        scope.launch { model.stopStream() }
    }

    override fun close() {
        runCatching { llm?.close() }
        llm = null
        identity = null
    }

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
 * The chat GenieX formats with the model's template. Model turns become "assistant";
 * user turns and tool results (already wrapped by [modelContentFor]) stay "user", as on LiteRT-LM.
 */
internal fun npuChatMessages(systemPrompt: String, history: List<RuntimeHistoryMessage>, userText: String): Array<GenieMessage> =
    (listOf(GenieMessage(role = "system", content = systemPrompt)) +
        history.map { item -> GenieMessage(role = if (item.role == RUNTIME_HISTORY_MODEL_ROLE) "assistant" else InferenceProtocol.ROLE_USER, content = item.content) } +
        GenieMessage(role = InferenceProtocol.ROLE_USER, content = userText)).toTypedArray()
