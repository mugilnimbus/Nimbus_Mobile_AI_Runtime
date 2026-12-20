package com.nimbus.ai.runtime

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager

/**
 * Consent screen for the local endpoint. An app starts it with
 * startActivityForResult(Intent("com.nimbus.ai.action.REQUEST_ACCESS").setPackage("com.nimbus.ai.runtime")
 *   .putExtra("scopes", arrayOf("CHAT", "VISION")).putExtra("reason", "...")).
 * Android tells the runtime which app is asking, so the token goes only to that app.
 */
class AccessActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Another app must not cover this screen to trick the user into tapping Allow.
        if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
        val caller = callingActivity?.packageName
        if (caller == null || caller == packageName) return finishWith(RESULT_CANCELED, "Start this screen with startActivityForResult")
        val identity = appIdentity(this, caller) ?: return finishWith(RESULT_CANCELED, "The calling app is not installed")
        val requested = intent.getStringArrayExtra("scopes").orEmpty()
            .mapNotNull { name -> runCatching { EndpointScope.valueOf(name.trim().uppercase()) }.getOrNull() }
            .toSet().ifEmpty { setOf(EndpointScope.CHAT) }
        val store = EndpointTokenStore(this)
        val existing = store.grants().firstOrNull { it.packageName == caller && it.certificateSha256 == identity.certificateSha256 }
        if (existing != null && existing.scopes.containsAll(requested)) {
            // Access lasts until the user removes it; only the token is short-lived. Same app, same key, nothing new: renew silently.
            // A silent renewal starts the endpoint again only while the user has it on (after an update or a restart
            // the service is not running); the user's "Turn off" stays in force.
            return grant(store, caller, existing.scopes, userApproved = false)
        }
        val reason = intent.getStringExtra("reason")?.take(200)?.let { "\n\nThe app says (not checked by the runtime): \"$it\"" }.orEmpty()
        // The dialog follows the light or dark choice made in Nimbus AI.
        val systemDark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val dialogTheme = if (AppearanceStore(this).dark(systemDark)) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        val dialog = AlertDialog.Builder(this, dialogTheme)
            .setTitle("Allow ${identity.label} to use the on-device model?")
            .setIcon(dialogLogo())
            .setMessage(
                "App: $caller\n\nIt will be able to:\n" + requested.joinToString("\n") { "• ${it.label}" } +
                    "\n\nEverything stays on this phone. You can remove access in Nimbus AI at any time." + reason
            )
            .setPositiveButton("Allow") { _, _ -> grant(store, caller, requested, userApproved = true) }
            .setNegativeButton("Don't allow") { _, _ -> finishWith(RESULT_CANCELED, "The user did not allow access") }
            .setOnCancelListener { finishWith(RESULT_CANCELED, "The user did not allow access") }
            .create()
        dialog.setOnShowListener {
            dialog.window?.let { window ->
                if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
                window.decorView.filterTouchesWhenObscured = true
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
        dialog.show()
    }

    private fun grant(store: EndpointTokenStore, caller: String, scopes: Set<EndpointScope>, userApproved: Boolean) {
        val (token, grant) = store.issue(caller, scopes)
        if (userApproved || (EndpointService.enabled(this) && !EndpointService.running)) EndpointService.start(this)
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

    /** The Nimbus planet at the size of a dialog icon, so the user sees who is asking. */
    private fun dialogLogo(): android.graphics.drawable.Drawable {
        val px = (32 * resources.displayMetrics.density).toInt()
        val source = android.graphics.BitmapFactory.decodeResource(resources, R.drawable.nimbus_planet)
        return android.graphics.drawable.BitmapDrawable(resources, android.graphics.Bitmap.createScaledBitmap(source, px, px, true))
    }

    private fun finishWith(code: Int, message: String) {
        setResult(code, Intent().putExtra("error", message))
        finish()
    }
}
