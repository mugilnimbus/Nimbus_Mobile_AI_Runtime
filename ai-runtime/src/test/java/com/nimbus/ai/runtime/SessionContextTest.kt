package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionContextTest {
    @Test
    fun theDefaultContextIs8K() = assertEquals(8_192, RuntimeSettings().contextTokens)

    @Test
    fun aChatFitsOnlyWithRoomForTheReply() {
        assertTrue(sessionContextHasCapacity(6_000, 200, 384, 8_192))
        assertFalse(sessionContextHasCapacity(6_000, 200, 384, 4_096))
    }

    @Test
    fun compactionKeepsPinnedTurnsAndNeverStartsWithAToolResult() {
        val call = ToolCallItem("c", "t", "{}")
        val history = listOf(
            RuntimeHistoryMessage("user", "ledger overview"),
            RuntimeHistoryMessage("user", "q1"),
            RuntimeHistoryMessage(RUNTIME_HISTORY_MODEL_ROLE, "", listOf(call)),
            RuntimeHistoryMessage(ROLE_TOOL_TURN, "{}", toolCallId = "c", toolName = "t"),
            RuntimeHistoryMessage(RUNTIME_HISTORY_MODEL_ROLE, "a1"),
            RuntimeHistoryMessage("user", "q2"),
            RuntimeHistoryMessage(RUNTIME_HISTORY_MODEL_ROLE, "a2")
        )
        assertEquals(listOf("ledger overview", "q2", "a2"), compactedRuntimeHistory(history, keepMessages = 4, pinnedTurns = 1).map { it.content })
        assertEquals(listOf("ledger overview", "q2", "a2"), compactedRuntimeHistory(history, keepMessages = 2, pinnedTurns = 1).map { it.content })
    }
}
