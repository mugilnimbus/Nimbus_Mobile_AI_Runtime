package com.nimbus.ai.sdk

import com.nimbus.ai.api.NimbusPermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AccessTest {
    @Test fun thePermissionsAreThoseOfTheContract() = assertEquals(NimbusPermission.ALL, Permission.entries.map { it.name })

    @Test fun aPermissionOfANewerNimbusAiIsIgnored() = assertEquals(setOf(Permission.CHAT), permissions(listOf("CHAT", "VIDEO")))

    @Test fun aRequestNeedsAPermissionAndAShortReason() {
        assertThrows(IllegalArgumentException::class.java) { AccessRequest(emptySet()) }
        assertThrows(IllegalArgumentException::class.java) { AccessRequest(reason = "x".repeat(201)) }
    }
}
