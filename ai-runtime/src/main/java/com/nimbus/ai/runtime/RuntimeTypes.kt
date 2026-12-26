package com.nimbus.ai.runtime

import android.content.Context
import com.nimbus.ai.contract.InferenceProtocol
import org.json.JSONArray
import org.json.JSONObject

/** EMBEDDING marks a model that turns text into vectors; it is never a chat model. */
enum class ModelCapability { TEXT, VISION, AUDIO, EMBEDDING }
enum class RuntimeBackend { AUTO, GPU, CPU }
enum class RuntimePhase { IDLE, LOADING, READY, GENERATING, ERROR }

data class InstalledModel(
    val id: String,
    val name: String,
    val fileName: String,
    val bytes: Long,
    val sha256: String,
    val capabilities: Set<ModelCapability>,
    val contextWindow: Int,
    val license: String,
    val source: String,
    /** Set only for an NPU pack from version 1.2 or earlier. Nothing uses it now; the person can remove it. */
    val accelerates: String? = null
)

data class CatalogModel(
    val id: String,
    val title: String,
    val description: String,
    val expectedBytes: Long,
    val license: String,
    val capabilities: Set<ModelCapability>,
    val contextWindow: Int,
    val url: String,
    val source: String,
    val sha256: String? = null,
    val deviceNote: String,
    val fileExtension: String = ".litertlm"
)

data class DownloadState(
    val modelId: String,
    val downloadId: Long,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val status: Int,
    val reason: Int
) {
    val percent: Int get() = if (totalBytes > 0) ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
}

data class RuntimeSettings(
    val backend: RuntimeBackend = RuntimeBackend.AUTO,
    val visionBackend: RuntimeBackend = RuntimeBackend.AUTO,
    val audioBackend: RuntimeBackend = RuntimeBackend.CPU,
    val maxOutputTokens: Int = 1024,
    /** 16K takes 7 GB with Gemma 4 E4B on the GPU, and 8K takes 4.5 GB. */
    val contextTokens: Int = 8_192,
    val temperature: Double = 0.7,
    val topK: Int = 40,
    val topP: Double = 0.95,
    val seed: Int = 0,
    val systemPrompt: String = "You are a helpful, accurate, private on-device assistant.",
    val enableMtp: Boolean = true,
    val keepWarm: Boolean = true,
    /** Unload the engine after this many minutes without requests; 0 keeps it loaded. */
    val idleUnloadMinutes: Int = 5,
    val maxImages: Int = 4,
    val maxOpenSessions: Int = 12,
    val maxSessionsPerClient: Int = 4,
    val maxQueuedRequests: Int = 3,
    val requestTimeoutSeconds: Int = 240,
    val historyRotationMessages: Int = 12,
    val retainedHistoryMessages: Int = 2,
    val maxAttachmentMegabytes: Int = 25,
    val maxTextAttachmentCharacters: Int = 80_000,
    val thinkingEnabled: Boolean = false,
    val thinkingTokenBudget: Int = 0,
    val prefillPrefaceOnInit: Boolean = false,
    val enableResponseFormat: Boolean = false,
    /** Set per session by the client, never stored: the JSON schema each reply must match. */
    val responseSchema: String? = null
)

class RuntimeSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("runtime_settings_v2", Context.MODE_PRIVATE)
    fun load(): RuntimeSettings {
        val defaults = RuntimeSettings()
        val storedContext = prefs.getInt("context", defaults.contextTokens)
        val contextTokens = if (
            prefs.getInt("context_default_version", 0) < CONTEXT_DEFAULT_VERSION && storedContext == 16_384
        ) defaults.contextTokens else storedContext
        return RuntimeSettings(
        backend = runCatching { RuntimeBackend.valueOf(prefs.getString("backend", "AUTO")!!) }.getOrDefault(RuntimeBackend.AUTO),
        visionBackend = runCatching { RuntimeBackend.valueOf(prefs.getString("vision_backend", "AUTO")!!) }.getOrDefault(RuntimeBackend.AUTO),
        audioBackend = runCatching { RuntimeBackend.valueOf(prefs.getString("audio_backend", "CPU")!!) }.getOrDefault(RuntimeBackend.CPU),
        maxOutputTokens = prefs.getInt("max_output", 1024),
        contextTokens = contextTokens.coerceIn(512, 16_384),
        temperature = prefs.getString("temperature", "0.7")!!.toDoubleOrNull() ?: 0.7,
        topK = prefs.getInt("top_k", 40),
        topP = prefs.getString("top_p", "0.95")!!.toDoubleOrNull() ?: 0.95,
        seed = prefs.getInt("seed", 0),
        systemPrompt = prefs.getString("system_prompt", RuntimeSettings().systemPrompt)!!,
        enableMtp = prefs.getBoolean("mtp", true),
        keepWarm = prefs.getBoolean("keep_warm", true),
        idleUnloadMinutes = storedIdleMinutes(
            prefs.getInt("idle_unload_minutes", defaults.idleUnloadMinutes), prefs.getInt("idle_default_version", 0)
        ).coerceIn(0, 240),
        maxImages = prefs.getInt("max_images", 4).coerceIn(1, 4),
        maxOpenSessions = prefs.getInt("max_open_sessions", 12).coerceIn(1, 32),
        maxSessionsPerClient = prefs.getInt("max_sessions_per_client", 4).coerceIn(1, 16),
        maxQueuedRequests = prefs.getInt("max_queued_requests", 3).coerceIn(0, 16),
        requestTimeoutSeconds = prefs.getInt("request_timeout_seconds", 240).coerceIn(30, 900),
        historyRotationMessages = prefs.getInt("history_rotation_messages", 12).coerceIn(2, 48),
        retainedHistoryMessages = prefs.getInt("retained_history_messages", 2).coerceIn(0, 12),
        maxAttachmentMegabytes = prefs.getInt("max_attachment_mb", 25).coerceIn(1, 100),
        maxTextAttachmentCharacters = prefs.getInt("max_text_attachment_chars", 80_000).coerceIn(1_000, 500_000),
        thinkingEnabled = prefs.getBoolean("thinking_enabled", false),
        thinkingTokenBudget = prefs.getInt("thinking_token_budget", 0).coerceIn(0, 8_192),
        prefillPrefaceOnInit = prefs.getBoolean("prefill_preface", false),
        enableResponseFormat = prefs.getBoolean("response_format", false)
        )
    }

    fun save(value: RuntimeSettings) {
        prefs.edit()
            .putString("backend", value.backend.name)
            .putString("vision_backend", value.visionBackend.name)
            .putString("audio_backend", value.audioBackend.name)
            .putInt("max_output", value.maxOutputTokens)
            .putInt("context", value.contextTokens)
            .putString("temperature", value.temperature.toString())
            .putInt("top_k", value.topK)
            .putString("top_p", value.topP.toString())
            .putInt("seed", value.seed)
            .putString("system_prompt", value.systemPrompt)
            .putBoolean("mtp", value.enableMtp)
            .putBoolean("keep_warm", value.keepWarm)
            .putInt("idle_unload_minutes", value.idleUnloadMinutes)
            .putInt("max_images", value.maxImages)
            .putInt("max_open_sessions", value.maxOpenSessions)
            .putInt("max_sessions_per_client", value.maxSessionsPerClient)
            .putInt("max_queued_requests", value.maxQueuedRequests)
            .putInt("request_timeout_seconds", value.requestTimeoutSeconds)
            .putInt("history_rotation_messages", value.historyRotationMessages)
            .putInt("retained_history_messages", value.retainedHistoryMessages)
            .putInt("max_attachment_mb", value.maxAttachmentMegabytes)
            .putInt("max_text_attachment_chars", value.maxTextAttachmentCharacters)
            .putBoolean("thinking_enabled", value.thinkingEnabled)
            .putInt("thinking_token_budget", value.thinkingTokenBudget)
            .putBoolean("prefill_preface", value.prefillPrefaceOnInit)
            .putBoolean("response_format", value.enableResponseFormat)
            .putInt("context_default_version", CONTEXT_DEFAULT_VERSION)
            .putInt("idle_default_version", IDLE_DEFAULT_VERSION)
            .apply()
    }

    private companion object {
        const val CONTEXT_DEFAULT_VERSION = 1
    }
}

