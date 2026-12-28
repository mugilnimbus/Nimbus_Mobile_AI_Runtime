package com.nimbus.ai.runtime

import android.app.ActivityManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.activity.viewModels
import com.nimbus.ai.runtime.control.ServerSettings
import androidx.compose.foundation.clickable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.SettingsBrightness

class MainActivity : ComponentActivity() {
    private val vm: RuntimeViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val appearance = AppearanceStore(this)
        setContent { RuntimeTheme(appearance) { RuntimeApplication(vm) } }
    }

    override fun onStart() {
        super.onStart()
        vm.screenVisible(true)
    }

    override fun onStop() {
        vm.screenVisible(false)
        super.onStop()
    }
}

/** Status marks: the only colour on a card. */
internal val RuntimeGreen: Color
    @Composable @ReadOnlyComposable get() = Aurora.colors.good
internal val RuntimeRed: Color
    @Composable @ReadOnlyComposable get() = Aurora.colors.bad

/** Space every screen leaves at the bottom, so the dock never covers its last row. */
internal val RuntimeNavigationContentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 112.dp)

private enum class RuntimeTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Default.Home),
    CHAT("Chat", Icons.AutoMirrored.Filled.Chat),
    MODELS("Models", Icons.Default.Download),
    APPS("Apps", Icons.Default.Apps),
    SETTINGS("Settings", Icons.Default.Settings)
}

@Composable
private fun RuntimeApplication(vm: RuntimeViewModel) {
    val state by vm.state.collectAsState()
    var tab by rememberSaveable { mutableStateOf(RuntimeTab.HOME) }
    val snackbar = remember { SnackbarHostState() }
    BackHandler(tab != RuntimeTab.HOME) { tab = RuntimeTab.HOME }
    val density = LocalDensity.current
    val keyboardVisible = WindowInsets.ime.getBottom(density) > 0
    val backdrop = rememberBackdropState()

    LaunchedEffect(state.notice) {
        state.notice?.let {
            snackbar.showSnackbar(it)
            vm.notice(null)
        }
    }

    Box(Modifier.fillMaxSize()) {
        // Everything behind the dock is recorded once, so the dock can blur it.
        Box(Modifier.fillMaxSize().backdropSource(backdrop)) {
            AuroraBackground()
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                contentWindowInsets = WindowInsets.safeDrawing,
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onBackground,
                snackbarHost = {
                    SnackbarHost(snackbar, Modifier.padding(bottom = if (keyboardVisible) 0.dp else RuntimeNavigationContentPadding.calculateBottomPadding()))
                },
                topBar = { RuntimeHeader(tab, state) }
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    when (tab) {
                        RuntimeTab.HOME -> HomeScreen(state, onChat = { tab = RuntimeTab.CHAT }, onModels = { tab = RuntimeTab.MODELS }, onLoad = vm::load, onUnload = vm::unload, onRetryGpu = vm::retryGpu)
                        RuntimeTab.CHAT -> ChatScreen(state, vm, navigationVisible = !keyboardVisible, onModels = { tab = RuntimeTab.MODELS })
                        RuntimeTab.MODELS -> ModelsScreen(state, vm)
                        RuntimeTab.APPS -> AppsScreen(state, vm::removeApp)
                        RuntimeTab.SETTINGS -> SettingsScreen(state.server.settings, vm::updateSettings)
                    }
                }
            }
        }
        if (!keyboardVisible) {
            Box(Modifier.align(Alignment.BottomCenter)) {
                RuntimeDock(tab, backdrop) { tab = it }
            }
        }
    }
}

@Composable
private fun RuntimeHeader(tab: RuntimeTab, state: RuntimeUiState) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        NimbusLogo(42.dp, description = "Nimbus AI")
        Column(Modifier.weight(1f)) {
            Text(if (tab == RuntimeTab.HOME) "Nimbus AI" else tab.label, color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                state.serving?.name ?: if (state.connected) "No model chosen" else "Starting",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = Aurora.colors.muted
            )
        }
        RuntimeStatusMark(state)
    }
}

