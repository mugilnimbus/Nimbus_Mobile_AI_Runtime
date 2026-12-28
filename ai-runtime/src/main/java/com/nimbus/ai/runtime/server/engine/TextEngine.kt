package com.nimbus.ai.runtime.server.engine

import com.nimbus.ai.runtime.models.InstalledModel
import com.nimbus.ai.runtime.models.ModelCapability
import com.nimbus.ai.runtime.models.RuntimeBackend
import com.nimbus.ai.runtime.server.requests.ServerRequest
import com.nimbus.ai.runtime.server.requests.ServerToolCall
import java.io.File

/**
 * One inference engine. It turns a conversation into an answer on its hardware, and knows no apps, limits or access.
 * A new engine is one new implementation of this interface. Its owner calls one method at a time, except [cancel].
 */
internal interface TextEngine {
    /** True while the engine's model is in memory. */
    val loaded: Boolean

    /** Loads the model of [request], or keeps it if it was loaded the same way. */
    suspend fun load(request: EngineRequest, events: EngineEvents)

    /** Writes the answer with the loaded model, and streams it. The chat stays in memory until [forget] or another chat. */
    suspend fun generate(request: EngineRequest, output: EngineOutput): EngineReply

    /** Stops the answer that is being written. Safe from any thread. */
    fun cancel()

    /** Drops the chat in memory. The model stays. */
    fun forget()

    /** Unloads the model. */
    fun release()
}

/** Progress an engine reports to its owner. */
internal interface EngineEvents {
    fun log(message: String)
    fun loaded(backend: String, milliseconds: Long)
}

internal interface EngineOutput {
    /** False after the request ended. [TextEngine.cancel] has no effect between two steps, so the engine also looks here. */
    val wanted: Boolean
    fun text(value: String)
    fun reasoning(value: String)
}

internal data class EngineRequest(
    val model: InstalledModel,
    val modelFile: File,
    val profile: EngineProfile,
    /** Its limits already fit the context. */
    val conversation: ServerRequest,
    /** Leave out the oldest turns of a chat that is too long. If false, the engine refuses it. */
    val rolling: Boolean
)

internal data class EngineReply(
    val text: String,
    val toolCalls: List<ServerToolCall>,
    val backend: String,
    /** The whole conversation that the model read. */
    val inputTokens: Int?,
    /** The part of [inputTokens] that was still in memory. */
    val cachedInputTokens: Int?,
    val outputTokens: Int?,
    /** Everything in the context after this answer. */
    val contextUsedTokens: Int?,
    /** The answer stopped at a limit, so it is not complete. The engine library itself reports a normal end. */
    val cutOff: Boolean,
    /** The oldest turns that the model did not read. */
    val leftOut: Int,
    val readPerSecond: Double,
    val writtenPerSecond: Double
)

/** How an engine is loaded. Another profile needs a new load. */
internal data class EngineProfile(
    val capabilities: Set<ModelCapability>,
    val contextTokens: Int,
    val maxImages: Int,
    val mtp: Boolean,
    val backend: RuntimeBackend
)

/** Whether an answer stopped at a limit. LiteRT-LM reports a normal end for it, so the counts decide. */
internal fun replyCutOff(outputTokens: Int?, maxOutputTokens: Int, chatTokens: Int?, contextTokens: Int, hasToolCalls: Boolean): Boolean =
    !hasToolCalls && ((outputTokens != null && outputTokens >= maxOutputTokens) || (chatTokens != null && chatTokens >= contextTokens - 1))
