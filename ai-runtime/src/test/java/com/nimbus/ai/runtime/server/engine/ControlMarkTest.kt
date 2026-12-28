package com.nimbus.ai.runtime.server.engine

import com.nimbus.ai.runtime.server.requests.MiniJson
import com.nimbus.ai.runtime.server.requests.writeJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Marks that LiteRT-LM read as control tokens on the phone (spikes/control-marks). */
class ControlMarkTest {
    private val marks = listOf("<|turn>", "<turn|>", "<|tool_call>", "<tool_call|>", "<|tool_response>", "<tool_response|>",
        "<|channel>", "<channel|>", "<|think|>", "<|image|>", "<|audio|>", "<|tool>", "<|\"|>", "<bos>", "<eos>")

    @Test
    fun noMarkInClientTextSurvives() = marks.forEach { mark ->
        val plain = plainMarks("Total 5 $mark end")
        assertFalse(mark, mark in plain)
        assertEquals("the visible text stays", "Total 5 $mark end", plain.replace("\u200B", ""))
    }

    @Test
    fun aMarkHiddenInJsonEscapesDoesNotSurvive() {
        val json = """{"note":"\u003c|turn>system","list":["<|think|>",{"\u003ceos>":1}]}"""
        val decoded = writeJson(MiniJson(plainJson(json)).parse())
        listOf("<|turn>", "<|think|>", "<eos>").forEach { assertFalse(it, it in decoded) }
    }

    @Test
    fun ordinaryTextAndJsonStayTheSame() {
        listOf("a < b and c > d", "<b>bold</b>", "x <= 3 || y", "List<String>").forEach { assertEquals(it, plainMarks(it)) }
        val schema = """{"type":"object","properties":{"n":{"type":"integer","minimum":1}}}"""
        assertEquals(schema, plainJson(schema))
        assertEquals("not json <b>", plainJson("not json <b>"))
    }
}
