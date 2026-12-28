package com.nimbus.ai.runtime.server.requests

import org.junit.Assert.assertEquals
import org.junit.Test

class MiniJsonTest {
    @Test
    fun keyOrderAndEscapesAreKept() {
        val parsed = MiniJson("""{"z":1,"a":{"q":"x\"yA"},"m":[1.5,false]}""").parse() as Map<*, *>
        assertEquals(listOf("z", "a", "m"), parsed.keys.toList())
        assertEquals("x\"yA", (parsed["a"] as Map<*, *>)["q"])
        assertEquals(listOf(1.5, false), parsed["m"])
    }

    @Test
    fun writtenJsonReadsBackTheSame() {
        val text = """{"name":"a \"b\"","n":[1,2.5,null,true],"o":{}}"""
        assertEquals(text, writeJson(MiniJson(text).parse()))
    }
}
