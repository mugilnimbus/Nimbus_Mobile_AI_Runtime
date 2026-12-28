package com.nimbus.ai.runtime.server.access

import android.content.Context
import com.nimbus.ai.api.NimbusPermission
import com.nimbus.ai.runtime.control.AppGrant
import org.json.JSONArray
import org.json.JSONObject

/** The apps that the person allowed, on disk. Only the server process opens it. */
internal class GrantStore(context: Context) {
    private val preferences = context.getSharedPreferences("app_grants", Context.MODE_PRIVATE)
    @Volatile private var known: List<AppGrant> = read() ?: grantsFrom1x(
        context.getSharedPreferences("endpoint_grants", Context.MODE_PRIVATE).getString("grants", null)
    ).also(::write)

    fun all(): List<AppGrant> = known
    fun of(packageName: String): AppGrant? = known.firstOrNull { it.packageName == packageName }

    @Synchronized fun put(grant: AppGrant) = save(known.filterNot { it.packageName == grant.packageName } + grant)
    @Synchronized fun remove(packageName: String) = save(known.filterNot { it.packageName == packageName })

    private fun save(grants: List<AppGrant>) {
        // A removal must not come back after a crash, so this waits for the disk.
        check(write(grants)) { "The change could not be saved" }
        known = grants
    }

    private fun write(grants: List<AppGrant>) = preferences.edit().putString(KEY, JSONArray(grants.map { it.toJson() }).toString()).commit()

    /** Null before the first use of 2.0. A damaged list gives no access. */
    private fun read(): List<AppGrant>? = preferences.getString(KEY, null)?.let { text ->
        runCatching { objects(text).mapNotNull { runCatching { AppGrant.of(it) }.getOrNull() } }.getOrDefault(emptyList())
    }

    private companion object { const val KEY = "grants" }
}

/** Access from 1.x lasted until the person removed it. Only its token had an end, and 2.0 has no tokens. */
internal fun grantsFrom1x(text: String?): List<AppGrant> = runCatching { objects(text ?: "[]") }.getOrDefault(emptyList()).mapNotNull { json ->
    runCatching {
        val scopes = json.getJSONArray("scopes").let { list -> (0 until list.length()).map(list::getString) }
        val permissions = scopes.mapNotNullTo(linkedSetOf()) { scopesOf1x[it] }
        AppGrant(json.getString("package"), json.getInt("uid"), json.getString("cert"), permissions).takeIf { permissions.isNotEmpty() }
    }.getOrNull()
}

private val scopesOf1x = mapOf(
    "CHAT" to NimbusPermission.CHAT, "VISION" to NimbusPermission.IMAGES, "AUDIO" to NimbusPermission.AUDIO, "EMBEDDINGS" to NimbusPermission.EMBEDDINGS
)

private fun objects(text: String): List<JSONObject> = JSONArray(text).let { list -> (0 until list.length()).mapNotNull(list::optJSONObject) }
