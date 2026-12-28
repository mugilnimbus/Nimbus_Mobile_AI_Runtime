package com.nimbus.ai.runtime.server.conversation

import com.nimbus.ai.runtime.server.requests.ChatOwner
import com.nimbus.ai.runtime.server.requests.MiniJson
import com.nimbus.ai.runtime.server.requests.ServerRequest
import com.nimbus.ai.runtime.server.requests.ServerTool
import com.nimbus.ai.runtime.server.requests.ServerTurn

/**
 * What the one chat in the engine's memory holds. A request that continues it needs only its new turns, which is
 * much faster. It is only a cache: every request still brings the whole conversation, and that one decides.
 */
internal data class LiveChat(private val owner: ChatOwner, private val fixed: Fixed, private val turns: List<ServerTurn>) {
    /** What the engine cannot change after a chat began. */
    data class Fixed(
        val instructions: String?, val tools: List<ServerTool>, val temperature: Double, val topP: Double, val topK: Int,
        val withSchema: Boolean, val withReasoning: Boolean
    )

    /** The turns of [request] that this chat does not have yet, or null if the chat must be read again. */
    fun newTurns(request: ServerRequest): List<ServerTurn>? {
        // A seed promises the same answer again, and only a new chat starts with it.
        if (request.chat != owner || request.seed != null || fixedOf(request) != fixed || request.turns.size <= turns.size) return null
        if (turns.indices.any { content(turns[it]) != content(request.turns[it]) }) return null
        return request.turns.drop(turns.size).takeIf { it == newestTurns(request.turns) }
    }

    companion object {
        /** The chat after [answer] to [request], or null if the app gave no key for it. */
        fun after(request: ServerRequest, answer: ServerTurn.Assistant): LiveChat? {
            val kept = request.turns.map { turn -> if (turn is ServerTurn.User) turn.copy(media = turn.media.map { it.copy(data = it.data?.withoutBytes()) }) else turn }
            return request.chat?.let { LiveChat(it, fixedOf(request), kept + answer) }
        }

        private fun fixedOf(request: ServerRequest) = request.run {
            Fixed(instructions, tools, temperature, topP, topK, responseSchema != null, reasoningTokens > 0)
        }

        /** What must be equal. The position of a file and the spaces in JSON can differ between two requests. */
        private fun content(turn: ServerTurn): Any = when (turn) {
            is ServerTurn.User -> turn.text to turn.media.map { it.kind to it.data }
            is ServerTurn.Assistant -> turn.text to turn.calls.map { call -> Triple(call.callId, call.name, runCatching { MiniJson(call.arguments).parse() }.getOrDefault(call.arguments)) }
            is ServerTurn.ToolResult -> turn
        }
    }
}

/** What the model must answer: the last user turn, or all tool results at the end. The engine reads it as one message. */
internal fun newestTurns(turns: List<ServerTurn>): List<ServerTurn> = turns.takeLastWhile { it is ServerTurn.ToolResult }.ifEmpty { turns.takeLast(1) }
