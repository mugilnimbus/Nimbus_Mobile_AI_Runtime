package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointSecurityTest {
    @Test
    fun onlyLoopbackHostsWithoutABrowserOriginAreServed() {
        assertTrue(loopbackRequestAllowed("127.0.0.1:8765", null, 8765))
        assertTrue(loopbackRequestAllowed("localhost:8765", null, 8765))
        assertFalse("browser page", loopbackRequestAllowed("127.0.0.1:8765", "https://evil.example", 8765))
        assertFalse("DNS rebinding", loopbackRequestAllowed("evil.example:8765", null, 8765))
        assertFalse("missing host", loopbackRequestAllowed(null, null, 8765))
        assertFalse("wrong port", loopbackRequestAllowed("127.0.0.1:80", null, 8765))
    }

    @Test
    fun eachAppGetsItsOwnRequestsPerMinute() {
        val limiter = RequestRateLimiter()
        repeat(3) { assertTrue(limiter.allow("app.a", 3, 60_000)) }
        assertFalse(limiter.allow("app.a", 3, 60_001))
        assertTrue("other app unaffected", limiter.allow("app.b", 3, 60_002))
        assertTrue("next minute resets", limiter.allow("app.a", 3, 120_000))
    }

    @Test
    fun tokensAreStoredAsHashes() {
        val hash = sha256Hex("nrt_example")
        assertEquals(64, hash.length)
        assertNotEquals("nrt_example", hash)
        assertEquals(hash, sha256Hex("nrt_example"))
    }

    @Test
    fun runtimeErrorsMapToHttpStatuses() {
        assertEquals(503, statusFor("TOO_HOT").first)
        assertEquals(429, statusFor("SESSION_LIMIT").first)
        assertEquals(404, statusFor("SESSION_NOT_FOUND").first)
        assertEquals(400, statusFor("INVALID_MESSAGE").first)
        assertEquals(500, statusFor("INFERENCE_FAILED").first)
    }

    @Test
    fun oneSignerKeepsItsDigestAndSeveralSignersAreAllMatched() {
        val a = byteArrayOf(1, 2, 3)
        val b = byteArrayOf(4, 5, 6)
        assertEquals("grants made before stay valid", sha256Hex(a), signerSetDigest(listOf(a)))
        assertEquals("order does not matter", signerSetDigest(listOf(a, b)), signerSetDigest(listOf(b, a)))
        assertNotEquals("a second signer changes the identity", signerSetDigest(listOf(a)), signerSetDigest(listOf(a, b)))
    }

    @Test
    fun statusChecksAndClosingAChatDoNotUseTheRequestLimit() {
        assertTrue(countsTowardRateLimit("POST"))
        assertFalse(countsTowardRateLimit("GET"))
        assertFalse(countsTowardRateLimit("DELETE"))
    }
}
