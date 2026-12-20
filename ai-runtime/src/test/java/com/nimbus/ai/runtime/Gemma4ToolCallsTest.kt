package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Gemma4ToolCallsTest {
    @Test
    fun aRealNpuReplyBecomesOneCallWithJsonArguments() {
        // The reply Gemma 4 E2B wrote on the NPU in the tool-call spike.
        val reply = "<|tool_call>call:add_expense{account:<|\"|>Bank account<|\"|>,amount:4,category:<|\"|>Coffee<|\"|>,note:<|\"|>Coffee<|\"|>}<tool_call|>"
        val (text, calls) = Gemma4ToolCalls.parse(reply)
        assertEquals("", text)
        assertEquals(1, calls.size)
        assertEquals("add_expense", calls[0].name)
        assertEquals("""{"account":"Bank account","amount":4,"category":"Coffee","note":"Coffee"}""", calls[0].argumentsJson)
        assertTrue(calls[0].id.startsWith("call_"))
    }

    @Test
    fun nestedValuesListsAndLiteralsConvert() {
        val (_, calls) = Gemma4ToolCalls.parse(
            "<|tool_call>call:find{range:{from:<|\"|>2026-01-01<|\"|>,to:null},tags:[<|\"|>a, b<|\"|>,2.5,true],limit:-3}<tool_call|>"
        )
        assertEquals("""{"range":{"from":"2026-01-01","to":null},"tags":["a, b",2.5,true],"limit":-3}""", calls.single().argumentsJson)
    }

    @Test
    fun textAroundCallsIsKeptAndSeveralCallsAreRead() {
        val (text, calls) = Gemma4ToolCalls.parse(
            "Checking. <|tool_call>call:a{}<tool_call|><|tool_call>call:b{x:1}<tool_call|>"
        )
        assertEquals("Checking.", text)
        assertEquals(listOf("a", "b"), calls.map { it.name })
        assertEquals("{}", calls[0].argumentsJson)
    }

    @Test
    fun plainTextHasNoCallsAndBrokenCallsAreDropped() {
        assertEquals("Compound interest grows." to emptyList<ToolCallItem>(), Gemma4ToolCalls.parse("Compound interest grows."))
        assertTrue(Gemma4ToolCalls.parse("<|tool_call>call:bad{amount:<|\"|>4}<tool_call|>").second.isEmpty())
    }

    @Test
    fun streamingFilterHidesMarkupEvenWhenTheMarkIsSplit() {
        val shown = StringBuilder()
        val filter = ToolMarkupFilter { shown.append(it) }
        listOf("Sure", ". <|tool", "_call>call:a{}", "<tool_call|>").forEach(filter::accept)
        filter.finish()
        assertEquals("Sure. ", shown.toString())
    }

    @Test
    fun streamingFilterPassesTextThatOnlyLooksLikeAMark() {
        val shown = StringBuilder()
        val filter = ToolMarkupFilter { shown.append(it) }
        listOf("a <|t", "able> b").forEach(filter::accept)
        filter.finish()
        assertEquals("a <|table> b", shown.toString())
    }

    @Test
    fun jsonWriterEscapes() {
        assertEquals("""{"q":"a\"b\\c\n","n":[1,2.5,null,false]}""", writeJson(linkedMapOf("q" to "a\"b\\c\n", "n" to listOf(1, 2.5, null, false))))
    }
}
