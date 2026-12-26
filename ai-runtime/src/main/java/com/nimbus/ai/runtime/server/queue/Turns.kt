package com.nimbus.ai.runtime.server.queue

/** A request in line, as far as its turn depends on it. */
internal interface InLine {
    val uid: Int
    val background: Boolean
    /** When it joined the line. */
    val since: Long
}

/** After this wait a background request goes next, so it is never pushed back for ever. */
internal const val BACKGROUND_PATIENCE_MS = 60_000L

/**
 * The order in which [waiting] will run if nothing new arrives. Interactive requests go first, and inside one priority
 * the app whose last turn is the longest ago. [waiting] is in order of arrival, [lastTurn] holds a rising number for each app.
 */
internal fun <T : InLine> inTurn(waiting: List<T>, lastTurn: Map<Int, Long>, now: Long): List<T> {
    val left = waiting.toMutableList()
    val turns = HashMap(lastTurn)
    var turn = turns.values.maxOrNull() ?: 0
    return List(waiting.size) {
        val first = left.filter { it.background && now - it.since >= BACKGROUND_PATIENCE_MS }.ifEmpty { left.filterNot { it.background } }.ifEmpty { left }
        first.minBy { turns[it.uid] ?: 0 }.also { left.remove(it); turns[it.uid] = ++turn }
    }
}
