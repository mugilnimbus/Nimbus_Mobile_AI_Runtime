package com.nimbus.ai.runtime

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.PowerManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import com.nimbus.ai.runtime.control.AppGrant
import com.nimbus.ai.runtime.server.gate.EventStream
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nimbus.ai.runtime.control.RecentRequest
import com.nimbus.ai.runtime.control.ServerSettings
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/** Home answers one question: is Nimbus AI ready, and what does it cost this phone? */
@Composable
internal fun HomeScreen(state: RuntimeUiState, onChat: () -> Unit, onModels: () -> Unit, onLoad: (String) -> Unit, onUnload: () -> Unit, onRetryGpu: () -> Unit) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(3_000); tick++ } }
    val device = remember(tick, state.server.engine) { deviceReading(context) }
    val engine = state.server.engine
    val last = state.server.recent.firstOrNull { it.outputTokens != null }
    // The speed of a few words says nothing: the time to the first one counts most.
    val written = state.server.recent.firstOrNull { (it.outputTokens ?: 0) >= 30 }?.writtenPerSecond
    val read = state.server.recent.firstOrNull { (it.inputTokens ?: 0) >= 200 && it.readPerSecond > 0 }?.readPerSecond
    var showDetails by rememberSaveable { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = RuntimeNavigationContentPadding, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item(key = "status") {
            RuntimeHeroCard {
                Text(statusHeadline(state, device), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text(statusDetail(state, device), color = Aurora.colors.muted)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlanceNumber("Speed", speed(written), "How fast the last answer of 30 tokens or more was written, in tokens per second", Modifier.weight(1f))
                    GlanceNumber("Waiting", state.server.waiting.size.toString(), "Requests from apps that wait for their turn", Modifier.weight(1f))
                    GlanceNumber("Phone", device.temperatureText, "Battery temperature; Nimbus AI pauses when the phone is too hot", Modifier.weight(1f))
                }
                val serving = state.serving
                when {
                    !state.connected -> Unit
                    serving == null -> GradientButton("Choose a model", onClick = onModels, modifier = Modifier.fillMaxWidth())
                    else -> {
                        GradientButton("Open chat", onClick = onChat, modifier = Modifier.fillMaxWidth())
                        if (state.loadedId != null) {
                            OutlinedButton(onClick = onUnload, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Unload the model") }
                        } else {
                            OutlinedButton(onClick = { onLoad(serving.id) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Load ${serving.name} now") }
                        }
                    }
                }
            }
        }
        if (state.server.gpuBlocked) item(key = "gpu-guard") {
            RuntimeCard {
                Text("GPU turned off after a crash", fontWeight = FontWeight.Bold, color = RuntimeRed)
                Text("The GPU stopped Nimbus AI once on this phone, so Auto now uses the slower CPU. After a system update you can try the GPU again.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = onRetryGpu, modifier = Modifier.fillMaxWidth()) { Text("Try the GPU again") }
            }
        }
        state.server.problem?.let { problem ->
            item(key = "problem") {
                RuntimeCard {
                    Text("Last problem", fontWeight = FontWeight.Bold, color = RuntimeRed)
                    Text(problem.message)
                }
            }
        }
        item(key = "details") {
            RuntimeCard {
                ExpandHeader("Performance and device", showDetails) { showDetails = !showDetails }
                if (showDetails) {
                    MetricLine("Engine", if (state.loadedId == null) "Not loaded" else "${engine.backend} · loaded in ${engine.loadMs} ms")
                    MetricLine("Last request", last?.inputTokens?.let { "$it tokens" } ?: "—")
                    MetricLine("Last answer", last?.outputTokens?.let { "$it tokens" } ?: "—")
                    MetricLine("Reading speed", speed(read))
                    MetricLine("Writing speed", speed(written))
                    engine.lastUnload?.let { MetricLine("Last unload", it) }
                    MetricLine("Free memory", readableSize(device.freeMemoryBytes) + if (device.lowMemory) " (low)" else "")
                    MetricLine("Storage free", readableSize(state.freeBytes))
                    MetricLine("Thermal state", device.thermalText)
                }
            }
        }
        item(key = "home-bottom") { Spacer(Modifier.height(24.dp)) }
    }
}

private fun speed(tokensPerSecond: Double?) = if (tokensPerSecond != null && tokensPerSecond > 0) "%.0f tok/s".format(tokensPerSecond) else "—"

/** Apps answers: which apps use the model, and what did they ask for? */
@Composable
internal fun AppsScreen(state: RuntimeUiState, onRemove: (String) -> Unit) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val notificationsAllowed = remember(tick) {
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val open = listOfNotNull(state.server.running?.let { it to "Answering" }) + state.server.waiting.map { it to "Waiting" }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = RuntimeNavigationContentPadding, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item(key = "access") {
            RuntimeHeroCard {
                Text("Who can connect", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text("Only the apps that you allow. An app asks you when it needs the model.", color = Aurora.colors.muted)
                if (!notificationsAllowed) {
                    OutlinedButton(onClick = { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Show a notification while a model is in memory")
                    }
                }
            }
        }
        item(key = "allowed-heading") { SectionLabel("Allowed apps", "An app that you remove must ask again") }
        item(key = "allowed") {
            RuntimeCard {
                if (state.server.apps.isEmpty()) Text("No app is allowed yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
                state.server.apps.forEach { AllowedApp(appName(context, it.packageName), it, onRemove) }
            }
        }
        item(key = "now-heading") { SectionLabel("Now", "Nimbus AI answers one request at a time") }
        item(key = "now") {
            RuntimeCard {
                if (open.isEmpty()) Text("No requests", color = MaterialTheme.colorScheme.onSurfaceVariant)
                open.forEach { (request, what) -> MetricLine(appName(context, request.app), what) }
            }
        }
        item(key = "recent-heading") { SectionLabel("Recent requests", "The last 50. Questions and answers are never kept.") }
        item(key = "recent") {
            RuntimeCard {
                if (state.server.recent.isEmpty()) Text("No requests yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
                state.server.recent.forEach { RecentLine(appName(context, it.app), it) }
            }
        }
        item(key = "apps-bottom") { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun AllowedApp(name: String, app: AppGrant, onRemove: (String) -> Unit) {
    var confirm by rememberSaveable(app.packageName) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(name, fontWeight = FontWeight.SemiBold)
            Text(app.packageName, style = MaterialTheme.typography.bodySmall, color = Aurora.colors.muted)
            Text(app.permissions.joinToString(" · ") { it.lowercase().replaceFirstChar(Char::uppercase) }, style = MaterialTheme.typography.bodySmall, color = Aurora.colors.muted)
        }
        TextButton(onClick = { confirm = true }, modifier = Modifier.semantics { contentDescription = "Remove $name" }) { Text("Remove") }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Remove the access of $name?") },
        text = { Text("Its requests stop now. It must ask you again before it can use the model.") },
        confirmButton = { TextButton(onClick = { confirm = false; onRemove(app.packageName) }) { Text("Remove access", color = RuntimeRed) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Keep") } }
    )
}

@Composable
private fun RecentLine(app: String, request: RecentRequest) {
    Column(Modifier.fillMaxWidth()) {
        MetricLine(app, endingText(request.ending))
        val tokens = if (request.inputTokens != null && request.outputTokens != null) " · ${request.inputTokens} tokens in, ${request.outputTokens} out" else ""
        Text(
            "${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(request.endedAt))} · ${"%.1f".format(request.durationMs / 1_000.0)} s$tokens",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** A finish reason or an error code, in words. */
internal fun endingText(ending: String): String = when (ending) {
    "stop" -> "Complete"
    EventStream.EMBEDDED -> "Vectors complete"
    "length" -> "Cut off"
    "tool_calls" -> "Asked for a tool"
    "cancelled" -> "Stopped"
    "app_left" -> "App closed"
    else -> ending.lowercase().replace('_', ' ').replaceFirstChar(Char::uppercase)
}

private fun appName(context: android.content.Context, packageName: String): String = runCatching {
    context.packageManager.run { getApplicationLabel(getApplicationInfo(packageName, 0)).toString() }
}.getOrDefault(packageName)

/** A preset sets several values at once; the detailed values stay under Advanced. */
internal enum class RuntimePreset(val title: String, val description: String) {
    BATTERY("Battery saver", "Unloads after 2 idle minutes"),
    BALANCED("Balanced", "Recommended. Unloads after 5 idle minutes"),
    FAST("Fast", "Keeps the model loaded, so answers start sooner");

    fun apply(settings: ServerSettings): ServerSettings = ServerSettings(
        idleMinutes = when (this) { BATTERY -> 2; BALANCED -> 5; FAST -> 0 },
        tryItInstructions = settings.tryItInstructions
    )

    companion object {
        fun matching(settings: ServerSettings): RuntimePreset? = entries.firstOrNull { it.apply(settings) == settings }
    }
}

@Composable
internal fun PresetPicker(settings: ServerSettings, update: (ServerSettings) -> Unit) {
    val current = RuntimePreset.matching(settings)
    RuntimeCard {
        Text("How should the runtime behave?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        RuntimePreset.entries.forEach { preset ->
            val selected = preset == current
            Surface(
                onClick = { update(preset.apply(settings)) },
                shape = MaterialTheme.shapes.large,
                color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "${preset.title}${if (selected) ", selected" else ""}" }
            ) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text((if (selected) "✓ " else "") + preset.title, fontWeight = FontWeight.SemiBold)
                    Text(preset.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (current == null) Text("Custom: you changed values under Advanced.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
    }
}

@Composable
internal fun ExpandHeader(title: String, expanded: Boolean, toggle: () -> Unit) {
    Surface(onClick = toggle, color = Color.Transparent, modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, if (expanded) "Hide $title" else "Show $title")
        }
    }
}

@Composable
private fun GlanceNumber(label: String, value: String, meaning: String, modifier: Modifier = Modifier) {
    Column(modifier.semantics { contentDescription = "$label: $value. $meaning" }) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Aurora.colors.muted)
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun MetricLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), color = Aurora.colors.muted)
        Text(value, fontWeight = FontWeight.SemiBold)
    }
}

internal data class DeviceReading(
    val temperatureC: Float?,
    val thermalStatus: Int,
    val freeMemoryBytes: Long,
    val lowMemory: Boolean
) {
    val temperatureText get() = temperatureC?.let { "%.0f °C".format(it) } ?: "—"
    val thermalText get() = when (thermalStatus) {
        PowerManager.THERMAL_STATUS_NONE -> "Normal"
        PowerManager.THERMAL_STATUS_LIGHT -> "Warm"
        PowerManager.THERMAL_STATUS_MODERATE -> "Hot"
        PowerManager.THERMAL_STATUS_SEVERE -> "Too hot: paused"
        else -> "Critical: paused"
    }
}

private fun deviceReading(context: android.content.Context): DeviceReading {
    val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val tenths = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
    val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
    val thermal = runCatching { context.getSystemService(PowerManager::class.java).currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
    return DeviceReading(if (tenths == Int.MIN_VALUE) null else tenths / 10f, thermal, memory.availMem, memory.lowMemory)
}

private fun statusHeadline(state: RuntimeUiState, device: DeviceReading): String = when {
    !state.connected -> "Starting"
    state.serving == null -> "No model yet"
    device.thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> "Paused: phone too hot"
    state.loading -> "Loading the model"
    state.answering -> "Answering"
    state.loadedId == null -> "Ready · nothing loaded"
    else -> "Loaded on ${state.server.engine.backend}"
}

private fun statusDetail(state: RuntimeUiState, device: DeviceReading): String = when {
    !state.connected -> "Nimbus AI starts its server."
    state.serving == null -> "Download or import a model to start."
    device.thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> "Requests are refused until the phone cools down."
    state.loading -> "${state.server.engine.loadingName} is being read into memory"
    state.loadedId == state.serving.id -> "${state.serving.name} is in memory and answers every request"
    else -> "${state.serving.name} loads on the next request"
}