/** State as a mark and a word: green when ready, the accent while busy. */
@Composable
private fun RuntimeStatusMark(state: RuntimeUiState) {
    val hasModel = state.serving != null
    // Idle with a model means ready: the model loads on the first request.
    val label = when {
        !state.connected -> "Starting"
        state.loading -> "Loading"
        state.answering -> "Answering"
        else -> if (hasModel) "Ready" else "No model"
    }
    val mark = when {
        state.busy -> MaterialTheme.colorScheme.primary
        else -> if (state.connected && hasModel) RuntimeGreen else Aurora.colors.muted
    }
    Row(
        Modifier.glass(RoundedCornerShape(50)).padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(mark))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** The floating tab bar: frosted glass over the screen, the open tab marked with the gradient. */
@Composable
private fun RuntimeDock(selected: RuntimeTab, backdrop: BackdropState, onSelect: (RuntimeTab) -> Unit) {
    val aurora = Aurora.colors
    val shape = RoundedCornerShape(50)
    Row(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, bottom = 14.dp)
            .height(66.dp)
            .clip(shape)
            .backdropBlur(backdrop, 24.dp, aurora.glassStrong.copy(alpha = aurora.glassStrong.alpha * .8f))
            .border(BorderStroke(1.dp, aurora.glassEdge), shape)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RuntimeTab.entries.forEach { item ->
            val active = selected == item
            Column(
                Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(50))
                    .clickable(onClickLabel = "Open ${item.label}", role = Role.Tab) { onSelect(item) }
                    .semantics { this.selected = active },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    Modifier.size(width = 48.dp, height = 30.dp).clip(RoundedCornerShape(50))
                        .then(if (active) Modifier.background(auroraGradient()) else Modifier),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(item.icon, null, Modifier.size(20.dp), tint = if (active) aurora.onGradient else aurora.muted)
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    item.label,
                    maxLines = 1,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) MaterialTheme.colorScheme.onSurface else aurora.muted
                )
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
                Text("Your private model library", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text("${readableSize(state.freeBytes)} free · up to 4 GB per model · ${state.installed.size} installed", color = Aurora.colors.muted)
                state.server.fileWork?.let {
                    Text(it)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                OutlinedButton(onClick = { importModel.launch(arrayOf("application/octet-stream", "*/*")) }, enabled = state.server.fileWork == null, modifier = Modifier.fillMaxWidth()) { Text("Import a .litertlm model") }
            }
        }
        state.server.download?.let { download ->
            item(key = "active-download") {
                RuntimeCard {
                    Text("Downloading ${publicModels.firstOrNull { it.id == download.modelId }?.title ?: "model"}", fontWeight = FontWeight.Bold)
                    Text(if (download.totalBytes > 0) "${download.percent}% · ${readableSize(download.downloadedBytes)} of ${readableSize(download.totalBytes)}" else "Waiting for Android download details")
                    LinearProgressIndicator(progress = { download.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = vm::cancelDownload, modifier = Modifier.fillMaxWidth()) { Text("Cancel download") }
                }
            }
        }
        if (state.installed.isNotEmpty()) item(key = "installed-heading") {
            SectionLabel("Installed models", "One model is in memory at a time. The default model answers every app, unless you load another one.")
        }
        items(modelListOrder(state.installed, state.serving?.id), key = { modelListKey("installed", it.id) }) { model ->
            ModelCard(
                model = model,
                isDefault = state.server.defaultId == model.id,
                isLoaded = state.loadedId == model.id,
                isDamaged = model.id in state.server.damaged,
                backend = state.server.engine.backend.orEmpty(),
                busy = state.busy,
                vm = vm
            )
        }
        item(key = "catalog-heading") { SectionLabel("Download models", "Downloads continue through Android when you leave this page") }
        items(publicModels.sortedByDescending { it.id == RECOMMENDED_MODEL }, key = { modelListKey("catalog", it.id) }) { model -> CatalogModelCard(model, state, vm) }
        item(key = "model-bottom-space") { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun ModelCard(
    model: InstalledModel,
    isDefault: Boolean,
    isLoaded: Boolean,
    isDamaged: Boolean,
    backend: String,
    busy: Boolean,
    vm: RuntimeViewModel
) {
    var confirmRemove by rememberSaveable(model.id) { mutableStateOf(false) }
    RuntimeCard {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(model.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("${readableSize(model.bytes)} · ${model.capabilities.joinToString { it.name.lowercase() }}", style = MaterialTheme.typography.bodyMedium, color = Aurora.colors.muted)
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when {
                    isLoaded -> StatusMark("Loaded · $backend", RuntimeGreen)
                    isDamaged -> StatusMark("File changed", RuntimeRed)
                    model.isRetired -> StatusMark("Not used", Aurora.colors.muted)
                }
                if (isDefault) StatusMark("Default", MaterialTheme.colorScheme.primary)
            }
        }
        val role = when {
            isDamaged -> "This file is not the one that was installed, so Nimbus AI does not use it. Remove it, then download or import it again."
            model.isRetired && model.isEmbedding -> "EmbeddingGemma 2 · Search replaces this model. Remove it to free ${readableSize(model.bytes)}."
            model.isRetired -> "Nimbus AI does not use the NPU any more. Remove this pack to free ${readableSize(model.bytes)}."
            model.isEmbedding -> "Used by apps for search"
            else -> null
        }
        role?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Text("${model.license} · ${model.source}\nSHA-256 ${model.sha256.take(16)}…", style = MaterialTheme.typography.bodySmall, color = Aurora.colors.muted)
        if (role == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isLoaded) OutlinedButton(onClick = vm::unload, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Unload") }
            else OutlinedButton(onClick = { vm.load(model.id) }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Load") }
            if (!isDefault) OutlinedButton(onClick = { vm.activate(model.id) }, modifier = Modifier.weight(1f)) { Text("Set as default") }
        }
        TextButton(onClick = { confirmRemove = true }, enabled = !isLoaded) { Icon(Icons.Default.Delete, null, Modifier.size(18.dp)); Text(" Remove") }
    }
    if (confirmRemove) AlertDialog(
        onDismissRequest = { confirmRemove = false },
        icon = { Icon(Icons.Default.Delete, null) },
        title = { Text("Remove ${model.name}?") },
        text = {
            Text(
                "This deletes the model file from this phone and frees ${readableSize(model.bytes)}. " +
                    (if (isDefault) "Another installed model becomes the default. " else "") +
                    (if (model.isRetired) "Your chat models stay." else "To use it again, you download it again.")
            )
        },
        confirmButton = {
            TextButton(onClick = { confirmRemove = false; vm.delete(model.id) }) { Text("Remove", color = RuntimeRed) }
        },
        dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Keep") } }
    )
}

@Composable
private fun CatalogModelCard(model: CatalogModel, state: RuntimeUiState, vm: RuntimeViewModel) {
    val installed = state.installed.any { it.id == model.id }
    RuntimeCard {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(model.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "${readableSize(model.expectedBytes)} · ${model.capabilities.joinToString { it.name.lowercase() }} · ${model.license}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Aurora.colors.muted
                )
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (installed) StatusMark("Installed", RuntimeGreen)
                if (model.id == RECOMMENDED_MODEL) StatusMark("Recommended", MaterialTheme.colorScheme.primary)
            }
        }
        Text(model.description, style = MaterialTheme.typography.bodyMedium)
        Text(model.deviceNote, style = MaterialTheme.typography.bodySmall, color = Aurora.colors.muted)
        if (!installed) OutlinedButton(onClick = { vm.download(model) }, enabled = state.server.download == null, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Download, null, Modifier.size(18.dp))
            Text(" Download and install")
        }
    }
}

