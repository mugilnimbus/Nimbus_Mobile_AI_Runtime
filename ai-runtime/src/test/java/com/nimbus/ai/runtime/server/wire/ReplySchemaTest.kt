package com.nimbus.ai.runtime.server.wire

import com.nimbus.ai.runtime.server.requests.ServerFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The reply schema of docs/API.md. */
class ReplySchemaTest {
    private val invoice = """{"type":"object","additionalProperties":false,"required":["shop","lines"],"properties":{
        "shop":{"type":["string","null"],"description":"Name"},"kind":{"enum":["sale","refund"]},
        "lines":{"type":"array","minItems":1,"maxItems":2,"items":{"type":"object","properties":{"count":{"type":"integer"},"price":{"type":"number"}},"required":["price"]}}}}"""
    private fun refusal(schema: String) = assertThrows(ServerFailure::class.java) { ReplySchema.check(schema) }

    @Test fun `an unknown keyword is refused by name`() {
        ReplySchema.check(invoice)
        val failure = refusal("""{"type":"object","properties":{"a":{"type":"string","pattern":"x"}}}""")
        assertEquals("UNSUPPORTED_OPTION", failure.code)
        assertTrue(failure.message!!.contains("pattern"))
        assertEquals("UNSUPPORTED_OPTION", refusal("""{"type":"date"}""").code)
        assertEquals("UNSUPPORTED_OPTION", refusal("""{"type":"object","additionalProperties":true}""").code)
    }

    @Test fun `a property can have the name of a keyword`() = ReplySchema.check("""{"type":"object","properties":{"pattern":{"type":"string"}}}""")

    @Test fun `a schema that contradicts itself is refused`() {
        assertEquals("INVALID_REQUEST", refusal("""{"type":"object","required":["a"]}""").code)
        assertEquals("INVALID_REQUEST", refusal("""{"type":"array","items":"text"}""").code)
        assertEquals("INVALID_REQUEST", refusal("""{"type":"array","minItems":-1}""").code)
        assertEquals("INVALID_REQUEST", refusal("""{"enum":[]}""").code)
    }

    @Test fun `an answer is checked against every rule`() {
        fun fits(answer: String) = ReplySchema.matches(answer, invoice)
        assertTrue(fits("""{"shop":null,"kind":"sale","lines":[{"count":2,"price":4.5}]}"""))
        listOf("", "text", """{"shop":"A"}""", """{"shop":1,"lines":[{"price":1}]}""", """{"shop":"A","lines":[]}""", """{"shop":"A","lines":[{"price":1},{"price":1},{"price":1}]}""",
            """{"shop":"A","lines":[{"price":"1"}]}""", """{"shop":"A","lines":[{"price":1,"count":1.5}]}""", """{"shop":"A","kind":"x","lines":[{"price":1}]}""",
            """{"shop":"A","lines":[{"price":1}],"more":1}""", """{"shop":"A","lines":[{"price":1}]""").forEach { assertFalse(it, fits(it)) }
    }
}
