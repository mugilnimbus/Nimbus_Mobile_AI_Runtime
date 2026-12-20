package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NpuBackendTest {
    private fun npu(
        choice: RuntimeBackend = RuntimeBackend.AUTO,
        pack: Boolean = true,
        crashed: Boolean = false,
        media: Boolean = false,
        schema: Boolean = true
    ) = runsOnNpu(choice, pack, crashed, media, schema)

    @Test
    fun autoAndNpuRunTextOnTheNpuWhenThePackIsInstalled() {
        assertTrue(npu(RuntimeBackend.AUTO))
        assertTrue(npu(RuntimeBackend.NPU))
    }

    @Test
    fun gpuAndCpuChoicesNeverUseTheNpu() {
        assertFalse(npu(RuntimeBackend.GPU))
        assertFalse(npu(RuntimeBackend.CPU))
    }

    @Test
    fun eachMissingConditionKeepsTheRequestOnLiteRt() {
        assertFalse(npu(pack = false))
        assertFalse(npu(crashed = true))
        assertFalse(npu(media = true))
        assertFalse(npu(schema = false))
    }

    @Test
    fun npuChoiceStillHasALiteRtFallbackOrder() {
        assertEquals(listOf(RuntimeBackend.GPU, RuntimeBackend.CPU), runtimeBackendOrder(RuntimeBackend.NPU, setOf(ModelCapability.TEXT)))
    }

    @Test
    fun npuPackIsPinnedAndAcceleratesGemma4E2B() {
        val pack = publicModels.single { it.isNpuPack }
        assertEquals("gemma-4-e2b-it", pack.accelerates)
        assertTrue(publicModels.any { it.id == pack.accelerates && !it.isNpuPack })
        assertEquals(".gguf", pack.fileExtension)
        assertTrue(pack.url.contains("/resolve/2a8538c2e2d4687953a86c422c7c623cfd022880/"))
        assertEquals("8e30dff3ac4c8434c49a7036fa15564bdbb6044e42bf04550bf1a096ad7e6a52", pack.sha256)
        val draft = assertNotNull(pack.companion).let { pack.companion!! }
        assertTrue(draft.url.startsWith("https://") && draft.url.contains("/resolve/2a8538c2e2d4687953a86c422c7c623cfd022880/"))
        assertEquals(64, draft.sha256.length)
        assertTrue(pack.expectedBytes < RuntimeModelStore.MAX_MODEL_BYTES)
    }

    @Test
    fun npuChatKeepsRolesOrderAndToolTurns() {
        val call = ToolCallItem("call_1", "spending_summary", """{"period":"this_month"}""")
        val messages = genieMessages(
            "system text",
            listOf(
                RuntimeHistoryMessage("user", "hi"),
                RuntimeHistoryMessage(RUNTIME_HISTORY_MODEL_ROLE, "", listOf(call)),
                RuntimeHistoryMessage(ROLE_TOOL_TURN, """{"total":3}""", toolCallId = "call_1", toolName = "spending_summary"),
                RuntimeHistoryMessage(ROLE_TOOL_TURN, "<tool_result tool_call_id=\"x\">old</tool_result>")
            )
        )
        assertEquals(listOf("system", "user", "assistant", "tool", "user"), messages.map { it.role })
        assertEquals("spending_summary", messages[2].toolCalls.single().name)
        assertEquals("call_1", messages[3].toolCallId)
        assertEquals("spending_summary", messages[3].toolName)
    }

    @Test
    fun toolsBecomeOpenAiFunctionTools() {
        assertEquals(
            """[{"type":"function","function":{"name":"a","description":"Adds \"x\"","parameters":{"type":"object"}}}]""",
            openAiToolsJson(listOf(ToolSpec("a", "Adds \"x\"", """{"type":"object"}""")))
        )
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
