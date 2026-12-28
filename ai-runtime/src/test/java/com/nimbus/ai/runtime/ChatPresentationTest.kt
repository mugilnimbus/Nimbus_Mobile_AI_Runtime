package com.nimbus.ai.runtime

import com.nimbus.ai.runtime.models.ChatMessage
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

    @Test
    fun `formulas become plain text`() {
        assertEquals("48175", readableMathText("$\\mathbf{48175}$"))
        assertEquals("x = (a + b)/2 ≤ 3", readableMathText("$$ x = \\frac{a + b}{2} \\le 3 $$"))
        assertEquals("(x)² + 10¹²", readableMathText("\\(\\left(x\\right)^2 + 10^{12}\\)"))
        assertEquals("√2 is 1.41", readableMathText("$\\sqrt{2}$ is 1.41"))
    }

    @Test
    fun `prices, names and code are not formulas`() {
        listOf("It costs \$5 and \$6.", "\$5, \$10 or \$20", "file_1 and user_id_22", "`\$x_1\$` stays", "C:\\temp\\new_2").forEach { assertEquals(it, readableMathText(it)) }
    }

    @Test
    fun `a numbered list goes on after its details`() {
        val blocks = parseMarkdownBlocks("1. One\n   - detail\n2. Two\n\n3. Three")
        assertEquals(listOf(1, 1, 2, 3), blocks.map { (it as MarkdownBlock.ListItems).first })
        assertEquals(listOf(0, 1, 0, 0), blocks.map { (it as MarkdownBlock.ListItems).level })
    }

    @Test
    fun `lines of an address stay lines`() = assertEquals("Main St 1\nBerlin", (parseMarkdownBlocks("Main St 1\nBerlin").single() as MarkdownBlock.Paragraph).text)

    @Test
    fun `an answer goes back to the model exactly as it came`() {
        val message = writtenMessage(" Hello \n", " why ").single()
        assertEquals("Hello", message.text)
        assertEquals("why", message.reasoning)
        assertEquals(" Hello \n", message.written)
    }

    @Test
    fun `an answer stopped before its first word adds no message`() {
        assertEquals(emptyList<ChatMessage>(), writtenMessage(""))
        assertEquals(emptyList<ChatMessage>(), writtenMessage(" \n"))
        assertEquals("Miso", writtenMessage("Miso").single().text)
    }
}