/** A small state mark: a coloured dot and a word. */
@Composable
internal fun StatusMark(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun SettingsScreen(settings: ServerSettings, update: (ServerSettings) -> Unit) {
    var systemPrompt by remember(settings.tryItInstructions) { mutableStateOf(settings.tryItInstructions) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = RuntimeNavigationContentPadding, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item(key = "presets") { PresetPicker(settings, update) }
        item(key = "appearance") { AppearanceCard() }
        item(key = "assistant-settings") { RuntimeCard {
            Text("Chat instruction", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(value = systemPrompt, onValueChange = { systemPrompt = it.take(ServerSettings.MAX_INSTRUCTIONS) }, label = { Text("How the Chat tab's assistant should behave") }, minLines = 3, modifier = Modifier.fillMaxWidth())
            Text("Only the Chat tab uses this. Each connected app sends its own instruction.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (systemPrompt != settings.tryItInstructions) GradientButton("Save instruction", onClick = { update(settings.copy(tryItInstructions = systemPrompt)) }, modifier = Modifier.fillMaxWidth())
        } }
        item(key = "advanced-toggle") { RuntimeCard { ExpandHeader("Advanced", advanced) { advanced = !advanced } } }
        if (advanced) item(key = "inference-heading") { SectionLabel("Engine", "Speed and memory use. A change applies to the next answer.") }
        if (advanced) item(key = "inference-settings") { RuntimeCard {
            Text("Backend", fontWeight = FontWeight.Bold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RuntimeBackend.entries.forEach { backend -> FilterChip(selected = settings.backend == backend, onClick = { update(settings.copy(backend = backend)) }, label = { Text(backend.name) }) }
            }
            Text(
                "Auto runs the model on the GPU, with the CPU as the fallback. If the GPU ever crashes the runtime, Auto stops using it on this phone.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text("Memory per conversation", fontWeight = FontWeight.Bold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ServerSettings.CONTEXT_CHOICES.forEach { tokens -> FilterChip(selected = settings.contextTokens == tokens, onClick = { update(settings.copy(contextTokens = tokens)) }, label = { Text("${tokens / 1024}K tokens") }) }
            }
            Text("Gemma 4 E4B takes about 4.4 GB with 4K, 5.4 GB with 8K and 8 GB with 16K.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ToggleRow("Faster writing (MTP)", "Predicts several tokens at once; about 65% faster on Gemma 4", settings.mtp) { update(settings.copy(mtp = it)) }
            ToggleRow("Rolling context", "A long chat goes on without its oldest messages, in every app. The instruction of an app always stays. Off: a full chat is refused", settings.rolling) { update(settings.copy(rolling = it)) }
            IdleTime(settings.idleMinutes) { update(settings.copy(idleMinutes = it)) }
        } }
        item(key = "privacy-card") { RuntimeCard { Text("Privacy", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold); Text("The model runs on this phone. The internet is used only when you download a model.", color = Aurora.colors.muted) } }
        item(key = "restore-defaults") { OutlinedButton(onClick = { systemPrompt = ServerSettings().tryItInstructions; update(ServerSettings()) }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Restore, null); Text(" Restore the default settings") } }
        item(key = "settings-bottom-space") { Spacer(Modifier.height(24.dp)) }
    }
}

/** Night or Pearl, then the glow colour: the same choices as Venusta. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearanceCard() {
    val appearance = LocalAppearance.current
    RuntimeCard {
        Text("Appearance", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("Base theme", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        Text("System default follows your phone. Pearl and Night stay fixed.", style = MaterialTheme.typography.bodySmall, color = Aurora.colors.muted)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RuntimeBaseTheme.entries.forEach { theme ->
                FilterChip(
                    selected = appearance.base == theme,
                    onClick = { appearance.choose(theme) },
                    label = { Text(theme.label) },
                    leadingIcon = {
                        Icon(
                            when (theme) {
                                RuntimeBaseTheme.SYSTEM -> Icons.Default.SettingsBrightness
                                RuntimeBaseTheme.LIGHT -> Icons.Default.LightMode
                                RuntimeBaseTheme.DARK -> Icons.Default.DarkMode
                            },
                            null,
                            Modifier.size(18.dp)
                        )
                    }
                )
            }
        }
        Text("Glow colour", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        Text("Changes the glow behind the glass and the colour of main actions.", style = MaterialTheme.typography.bodySmall, color = Aurora.colors.muted)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RuntimeColorTheme.entries.forEach { theme ->
                val palette = auroraPalette(theme, dark = true)
                FilterChip(
                    selected = appearance.color == theme,
                    onClick = { appearance.choose(theme) },
                    label = { Text(theme.label) },
                    leadingIcon = { Box(Modifier.size(16.dp).background(Brush.linearGradient(listOf(palette.glowA, palette.glowB)), CircleShape)) }
                )
            }
        }
    }
}

/** The value moves with the finger, and the server gets it when the finger leaves. */
@Composable
private fun IdleTime(minutes: Int, change: (Int) -> Unit) {
    var shown by remember(minutes) { mutableStateOf(minutes.toFloat()) }
    Row {
        Text("Unload after idle time", Modifier.weight(1f))
        Text(if (shown.toInt() == 0) "Never" else "${shown.toInt()} min", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
    }
    Slider(value = shown.coerceAtMost(60f), onValueChange = { shown = it }, onValueChangeFinished = { change(shown.toInt()) }, valueRange = 0f..60f)
}

@Composable
private fun ToggleRow(title: String, description: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) { Text(title, fontWeight = FontWeight.SemiBold); Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Switch(checked, change)
    }
}

@Composable
internal fun SectionLabel(title: String, description: String? = null) {
    Column(Modifier.padding(start = 4.dp, top = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Aurora.colors.muted) }
    }
}

/** A plain frosted card. Colour only on marks and on the screen's one main action. */
@Composable
internal fun RuntimeCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().glass(RoundedCornerShape(22.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}

/** The first card of a screen: the same glass, a little stronger, with more room. */
@Composable
internal fun RuntimeHeroCard(content: @Composable ColumnScope.() -> Unit) {
    val aurora = Aurora.colors
    Column(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(26.dp), aurora.glassStrong, aurora.glassEdge).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content
    )
}
