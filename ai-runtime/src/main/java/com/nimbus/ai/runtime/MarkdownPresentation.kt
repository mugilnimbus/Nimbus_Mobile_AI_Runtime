package com.nimbus.ai.runtime

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class ListItems(val ordered: Boolean, val items: List<String>) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class Code(val language: String, val text: String) : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data object Divider : MarkdownBlock
}

/** Small, deterministic Markdown parser for model output. It deliberately covers
 * the structures that on-device chat models commonly emit without adding a WebView. */
fun parseMarkdownBlocks(source: String): List<MarkdownBlock> {
    val lines = source.replace("\r\n", "\n").replace('\r', '\n').lines()
    val blocks = mutableListOf<MarkdownBlock>()
    var index = 0
    while (index < lines.size) {
        val line = lines[index]
        if (line.isBlank()) { index++; continue }

        if (line.trimStart().startsWith("```")) {
            val marker = line.trimStart()
            val language = marker.removePrefix("```").trim()
            val content = mutableListOf<String>()
            index++
            while (index < lines.size && !lines[index].trimStart().startsWith("```")) content += lines[index++]
            if (index < lines.size) index++
            blocks += MarkdownBlock.Code(language, content.joinToString("\n"))
            continue
        }

        val heading = Regex("^(#{1,6})\\s+(.+)$").matchEntire(line.trim())
        if (heading != null) {
            blocks += MarkdownBlock.Heading(heading.groupValues[1].length, heading.groupValues[2].trim())
            index++
            continue
        }

        if (Regex("^([-*_])(?:\\s*\\1){2,}\\s*$").matches(line.trim())) {
            blocks += MarkdownBlock.Divider
            index++
            continue
        }

        if (index + 1 < lines.size && isTableRow(line) && isTableSeparator(lines[index + 1])) {
            val headers = tableCells(line)
            val rows = mutableListOf<List<String>>()
            index += 2
            while (index < lines.size && isTableRow(lines[index]) && lines[index].isNotBlank()) {
                rows += tableCells(lines[index], headers.size)
                index++
            }
            blocks += MarkdownBlock.Table(headers, rows)
            continue
        }

        val bullet = Regex("^\\s*[-+*]\\s+(.+)$")
        val ordered = Regex("^\\s*\\d+[.)]\\s+(.+)$")
        val firstBullet = bullet.matchEntire(line)
        val firstOrdered = ordered.matchEntire(line)
        if (firstBullet != null || firstOrdered != null) {
            val orderedList = firstOrdered != null
            val pattern = if (orderedList) ordered else bullet
            val items = mutableListOf<String>()
            while (index < lines.size) {
                val match = pattern.matchEntire(lines[index]) ?: break
                items += match.groupValues[1].trim()
                index++
            }
            blocks += MarkdownBlock.ListItems(orderedList, items)
            continue
        }

        if (line.trimStart().startsWith('>')) {
            val quoted = mutableListOf<String>()
            while (index < lines.size && lines[index].trimStart().startsWith('>')) {
                quoted += lines[index].trimStart().removePrefix(">").trimStart()
                index++
            }
            blocks += MarkdownBlock.Quote(quoted.joinToString("\n"))
            continue
        }

        val paragraph = mutableListOf(line.trim())
        index++
        while (index < lines.size && lines[index].isNotBlank() && !startsBlock(lines, index)) {
            paragraph += lines[index].trim()
            index++
        }
        blocks += MarkdownBlock.Paragraph(paragraph.joinToString(" "))
    }
    return blocks
}

fun readableMathText(source: String): String {
    var text = source
        .replace("\\beta", "β").replace("\\alpha", "α").replace("\\gamma", "γ")
        .replace("\\delta", "δ").replace("\\epsilon", "ε").replace("\\theta", "θ")
        .replace("\\lambda", "λ").replace("\\mu", "μ").replace("\\sigma", "σ")
        .replace("\\times", "×").replace("\\cdot", "·").replace("\\pm", "±")
        .replace("\\le", "≤").replace("\\ge", "≥").replace("\\neq", "≠")
        .replace("\\(", "").replace("\\)", "").replace("\\[", "").replace("\\]", "")
    text = Regex("(?<!\\\\)\\$([^$\n]+)\\$").replace(text) { it.groupValues[1] }
    val subscripts = mapOf('0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄', '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉')
    return Regex("_([0-9]+)").replace(text) { match -> match.groupValues[1].map { subscripts[it] ?: it }.joinToString("") }
}

private fun startsBlock(lines: List<String>, index: Int): Boolean {
    val line = lines[index]
    return line.trimStart().startsWith("```") ||
        Regex("^(#{1,6})\\s+(.+)$").matches(line.trim()) ||
        Regex("^([-*_])(?:\\s*\\1){2,}\\s*$").matches(line.trim()) ||
        Regex("^\\s*[-+*]\\s+(.+)$").matches(line) ||
        Regex("^\\s*\\d+[.)]\\s+(.+)$").matches(line) ||
        line.trimStart().startsWith('>') ||
        (index + 1 < lines.size && isTableRow(line) && isTableSeparator(lines[index + 1]))
}

private fun isTableRow(line: String): Boolean = line.count { it == '|' } >= 2

private fun isTableSeparator(line: String): Boolean {
    val cells = tableCells(line)
    return cells.isNotEmpty() && cells.all { Regex(":?-{3,}:?").matches(it.replace(" ", "")) }
}

private fun tableCells(line: String, size: Int? = null): List<String> {
    val cells = line.trim().trim('|').split('|').map(String::trim)
    return if (size == null) cells else List(size) { cells.getOrElse(it) { "" } }
}
