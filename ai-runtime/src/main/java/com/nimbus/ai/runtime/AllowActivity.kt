package com.nimbus.ai.runtime

import android.content.Intent
import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.nimbus.ai.api.NimbusApi
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.api.NimbusPermission
import com.nimbus.ai.runtime.control.AppGrant
import com.nimbus.ai.runtime.control.ControlAction
import com.nimbus.ai.runtime.control.ServerState
import com.nimbus.ai.runtime.control.knownPermissions
import com.nimbus.ai.runtime.server.access.AppIdentity
import com.nimbus.ai.runtime.server.access.appIdentity
import com.nimbus.ai.runtime.server.access.plainLine
import com.nimbus.ai.runtime.server.access.sharesUserId
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.json.JSONArray

/**
 * Asks the person whether an app may use the model: docs/API.md. Android names the app that asks. The app supplies
 * only the permissions and its reason. The server process saves the answer.
 */
class AllowActivity : ComponentActivity() {
    private lateinit var link: ServerLink
    private lateinit var app: AppIdentity
    private var wanted = emptySet<String>()
    private var had by mutableStateOf<Set<String>?>(null)
    private var message by mutableStateOf<String?>(null)
    /** True after this screen was in front for a second, so a tap that was meant for another screen allows nothing. */
    private var settled by mutableStateOf(false)
    private var sending by mutableStateOf(false)
    private var settling: Job? = null
    private var shownProblem: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setHideOverlayWindows(true)
        link = ServerLink(this)
        val caller = callingActivity?.packageName?.takeIf { it != packageName }?.let { appIdentity(this, it) }
        if (caller == null || sharesUserId(this, caller.uid)) return refuse(NimbusErrorCode.UNSUPPORTED_CLIENT)
        app = caller
        wanted = knownPermissions(intent.getStringArrayExtra(NimbusApi.EXTRA_PERMISSIONS)?.filterNotNull().orEmpty())
        if (wanted.isEmpty()) return refuse(NimbusApi.REFUSED)
        val reason = plainLine(intent.getStringExtra(NimbusApi.EXTRA_REASON).orEmpty(), NimbusApi.MAX_REASON_CHARACTERS)
        enableEdgeToEdge()
        val appearance = AppearanceStore(this)
        lifecycleScope.launch { link.state.filterNotNull().collect(::serverSays) }
        setContent {
            RuntimeTheme(appearance) {
                had?.let { AllowScreen(app, wanted, it, reason, message, settled && !sending, ::allow) { refuse(NimbusApi.REFUSED) } } ?: AuroraBackground()
            }
        }
    }

    private fun serverSays(state: ServerState) {
        val granted = state.apps.firstOrNull { it.packageName == app.packageName && it.uid == app.uid }?.permissions.orEmpty()
        if (granted.containsAll(wanted)) {
            // Allowed now, or already before: the person is not asked twice.
            setResult(RESULT_OK, Intent().putExtra(NimbusApi.EXTRA_GRANTED, granted.toTypedArray()))
            return finish()
        }
        val problem = state.problem
        if (sending && problem != null && problem.id != shownProblem) {
            message = problem.message
            sending = false
        }
        shownProblem = problem?.id
        had = granted
    }

    private fun allow() {
        if (!settled || sending) return
        val grant = AppGrant(app.packageName, app.uid, app.key, had.orEmpty() + wanted)
        sending = link.send(ControlAction.GRANT, "package" to grant.packageName, "uid" to grant.uid, "key" to grant.key, "permissions" to JSONArray(grant.permissions))
        message = if (sending) null else "Nimbus AI is starting. Try again"
    }

    private fun refuse(code: String) {
        setResult(RESULT_CANCELED, Intent().putExtra(NimbusApi.EXTRA_CODE, code))
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = refuse(NimbusApi.REFUSED)

    override fun onStart() { super.onStart(); if (!isFinishing) link.open() }
    override fun onStop() { link.close(); sending = false; super.onStop() }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        settling?.cancel()
        settled = false
        if (hasFocus) settling = lifecycleScope.launch { delay(SETTLE_MS); settled = true }
    }

    /** Another window over this one could hide what the person allows. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.flags and COVERED != 0) {
            message = "Another app covers this screen. Close it, then try again"
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    private companion object {
        const val SETTLE_MS = 1_000L
        const val COVERED = MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
    }
}

/** A permission in words for the person. */
internal fun permissionText(permission: String): String = when (permission) {
    NimbusPermission.CHAT -> "Ask the model"
    NimbusPermission.IMAGES -> "Send pictures"
    NimbusPermission.AUDIO -> "Send sound"
    NimbusPermission.EMBEDDINGS -> "Make search data from what it sends"
    else -> permission
}

@Composable
private fun AllowScreen(app: AppIdentity, wanted: Set<String>, had: Set<String>, reason: String, message: String?, ready: Boolean, allow: () -> Unit, refuse: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) {
        AuroraBackground()
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NimbusLogo(42.dp, description = null)
                Text("Nimbus AI", style = MaterialTheme.typography.titleLarge)
            }
            RuntimeHeroCard {
                Text("Allow ${app.label} to use the model on this phone?", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { AppIcon(app.packageName, 36.dp); Text(app.packageName, color = Aurora.colors.muted) }
                Text(if (had.isEmpty()) "It will be able to:" else "It asks for more. It will also be able to:", fontWeight = FontWeight.SemiBold)
                (wanted - had).forEach { PermissionLine(it) }
                if (had.isNotEmpty()) {
                    Text("It can already:", fontWeight = FontWeight.SemiBold)
                    had.forEach { PermissionLine(it, muted = true) }
                }
                Text("What it sends to the model stays on this phone inside Nimbus AI. You can remove the access on the Apps tab.", style = MaterialTheme.typography.bodyMedium, color = Aurora.colors.muted)
            }
            if (reason.isNotEmpty()) RuntimeCard {
                Text("The app says", fontWeight = FontWeight.SemiBold)
                Text("“$reason”")
                Text("Nimbus AI did not check this.", style = MaterialTheme.typography.bodySmall, color = Aurora.colors.muted)
            }
            message?.let { Text(it, Modifier.padding(horizontal = 4.dp), color = Aurora.colors.bad) }
            Button(onClick = allow, enabled = ready, modifier = Modifier.fillMaxWidth()) { Text("Allow") }
            OutlinedButton(onClick = refuse, modifier = Modifier.fillMaxWidth()) { Text("Don't allow") }
        }
    }
}
