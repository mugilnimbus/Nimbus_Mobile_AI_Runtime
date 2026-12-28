package com.nimbus.ai.runtime

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nimbus.ai.runtime.control.ServerSettings

private enum class Choice { IDLE, LENGTH, PROCESSOR, THEME, COLOUR, PRIVACY }

/** The memory that Gemma 4 E4B takes on the GPU, in GB. Measured on the reference phone. */
private val MEMORY = mapOf(4_096 to 4.4f, 8_192 to 5.4f, 16_384 to 8f)

/** Settings: each row shows its value. A tap explains it and changes it. */
@Composable
internal fun SettingsScreen(settings: ServerSettings, update: (ServerSettings) -> Unit) {
    val context = LocalContext.current
    val look = LocalAppearance.current
    var choice by rememberSaveable { mutableStateOf<Choice?>(null) }
    var restore by rememberSaveable { mutableStateOf(false) }
    var notifies by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        notifies = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        onPauseOrDispose {}
    }
    ScreenList {
        item(key = "server-heading") { Section("Server") }
        item(key = "server") {
            RowsCard(listOf<@Composable () -> Unit>(
                { ValueRow(LineIcons.Clock, "Sleep after", idleText(settings.idleMinutes)) { choice = Choice.IDLE } },
                { ValueRow(LineIcons.Length, "Chat length", contextText(settings.contextTokens)) { choice = Choice.LENGTH } },
                { SwitchRow(LineIcons.Roll, "Long chats go on", "Without their oldest messages", settings.rolling) { update(settings.copy(rolling = it)) } },
                { SwitchRow(LineIcons.Bolt, "Faster writing", "About 65% faster", settings.mtp) { update(settings.copy(mtp = it)) } },
                { ValueRow(LineIcons.Memory, "Processor", processorText(settings.backend)) { choice = Choice.PROCESSOR } }
            )) { it() }
        }
        item(key = "app-heading") { Section("App") }
        item(key = "app") {
            RowsCard(listOf<@Composable () -> Unit>(
                { ValueRow(LineIcons.Moon, "Theme", look.base.label) { choice = Choice.THEME } },
                { ItemRow("Colour", onClick = { choice = Choice.COLOUR }, leading = { LineIcon(LineIcons.Colour, null) }, trailing = { Glow(look.color, 22); LineIcon(LineIcons.Next, null, 18.dp) }) },
                { ValueRow(LineIcons.Bell, "Notification", if (notifies) "On" else "Off") { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) } }
            )) { it() }
        }
        item(key = "about-heading") { Section("About") }
        item(key = "about") {
            RowsCard(listOf<@Composable () -> Unit>(
                { ValueRow(LineIcons.Shield, "Privacy", "") { choice = Choice.PRIVACY } },
                { ItemRow("Version", leading = { LineIcon(LineIcons.Info, null) }, trailing = { Small(BuildConfig.VERSION_NAME) }) },
                { ItemRow("Restore the server settings", onClick = { restore = true }, leading = { LineIcon(LineIcons.Restore, null) }) }
            )) { it() }
        }
    }
    val close = { choice = null }
    when (choice) {
        Choice.IDLE -> Sheet(close) {
            SheetTitle("Sleep after", "Without a request for this long, the model gives its memory back. The next answer then starts about 10 seconds later.")
            ServerSettings.IDLE_CHOICES.forEach { minutes -> Option(idleText(minutes), if (minutes == ServerSettings().idleMinutes) "Recommended" else if (minutes == 0) "Keeps the memory in use" else null, settings.idleMinutes == minutes) { update(settings.copy(idleMinutes = minutes)); close() } }
        }
        Choice.LENGTH -> Sheet(close) {
            SheetTitle("Chat length", "How much of a chat the model can read at once. The bar shows how much of this phone's memory Gemma 4 E4B then takes.")
            val total = remember { ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem / (1024f * 1024f * 1024f) }
            ServerSettings.CONTEXT_CHOICES.forEach { tokens ->
                val memory = MEMORY.getValue(tokens)
                Option(contextText(tokens), "About %,d words".format(tokens * 3 / 4 / 1_000 * 1_000) + if (tokens == ServerSettings().contextTokens) " · recommended" else "", settings.contextTokens == tokens,
                    below = { ShareBar(listOf(memory / total to if (memory / total > .5f) Aurora.colors.bad else MaterialTheme.colorScheme.primary)) }, end = "%.1f GB".format(memory)) { update(settings.copy(contextTokens = tokens)); close() }
            }
        }
        Choice.PROCESSOR -> Sheet(close) {
            SheetTitle("Processor", "The GPU answers much sooner and needs less battery.")
            RuntimeBackend.entries.forEach { backend ->
                Option(processorText(backend), when (backend) { RuntimeBackend.AUTO -> "GPU, or CPU if the GPU fails · recommended"; RuntimeBackend.GPU -> "Never the CPU"; else -> "Slower" }, settings.backend == backend) { update(settings.copy(backend = backend)); close() }
            }
        }
        Choice.THEME -> Sheet(close) {
            SheetTitle("Theme", null)
            RuntimeBaseTheme.entries.forEach { theme -> Option(theme.label, null, look.base == theme) { look.choose(theme) } }
        }
        Choice.COLOUR -> Sheet(close) {
            SheetTitle("Colour", null)
            RuntimeColorTheme.entries.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    row.forEach { color ->
                        val on = look.color == color
                        Column(Modifier.width(96.dp).clip(RoundedCornerShape(18.dp)).background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent).clickable(role = Role.RadioButton) { look.choose(color) }.semantics { this.selected = on }.padding(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) { Glow(color, 44); Text(color.label, style = MaterialTheme.typography.labelLarge) }
                    }
                }
            }
        }
        Choice.PRIVACY -> Sheet(close) {
            SheetTitle("Privacy", null)
            listOf(LineIcons.Shield to "The model runs on this phone", LineIcons.Chat to "Questions and answers of apps are never kept", LineIcons.Download to "The internet is used only to download a model").forEach { (icon, text) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) { IconTile(icon); Text(text) }
            }
        }
        null -> Unit
    }
    if (restore) Confirm("Restore the server settings?", "The five server settings go back to the recommended values.", "Restore", { restore = false }) { restore = false; update(ServerSettings(tryItInstructions = settings.tryItInstructions)) }
}