data class RuntimeMetrics(
    val phase: RuntimePhase = RuntimePhase.IDLE,
    val backend: String = "Not loaded",
    val activeModel: String? = null,
    /** The model in memory, or null when none is loaded and the default model answers next. */
    val loadedModelId: String? = null,
    val currentTask: String = "Waiting",
    val loadMilliseconds: Long = 0,
    val generationMilliseconds: Long = 0,
    val promptTokens: Int = 0,
    val outputTokens: Int = 0,
    val prefillTokensPerSecond: Double = 0.0,
    val decodeTokensPerSecond: Double = 0.0,
    val completedRequests: Int = 0,
    val failedRequests: Int = 0,
    val lastError: String? = null,
    val log: List<String> = listOf("Runtime created")
) {
    fun toJson(version: String, ready: Boolean, modelName: String?, modelBytes: Long, capabilities: Set<ModelCapability> = emptySet()) = JSONObject()
        .put(InferenceProtocol.FIELD_PROTOCOL_VERSION, InferenceProtocol.VERSION)
        .put("version", version).put("ready", ready).put("phase", phase.name)
        .put("model", modelName ?: JSONObject.NULL).put("modelBytes", modelBytes)
        .put("backend", backend).put("task", currentTask)
        .put("loadMilliseconds", loadMilliseconds).put("generationMilliseconds", generationMilliseconds)
        .put("promptTokens", promptTokens).put("outputTokens", outputTokens)
        .put("prefillTokensPerSecond", prefillTokensPerSecond).put("decodeTokensPerSecond", decodeTokensPerSecond)
        .put("capabilities", JSONArray(capabilities.map(Enum<*>::name)))
        .put("completedRequests", completedRequests).put("failedRequests", failedRequests)
        .put("lastError", lastError ?: JSONObject.NULL).toString()
}

data class ChatAttachment(val path: String, val name: String, val capability: ModelCapability)
data class ChatMessage(
    val id: String,
    val fromUser: Boolean,
    val text: String,
    val attachments: List<ChatAttachment> = emptyList(),
    val reasoning: String = ""
)

data class RuntimeSessionKey(val ownerUid: Int, val sessionId: String)

data class RuntimeSessionConfig(
    val key: RuntimeSessionKey,
    val clientName: String,
    val capabilities: Set<ModelCapability>,
    val systemPrompt: String,
    val contextLimit: Int,
    val settings: RuntimeSettings,
    /** Functions the model may call. The client runs them and sends back each result. */
    val tools: List<ToolSpec> = emptyList()
)

data class RuntimeSessionMessage(
    val requestId: String,
    val role: String,
    val content: String,
    val toolCallId: String? = null,
    val attachments: List<ChatAttachment> = emptyList()
)

data class RuntimeSessionStatus(
    val sessionId: String,
    val clientName: String,
    val state: String,
    val messageCount: Int,
    val estimatedContextTokens: Int,
    val activeRequestId: String? = null,
    val created: Boolean = false
)

data class RuntimeGenerationResult(
    val text: String,
    val backend: String,
    val modelId: String,
    val modelName: String,
    val promptTokens: Int,
    val outputTokens: Int,
    val estimatedContextTokens: Int,
    val contextLimit: Int,
    val generationMilliseconds: Long,
    /** Tool calls the model wrote instead of, or after, its text. */
    val toolCalls: List<ToolCallItem> = emptyList(),
    /** Prompt tokens the engine reused from its cache. */
    val cachedPromptTokens: Int = 0,
    /** The answer stopped at the output limit or at the end of the context, so it is not complete. */
    val cutOff: Boolean = false
)

