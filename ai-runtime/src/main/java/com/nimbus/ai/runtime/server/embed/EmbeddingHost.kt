package com.nimbus.ai.runtime.server.embed

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.InputData
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.InstalledModel
import com.nimbus.ai.runtime.isEmbedding
import com.nimbus.ai.runtime.server.EmbeddingRequest
import com.nimbus.ai.runtime.server.ServerFailure
import com.nimbus.ai.runtime.server.control.RuntimeModelStore
import com.nimbus.ai.runtime.server.control.embeddingCache
import com.nimbus.ai.runtime.server.gate.EventStream
import com.nimbus.ai.runtime.server.queue.Work
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Turns texts into vectors for search on the phone. Its model is small (165 MB) and runs on the CPU, so it never
 * competes with the chat model for the GPU. It loads with the first request.
 *
 * @param watchIdle starts the rules that end an idle model: is it loaded, and how to unload it.
 */
internal class EmbeddingHost(
    private val context: Context,
    private val models: RuntimeModelStore,
    private val watchIdle: (() -> Boolean, (String) -> Boolean) -> Job
) {
    private val use = Mutex()
    @Volatile private var engine: EmbeddingEngine? = null
    private var loadedId: String? = null
    private var idle: Job? = null

    /** Called after the model left memory, from any thread. */
    @Volatile var unloaded: () -> Unit = {}
    val loaded: Boolean get() = engine != null

    fun installedModel(): InstalledModel? = models.installed().firstOrNull { it.isEmbedding }

    suspend fun embed(request: EmbeddingRequest, events: EventStream) = use.withLock {
        idle?.cancel()
        try {
            val model = installedModel() ?: throw ServerFailure(NimbusErrorCode.NO_MODEL, "No embedding model is installed. Open Models in Nimbus AI")
            withContext(Dispatchers.Default) {
                val engine = engineFor(model, events)
                if (events.isFinished) return@withContext
                events.started()
                val options = EmbeddingOptions(true, true, request.dimensions)
                request.texts.forEachIndexed { index, text ->
                    // The library cannot stop inside one text.
                    if (events.isFinished) return@withContext
                    val vector = try {
                        engine.computeEmbedding(listOf(InputData.Text(text)), options).embedding
                    } catch (error: Exception) {
                        val tokens = tooManyTokens(error) ?: throw error
                        throw ServerFailure(NimbusErrorCode.INPUT_TOO_LARGE, "Text $index has $tokens tokens. The limit is $MAX_INPUT_TOKENS", requiredTokens = tokens, contextTokens = MAX_INPUT_TOKENS)
                    }
                    events.embedding(index, vector)
                }
                events.embedded(model.id, request.dimensions)
            }
        } finally {
            idle = watchIdle({ loaded }, ::unload)
        }
    }

    private fun engineFor(model: InstalledModel, events: EventStream): EmbeddingEngine {
        engine?.takeIf { loadedId == model.id }?.let { return it }
        release("Another model was installed")
        events.loading(model.name)
        val file = models.fileFor(model)
        if (!models.intact(model)) throw ServerFailure(NimbusErrorCode.NO_MODEL, "The file of ${model.name} was changed or removed. Open Models in Nimbus AI")
        val memory = ActivityManager.MemoryInfo().also(context.getSystemService(ActivityManager::class.java)::getMemoryInfo)
        if (memory.lowMemory) throw ServerFailure(NimbusErrorCode.NOT_ENOUGH_MEMORY, "The phone has too little free memory for ${model.name}. Close other apps")
        val cache = embeddingCache(context).apply { mkdirs() }
        val created = EmbeddingEngine(EmbeddingEngineConfig(file.absolutePath, Backend.CPU(), null, null, cache.absolutePath, null, MAX_INPUT_TOKENS))
        try {
            created.initialize()
        } catch (error: Exception) {
            runCatching { created.close() }
            if (error is CancellationException) throw error
            throw ServerFailure(NimbusErrorCode.MODEL_LOAD_FAILED, "${model.name} could not start on this phone")
        }
        Log.i(TAG, "Embedding model loaded")
        engine = created
        loadedId = model.id
        return created
    }

    /** Gives the memory back. False while a request runs. */
    fun unload(reason: String): Boolean = whileFree { release(reason) }

    /** Runs [action] while the model [id] is not in use. False while a request runs. */
    fun withoutModel(id: String, action: () -> Unit): Boolean = whileFree {
        if (loadedId == id) release("Its file is being removed")
        action()
    }

    private fun whileFree(action: () -> Unit): Boolean {
        if (!use.tryLock()) return false
        try { action() } finally { use.unlock() }
        return true
    }

    /** Only while holding [use]. */
    private fun release(reason: String) {
        val old = engine ?: return
        engine = null
        loadedId = null
        runCatching { old.close() }
        Log.i(TAG, "Embedding model unloaded: $reason")
        unloaded()
    }

    companion object {
        const val MAX_INPUT_TOKENS = 2_048
        private const val TAG = "NimbusServer"
    }
}

/** The exact length that LiteRT-LM gives when it refuses a text, or null for any other error. */
internal fun tooManyTokens(error: Throwable): Int? = tooLong.find(error.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()

private val tooLong = Regex("""Input sequence length \((\d+)\) exceeds""")

internal class EmbeddingWork(private val host: EmbeddingHost, private val request: EmbeddingRequest) : Work {
    override val background get() = request.background
    override val timeoutMs get() = request.timeoutMs
    override suspend fun run(events: EventStream) = host.embed(request, events)
    /** The host looks at the ending of the request before each text. */
    override fun stop() = Unit
}
