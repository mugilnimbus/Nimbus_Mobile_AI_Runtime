package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPresentationTest {
    @Test
    fun `completed qwen reasoning is separated from the answer`() {
        val result = presentModelResponse("<think>Work it out privately</think>\nHello there")
        assertEquals("Hello there", result.answer)
        assertEquals("Work it out privately", result.reasoning)
        assertTrue(result.hasReasoning)
        assertTrue(result.reasoningComplete)
    }

    @Test
    fun `streaming reasoning is progress rather than an answer`() {
        val result = presentModelResponse("<think>Still calculating")
        assertEquals("", result.answer)
        assertEquals("Still calculating", result.reasoning)
        assertFalse(result.reasoningComplete)
    }

    @Test
    fun `plain model output remains unchanged`() {
        assertEquals("A direct answer", finalChatMessage("A direct answer").answer)
    }

    @Test
    fun `reasoning-only output gets an actionable explanation`() {
        val result = finalChatMessage("<think>Too much internal work</think>")
        assertTrue(result.answer.contains("response limit"))
        assertEquals("Too much internal work", result.reasoning)
    }

    @Test
    fun `stream buffer is bounded`() {
        val stream = BoundedStreamingText(5)
        assertEquals("abc", stream.append("abc"))
        assertEquals("abcde", stream.append("de"))
        val failure = runCatching { stream.append("f") }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
    }

    @Test
    fun `model sections never reuse lazy list keys`() {
        assertFalse(modelListKey("installed", "same") == modelListKey("catalog", "same"))
    }

    @Test
    fun `markdown table is parsed into responsive rows instead of raw pipes`() {
        val blocks = parseMarkdownBlocks(
            """
                ### Summary Table

                | Feature | Description |
                | :--- | :--- |
                | **What it is** | A statistical method. |
                | **Core output** | A line. |
            """.trimIndent()
        )

        assertEquals(MarkdownBlock.Heading(3, "Summary Table"), blocks[0])
        val table = blocks[1] as MarkdownBlock.Table
        assertEquals(listOf("Feature", "Description"), table.headers)
        assertEquals(2, table.rows.size)
        assertEquals("**What it is**", table.rows[0][0])
    }

    @Test
    fun `latex-like model text is made readable without raw delimiters`() {
        assertEquals("Intercept (β₀), slope (β₁), error (ε)", readableMathText("Intercept ($\\beta_0$), slope ($\\beta_1$), error ($\\epsilon$)"))
    }

}