private fun processorText(backend: RuntimeBackend) = if (backend == RuntimeBackend.AUTO) "Automatic" else backend.name

@Composable
private fun Glow(theme: RuntimeColorTheme, size: Int) = auroraPalette(theme, dark = true).let { Box(Modifier.size(size.dp).background(Brush.linearGradient(listOf(it.glowA, it.glowB)), CircleShape)) }

@Composable
private fun ValueRow(icon: ImageVector, title: String, value: String, open: () -> Unit) = ItemRow(title, onClick = open, leading = { LineIcon(icon, null) }, trailing = { Small(value, MaterialTheme.colorScheme.primary); LineIcon(LineIcons.Next, null, 18.dp) })

@Composable
private fun SwitchRow(icon: ImageVector, title: String, detail: String, on: Boolean, change: (Boolean) -> Unit) =
    ItemRow(title, Modifier.toggleable(on, role = Role.Switch, onValueChange = change), leading = { LineIcon(icon, null) }, detail = { Small(detail) }, trailing = { Switch(on, null) })

@Composable
private fun Option(title: String, detail: String?, chosen: Boolean, below: (@Composable () -> Unit)? = null, end: String? = null, choose: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).selectable(chosen, role = Role.RadioButton, onClick = choose).padding(vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)
) {
    RadioButton(chosen, null)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) { Text(title, fontWeight = FontWeight.Medium); detail?.let { Small(it) }; below?.invoke() }
    end?.let { Text(it, style = MaterialTheme.typography.labelLarge) }
}
