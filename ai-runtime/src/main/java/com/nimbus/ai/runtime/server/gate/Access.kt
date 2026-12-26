package com.nimbus.ai.runtime.server.gate

import android.content.Context
import android.content.pm.PackageManager
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.api.NimbusPermission
import com.nimbus.ai.runtime.appIdentity
import com.nimbus.ai.runtime.control.AppGrant
import com.nimbus.ai.runtime.server.Caller
import com.nimbus.ai.runtime.server.ServerFailure
import com.nimbus.ai.runtime.sharesUserId

/** Tells who calls and what the person allowed. Only the server process uses it. */
internal class Access(private val context: Context, private val grants: GrantStore) {
    /** Throws UNSUPPORTED_CLIENT if Android cannot name one app for [uid]. */
    fun caller(uid: Int): Caller {
        val name = context.packageManager.getPackagesForUid(uid)?.singleOrNull()
            ?: throw ServerFailure(NimbusErrorCode.UNSUPPORTED_CLIENT, "The app shares its Android user ID")
        return Caller(uid, name)
    }

    /** The granted permissions. An empty set means no access. Nimbus AI itself needs no grant. */
    fun granted(caller: Caller): Set<String> {
        if (caller.uid == context.applicationInfo.uid) return NimbusPermission.ALL.toSet()
        val grant = grants.of(caller.packageName) ?: return emptySet()
        return if (grant.uid == caller.uid && hasKey(grant)) grant.permissions else emptySet()
    }

    /** Throws the refusal for a request that needs [permission]. */
    fun require(caller: Caller, permission: String) {
        val granted = granted(caller)
        if (granted.isEmpty()) throw ServerFailure(NimbusErrorCode.ACCESS_REQUIRED, "The person has not allowed this app")
        if (permission !in granted) throw ServerFailure(NimbusErrorCode.PERMISSION_MISSING, "The app has no $permission permission")
    }

    /** The grants that count now. One of a removed or replaced app is not among them. */
    fun current(): List<AppGrant> = grants.all().filter { grant -> appIdentity(context, grant.packageName)?.uid == grant.uid && hasKey(grant) }

    /** Saves what the person allowed. The app must still be the one that they saw. */
    fun allow(grant: AppGrant) {
        val app = appIdentity(context, grant.packageName)
        require(app != null && app.uid == grant.uid && app.key == grant.key) { "The app changed. Ask again from the app" }
        require(!sharesUserId(context, app.uid)) { "The app shares its Android user ID, so it cannot be allowed" }
        require(grant.permissions.isNotEmpty()) { "Nothing to allow" }
        grants.put(grant)
    }

    fun remove(packageName: String) = grants.remove(packageName)

    private fun hasKey(grant: AppGrant): Boolean {
        if (appIdentity(context, grant.packageName)?.key == grant.key) return true
        // An update to a new key that Android accepted: the old key is in the app's signing history.
        val digest = runCatching { grant.key.chunked(2).map { it.toInt(16).toByte() }.toByteArray() }.getOrNull() ?: return false
        return runCatching { context.packageManager.hasSigningCertificate(grant.packageName, digest, PackageManager.CERT_INPUT_SHA256) }.getOrDefault(false)
    }
}
