package com.nimbus.ai.runtime

import com.nimbus.ai.contract.InferenceProtocol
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
    fun theContractNamesTheEnding() = assertEquals("length", InferenceProtocol.FINISH_LENGTH)
}
