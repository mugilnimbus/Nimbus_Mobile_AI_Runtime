package com.nimbus.ai.runtime

import android.app.ActivityManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { RuntimeTheme { RuntimeApplication() } }
    }
}

internal val RuntimePurple = Color(0xFFC4B5FD)
internal val RuntimeDeepPurple = Color(0xFF6D28D9)
internal val RuntimeBackground = Color(0xFF0D0D12)
internal val RuntimeSurface = Color(0xFF17171F)
internal val RuntimeSurfaceRaised = Color(0xFF292730)
internal val RuntimeGreen = Color(0xFF6EE7B7)
internal val RuntimeRed = Color(0xFFFF8A8A)
internal val RuntimeNavigationContentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 120.dp)

@Composable
private fun RuntimeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = RuntimePurple,
            onPrimary = Color(0xFF32116B),
            primaryContainer = Color(0xFF4C1D95),
            onPrimaryContainer = Color(0xFFEDE9FE),
            secondary = Color(0xFFDDD6FE),
            background = RuntimeBackground,
            onBackground = Color(0xFFE8E8EF),
            surface = RuntimeSurface,
            onSurface = Color(0xFFE8E8EF),
            surfaceVariant = RuntimeSurfaceRaised,
            onSurfaceVariant = Color(0xFFCAC4D0),
            outline = Color(0xFF938F99),
            outlineVariant = Color(0xFF49454F),
            error = RuntimeRed
        ),
        content = content
    )
}

private enum class RuntimeTab(val label: String, val icon: ImageVector) {
    CHAT("Chat", Icons.AutoMirrored.Filled.Chat),
    MODELS("Models", Icons.Default.Download),
    RUNTIME("Runtime", Icons.Default.Memory),
    SETTINGS("Settings", Icons.Default.Settings)
}

@Composable
private fun RuntimeApplication(vm: RuntimeViewModel = viewModel()) {
    val state by vm.state.collectAsState()
    val metrics by vm.metrics.collectAsState()
    var tab by remember { mutableStateOf(RuntimeTab.CHAT) }
    val snackbar = remember { SnackbarHostState() }
    val density = LocalDensity.current
    val keyboardVisible = WindowInsets.ime.getBottom(density) > 0

    LaunchedEffect(state.notice) {
        state.notice?.let {
            snackbar.showSnackbar(it)
            vm.notice(null)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = RuntimeBackground,
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = { RuntimeHeader(tab, state.active, metrics) }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                when (tab) {
                    RuntimeTab.CHAT -> ChatScreen(state, vm, navigationVisible = !keyboardVisible, onModels = { tab = RuntimeTab.MODELS })
                    RuntimeTab.MODELS -> ModelsScreen(state, vm)
                    RuntimeTab.RUNTIME -> RuntimeScreen(state, metrics)
                    RuntimeTab.SETTINGS -> SettingsScreen(state.settings, vm::updateSettings, vm::clearChat)
                }
            }
        }
        if (!keyboardVisible) {
            Box(Modifier.align(Alignment.BottomCenter)) {
                RuntimeNavigation(tab) { tab = it }
            }
        }
    }
}

