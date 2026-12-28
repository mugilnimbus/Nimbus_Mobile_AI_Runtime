package com.nimbus.ai.runtime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Android's regular expressions refuse a closing brace that is not escaped. The Java of these tests accepts it, so only the phone would crash. */
class AndroidRegexTest {
    private val pattern = Regex("Regex\\((\"\"\".*?\"\"\"|\"(?:[^\"\\\\]|\\\\.)*\")", RegexOption.DOT_MATCHES_ALL)

    @Test
    fun `every closing brace in a pattern is escaped or closes a count`() {
        val sources = File("src/main/java").walk().filter { it.extension == "kt" }.toList()
        assertTrue(sources.isNotEmpty())
        val wrong = sources.flatMap { file -> pattern.findAll(file.readText()).map { it.groupValues[1] }.map { if (it.startsWith("\"\"\"")) it else it.replace("\\\\", "\\") }.filter(::hasBareBrace).map { "${file.name}: $it" } }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `the check finds the mistake`() {
        assertTrue(hasBareBrace("a\\{b}"))
        assertTrue(!hasBareBrace("a\\{[^{}]*\\}[0-9]{1,6}"))
    }

    private fun hasBareBrace(source: String): Boolean {
        val rest = source.replace(Regex("\\\\."), "").replace(Regex("\\$\\{[^}]*\\}"), "").replace(Regex("\\[[^\\]]*\\]"), "").replace(Regex("\\{[0-9]+,?[0-9]*\\}"), "")
        return '}' in rest || '{' in rest
    }
}
