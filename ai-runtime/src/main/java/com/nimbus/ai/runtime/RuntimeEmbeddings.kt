package com.nimbus.ai.runtime

import android.content.Context
import android.util.Base64
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.InputData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Text embeddings for personal search (RAG) through `POST /v1/embeddings`.
 * The embedding model is separate from the chat model, small (165 MB), and runs on the CPU,
 * so it never competes with the chat engine for the GPU. It loads on first use and unloads when idle.
 */
class RuntimeEmbeddings(private val context: Context) {
    private val store = RuntimeModelStore(context)
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var engine: EmbeddingEngine? = null
    private var loadedId: String? = null
    private var idleJob: Job? = null

    data class Result(val modelId: String, val vectors: List<FloatArray>, val estimatedTokens: Int)

    fun installedModel(): InstalledModel? = store.installed().firstOrNull { it.isEmbedding }

    suspend fun embed(texts: List<String>, dimensions: Int?, requestedModel: String?): Result = lock.withLock {
        val model = installedModel()?.takeIf { requestedModel.isNullOrBlank() || requestedModel == it.id }
            ?: throw RuntimeSessionException(
                "MODEL_NOT_READY",
                if (requestedModel.isNullOrBlank() || installedModel() == null) "Install an embedding model in the runtime's Models tab"
                else "Embedding model $requestedModel is not installed"
            )
        val vectors = withContext(Dispatchers.Default) {
            val current = engineFor(model)
            texts.map { text ->
                current.computeEmbedding(listOf(InputData.Text(text)), EmbeddingOptions(true, true, dimensions)).embedding
            }
        }
        scheduleUnload()
        Result(model.id, vectors, texts.sumOf { estimatedTokenCount(it.length) })
    }

    suspend fun release() = lock.withLock { closeEngine() }

    private fun engineFor(model: InstalledModel): EmbeddingEngine {
        engine?.takeIf { loadedId == model.id }?.let { return it }
        closeEngine()
        val cache = File(context.cacheDir, "litertlm-embedding").apply { mkdirs() }
        val created = EmbeddingEngine(
            EmbeddingEngineConfig(store.fileFor(model).absolutePath, Backend.CPU(), null, null, cache.absolutePath, null, MAX_INPUT_TOKENS)
        )
        created.initialize()
        engine = created
        loadedId = model.id
        return created
    }

    private fun closeEngine() {
        idleJob?.cancel()
        runCatching { engine?.close() }
        engine = null
        loadedId = null
    }

    private fun scheduleUnload() {
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(IDLE_UNLOAD_MILLIS)
            release()
        }
    }

    companion object {
        const val MAX_INPUT_TOKENS = 2_048
        const val MAX_INPUTS = 64
        const val MAX_INPUT_CHARACTERS = 8_000
        val SUPPORTED_DIMENSIONS = setOf(128, 256, 512, 768)
        private const val IDLE_UNLOAD_MILLIS = 5 * 60_000L
    }
}

val InstalledModel.isEmbedding get() = ModelCapability.EMBEDDING in capabilities

/** Reads OpenAI's `input`: one string or an array of strings. Token-ID arrays are not supported. */
internal fun embeddingInputs(input: Any?): List<String> {
    val texts = when (input) {
        is String -> listOf(input)
        is JSONArray -> embeddingInputs((0 until input.length()).map { input.opt(it) }).let { return it }
        is List<*> -> input.map { it as? String ?: throw IllegalArgumentException("input must be a string or an array of strings") }
        else -> throw IllegalArgumentException("input must be a string or an array of strings")
    }
    require(texts.isNotEmpty()) { "input is empty" }
    require(texts.size <= RuntimeEmbeddings.MAX_INPUTS) { "Send at most ${RuntimeEmbeddings.MAX_INPUTS} inputs per request" }
    require(texts.all { it.isNotBlank() }) { "input contains an empty string" }
    require(texts.all { it.length <= RuntimeEmbeddings.MAX_INPUT_CHARACTERS }) {
        "Each input is limited to ${RuntimeEmbeddings.MAX_INPUT_CHARACTERS} characters; split long documents into chunks"
    }
    return texts
}

/** OpenAI `encoding_format: base64`: little-endian float32 values. */
internal fun embeddingBase64(vector: FloatArray): String {
    val buffer = ByteBuffer.allocate(vector.size * 4).order(ByteOrder.LITTLE_ENDIAN)
    vector.forEach(buffer::putFloat)
    return Base64.encodeToString(buffer.array(), Base64.NO_WRAP)
}
