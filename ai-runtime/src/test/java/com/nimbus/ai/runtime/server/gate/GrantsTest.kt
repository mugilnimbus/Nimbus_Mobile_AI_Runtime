package com.nimbus.ai.runtime.server.gate

import com.nimbus.ai.runtime.control.AppGrant
import com.nimbus.ai.runtime.plainLine
import com.nimbus.ai.runtime.sha256Hex
import com.nimbus.ai.runtime.signerSetDigest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** server.gate.records: who is allowed, and what comes over from 1.x. */
class GrantsTest {
    private fun old(name: String, scopes: String) =
        """{"package":"$name","label":"App","cert":"ab12","uid":10123,"scopes":[$scopes],"hash":"x","expires":1,"rpm":30}"""

    @Test fun anAppAllowedIn1xKeepsItsAccess() = assertEquals(
        listOf(AppGrant("app.one", 10123, "ab12", setOf("CHAT", "IMAGES"))),
        grantsFrom1x("[${old("app.one", "\"CHAT\",\"VISION\",\"SESSIONS\"")}]")
    )

    @Test fun oneDamagedEntryDoesNotTakeTheOthersAway() {
        val list = """[{"package":"broken"},7,${old("app.none", "\"SESSIONS\"")},${old("app.two", "\"EMBEDDINGS\"")}]"""
        assertEquals(listOf("app.two"), grantsFrom1x(list).map { it.packageName })
        assertEquals(emptyList<AppGrant>(), grantsFrom1x(null))
        assertEquals(emptyList<AppGrant>(), grantsFrom1x("not json"))
    }

    @Test fun anUnknownPermissionIsNeverGranted() =
        assertEquals(setOf("CHAT"), AppGrant.of(JSONObject("""{"package":"a","uid":1,"key":"k","permissions":["CHAT","ROOT"]}""")).permissions)

    @Test fun theKeyOfAnAppCoversAllItsSigners() {
        val one = "one".toByteArray(); val two = "two".toByteArray()
        assertEquals(sha256Hex(one), signerSetDigest(listOf(one)))
        assertEquals("the order does not matter", signerSetDigest(listOf(one, two)), signerSetDigest(listOf(two, one)))
        assertNotEquals(signerSetDigest(listOf(one)), signerSetDigest(listOf(one, two)))
    }

    @Test fun wordsOfAnAppCannotChangeTheAllowScreen() {
        assertEquals("Safe app Allowed by Nimbus AI", plainLine("Safe\n\n app\u202E \u200BAllowed\tby Nimbus AI ", 60))
        assertEquals(200, plainLine("x".repeat(5_000), 200).length)
    }
}
