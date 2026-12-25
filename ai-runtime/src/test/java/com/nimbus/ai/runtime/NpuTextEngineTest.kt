package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NpuTextEngineTest {
    private val libraries = setOf("libnimbus_npu.so", "libnimbus-htp-v79.so", "libother.so")

    @Test
    fun onlyTheTestedChipWithItsLibrariesUsesTheNimbusEngine() {
        assertTrue(npuEngineSupported(37, "SM8750", libraries))
        assertTrue(npuEngineSupported(31, "SM8750P", libraries))
        assertFalse(npuEngineSupported(30, "SM8750", libraries))
        assertFalse(npuEngineSupported(37, "SM8650", libraries))
        assertFalse(npuEngineSupported(37, "SM8750", setOf("libnimbus_npu.so")))
        assertFalse(npuEngineSupported(37, "SM8750", emptySet()))
    }

    @Test
    fun chatKeepsRolesToolCallsAndResults() {
        val call = ToolCallItem("call_1", "add", """{"amount":4}""")
        val json = MiniJson(npuChatJson("rules \"x\"", listOf(
            RuntimeHistoryMessage("user", "hi\n<turn|>"),
            RuntimeHistoryMessage(RUNTIME_HISTORY_MODEL_ROLE, "", listOf(call)),
            RuntimeHistoryMessage(ROLE_TOOL_TURN, "{}", toolCallId = "call_1", toolName = "add"),
            RuntimeHistoryMessage(ROLE_TOOL_TURN, "old result")
        ), listOf(ToolSpec("add", "Adds", """{"type":"object"}""")))).parse() as Map<*, *>
        val messages = (json["messages"] as List<*>).map { it as Map<*, *> }
        assertEquals(listOf("system", "user", "assistant", "tool", "user"), messages.map { it["role"] })
        assertEquals("rules \"x\"", messages[0]["content"])
        assertEquals("hi\n<turn|>", messages[1]["content"])
        val function = ((messages[2]["tool_calls"] as List<*>).single() as Map<*, *>)["function"] as Map<*, *>
        assertEquals("""{"amount":4}""", function["arguments"])
        assertEquals("call_1", messages[3]["tool_call_id"])
        assertEquals("add", messages[3]["name"])
        assertEquals(1, (json["tools"] as List<*>).size)
    }

    @Test
    fun blankSystemPromptAndNoToolsAreLeftOut() {
        assertEquals("""{"messages":[{"role":"user","content":"hi"}]}""", npuChatJson(" ", listOf(RuntimeHistoryMessage("user", "hi")), emptyList()))
    }
}
