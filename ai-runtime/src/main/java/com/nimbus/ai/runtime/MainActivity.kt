package com.nimbus.ai.runtime

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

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

private enum class RuntimeTab(val label: String, val icon: ImageVector) {
    HOME("Home", LineIcons.Home),
    APPS("Apps", LineIcons.Apps),
    MODELS("Models", LineIcons.Models),
    SETTINGS("Settings", LineIcons.Settings)
}

@Composable
private fun RuntimeApplication(vm: RuntimeViewModel) {
    val state by vm.state.collectAsState()
    var tab by rememberSaveable { mutableStateOf(RuntimeTab.HOME) }
    /** Try it lies over the tabs, because it is a test of the model and not a part of the server. */
    var trying by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val importModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importModel) }
    BackHandler(trying || tab != RuntimeTab.HOME) { if (trying) trying = false else tab = RuntimeTab.HOME }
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
                snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = if (trying) 72.dp else RuntimeNavigationContentPadding.calculateBottomPadding())) },
                topBar = {
                    if (!trying) RuntimeHeader(tab, state) {
                        when (tab) {
                            RuntimeTab.HOME -> if (state.serving != null) QuietButton("Try it", LineIcons.Chat) { trying = true }
                            RuntimeTab.MODELS -> RoundButton(LineIcons.Add, "Add a .litertlm file from this phone", state.server.fileWork == null) { importModel.launch(arrayOf("application/octet-stream", "*/*")) }
                            else -> Unit
                        }
                    }
                }
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    if (trying) ChatScreen(state, vm, onBack = { trying = false })
                    else when (tab) {
                        RuntimeTab.HOME -> HomeScreen(state, vm, onModels = { tab = RuntimeTab.MODELS }, onApps = { tab = RuntimeTab.APPS })
                        RuntimeTab.APPS -> AppsScreen(state, vm::removeApp)
                        RuntimeTab.MODELS -> ModelsScreen(state, vm, onTry = { trying = true })
                        RuntimeTab.SETTINGS -> SettingsScreen(state.server.settings, state.server.contextMemory, vm::updateSettings)
                    }
                }
            }
        }
        if (!trying) Box(Modifier.align(Alignment.BottomCenter)) { RuntimeDock(tab, backdrop) { tab = it } }
    }
}

@Composable
private fun RuntimeHeader(tab: RuntimeTab, state: RuntimeUiState, action: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().statusBarsPadding().padding(start = 22.dp, end = 16.dp, top = 8.dp, bottom = 4.dp).heightIn(min = 56.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    if (tab == RuntimeTab.HOME) {
        NimbusLogo(46.dp)
        Spacer(Modifier.width(14.dp))
    }
    Column(Modifier.weight(1f)) {
        Text(if (tab == RuntimeTab.HOME) "Nimbus AI" else tab.label, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        if (tab == RuntimeTab.HOME) HomeStatus(state)
    }
    action()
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
