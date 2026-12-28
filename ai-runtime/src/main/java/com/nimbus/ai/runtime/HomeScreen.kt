package com.nimbus.ai.runtime

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nimbus.ai.runtime.control.ServerSettings
import kotlinx.coroutines.delay

/** Home answers one question: is Nimbus AI well, and what does it do now? The controls that a person needs most are here too. */
@Composable
internal fun HomeScreen(state: RuntimeUiState, vm: RuntimeViewModel, onModels: () -> Unit, onApps: () -> Unit) {
    val context = LocalContext.current
    var device by remember { mutableStateOf(deviceReading(context)) }
    LaunchedEffect(state.busy) { while (true) { device = deviceReading(context); delay(if (state.busy) 1_000 else 3_000) } }
    var showDetails by rememberSaveable { mutableStateOf(false) }

    ScreenList {
        item(key = "status") { StatusCard(state, device) { showDetails = true } }
        val needs = needs(state, vm, onModels)
        if (needs.isNotEmpty()) {
            item(key = "needs-heading") { Section("Needs you") }
            item(key = "needs") { RowsCard(needs) { NeedRow(it) } }
        }
        val chat = state.serving
        val search = state.installed.firstOrNull { it.isEmbedding && !it.isRetired }
        if (chat != null || search != null) {
            item(key = "models-heading") { Section("Models", "Manage", onModels) }
            item(key = "models") {
                RowsCard(listOfNotNull(chat, search)) { model ->
                    if (model.isEmbedding) ModelPower(model, state.server.searchLoaded, null, !state.busy, onLoad = null, onUnload = vm::unloadSearch)
                    else ModelPower(model, state.loadedId == model.id, state.server.engine.loadingName, !state.busy, onLoad = { vm.load(model.id) }, onUnload = vm::unload)
                }
            }
        }
        item(key = "controls-heading") { Section("Quick controls") }
        item(key = "controls") {
            val settings = state.server.settings
            RuntimeCard {
                ControlLabel(LineIcons.Clock, "Sleep after")
                Choices(ServerSettings.IDLE_CHOICES, settings.idleMinutes, ::idleText) { vm.updateSettings(settings.copy(idleMinutes = it)) }
                ControlLabel(LineIcons.Length, "Chat length")
                Choices(ServerSettings.CONTEXT_CHOICES, settings.contextTokens, ::contextText, { tokens, color -> LengthMark(tokens, color) }) { vm.updateSettings(settings.copy(contextTokens = it)) }
            }
        }
        item(key = "recent-heading") { Section("Last requests", "See all".takeIf { state.server.recent.isNotEmpty() }, onApps) }
        item(key = "recent") {
            RuntimeCard {
                RequestBars(state.server.recent)
                val last = state.server.recent.firstOrNull()
                if (last == null) Small("No requests yet")
                else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AppIcon(last.app, 24.dp)
                    Small("${appName(context, last.app)} · ${ago(last.endedAt)}", modifier = Modifier.weight(1f))
                    EndingIcon(last.ending)
                }
            }
        }
    }
    if (showDetails) Sheet({ showDetails = false }) { Details(state, device) }
}

@Composable
private fun StatusCard(state: RuntimeUiState, device: DeviceReading, onDetails: () -> Unit) {
    val context = LocalContext.current
    val running = state.server.running
    val hot = device.thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
    val (headline, detail) = when {
        !state.connected -> "Starting" to "One moment"
        state.serving == null -> "No model yet" to "Choose one to start"
        hot -> "Phone too hot" to "Answers wait until it cools down"
        state.loading -> "Loading" to state.server.engine.loadingName.orEmpty().substringBefore(" ·")
        running != null -> appName(context, running.app) to "Working · ${seconds((System.currentTimeMillis() - running.arrivedAt).coerceAtLeast(0))}"
        state.loadedId != null -> "Ready" to "Answers at once"
        else -> "Ready" to "Loads when an app asks"
    }
    val color = when {
        hot -> Aurora.colors.bad
        state.busy || !state.connected -> MaterialTheme.colorScheme.primary
        state.serving == null -> Aurora.colors.muted
        else -> Aurora.colors.good
    }
    RuntimeHeroCard(Modifier.clip(RoundedCornerShape(26.dp)).clickable(onClickLabel = "Show speed and memory", role = Role.Button, onClick = onDetails)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            WorkRing(state.busy || !state.connected, color, 64.dp) { if (running != null) AppIcon(running.app, 38.dp) else NimbusLogo(42.dp) }
            Column(Modifier.weight(1f)) {
                Text(headline, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = Aurora.colors.muted)
            }
            // Each app that waits for its turn.
            val waiting = state.server.waiting
            if (waiting.isNotEmpty()) Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "${waiting.size} waiting" }, horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
                waiting.take(3).forEach { AppIcon(it.app, 28.dp) }
            }
        }
        val written = writingSpeed(state)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            val free = device.freeMemoryBytes / GB
            Gauge(LineIcons.Memory, "%.1f".format(free), "GB free", (free / (device.totalMemoryBytes / GB)).toFloat(), "%.1f gigabytes of memory are free".format(free), if (device.lowMemory) Aurora.colors.bad else MaterialTheme.colorScheme.primary)
            Gauge(LineIcons.Heat, device.temperatureC?.let { "%.0f°".format(it) } ?: "—", device.thermalText, ((device.temperatureC ?: COOL) - COOL) / (HOT - COOL), "The phone is at ${device.temperatureC ?: "an unknown number of"} degrees: ${device.thermalText}",
                if (device.thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) Aurora.colors.bad else MaterialTheme.colorScheme.primary)
            Gauge(LineIcons.Speed, written?.let { "%.0f".format(it) } ?: "—", "tokens/s", ((written ?: 0.0) / FASTEST).toFloat(), written?.let { "The last long answer was written at %.0f tokens a second".format(it) } ?: "No speed yet", MaterialTheme.colorScheme.primary)
        }
    }
}

