package com.nimbus.ai.runtime.models

import org.json.JSONArray
import org.json.JSONObject

/** EMBEDDING marks a model that turns text into vectors; it is never a chat model. */
enum class ModelCapability { TEXT, VISION, AUDIO, EMBEDDING }
enum class RuntimeBackend { AUTO, GPU, CPU }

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

class ChatMessage(
    val id: String,
    val fromUser: Boolean,
    val text: String,
    val reasoning: String = "",
    /** The answer exactly as it came. The next request sends it back, so the chat in memory still fits. */
    val written: String = text,
    /** JPEG files. */
    val pictures: List<ByteArray> = emptyList()
)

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
        id = "embeddinggemma-2-740m",
        title = "EmbeddingGemma 2 · Search",
        description = "Turns text, pictures and sound into vectors for on-device search. Not a chat model.",
        expectedBytes = 484_622_336L,
        license = "Apache-2.0",
        capabilities = setOf(ModelCapability.EMBEDDING, ModelCapability.VISION, ModelCapability.AUDIO),
        contextWindow = 2_048,
        url = "https://huggingface.co/litert-community/embeddinggemma-2-740m-litert-lm/resolve/8e39b14c46793eb93dbcda2aa21c6c7bf9779689/embeddinggemma-2-740m.litertlm?download=true",
        source = "litert-community/embeddinggemma-2-740m-litert-lm",
        sha256 = "e7a8a2204b91e0f96e92960e84a09a89212e1633dcb7575a9bf3378b4df77f4c",
        deviceNote = "Loads only when an app asks for vectors"
    )
)

/** The chat model for every phone. Gemma 4 E2B stays an optional download. */
const val RECOMMENDED_MODEL = "gemma-4-e4b-it"

/** The default when the person did not choose one: the recommended model if it is installed, or else the first chat model. */
internal fun automaticDefault(installed: List<InstalledModel>, recommendedId: String): InstalledModel? =
    installed.filter { !it.isEmbedding && !it.isRetired }.let { chat -> chat.firstOrNull { it.id == recommendedId } ?: chat.firstOrNull() }

/** A downloaded chat model becomes the default, but it does not replace the recommended model. */
internal fun downloadBecomesDefault(downloaded: InstalledModel, currentDefaultId: String?, recommendedId: String): Boolean =
    !downloaded.isEmbedding && (currentDefaultId != recommendedId || downloaded.id == recommendedId)

fun isCompatibleRuntimeModelName(name: String) = name.endsWith(".litertlm", ignoreCase = true)

/** What a request to this model can hold, in the words of the contract. */
val InstalledModel.inputs: List<String> get() = listOfNotNull("text", "image".takeIf { ModelCapability.VISION in capabilities }, "audio".takeIf { ModelCapability.AUDIO in capabilities })

/** The name without its extra words, for the screen. A retired file keeps them, so it differs from the one that replaced it. The contract uses the whole name. */
val InstalledModel.shortName: String get() = if (isRetired) name else name.substringBefore(" ·")

val InstalledModel.isEmbedding get() = ModelCapability.EMBEDDING in capabilities

/** True for a file of an earlier version that nothing uses now. It is only listed, so the person can free its space. */
val InstalledModel.isRetired get() = accelerates != null || id == RETIRED_TEXT_SEARCH

/** The search model of 2.0.0-beta.1. The new file holds the same text model, and reads pictures and sound too. */
private const val RETIRED_TEXT_SEARCH = "embeddinggemma-2-text-270m"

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
 * The model that answers the next request: the one that the person loaded by hand, or else the default model.
 * Apps never choose a model; the person chooses in Nimbus AI.
 */
fun servingModel(loadedId: String?, default: InstalledModel?, installed: List<InstalledModel>): InstalledModel? =
    installed.firstOrNull { it.id == loadedId && !it.isRetired && !it.isEmbedding }
        ?: default?.takeIf { chosen -> installed.any { it.id == chosen.id } }

/** Models in the order the Models screen lists them: the model that answers, other chat models, embeddings, then retired files. */
fun modelListOrder(installed: List<InstalledModel>, servingId: String?): List<InstalledModel> =
    installed.sortedBy { model ->
        when {
            model.id == servingId -> 0
            model.isRetired -> 3
            model.isEmbedding -> 2
            else -> 1
        }
    }

fun shouldRetryModelVerification(nowMillis: Long, lastModifiedMillis: Long, graceMillis: Long): Boolean =
    lastModifiedMillis > 0L && nowMillis >= lastModifiedMillis && nowMillis - lastModifiedMillis < graceMillis

fun readableSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> "%.0f MB".format(bytes / (1024.0 * 1024.0))
    else -> "${bytes / 1024L} KB"
}

/** The stored model list, and the state that the screens get. The names stay as in 1.x. */
internal fun InstalledModel.toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("file", fileName)
    .put("bytes", bytes).put("sha", sha256).put("context", contextWindow).put("license", license).put("source", source)
    .put("accelerates", accelerates ?: "").put("capabilities", JSONArray(capabilities.map(ModelCapability::name)))

internal fun installedModel(item: JSONObject): InstalledModel {
    val names = item.getJSONArray("capabilities")
    return InstalledModel(
        item.getString("id"), item.getString("name"), item.getString("file"), item.getLong("bytes"), item.optString("sha"),
        (0 until names.length()).mapNotNull { runCatching { ModelCapability.valueOf(names.getString(it)) }.getOrNull() }.toSet(),
        item.optInt("context", 4096), item.optString("license", "Unknown"), item.optString("source", "Unknown"),
        item.optString("accelerates").takeIf { it.isNotBlank() }
    )
}
