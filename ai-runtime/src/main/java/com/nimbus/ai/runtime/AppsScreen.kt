package com.nimbus.ai.runtime

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nimbus.ai.runtime.control.AppGrant
import com.nimbus.ai.runtime.control.RecentRequest

/** The requests that show before "Show all". */
private const val SHOWN = 5

/** Apps answers: who uses the model now, who may, and what did they do? */
@Composable
internal fun AppsScreen(state: RuntimeUiState, onRemove: (String) -> Unit) {
    val context = LocalContext.current
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var all by rememberSaveable { mutableStateOf(false) }
    val open = listOfNotNull(state.server.running?.let { it to true }) + state.server.waiting.map { it to false }
    ScreenList {
        if (open.isNotEmpty()) {
            item(key = "now-heading") { Section("Now") }
            item(key = "now") {
                RowsCard(open) { (request, working) ->
                    ItemRow(appName(context, request.app),
                        leading = { WorkRing(working, if (working) MaterialTheme.colorScheme.primary else Aurora.colors.muted.copy(alpha = .4f), 46.dp) { AppIcon(request.app, 30.dp) } },
                        detail = { Small(if (working) "Working" else "Waits for its turn") })
                }
            }
        }
        item(key = "allowed-heading") { Section("Allowed apps") }
        item(key = "allowed") {
            if (state.server.apps.isEmpty()) RuntimeCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    IconTile(LineIcons.Apps)
                    Text("Open an app that uses Nimbus AI and turn on its AI. It then asks you.", Modifier.weight(1f), color = Aurora.colors.muted)
                }
            } else RowsCard(state.server.apps) { app ->
                ItemRow(appName(context, app.packageName), onClick = { opened = app.packageName },
                    leading = { AppIcon(app.packageName) },
                    detail = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            PermissionIcons(app.permissions)
                            state.server.recent.firstOrNull { it.app == app.packageName }?.let { Small(ago(it.endedAt)) }
                        }
                    },
                    trailing = { LineIcon(LineIcons.Next, null, 18.dp) })
            }
        }
        val recent = state.server.recent
        item(key = "recent-heading") { Section("Last requests", (if (all) "Show less" else "Show all").takeIf { recent.size > SHOWN }) { all = !all } }
        item(key = "recent") {
            if (recent.isEmpty()) RuntimeCard { Small("No requests yet") }
            else RowsCard(if (all) recent else recent.take(SHOWN)) { RequestRow(it, showApp = true) }
        }
        item(key = "recent-note") { Small("Questions and answers are never kept.", modifier = Modifier.padding(horizontal = 6.dp)) }
    }
    state.server.apps.firstOrNull { it.packageName == opened }?.let { app -> Sheet({ opened = null }) { AppSheet(app, state.server.recent.filter { it.app == app.packageName }) { opened = null; onRemove(app.packageName) } } }
}

@Composable
private fun RequestRow(request: RecentRequest, showApp: Boolean) {
    val title = if (showApp) appName(LocalContext.current, request.app) else ago(request.endedAt)
    ItemRow(title, leading = if (showApp) { { AppIcon(request.app, 32.dp) } } else null, detail = {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (showApp) Small(ago(request.endedAt))
            Small(seconds(request.durationMs))
            // What went in and what came out, in tokens.
            if (request.inputTokens != null && request.outputTokens != null) Small("↓%,d  ↑%,d".format(request.inputTokens, request.outputTokens),
                modifier = Modifier.semantics { contentDescription = "${request.inputTokens} tokens read, ${request.outputTokens} written" })
        }
    }, trailing = { EndingIcon(request.ending) })
}

@Composable
private fun AppSheet(app: AppGrant, requests: List<RecentRequest>, onRemove: () -> Unit) {
    val name = appName(LocalContext.current, app.packageName)
    var confirm by rememberSaveable { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        AppIcon(app.packageName, 56.dp)
        Column { Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold); Small(app.packageName) }
    }
    Section("It may")
    PermissionTiles(app.permissions)
    Section("Last requests")
    if (requests.isEmpty()) Small("No requests yet", modifier = Modifier.padding(horizontal = 6.dp))
    else { RequestBars(requests); RowsCard(requests.take(3)) { RequestRow(it, showApp = false) } }
    QuietButton("Remove access", LineIcons.Remove, Modifier.fillMaxWidth(), color = Aurora.colors.bad) { confirm = true }
    if (confirm) Confirm("Remove the access of $name?", "Its requests stop now. It must ask you again before it can use the model.", "Remove access", { confirm = false }, onRemove)
}
