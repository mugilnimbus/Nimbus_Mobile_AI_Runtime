package com.nimbus.ai.runtime.server

import com.nimbus.ai.runtime.server.queue.InLine
import com.nimbus.ai.runtime.server.queue.inTurn
import org.junit.Assert.assertEquals
import org.junit.Test

/** server.queue.turn: interactive before background, turns between the apps, and nobody waits for ever. */
class TurnsTest {
    private data class Waits(val name: String, override val uid: Int, override val background: Boolean = false, override val since: Long = 0) : InLine
    private fun order(vararg waiting: Waits, turns: Map<Int, Long> = emptyMap(), now: Long = 0) = inTurn(waiting.toList(), turns, now).joinToString(" ") { it.name }

    @Test fun appsTakeTurnsAndInsideOneAppTheOldestGoesFirst() =
        assertEquals("a1 b1 a2 b2 a3", order(Waits("a1", 1), Waits("a2", 1), Waits("a3", 1), Waits("b1", 2), Waits("b2", 2)))

    @Test fun theAppWhoseTurnIsLongestAgoGoesFirst() =
        assertEquals("c b a", order(Waits("a", 1), Waits("b", 2), Waits("c", 3), turns = mapOf(1 to 9, 2 to 8, 3 to 7)))

    @Test fun aPersonGoesBeforeBackgroundWorkAlsoOfTheSameApp() =
        assertEquals("a b index", order(Waits("index", 1, background = true), Waits("a", 1), Waits("b", 2)))

    @Test fun oldBackgroundWorkGoesFirstAndInTurns() =
        assertEquals("i1 j1 i2 person", order(
            Waits("i1", 1, true), Waits("i2", 1, true), Waits("j1", 2, true, 5), Waits("person", 3, since = 60_000), now = 60_005))

    @Test fun nothingWaits() = assertEquals("", order())
}