@Composable
private fun RuntimeHeader(tab: RuntimeTab, active: InstalledModel?, metrics: RuntimeMetrics) {
    Surface(color = RuntimeBackground, shadowElevation = 2.dp) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier.size(46.dp).clip(RoundedCornerShape(15.dp)).background(
                    Brush.linearGradient(listOf(Color(0xFF4C1D95), RuntimeDeepPurple))
                ),
                contentAlignment = Alignment.Center
            ) { Icon(tab.icon, null, tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text(if (tab == RuntimeTab.CHAT) "Nimbus AI" else tab.label, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(active?.name ?: "No active model", maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            RuntimeStatusPill(metrics)
        }
    }
}

@Composable
private fun RuntimeStatusPill(metrics: RuntimeMetrics) {
    val ready = metrics.phase == RuntimePhase.READY || metrics.phase == RuntimePhase.GENERATING
    val label = if (metrics.phase == RuntimePhase.GENERATING) metrics.backend else if (ready) "Ready" else metrics.phase.name.lowercase().replaceFirstChar(Char::uppercase)
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (ready) RuntimeGreen.copy(alpha = .12f) else MaterialTheme.colorScheme.primary.copy(alpha = .10f),
        border = BorderStroke(1.dp, if (ready) RuntimeGreen.copy(alpha = .45f) else MaterialTheme.colorScheme.primary.copy(alpha = .35f))
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(if (ready) RuntimeGreen else MaterialTheme.colorScheme.primary))
            Text(label, color = if (ready) RuntimeGreen else MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun RuntimeNavigation(selected: RuntimeTab, onSelect: (RuntimeTab) -> Unit) {
    val dockShape = RoundedCornerShape(31.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .navigationBarsPadding()
            .shadow(
                elevation = 12.dp,
                shape = dockShape,
                clip = false,
                ambientColor = RuntimeDeepPurple.copy(alpha = .28f),
                spotColor = RuntimeDeepPurple.copy(alpha = .58f)
            )
            .background(
                Brush.linearGradient(
                    listOf(
                        RuntimePurple.copy(alpha = .82f),
                        RuntimeDeepPurple.copy(alpha = .76f),
                        RuntimePurple.copy(alpha = .34f)
                    )
                ),
                dockShape
            )
            .padding(1.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(30.dp),
            color = Color(0xD624103D),
            shadowElevation = 0.dp
        ) {
            Row(
                Modifier.fillMaxWidth().height(76.dp).padding(horizontal = 5.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RuntimeTab.entries.forEach { item ->
                    val active = selected == item
                    Surface(
                        onClick = { onSelect(item) },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        shape = RoundedCornerShape(20.dp),
                        color = Color.Transparent,
                        contentColor = if (active) Color.White else RuntimePurple
                    ) {
                        Column(
                            Modifier.fillMaxSize().padding(horizontal = 3.dp, vertical = 2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Surface(
                                modifier = Modifier
                                    .size(38.dp)
                                    .then(
                                        if (active) Modifier.shadow(
                                            elevation = 8.dp,
                                            shape = CircleShape,
                                            clip = false,
                                            ambientColor = RuntimeDeepPurple.copy(alpha = .30f),
                                            spotColor = RuntimeDeepPurple.copy(alpha = .66f)
                                        ) else Modifier
                                    ),
                                shape = CircleShape,
                                color = if (active) RuntimeDeepPurple else Color.Transparent,
                                contentColor = if (active) Color.White else RuntimePurple,
                                border = if (active) BorderStroke(1.dp, RuntimePurple.copy(alpha = .58f)) else null,
                                shadowElevation = 0.dp
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(item.icon, item.label, Modifier.size(22.dp))
                                }
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                item.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) Color.White else RuntimePurple
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelsScreen(state: RuntimeUiState, vm: RuntimeViewModel) {
    val importModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importModel) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = RuntimeNavigationContentPadding, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item(key = "model-storage") {
            RuntimeHeroCard {
                Text("Your private model library", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("${readableSize(state.freeBytes)} free · Up to 4 GB per model · ${state.installed.size} installed", color = Color(0xFFE3D8FF))
                OutlinedButton(onClick = { importModel.launch(arrayOf("application/octet-stream", "*/*")) }, enabled = !state.working, modifier = Modifier.fillMaxWidth()) { Text("Import a .litertlm model") }
            }
        }
        state.download?.let { download ->
            item(key = "active-download") {
                RuntimeCard {
                    Text("Downloading ${publicModels.firstOrNull { it.id == download.modelId }?.title ?: "model"}", fontWeight = FontWeight.Bold)
                    Text(if (download.totalBytes > 0) "${download.percent}% · ${readableSize(download.downloadedBytes)} of ${readableSize(download.totalBytes)}" else "Waiting for Android download details")
                    LinearProgressIndicator(progress = { download.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = vm::cancelDownload, modifier = Modifier.fillMaxWidth()) { Text("Cancel download") }
                }
            }
        }
        if (state.installed.isNotEmpty()) item(key = "installed-heading") { SectionLabel("Installed models", "Select which model Chat and trusted apps use") }
        items(state.installed, key = { modelListKey("installed", it.id) }) { model -> ModelCard(model, state.active?.id == model.id, vm) }
        item(key = "catalog-heading") { SectionLabel("Download models", "Downloads continue through Android when you leave this page") }
        items(publicModels, key = { modelListKey("catalog", it.id) }) { model -> CatalogModelCard(model, state, vm) }
        item(key = "model-bottom-space") { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun ModelCard(model: InstalledModel, active: Boolean, vm: RuntimeViewModel) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .62f)),
        border = BorderStroke(1.dp, if (active) RuntimePurple else MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(model.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("${readableSize(model.bytes)} · ${model.capabilities.joinToString { it.name.lowercase() }}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (active) Text("ACTIVE", color = RuntimeGreen, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
            }
            Text("${model.license} · ${model.source}\nSHA-256 ${model.sha256.take(16)}…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!active) Button(onClick = { vm.activate(model.id) }, modifier = Modifier.weight(1f)) { Text("Activate") }
                OutlinedButton(onClick = { vm.delete(model.id) }, modifier = Modifier.weight(1f)) { Icon(Icons.Default.Delete, null, Modifier.size(18.dp)); Text(" Remove") }
            }
        }
    }
}

@Composable
private fun CatalogModelCard(model: CatalogModel, state: RuntimeUiState, vm: RuntimeViewModel) {
    val installed = state.installed.any { it.id == model.id }
    RuntimeCard {
        Text(model.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(model.description, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            model.capabilities.forEach { capability -> AssistChip(onClick = {}, enabled = false, label = { Text(capability.name.lowercase().replaceFirstChar(Char::uppercase)) }) }
        }
        Text("${readableSize(model.expectedBytes)} · ${model.license}", color = MaterialTheme.colorScheme.secondary)
        Text(model.deviceNote, style = MaterialTheme.typography.bodySmall)
        Button(onClick = { vm.download(model) }, enabled = state.download == null && !installed, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Download, null)
            Text(if (installed) " Installed" else " Download and install")
        }
    }
}

@Composable
private fun RuntimeScreen(state: RuntimeUiState, metrics: RuntimeMetrics) {
    val context = LocalContext.current
    val memory = remember(metrics) { ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = RuntimeNavigationContentPadding, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item(key = "runtime-summary") { RuntimeHeroCard {
            Text("${metrics.phase.name.lowercase().replaceFirstChar(Char::uppercase)} · ${metrics.backend}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(metrics.currentTask, color = Color(0xFFE3D8FF))
            MetricRow("Active model", metrics.activeModel ?: state.active?.name ?: "None")
            MetricRow("Model load", if (metrics.loadMilliseconds > 0) "${metrics.loadMilliseconds} ms" else "Not measured")
            MetricRow("Last generation", if (metrics.generationMilliseconds > 0) "${metrics.generationMilliseconds} ms" else "Not measured")
        } }
        item(key = "performance-heading") { SectionLabel("Performance", "Private operational metrics; prompts are never logged") }
        item(key = "performance-card") { RuntimeCard {
            MetricRow("Prompt tokens", metrics.promptTokens.toString()); MetricRow("Output tokens", metrics.outputTokens.toString())
            MetricRow("Prefill speed", if (metrics.prefillTokensPerSecond > 0) "%.1f tok/s".format(metrics.prefillTokensPerSecond) else "Not measured")
            MetricRow("Decode speed", if (metrics.decodeTokensPerSecond > 0) "%.1f tok/s".format(metrics.decodeTokensPerSecond) else "Not measured")
            MetricRow("Completed / failed", "${metrics.completedRequests} / ${metrics.failedRequests}")
        } }
        item(key = "device-heading") { SectionLabel("Device", "Memory and private model storage available now") }
        item(key = "device-card") { RuntimeCard { MetricRow("Available memory", readableSize(memory.availMem)); MetricRow("Low-memory state", if (memory.lowMemory) "Yes" else "No"); MetricRow("Model storage free", readableSize(state.freeBytes)) } }
        metrics.lastError?.let { error -> item(key = "last-error") { RuntimeCard { Text("Last error", fontWeight = FontWeight.Bold, color = RuntimeRed); Text(error) } } }
        item(key = "log-heading") { SectionLabel("Runtime log", "Newest event first") }
        item(key = "runtime-log") { RuntimeCard { metrics.log.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } } }
        item(key = "endpoint") { RuntimeCard { Text("Private application endpoint", fontWeight = FontWeight.Bold); Text("com.nimbus.ai.action.INFERENCE\nSignature-protected Android Binder · no network server", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        item(key = "runtime-bottom-space") { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun SettingsScreen(settings: RuntimeSettings, update: (RuntimeSettings) -> Unit, clearChat: () -> Unit) {
    var systemPrompt by remember(settings.systemPrompt) { mutableStateOf(settings.systemPrompt) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = RuntimeNavigationContentPadding, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item(key = "inference-heading") { SectionLabel("Inference", "Tune speed, memory use, and response style") }
        item(key = "inference-settings") { RuntimeCard {
            Text("Backend", fontWeight = FontWeight.Bold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RuntimeBackend.entries.forEach { backend -> AssistChip(onClick = { update(settings.copy(backend = backend)) }, label = { Text(if (settings.backend == backend) "✓ ${backend.name}" else backend.name) }) }
            }
            Text(
                "Auto uses the GPU and falls back to CPU. If the GPU ever crashes the runtime, Auto stays on CPU on this phone.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text("Vision component backend", fontWeight = FontWeight.Bold)
            BackendChoices(settings.visionBackend) { update(settings.copy(visionBackend = it)) }
            Text("Audio component backend", fontWeight = FontWeight.Bold)
            BackendChoices(settings.audioBackend) { update(settings.copy(audioBackend = it)) }
            SettingSlider("Context window", settings.contextTokens.toFloat(), 512f..16384f, "${settings.contextTokens} tokens") { update(settings.copy(contextTokens = it.toInt())) }
            SettingSlider("Maximum response", settings.maxOutputTokens.toFloat(), 32f..8192f, "${settings.maxOutputTokens} tokens") { update(settings.copy(maxOutputTokens = it.toInt())) }
            SettingSlider("Temperature", settings.temperature.toFloat(), 0f..2f, "%.2f".format(settings.temperature)) { update(settings.copy(temperature = it.toDouble())) }
            SettingSlider("Top P", settings.topP.toFloat(), 0.05f..1f, "%.2f".format(settings.topP)) { update(settings.copy(topP = it.toDouble())) }
            SettingSlider("Top K", settings.topK.toFloat(), 1f..100f, settings.topK.toString()) { update(settings.copy(topK = it.toInt())) }
            OutlinedTextField(value = settings.seed.toString(), onValueChange = { it.toIntOrNull()?.let { seed -> update(settings.copy(seed = seed)) } }, label = { Text("Random seed") }, modifier = Modifier.fillMaxWidth())
            ToggleRow("Multi-token prediction", "Faster Gemma 4 generation where supported", settings.enableMtp) { update(settings.copy(enableMtp = it)) }
            ToggleRow("Keep model warm", "Retain the loaded engine between requests", settings.keepWarm) { update(settings.copy(keepWarm = it)) }
            SettingSlider("Unload after idle (min, 0 = never)", settings.idleUnloadMinutes.toFloat(), 0f..60f, settings.idleUnloadMinutes.toString()) { update(settings.copy(idleUnloadMinutes = it.toInt())) }
            ToggleRow("Prefill model preface", "Precompute the model response preface when LiteRT supports it", settings.prefillPrefaceOnInit) { update(settings.copy(prefillPrefaceOnInit = it)) }
            ToggleRow("Structured response format", "Enable the model bundle's native response-format support", settings.enableResponseFormat) { update(settings.copy(enableResponseFormat = it)) }
            ToggleRow("Thinking mode", "Allow a compatible model to spend a separate bounded thinking budget", settings.thinkingEnabled) { update(settings.copy(thinkingEnabled = it)) }
            if (settings.thinkingEnabled) {
                SettingSlider("Thinking budget", settings.thinkingTokenBudget.toFloat(), 0f..8192f, "${settings.thinkingTokenBudget} tokens") { update(settings.copy(thinkingTokenBudget = it.toInt())) }
            }
        } }
        item(key = "resource-heading") { SectionLabel("Loading, sessions, and concurrency", "Every orchestration limit enforced by the private inference endpoint") }
        item(key = "resource-settings") { RuntimeCard {
            MetricRow("Native decoding workers", "1 (LiteRT safety limit)")
            Text("Requests from different apps share one serialized engine. Queue and session limits prevent memory spikes while preserving retained sessions.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SettingSlider("Queued requests", settings.maxQueuedRequests.toFloat(), 0f..16f, settings.maxQueuedRequests.toString()) { update(settings.copy(maxQueuedRequests = it.toInt())) }
            SettingSlider("Open sessions", settings.maxOpenSessions.toFloat(), 1f..32f, settings.maxOpenSessions.toString()) { update(settings.copy(maxOpenSessions = it.toInt())) }
            SettingSlider("Sessions per app", settings.maxSessionsPerClient.toFloat(), 1f..16f, settings.maxSessionsPerClient.toString()) { update(settings.copy(maxSessionsPerClient = it.toInt())) }
            SettingSlider("Request timeout", settings.requestTimeoutSeconds.toFloat(), 30f..900f, "${settings.requestTimeoutSeconds} seconds") { update(settings.copy(requestTimeoutSeconds = it.toInt())) }
            SettingSlider("History rotation", settings.historyRotationMessages.toFloat(), 2f..48f, "${settings.historyRotationMessages} messages") { update(settings.copy(historyRotationMessages = it.toInt())) }
            SettingSlider("Retained after rotation", settings.retainedHistoryMessages.toFloat(), 0f..12f, "${settings.retainedHistoryMessages} messages") { update(settings.copy(retainedHistoryMessages = it.toInt())) }
            SettingSlider("Images per request", settings.maxImages.toFloat(), 1f..4f, settings.maxImages.toString()) { update(settings.copy(maxImages = it.toInt())) }
            SettingSlider("Attachment size", settings.maxAttachmentMegabytes.toFloat(), 1f..100f, "${settings.maxAttachmentMegabytes} MB") { update(settings.copy(maxAttachmentMegabytes = it.toInt())) }
            SettingSlider("Text attachment", settings.maxTextAttachmentCharacters.toFloat(), 1000f..500000f, "${settings.maxTextAttachmentCharacters} chars") { update(settings.copy(maxTextAttachmentCharacters = it.toInt())) }
        } }
        item(key = "assistant-heading") { SectionLabel("Chat assistant", "This instruction belongs only to Runtime Chat; every connected app session supplies and retains its own instruction") }
        item(key = "assistant-settings") { RuntimeCard {
            OutlinedTextField(value = systemPrompt, onValueChange = { systemPrompt = it.take(4000) }, label = { Text("Chat system instruction") }, minLines = 4, modifier = Modifier.fillMaxWidth())
            Text("Invoice transcription and categorisation ignore this chat preference so a custom persona cannot change financial extraction.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { update(settings.copy(systemPrompt = systemPrompt)) }, modifier = Modifier.fillMaxWidth()) { Text("Save chat instruction") }
            OutlinedButton(onClick = clearChat, modifier = Modifier.fillMaxWidth()) { Text("Clear current chat") }
        } }
        item(key = "privacy-card") { RuntimeCard { Text("Privacy and compatibility", fontWeight = FontWeight.Bold); Text("Inference is local. Internet is used only when you choose to download a model. Trusted apps must share this project's signing key to call the private Binder endpoint.", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        item(key = "restore-defaults") { OutlinedButton(onClick = { systemPrompt = RuntimeSettings().systemPrompt; update(RuntimeSettings()) }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Restore, null); Text(" Restore all Runtime defaults") } }
        item(key = "settings-bottom-space") { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun BackendChoices(selected: RuntimeBackend, change: (RuntimeBackend) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RuntimeBackend.entries.forEach { backend ->
            AssistChip(onClick = { change(backend) }, label = { Text(if (selected == backend) "✓ ${backend.name}" else backend.name) })
        }
    }
}

@Composable
private fun SettingSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: String, change: (Float) -> Unit) {
    Row { Text(label, Modifier.weight(1f)); Text(shown, color = MaterialTheme.colorScheme.secondary) }
    Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = change, valueRange = range)
}

@Composable
private fun ToggleRow(title: String, description: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) { Text(title, fontWeight = FontWeight.SemiBold); Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Switch(checked, change)
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) { Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant); Text(value, fontWeight = FontWeight.SemiBold) }
}

@Composable
internal fun SectionLabel(title: String, description: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold); description?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
}

@Composable
internal fun RuntimeCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .62f)),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) { Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content) }
}

@Composable
internal fun RuntimeHeroCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(
            Brush.linearGradient(listOf(Color(0xFF2E1065), Color(0xFF5B21B6), RuntimeDeepPurple))
        ).border(1.dp, Color(0x668B5CF6), RoundedCornerShape(26.dp)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}
