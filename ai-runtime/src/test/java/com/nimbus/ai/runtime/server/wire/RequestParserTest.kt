package com.nimbus.ai.runtime.server.wire

import com.nimbus.ai.runtime.server.requests.EmbeddingRequest
import com.nimbus.ai.runtime.server.requests.Media
import com.nimbus.ai.runtime.server.requests.MediaKind
import com.nimbus.ai.runtime.server.requests.ServerFailure
import com.nimbus.ai.runtime.server.requests.ServerTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** server.gate.limits: the request format of docs/API.md. */
class RequestParserTest {
    private val hi = """{"type":"message","role":"user","content":[{"type":"input_text","text":"Hi"}]}"""
    private fun parse(extra: String = "", input: String = hi) = RequestParser.parse("""{"input":[$input]$extra}""")
    private fun code(action: () -> Unit) = assertThrows(ServerFailure::class.java) { action() }.code

    @Test fun `the defaults are those of the contract`() {
        val request = parse()
        assertEquals(listOf(ServerTurn.User("Hi")), request.turns)
        assertEquals(1_024, request.maxOutputTokens)
        assertEquals(240_000, request.timeoutMs)
        assertEquals(0.7, request.temperature, 0.0)
        assertEquals(null, request.seed)
    }

    @Test fun `a tool conversation keeps its calls and names`() {
        val turns = parse(input = """$hi,
            {"type":"message","role":"assistant","content":[{"type":"output_text","text":"Looking"}]},
            {"type":"function_call","call_id":"a","name":"find","arguments":"{\"n\":1}"},
            {"type":"function_call","call_id":"b","name":"list","arguments":"{}"},
            {"type":"function_call_output","call_id":"b","output":"two"},
            {"type":"function_call_output","call_id":"a","output":"one"}""").turns
        assertEquals(listOf("find", "list"), (turns[1] as ServerTurn.Assistant).calls.map { it.name })
        assertEquals(ServerTurn.ToolResult("b", "list", "two"), turns[2])
        assertEquals(ServerTurn.ToolResult("a", "find", "one"), turns[3])
    }

    @Test fun `an unknown field is refused by name`() {
        val failure = assertThrows(ServerFailure::class.java) { parse(""","top_x":1""") }
        assertEquals("UNSUPPORTED_OPTION", failure.code)
        assertTrue(failure.message!!.contains("top_x"))
    }