class RuntimeSessionException(val code: String, message: String) : IllegalStateException(message)

val publicModels = listOf(
    CatalogModel(
        id = "gemma-4-e2b-it",
        title = "Gemma 4 E2B · Vision + audio",
        description = "Google's on-device multimodal model for chat, image understanding and audio understanding.",
        expectedBytes = 2_588_147_712L,
        license = "Apache-2.0",
        capabilities = setOf(ModelCapability.TEXT, ModelCapability.VISION, ModelCapability.AUDIO),
        contextWindow = 32_768,
        // Pin the repository revision as well as the digest. Hugging Face's main
        // file changed in August 2026, so a moving URL made a valid new bundle
        // fail against the older catalog fingerprint after a 2.4 GB download.
        url = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/6b78abd019e61a1ca4cbe3b212d2c9ce8ff38a94/gemma-4-E2B-it.litertlm?download=true",
        source = "litert-community/gemma-4-E2B-it-litert-lm",
        sha256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
        deviceNote = "Needs a recent high-memory phone and about 3 GB free"
    ),
    CatalogModel(
        id = "gemma-4-e4b-it",
        title = "Gemma 4 E4B · Vision + audio",
        description = "Google's larger on-device multimodal model: better answers than E2B, slower and needs more memory.",
        expectedBytes = 3_486_040_064L,
        license = "Apache-2.0",
        capabilities = setOf(ModelCapability.TEXT, ModelCapability.VISION, ModelCapability.AUDIO),
        contextWindow = 32_768,
        url = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/80a37bb066c198b9464c839124b8541c33d5463f/gemma-4-E4B-it.litertlm?download=true",
        source = "litert-community/gemma-4-E4B-it-litert-lm",
        sha256 = "5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d",
        deviceNote = "Needs a phone with 12 GB of memory or more and about 4 GB free"
    ),
    CatalogModel(
        id = "embeddinggemma-2-text-270m",
        title = "EmbeddingGemma 2 · Text search",
        description = "Turns text into vectors for on-device search and RAG through /v1/embeddings. Not a chat model.",
        expectedBytes = 164_626_432L,
        license = "Apache-2.0",
        capabilities = setOf(ModelCapability.EMBEDDING),
        contextWindow = RuntimeEmbeddings.MAX_INPUT_TOKENS,
        url = "https://huggingface.co/litert-community/embeddinggemma-2-text-270m-litert-lm/resolve/9be6e8b90982095dc05c2bd162e4b954ee4dbac7/embeddinggemma-2-text-270m.litertlm?download=true",
        source = "litert-community/embeddinggemma-2-text-270m-litert-lm",
        sha256 = "2d079ee2f6f066b1f368e8d7c819f55214eaef1d0513b312321901f30ab286fb",
        deviceNote = "165 MB; runs on the CPU and loads only when an app asks for embeddings"
    )
)

/**
 * The chat model for a phone with this much memory. Gemma 4 E4B finds more facts in long chats, and takes about
 * 5.4 GB with 8K of context, so a phone with less than 12 GB gets E2B. Android reports less than the size on the
 * box, because the hardware keeps a part: a 12 GB phone shows about 11 to 12 billion bytes.
 */
internal fun recommendedModelId(phoneMemoryBytes: Long): String =
    if (phoneMemoryBytes >= 10_500_000_000L) "gemma-4-e4b-it" else "gemma-4-e2b-it"

/** The default when the person did not choose one: the recommended model if it is installed, or else the first chat model. */
internal fun automaticDefault(installed: List<InstalledModel>, recommendedId: String): InstalledModel? =
    installed.filter { !it.isEmbedding && !it.isRetiredPack }.let { chat -> chat.firstOrNull { it.id == recommendedId } ?: chat.firstOrNull() }