/** Something that only the person can solve. */
private data class Need(val title: String, val detail: String, val action: String?, val solve: () -> Unit)

private fun needs(state: RuntimeUiState, vm: RuntimeViewModel, onModels: () -> Unit): List<Need> = buildList {
    if (!state.connected) return@buildList
    if (state.serving == null) add(Need("Choose a model", "Apps get no answer without one", "Models", onModels))
    if (state.server.gpuBlocked) add(Need("The GPU is off after a crash", "Answers use the slower CPU", "Try again", vm::retryGpu))
    if (state.server.damaged.isNotEmpty()) add(Need("A model file changed", "It is not used", "Look", onModels))
    val search = publicModels.first { ModelCapability.EMBEDDING in it.capabilities }
    if (state.installed.any { it.isEmbedding && it.isRetired } && state.installed.none { it.id == search.id } && state.server.download == null) {
        add(Need("Search has a new model", "It also finds pictures and sound · ${readableSize(search.expectedBytes)}", "Get it") { vm.download(search); onModels() })
    }
    state.server.problem?.let { add(Need("Last problem", it.message, null) {}) }
}

@Composable
private fun NeedRow(need: Need) = ItemRow(need.title, leading = { LineIcon(LineIcons.Alert, null, 24.dp, Aurora.colors.bad) }, detail = { Small(need.detail) },
    trailing = need.action?.let { { SmallButton(it, need.solve) } })

/** A model with its switch for the memory. The search model has no Load: it loads what an app needs. */
@Composable
private fun ModelPower(model: InstalledModel, loaded: Boolean, loading: String?, enabled: Boolean, onLoad: (() -> Unit)?, onUnload: () -> Unit) = ItemRow(
    model.shortName, Modifier.heightIn(min = 70.dp),
    leading = { IconTile(if (model.isEmbedding) LineIcons.Search else LineIcons.Chat, on = loaded) },
    detail = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            InputIcons(model.capabilities)
            Small(if (loaded) "In memory" else if (loading != null) "Loading" else "Asleep", if (loaded) Aurora.colors.good else Aurora.colors.muted)
        }
    },
    trailing = {
        if (loaded) RoundButton(LineIcons.Power, "Unload ${model.shortName}", enabled, on = true, onClick = onUnload)
        else if (onLoad != null) RoundButton(LineIcons.Power, "Load ${model.shortName}", enabled, onClick = onLoad)
    }
)

@Composable
private fun ControlLabel(icon: ImageVector, text: String) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    LineIcon(icon, null, 18.dp); Text(text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
}

/** Longer chats are longer lines. */
@Composable
private fun LengthMark(tokens: Int, color: Color) = Box(Modifier.width((12 * tokens / ServerSettings.CONTEXT_CHOICES.first()).dp).padding(vertical = 1.dp).size(width = 48.dp, height = 3.dp).background(color, CircleShape))

@Composable
private fun Details(state: RuntimeUiState, device: DeviceReading) {
    val engine = state.server.engine
    Text("Speed and memory", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    Column {
        // The speed of a few words says nothing: the time to the first one counts most.
        Fact("Writes", speed(writingSpeed(state)))
        Fact("Reads", speed(state.server.recent.firstOrNull { (it.inputTokens ?: 0) >= 200 && it.readPerSecond > 0 }?.readPerSecond))
        Fact("Chat model runs on", engine.backend?.takeIf { state.loadedId != null } ?: "Not in memory")
        if (state.loadedId != null) Fact("Time to load", seconds(engine.loadMs))
        engine.lastUnload?.let { Fact("Last left memory", it) }
        Fact("Free memory", "${readableSize(device.freeMemoryBytes)} of ${readableSize(device.totalMemoryBytes)}")
        Fact("Free storage", readableSize(state.freeBytes))
        Fact("Phone", device.thermalText)
    }
}

private fun writingSpeed(state: RuntimeUiState): Double? = state.server.recent.firstOrNull { (it.outputTokens ?: 0) >= 30 && it.writtenPerSecond > 0 }?.writtenPerSecond
private fun speed(tokensPerSecond: Double?) = tokensPerSecond?.let { "%.0f tokens/s".format(it) } ?: "—"

private const val GB = 1024.0 * 1024.0 * 1024.0

/** The ends of the two scales: a phone in a pocket and one that is about to slow down, and a little more than E4B wrote at best. */
private const val COOL = 20f
private const val HOT = 50f
private const val FASTEST = 60.0

private data class DeviceReading(val temperatureC: Float?, val thermalStatus: Int, val freeMemoryBytes: Long, val totalMemoryBytes: Long, val lowMemory: Boolean) {
    val thermalText get() = when (thermalStatus) {
        PowerManager.THERMAL_STATUS_NONE -> "Normal"
        PowerManager.THERMAL_STATUS_LIGHT -> "Warm"
        PowerManager.THERMAL_STATUS_MODERATE -> "Hot"
        else -> "Too hot"
    }
}

private fun deviceReading(context: Context): DeviceReading {
    val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val tenths = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
    val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
    val thermal = runCatching { context.getSystemService(PowerManager::class.java).currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
    return DeviceReading(if (tenths == Int.MIN_VALUE) null else tenths / 10f, thermal, memory.availMem, memory.totalMem, memory.lowMemory)
}
