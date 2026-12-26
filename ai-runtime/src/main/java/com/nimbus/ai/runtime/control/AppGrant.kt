package com.nimbus.ai.runtime.control

import com.nimbus.ai.api.NimbusPermission
import org.json.JSONArray
import org.json.JSONObject

/** The person allowed this app. It counts only for the package, Android user ID and signing key that they saw. */
internal data class AppGrant(val packageName: String, val uid: Int, val key: String, val permissions: Set<String>) {
    fun toJson(): JSONObject = JSONObject().put("package", packageName).put("uid", uid).put("key", key).put("permissions", JSONArray(permissions.sorted()))

    companion object {
        fun of(json: JSONObject) = AppGrant(
            json.getString("package"), json.getInt("uid"), json.getString("key"), knownPermissions(json.getJSONArray("permissions").strings())
        )
    }
}

/** The permissions that this version knows, whatever an app or an old file names. */
internal fun knownPermissions(names: Collection<String>): Set<String> = NimbusPermission.ALL.filterTo(linkedSetOf()) { it in names }

internal fun JSONArray.strings(): List<String> = (0 until length()).map(::getString)