/** A downloaded chat model becomes the default, but it does not replace the recommended model. */
internal fun downloadBecomesDefault(downloaded: InstalledModel, currentDefaultId: String?, recommendedId: String): Boolean =
    !downloaded.isEmbedding && (currentDefaultId != recommendedId || downloaded.id == recommendedId)

fun isCompatibleRuntimeModelName(name: String) = name.endsWith(".litertlm", ignoreCase = true)

/** True for an NPU pack that an earlier version installed. It is only listed, so the person can free its space. */
val InstalledModel.isRetiredPack get() = accelerates != null

/** Auto prefers GPU and falls back to CPU. A GPU driver abort cannot be caught in Kotlin,
 * so [GpuCrashGuard] switches AUTO to CPU on a phone where GPU crashed the runtime. */
fun runtimeBackendOrder(backend: RuntimeBackend, capabilities: Set<ModelCapability>): List<RuntimeBackend> = when (backend) {
    RuntimeBackend.CPU -> listOf(RuntimeBackend.CPU)
    RuntimeBackend.GPU -> listOf(RuntimeBackend.GPU)
    // GPU first: on the reference phone it answers a 1,000-token prompt about 7x sooner and
    // uses about a quarter of the memory. CPU stays as the fallback when the GPU engine cannot start.
    RuntimeBackend.AUTO -> listOf(RuntimeBackend.GPU, RuntimeBackend.CPU)
}

/**
 * LiteRT-LM calculates with 16-bit numbers on the GPU. Gemma 4 E2B then misreads chats of about 3,500 tokens
 * and more, so it gets 32-bit numbers. Gemma 4 E4B reads them correctly, and 32 bits cost it 2 GB more memory.
 */
internal fun gpuNeedsFullPrecision(modelId: String): Boolean = modelId == "gemma-4-e2b-it"

/**
 * The model that answers every request: the loaded model, or the default model when none is
 * loaded. Apps never choose a model; the person chooses in Nimbus AI.
 */
fun servingModel(loadedId: String?, default: InstalledModel?, installed: List<InstalledModel>): InstalledModel? =
    installed.firstOrNull { it.id == loadedId && !it.isRetiredPack && !it.isEmbedding }
        ?: default?.takeIf { chosen -> installed.any { it.id == chosen.id } }

/** Models in the order the Models screen lists them: the model that answers, other chat models, embeddings, then retired packs. */
fun modelListOrder(installed: List<InstalledModel>, servingId: String?): List<InstalledModel> =
    installed.sortedBy { model ->
        when {
            model.id == servingId -> 0
            model.isRetiredPack -> 3
            model.isEmbedding -> 2
            else -> 1
        }
    }

/** One app conversation, for the Home and Apps screens: which model answers it, and on which engine. */
data class OpenChat(val clientName: String, val modelName: String, val engine: String?)

private const val IDLE_DEFAULT_VERSION = 1

/** Version 1.3 changed the default from 10 to 5 minutes. A stored 10 from an earlier version is the old default. */
internal fun storedIdleMinutes(stored: Int, defaultVersion: Int): Int =
    if (defaultVersion < IDLE_DEFAULT_VERSION && stored == 10) RuntimeSettings().idleUnloadMinutes else stored

fun estimatedTokenCount(characters: Int): Int = ((characters.coerceAtLeast(0) + 3) / 4)

fun shouldRetryModelVerification(nowMillis: Long, lastModifiedMillis: Long, graceMillis: Long): Boolean =
    lastModifiedMillis > 0L && nowMillis >= lastModifiedMillis && nowMillis - lastModifiedMillis < graceMillis

fun readableSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> "%.0f MB".format(bytes / (1024.0 * 1024.0))
    else -> "${bytes / 1024L} KB"
}
