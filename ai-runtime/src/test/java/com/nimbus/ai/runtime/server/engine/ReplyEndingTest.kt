package com.nimbus.ai.runtime.server.engine

import com.nimbus.ai.runtime.server.requests.Answer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The engine library reports a normal end for a cut answer, so Nimbus AI must notice it. */
class ReplyEndingTest {
    @Test
    fun anAnswerAtItsOutputLimitIsCutOff() {
        assertTrue(replyCutOff(32, 32, 400, 8_192, hasToolCalls = false))
        assertTrue("MTP can write a token more", replyCutOff(33, 32, 400, 8_192, hasToolCalls = false))
        assertFalse(replyCutOff(31, 32, 400, 8_192, hasToolCalls = false))
    }

    @Test
    fun anAnswerAtTheEndOfTheContextIsCutOff() {
        assertTrue(replyCutOff(100, 1_024, 8_192, 8_192, hasToolCalls = false))
        assertFalse(replyCutOff(100, 1_024, 8_000, 8_192, hasToolCalls = false))
    }

    @Test
    fun aFinishedToolCallAndAnUncountedAnswerAreComplete() {
        assertFalse(replyCutOff(32, 32, 400, 8_192, hasToolCalls = true))
        assertFalse(replyCutOff(null, 32, null, 8_192, hasToolCalls = false))
    }

    @Test
    fun aNumberWithoutAnEndIsFound() {
        assertTrue(endlessNumber("{\"price\": 3.2" + "0".repeat(32)))
        assertFalse(endlessNumber("{\"iban\": \"" + "1".repeat(31)))
        assertFalse(endlessNumber("{\"price\": " + "0".repeat(40) + "}"))
    }

    @Test
    fun theContractNamesTheEnding() = assertEquals("length", Answer.LENGTH)
}
