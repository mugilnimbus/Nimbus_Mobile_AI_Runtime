package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Test

/** A chat an app carries over from another engine: only its opening background stays pinned. */
class CarriedChatTest {
    private fun turn(role: String, text: String) = RuntimeHistoryMessage(role, text)

    @Test fun onlyTheLeadingUserTurnsArePinned() {
        val history = listOf(turn("user", "ledger overview"), turn("user", "hi"), turn(RUNTIME_HISTORY_MODEL_ROLE, "hello"), turn("user", "and?"))
        assertEquals(2, openingTurns(history))
    }

    @Test fun aCarriedChatCompactsBeyondItsOpening() {
        val history = listOf(turn("user", "ledger overview"), turn(RUNTIME_HISTORY_MODEL_ROLE, "ok"), turn("user", "old"),
            turn(RUNTIME_HISTORY_MODEL_ROLE, "old reply"), turn("user", "new"), turn(RUNTIME_HISTORY_MODEL_ROLE, "new reply"))
        val kept = compactedRuntimeHistory(history, keepMessages = 2, pinnedTurns = openingTurns(history))
        assertEquals(listOf("ledger overview", "new", "new reply"), kept.map { it.content })
    }

    @Test fun nothingIsPinnedWithoutAnOpeningUserTurn() {
        assertEquals(0, openingTurns(listOf(turn(RUNTIME_HISTORY_MODEL_ROLE, "hello"))))
    }
}
