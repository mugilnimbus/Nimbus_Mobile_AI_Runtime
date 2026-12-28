package com.nimbus.ai.runtime.server.conversation

import com.nimbus.ai.runtime.server.requests.ServerRequest
import com.nimbus.ai.runtime.server.requests.ServerTurn

/**
 * The first turn that the model reads when a chat is too long for the context. The turns before it are left out.
 * Instructions and tools always stay, and so does the newest question with everything after it.
 *
 * The engine must read a chat again without its first turns, so many leave at once: half of what can leave.
 *
 * @param room the most tokens that leave space for the whole answer.
 * @param count the engine's exact tokens of the request from one turn on, or null if it gives none. Nothing is left out then.
 */
internal fun rollingStart(turns: List<ServerTurn>, room: Int, count: (Int) -> Int?): Int {
    val starts = exchanges(turns)
    if (starts.size == 1 || (count(0) ?: return 0) <= room) return 0
    val least = count(starts.last()) ?: return 0
    val target = least + (room - least).coerceAtLeast(0) / 2
    var tooLong = 0
    var fits = starts.lastIndex
    while (fits - tooLong > 1) {
        val middle = (tooLong + fits) / 2
        if ((count(starts[middle]) ?: return 0) <= target) fits = middle else tooLong = middle
    }
    return starts[fits]
}

/** Where each question begins. Its answer, tool calls and tool results belong to it, so they stay or leave together. */
private fun exchanges(turns: List<ServerTurn>): List<Int> =
    listOf(0) + turns.indices.filter { it > 0 && turns[it] is ServerTurn.User && turns[it - 1] !is ServerTurn.User }

/** Where the newest question begins. Nothing from there on can be left out. */
internal fun newestQuestion(turns: List<ServerTurn>): Int = exchanges(turns).last()

/** More tokens than [request] can have. Most chats are far below the context, so the engine need not count them. */
internal fun mostTokens(request: ServerRequest): Int = mostTokens(request.turns) + bytes(request.instructions.orEmpty()) + MARKS +
    request.tools.sumOf { bytes(it.name) + bytes(it.description) + bytes(it.parametersJson) + MARKS }

/** Each token has one byte or more, and the marks around a turn are a few tokens. */
internal fun mostTokens(turns: List<ServerTurn>): Int = turns.sumOf { turn ->
    MARKS + when (turn) {
        is ServerTurn.User -> bytes(turn.text) + turn.media.size * MEDIA
        is ServerTurn.Assistant -> bytes(turn.text) + turn.calls.sumOf { bytes(it.name) + bytes(it.arguments) + MARKS }
        is ServerTurn.ToolResult -> bytes(turn.toolName) + bytes(turn.output)
    }
}

private fun bytes(text: String) = text.encodeToByteArray().size

private const val MARKS = 32
/** A picture takes about 260 tokens and 30 s of sound about 750. */
private const val MEDIA = 1_200
