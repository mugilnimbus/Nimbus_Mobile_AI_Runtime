package com.nimbus.ai.runtime

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle

/**
 * Consent screen for the local endpoint. An app starts it with
 * startActivityForResult(Intent("com.nimbus.ai.action.REQUEST_ACCESS").setPackage("com.nimbus.ai.runtime")
 *   .putExtra("scopes", arrayOf("CHAT", "VISION")).putExtra("reason", "...")).
 * Android tells the runtime which app is asking, so the token goes only to that app.
 */
class AccessActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val caller = callingActivity?.packageName
        if (caller == null || caller == packageName) return finishWith(RESULT_CANCELED, "Start this screen with startActivityForResult")
        val identity = appIdentity(this, caller) ?: return finishWith(RESULT_CANCELED, "The calling app is not installed")
        val requested = intent.getStringArrayExtra("scopes").orEmpty()
            .mapNotNull { name -> runCatching { EndpointScope.valueOf(name.trim().uppercase()) }.getOrNull() }
            .toSet().ifEmpty { setOf(EndpointScope.CHAT) }
        val store = EndpointTokenStore(this)
        val existing = store.grants().firstOrNull { it.packageName == caller && it.certificateSha256 == identity.certificateSha256 }
        if (existing != null && existing.scopes.containsAll(requested)) {
            // Same app, same signing key, nothing new asked: renew without asking again.
            return grant(store, caller, existing.scopes)
        }
        val reason = intent.getStringExtra("reason")?.take(200)?.let { "\n\nReason given by the app: $it" }.orEmpty()
        AlertDialog.Builder(this)
            .setTitle("Allow ${identity.label} to use the on-device model?")
            .setMessage(
                "It will be able to:\n" + requested.joinToString("\n") { "• ${it.label}" } +
                    "\n\nEverything stays on this phone. You can remove access in Nimbus AI Runtime at any time." + reason
            )
            .setPositiveButton("Allow") { _, _ -> grant(store, caller, requested) }
            .setNegativeButton("Don't allow") { _, _ -> finishWith(RESULT_CANCELED, "The user did not allow access") }
            .setOnCancelListener { finishWith(RESULT_CANCELED, "The user did not allow access") }
            .show()
    }

    private fun grant(store: EndpointTokenStore, caller: String, scopes: Set<EndpointScope>) {
        val (token, grant) = store.issue(caller, scopes)
        EndpointService.start(this)
        setResult(
            RESULT_OK,
            Intent()
                .putExtra("token", token)
                .putExtra("baseUrl", "http://127.0.0.1:${LocalEndpointServer.DEFAULT_PORT}/v1")
                .putExtra("socketName", LocalEndpointServer.LOCAL_SOCKET_NAME)
                .putExtra("expiresAtMillis", grant.expiresAtMillis)
                .putExtra("scopes", grant.scopes.map { it.name }.toTypedArray())
        )
        finish()
    }

    private fun finishWith(code: Int, message: String) {
        setResult(code, Intent().putExtra("error", message))
        finish()
    }
}
