package com.nimbus.ai.runtime

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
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
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Home answers one question: is the runtime ready, and what does it cost this phone? */
@Composable
internal fun HomeScreen(state: RuntimeUiState, metrics: RuntimeMetrics, onChat: () -> Unit, onModels: () -> Unit, onApps: () -> Unit, onLoad: (String) -> Unit, onUnload: () -> Unit) {
    val context = LocalContext.current
    val engine = remember { RuntimeCoordinator.get(context).engine }
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(3_000); tick++ } }
    val device = remember(tick, metrics) { deviceReading(context) }
    val openChats = remember(tick, metrics) { engine.openChats() }
    val openSessions = openChats.size
    val gpuGuard = remember(tick) { GpuCrashGuard(context) }
    val npuGuard = remember(tick) { NpuCrashGuard(context) }
    var showDetails by rememberSaveable { mutableStateOf(false) }
    var showLog by rememberSaveable { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = RuntimeNavigationContentPadding, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item(key = "status") {
            RuntimeHeroCard {
                Text(statusHeadline(state, metrics, device), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text(statusDetail(state, metrics, device), color = Aurora.colors.muted)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlanceNumber(
                        "Speed",
                        if (metrics.decodeTokensPerSecond > 0) "%.0f tok/s".format(metrics.decodeTokensPerSecond) else "—",
                        "How fast the last answer was written, in tokens per second",
                        Modifier.weight(1f)
                    )
                    GlanceNumber("Apps", openSessions.toString(), "Conversations that apps have open now", Modifier.weight(1f))
                    GlanceNumber("Phone", device.temperatureText, "Battery temperature; the runtime slows down or pauses when the phone is hot", Modifier.weight(1f))
                }
                openChats.forEach { chat -> ChatLine(chat) }
                val serving = state.serving
                when {
                    serving == null -> GradientButton("Choose a model", onClick = onModels, modifier = Modifier.fillMaxWidth())
                    else -> {
                        GradientButton("Open chat", onClick = onChat, modifier = Modifier.fillMaxWidth())
                        val busy = state.loading || metrics.phase == RuntimePhase.GENERATING || metrics.phase == RuntimePhase.LOADING
                        if (state.loadedId == serving.id) {
                            OutlinedButton(onClick = onUnload, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Unload ${serving.name}") }
                        } else {
                            OutlinedButton(onClick = { onLoad(serving.id) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Load ${serving.name} now") }
                        }
                    }
                }
            }
        }
        if (gpuGuard.knownUnsafe()) item(key = "gpu-guard") {
            RuntimeCard {
                Text("GPU turned off after a crash", fontWeight = FontWeight.Bold, color = RuntimeRed)
                Text("The GPU stopped the runtime once on this phone, so Auto now uses the slower CPU. After a system update you can try the GPU again.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = { gpuGuard.reset(); tick++ }, modifier = Modifier.fillMaxWidth()) { Text("Try the GPU again") }
            }
        }
        if (npuGuard.knownUnsafe()) item(key = "npu-guard") {
            RuntimeCard {
                Text("NPU turned off after a crash", fontWeight = FontWeight.Bold, color = RuntimeRed)
                Text("The NPU stopped the runtime once on this phone, so text now runs on the GPU. After a system or app update you can try the NPU again.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = { npuGuard.reset(); tick++ }, modifier = Modifier.fillMaxWidth()) { Text("Try the NPU again") }
            }
        }
        metrics.lastError?.let { error ->
            item(key = "error") {
                RuntimeCard {
                    Text("Last problem", fontWeight = FontWeight.Bold, color = RuntimeRed)
                    Text(error)
                }
            }
        }
        item(key = "endpoint") {
            RuntimeCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Local endpoint", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (EndpointService.running) "127.0.0.1:${LocalEndpointServer.DEFAULT_PORT}" else "Only built-in apps can connect",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Aurora.colors.muted
                        )
                    }
                    if (EndpointService.running) StatusMark("On", RuntimeGreen) else StatusMark("Off", Aurora.colors.muted)
                    TextButton(onClick = onApps) { Text("Manage") }
                }
            }
        }
        item(key = "details") {
            RuntimeCard {
                ExpandHeader("Performance and device", showDetails) { showDetails = !showDetails }
                if (showDetails) {
                    MetricLine("Engine", if (metrics.backend == "Not loaded") "Not loaded" else "${metrics.backend} · loaded in ${metrics.loadMilliseconds} ms")
                    MetricLine("Last prompt", "${metrics.promptTokens} tokens")
                    MetricLine("Last answer", "${metrics.outputTokens} tokens in ${metrics.generationMilliseconds} ms")
                    MetricLine("Reading speed", if (metrics.prefillTokensPerSecond > 0) "%.0f tok/s".format(metrics.prefillTokensPerSecond) else "—")
                    MetricLine("Writing speed", if (metrics.decodeTokensPerSecond > 0) "%.0f tok/s".format(metrics.decodeTokensPerSecond) else "—")
                    MetricLine("Answers / failures", "${metrics.completedRequests} / ${metrics.failedRequests}")
                    MetricLine("Free memory", readableSize(device.freeMemoryBytes) + if (device.lowMemory) " (low)" else "")
                    MetricLine("Model storage free", readableSize(state.freeBytes))
                    MetricLine("Thermal state", device.thermalText)
                    OutlinedButton(
                        onClick = { scope.launch { engine.releaseEngineIfIdle("Unloaded from Home"); tick++ } },
                        enabled = metrics.backend != "Not loaded",
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Unload the model now") }
                    Text("Unloading frees memory. Open conversations keep their history and reload on the next message.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item(key = "log") {
            RuntimeCard {
                ExpandHeader("Activity log", showLog) { showLog = !showLog }
                if (showLog) metrics.log.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (showLog) Text("Prompts and answers are never logged.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item(key = "home-bottom") { Spacer(Modifier.height(24.dp)) }
    }
}

/** Apps answers: which apps use the runtime, and can I stop one? */
@Composable
internal fun AppsScreen() {
    val context = LocalContext.current
    val engine = remember { RuntimeCoordinator.get(context).engine }
    val store = remember { EndpointTokenStore(context) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(3_000); tick++ } }
    val grants = remember(tick) { store.grants() }
    val sessions = remember(tick) { engine.sessionsByClient() }
    val openChats = remember(tick) { engine.openChats() }
    var endpointOn by remember(tick) { mutableStateOf(EndpointService.enabled(context) && EndpointService.running) }
    val notificationsAllowed = remember(tick) {
        Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = RuntimeNavigationContentPadding, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item(key = "endpoint") {
            RuntimeHeroCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Local endpoint", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        StatusMark(if (endpointOn) "On · apps you allow can connect" else "Off", if (endpointOn) RuntimeGreen else Aurora.colors.muted)
                    }
                    Switch(
                        checked = endpointOn,
                        onCheckedChange = { on ->
                            if (on) EndpointService.start(context) else EndpointService.stop(context)
                            endpointOn = on
                        },
                        modifier = Modifier.semantics { contentDescription = "Local endpoint" }
                    )
                }
                Text(
                    "OpenAI-compatible API at http://127.0.0.1:${LocalEndpointServer.DEFAULT_PORT}/v1 and on the local socket \"${LocalEndpointServer.LOCAL_SOCKET_NAME}\". " +
                        "It never listens on Wi-Fi, and refuses web pages.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Aurora.colors.muted
                )
                EndpointService.lastStartError?.takeIf { !endpointOn }?.let { Text(it, color = RuntimeRed, style = MaterialTheme.typography.bodySmall) }
                if (!notificationsAllowed) {
                    OutlinedButton(onClick = { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Show a notification while it runs")
                    }
                }
            }
        }
        item(key = "allowed-heading") { SectionLabel("Allowed apps", "Each app asked first, and you chose what it may do") }
        if (grants.isEmpty()) item(key = "no-grants") {
            RuntimeCard {
                Text("No app has asked yet", fontWeight = FontWeight.Bold)
                Text("When an app asks to use the model, you see an Allow screen. Allowed apps appear here.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(grants, key = { it.packageName }) { grant ->
            RuntimeCard {
                Text(grant.appLabel.ifBlank { grant.packageName }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(grant.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(grant.scopes.joinToString(" · ") { it.label }, style = MaterialTheme.typography.bodyMedium)
                val hours = ((grant.expiresAtMillis - System.currentTimeMillis()) / 3_600_000).coerceAtLeast(0)
                Text(
                    "${grant.requestsPerMinute} requests per minute · key renews in $hours h · ${sessions[grant.appLabel] ?: 0} open",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(onClick = { store.revoke(grant.packageName); tick++ }, modifier = Modifier.fillMaxWidth()) { Text("Remove access") }
            }
        }
        item(key = "connected-heading") { SectionLabel("Connected now", "Open conversations by app, through the endpoint or the built-in connection") }
        item(key = "connected") {
            RuntimeCard {
                if (sessions.isEmpty()) Text("No open conversations", color = MaterialTheme.colorScheme.onSurfaceVariant)
                openChats.forEach { chat -> ChatLine(chat) }
                Text(
                    "Nimbus apps signed with the same key, such as Finance, use the built-in connection and need no token.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        item(key = "apps-bottom") { Spacer(Modifier.height(24.dp)) }
    }
}

/** A preset sets several values at once; the detailed values stay under Advanced. */
internal enum class RuntimePreset(val title: String, val description: String) {
    BATTERY("Battery saver", "Shorter answers, unloads after 2 idle minutes"),
    BALANCED("Balanced", "Recommended. Unloads after 10 idle minutes"),
    FAST("Fast", "Keeps the model loaded for instant answers");

    fun apply(settings: RuntimeSettings): RuntimeSettings = when (this) {
        BATTERY -> settings.copy(backend = RuntimeBackend.AUTO, enableMtp = true, maxOutputTokens = 512, keepWarm = false, idleUnloadMinutes = 2, contextTokens = RuntimeSettings().contextTokens)
        BALANCED -> settings.copy(backend = RuntimeBackend.AUTO, enableMtp = true, maxOutputTokens = 1_024, keepWarm = true, idleUnloadMinutes = 10, contextTokens = RuntimeSettings().contextTokens)
        FAST -> settings.copy(backend = RuntimeBackend.AUTO, enableMtp = true, maxOutputTokens = 1_024, keepWarm = true, idleUnloadMinutes = 0, contextTokens = RuntimeSettings().contextTokens)
    }

    companion object {
        fun matching(settings: RuntimeSettings): RuntimePreset? = entries.firstOrNull { it.apply(settings) == settings }
    }
}

@Composable
internal fun PresetPicker(settings: RuntimeSettings, update: (RuntimeSettings) -> Unit) {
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

/** "Gemma 4 E4B · GPU", or the model alone before its first answer on that model. */
internal fun OpenChat.label() = listOfNotNull(modelName, engine).joinToString(" · ")

/** One open app chat: the app's name on one line, then its model and engine, which may wrap. */
@Composable
private fun ChatLine(chat: OpenChat) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(chat.clientName, color = Aurora.colors.muted, maxLines = 1, softWrap = false)
        Text(chat.label(), Modifier.weight(1f), fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End)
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
    val thermal = if (Build.VERSION.SDK_INT < 29) PowerManager.THERMAL_STATUS_NONE
    else runCatching { context.getSystemService(PowerManager::class.java).currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
    return DeviceReading(if (tenths == Int.MIN_VALUE) null else tenths / 10f, thermal, memory.availMem, memory.lowMemory)
}

private fun statusHeadline(state: RuntimeUiState, metrics: RuntimeMetrics, device: DeviceReading): String = when {
    state.serving == null -> "No model yet"
    device.thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> "Paused: phone too hot"
    metrics.phase == RuntimePhase.GENERATING -> "Answering"
    metrics.phase == RuntimePhase.LOADING -> "Loading the model"
    metrics.phase == RuntimePhase.ERROR -> "Needs attention"
    state.loadedId == null -> "Ready · nothing loaded"
    else -> "Loaded on ${metrics.backend}"
}

private fun statusDetail(state: RuntimeUiState, metrics: RuntimeMetrics, device: DeviceReading): String = when {
    state.serving == null -> "Download or import a model to start."
    device.thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> "New requests wait until the phone cools down."
    state.loadedId == null -> "${state.serving.name}, the default model, loads on the next request"
    else -> "${state.serving.name} is in memory and answers every request"
}
