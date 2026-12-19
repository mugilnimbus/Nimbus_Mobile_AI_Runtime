package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonSchemaGrammarTest {
    private fun reply(type: String, fields: String, required: String) =
        """{"type":"object","properties":{"type":{"const":"$type"},$fields},"required":["type",$required],"additionalProperties":false}"""

    /** The shape of Venusta's reply schema (FinanceAssistantTools.replySchema). */
    private val venusta = """{"anyOf":[""" +
        reply("tool_call", """"id":{"type":"string"},"name":{"enum":["add_expense","list_accounts"]},"arguments":{"type":"object"}""", """"id","name","arguments"""") + "," +
        reply("final", """"message":{"type":"string"}""", """"message"""") + "," +
        reply("clarification", """"message":{"type":"string"}""", """"message"""") + "]}"

    @Test
    fun venustaReplySchemaBecomesAGrammarWithEveryReplyType() {
        val grammar = JsonSchemaGrammar.toGbnf(venusta)
        assertNotNull(grammar)
        grammar!!
        assertTrue(grammar.startsWith("root ::= ("))
        listOf("tool_call", "final", "clarification", "add_expense", "list_accounts").forEach { word ->
            assertTrue("missing $word", grammar.contains("\\\"$word\\\""))
        }
        // Each rule is defined once, and every rule it names is defined.
        val defined = grammar.lines().filter { it.contains(" ::= ") }.map { it.substringBefore(" ::= ") }
        assertEquals(defined.size, defined.toSet().size)
        val used = Regex("[a-z][a-z0-9-]*-[0-9]+").findAll(grammar).map { it.value }.toSet()
        assertTrue((used - defined.toSet()).isEmpty())
    }

    @Test
    fun propertiesKeepTheSchemaOrder() {
        val grammar = JsonSchemaGrammar.toGbnf(reply("final", """"message":{"type":"string"}""", """"message""""))!!
        val root = grammar.lines().first()
        assertTrue(root.startsWith("root ::= \"{\""))
        assertTrue(root.indexOf("\\\"type\\\"") < root.indexOf("\\\"message\\\""))
    }

    @Test
    fun optionalPropertiesAreOptional() {
        val grammar = JsonSchemaGrammar.toGbnf(
            """{"type":"object","properties":{"a":{"type":"integer"},"b":{"type":"boolean"}},"required":["a"],"additionalProperties":false}"""
        )!!
        val root = grammar.lines().first()
        assertTrue(root.contains("( \",\" ws \"\\\"b\\\"\""))
    }

    @Test
    fun unsupportedKeywordsFallBackToTheGpuEngine() {
        assertNull(JsonSchemaGrammar.toGbnf("""{"type":"string","pattern":"^[0-9]+$"}"""))
        assertNull(JsonSchemaGrammar.toGbnf("""{"${'$'}ref":"#/defs/x"}"""))
        assertNull(JsonSchemaGrammar.toGbnf("""{"type":"object","properties":{"a":{"type":"string"}},"required":["b"]}"""))
        assertNull(JsonSchemaGrammar.toGbnf("not json"))
    }

    @Test
    fun arraysEnumsAndConstants() {
        val grammar = JsonSchemaGrammar.toGbnf(
            """{"type":"array","items":{"enum":["a",1,true,null]}}"""
        )!!
        assertTrue(grammar.contains("(\"\\\"a\\\"\" ws | \"1\" ws | \"true\" ws | \"null\" ws)"))
    }

    @Test
    fun miniJsonKeepsKeyOrderAndEscapes() {
        val parsed = MiniJson("""{"z":1,"a":{"q":"x\"yA"},"m":[1.5,false]}""").parse() as Map<*, *>
        assertEquals(listOf("z", "a", "m"), parsed.keys.toList())
        assertEquals("x\"yA", (parsed["a"] as Map<*, *>)["q"])
        assertEquals(listOf(1.5, false), parsed["m"])
    }
}