    @Test fun `numbers outside their range are refused`() {
        listOf(""","max_output_tokens":31""", ""","max_output_tokens":8193""", ""","temperature":2.1""", ""","top_p":0""", ""","top_k":0""",
            ""","timeout_ms":4999""", ""","timeout_ms":600001""", ""","max_output_tokens":"5"""", ""","top_k":1.5""")
            .forEach { assertEquals(it, "INVALID_REQUEST", code { parse(it) }) }
    }

    @Test fun `a conversation must end with something to answer`() {
        assertEquals("INVALID_REQUEST", code { parse(input = "") })
        assertEquals("INVALID_REQUEST", code { parse(input = """$hi,{"type":"message","role":"assistant","content":[{"type":"output_text","text":"x"}]}""") })
        assertEquals("INVALID_REQUEST", code { parse(input = """{"type":"function_call_output","call_id":"zz","output":"x"}""") })
    }

    @Test fun `a schema and tools cannot be used together`() {
        val tools = ""","tools":[{"type":"function","name":"f","parameters":{"type":"object"}}]"""
        assertEquals("UNSUPPORTED_OPTION", code { parse("""$tools,"response_schema":{"type":"object"}""") })
        assertTrue(parse("""$tools,"tool_choice":"none"""").tools.isEmpty())
    }

    @Test fun `limits on size are kept`() {
        assertEquals("INPUT_TOO_LARGE", code { parse(""","instructions":"${"x".repeat(32_001)}"""") })
        assertEquals("INPUT_TOO_LARGE", code { parse(""","conversation_key":"${"x".repeat(65)}"""") })
    }

    @Test fun `pictures and sounds point to their attachments`() {
        fun request(content: String, files: Int) = RequestParser.parse("""{"input":[{"type":"message","role":"user","content":[$content]}]}""", files)
        val both = """{"type":"input_image","file":1},{"type":"input_text","text":"Read"},{"type":"input_audio","file":0}"""
        assertEquals(ServerTurn.User("Read", listOf(Media(MediaKind.IMAGE, 1), Media(MediaKind.AUDIO, 0))), request(both, 2).turns.single())
        assertEquals("a file is missing", "INVALID_REQUEST", code { request(both, 1) })
        assertEquals("a file is not used", "INVALID_REQUEST", code { request(both, 3) })
        assertEquals("one file twice", "INVALID_REQUEST", code { request("""{"type":"input_image","file":0},{"type":"input_image","file":0}""", 1) })
        assertEquals("no position", "INVALID_REQUEST", code { request("""{"type":"input_image"}""", 1) })
        assertEquals("a picture of the assistant", "UNSUPPORTED_OPTION", code {
            RequestParser.parse("""{"input":[{"type":"message","role":"assistant","content":[{"type":"input_image","file":0}]},$hi]}""", 1)
        })
    }

    @Test fun `reasoning and the chat key are read`() {
        val request = parse(""","reasoning_tokens":512,"conversation_key":"chat-1"""")
        assertEquals(512, request.reasoningTokens)
        assertEquals("chat-1", request.chat?.key)
        assertEquals("INVALID_REQUEST", code { parse(""","reasoning_tokens":8193""") })
        assertEquals(null, parse().chat)
    }

    @Test fun `each turn knows its place in the input of the client`() {
        val call = """{"type":"function_call","call_id":"a","name":"find","arguments":"{}"}"""
        val result = """{"type":"function_call_output","call_id":"a","output":"x"}"""
        val said = """{"type":"message","role":"assistant","content":[{"type":"output_text","text":"I look"}]}"""
        val request = parse(input = "$hi,$said,$call,$result,$hi")
        assertEquals("the words and the call are one turn of the model", 4, request.turns.size)
        assertEquals(listOf(0, 1, 3, 4), request.inputItems)
    }

    @Test fun `broken and very deep JSON is refused without quoting it`() {
        val failure = assertThrows(ServerFailure::class.java) { RequestParser.parse("{\"input\": secret words") }
        assertEquals("INVALID_REQUEST", failure.code)
        assertFalse(failure.message!!.contains("secret"))
        assertEquals("INVALID_REQUEST", code { RequestParser.parse("{\"input\":" + "[".repeat(200_000)) })
        assertEquals("brackets inside a text do not count", 1, parse(input = hi.replace("Hi", "[".repeat(500))).turns.size)
    }

    @Test fun inputsForVectorsAreChecked() {
        fun embed(json: String, files: Int = 0) = RequestParser.parseEmbeddings(json, files)
        fun text(value: String) = """{"content":[{"type":"input_text","text":"$value"}]}"""
        fun media(vararg files: Int, type: String = "input_image") = """{"content":[${files.joinToString { """{"type":"$type","file":$it}""" }}]}"""
        assertEquals(EmbeddingRequest(listOf(ServerTurn.User("a"), ServerTurn.User("b")), 768), embed("""{"input":[${text("a")},${text("b")}]}"""))
        assertEquals(EmbeddingRequest(listOf(ServerTurn.User("a")), 256, 9_000, background = true), embed("""{"input":[${text("a")}],"dimensions":256,"timeout_ms":9000,"priority":"background"}"""))
        assertEquals("a picture needs no text", listOf(Media(MediaKind.IMAGE, 0)), embed("""{"input":[${media(0)}]}""", 1).inputs.single().media)
        listOf("""{"input":[]}""", """{"input":["a"]}""", """{"input":[${text("  ")}]}""", """{"input":[{"content":[]}]}""", """{"input":"a"}""", """{"input":[${text("a")}],"dimensions":100}""")
            .forEach { assertEquals(it, "INVALID_REQUEST", code { embed(it) }) }
        assertEquals("a file that nobody names", "INVALID_REQUEST", code { embed("""{"input":[${text("a")}]}""", 1) })
        assertEquals("a name without a file", "INVALID_REQUEST", code { embed("""{"input":[${media(1)}]}""", 1) })
        assertEquals("INPUT_TOO_LARGE", code { embed("""{"input":[${List(65) { text("a") }.joinToString()}]}""") })
        assertEquals("INPUT_TOO_LARGE", code { embed("""{"input":[${text("x".repeat(8_001))}]}""") })
        assertEquals(8, embed("""{"input":[${media(*IntArray(8) { it })}]}""", 8).inputs.single().media.size)
        assertEquals("INPUT_TOO_LARGE", code { embed("""{"input":[${media(*IntArray(9) { it })}]}""", 9) })
        assertEquals("UNSUPPORTED_OPTION", code { embed("""{"input":[${text("a")}],"model":"x"}""") })
    }

    @Test fun thePriorityIsKnownToTheQueue() {
        assertEquals(false, parse().background)
        assertEquals(true, parse(""","priority":"background"""").background)
        assertEquals("UNSUPPORTED_OPTION", code { parse(""","priority":"first"""") })
    }
}
