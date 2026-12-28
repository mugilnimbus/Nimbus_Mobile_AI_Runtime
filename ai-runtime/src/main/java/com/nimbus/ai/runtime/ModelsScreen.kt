package com.nimbus.ai.runtime

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nimbus.ai.runtime.models.CatalogModel
import com.nimbus.ai.runtime.models.InstalledModel
import com.nimbus.ai.runtime.models.ModelCapability
import com.nimbus.ai.runtime.models.RECOMMENDED_MODEL
import com.nimbus.ai.runtime.models.isEmbedding
import com.nimbus.ai.runtime.models.isRetired
import com.nimbus.ai.runtime.models.modelListOrder
import com.nimbus.ai.runtime.models.publicModels
import com.nimbus.ai.runtime.models.readableSize
import com.nimbus.ai.runtime.models.shortName

/** Models answers: what is on this phone, how much room does it take, and what can I add? */
@Composable
internal fun ModelsScreen(state: RuntimeUiState, vm: RuntimeViewModel, onTry: () -> Unit) {
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    val used = state.installed.sumOf { it.bytes }
    val installed = modelListOrder(state.installed, state.serving?.id)
    ScreenList {
        item(key = "storage") {
            RuntimeHeroCard {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(readableSize(used), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    Small("${readableSize(state.freeBytes)} free")
                }
                val tones = listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary, Aurora.colors.muted)
                val room = (used + state.freeBytes).coerceAtLeast(1).toFloat()
                ShareBar(installed.mapIndexed { index, model -> model.bytes / room to tones[index % tones.size] })
                state.server.fileWork?.let { Small(it); LinearProgressIndicator(Modifier.fillMaxWidth()) }
            }
        }
        state.server.download?.let { download ->
            item(key = "download") {
                RuntimeCard {
                    val name = publicModels.firstOrNull { it.id == download.modelId }?.title?.substringBefore(" ·") ?: "Model"
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        IconTile(LineIcons.Download, on = true)
                        Column(Modifier.weight(1f)) {
                            Text(name, fontWeight = FontWeight.Medium)
                            Small(if (download.totalBytes > 0) "${readableSize(download.downloadedBytes)} of ${readableSize(download.totalBytes)}" else "Waits for Android")
                        }
                        Text("${download.percent}%", style = MaterialTheme.typography.titleMedium)
                        RoundButton(LineIcons.Close, "Stop the download of $name", onClick = vm::cancelDownload)
                    }
                    ShareBar(listOf(download.percent / 100f to MaterialTheme.colorScheme.primary))
                }
            }
        }
        if (installed.isNotEmpty()) {
            item(key = "installed-heading") { Section("On this phone") }
            item(key = "installed") {
                RowsCard(installed) { model ->
                    val loaded = model.isLoaded(state)
                    val unused = model.isRetired || model.id in state.server.damaged
                    ItemRow(model.shortName, onClick = { opened = model.id },
                        leading = { IconTile(if (unused) LineIcons.Alert else if (model.isEmbedding) LineIcons.Search else LineIcons.Chat, on = loaded) },
                        detail = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (unused) Small("Not used", Aurora.colors.bad) else InputIcons(model.capabilities)
                                Small(readableSize(model.bytes))
                            }
                        },
                        trailing = {
                            if (state.server.defaultId == model.id) LineIcon(LineIcons.Check, "Answers your apps", 20.dp, Aurora.colors.good)
                            LineIcon(LineIcons.Next, null, 18.dp)
                        })
                }
            }
        }
        val more = publicModels.filter { offer -> state.installed.none { it.id == offer.id } && state.server.download?.modelId != offer.id }.sortedByDescending { it.id == RECOMMENDED_MODEL }
        if (more.isNotEmpty() && state.connected) {
            item(key = "more-heading") { Section("Get more") }
            item(key = "more") {
                RowsCard(more) { model ->
                    ItemRow(model.title.substringBefore(" ·"), onClick = { opened = model.id },
                        leading = { IconTile(if (ModelCapability.EMBEDDING in model.capabilities) LineIcons.Search else LineIcons.Chat) },
                        detail = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                InputIcons(model.capabilities)
                                Small(readableSize(model.expectedBytes) + if (model.id == RECOMMENDED_MODEL) " · best" else "")
                            }
                        },
                        trailing = { RoundButton(LineIcons.Download, "Download ${model.title.substringBefore(" ·")}", state.server.download == null) { vm.download(model) } })
                }
            }
        }
    }
    val model = state.installed.firstOrNull { it.id == opened }
    val offer = publicModels.firstOrNull { it.id == opened }
    val close = { opened = null }
    if (model != null) Sheet(close) { ModelSheet(model, state, vm, close, onTry) }
    else if (offer != null) Sheet(close) { OfferSheet(offer, state.server.download == null) { close(); vm.download(offer) } }
}

private fun InstalledModel.isLoaded(state: RuntimeUiState) = if (isEmbedding) state.server.searchLoaded && !isRetired else state.loadedId == id

@Composable
private fun ModelSheet(model: InstalledModel, state: RuntimeUiState, vm: RuntimeViewModel, close: () -> Unit, onTry: () -> Unit) {
    val loaded = model.isLoaded(state)
    val isDefault = state.server.defaultId == model.id
    val unused = when {
        model.id in state.server.damaged -> "This file is not the one that was installed. Remove it, then get it again."
        model.isRetired && model.isEmbedding -> "A newer model replaces this one. Remove it to free ${readableSize(model.bytes)}."
        model.isRetired -> "Nimbus AI does not use the NPU any more. Remove this pack to free ${readableSize(model.bytes)}."
        else -> null
    }
    var confirm by rememberSaveable { mutableStateOf(false) }
    SheetTitle(model.shortName, if (loaded) "In memory" + (state.server.engine.backend?.takeIf { !model.isEmbedding }?.let { " on the $it" } ?: "") else unused ?: "Loads when an app asks")
    if (unused == null) {
        InputTiles(model.capabilities)
        if (!model.isEmbedding) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GradientButton("Try it", onClick = { if (state.serving?.id != model.id) vm.load(model.id); close(); onTry() }, modifier = Modifier.weight(1f), enabled = !state.busy || state.serving?.id == model.id)
            if (loaded) QuietButton("Unload", LineIcons.Power, Modifier.weight(1f), !state.busy) { vm.unload() }
            else QuietButton("Load", LineIcons.Power, Modifier.weight(1f), !state.busy) { vm.load(model.id) }
        } else if (loaded) QuietButton("Unload", LineIcons.Power, Modifier.fillMaxWidth(), !state.busy) { vm.unloadSearch() }
        if (!model.isEmbedding && !isDefault) QuietButton("Use for all apps", LineIcons.Check, Modifier.fillMaxWidth()) { vm.activate(model.id) }
    }
    Column {
        if (isDefault) Fact("Answers your apps", "Yes")
        Fact("Size", readableSize(model.bytes))
        Fact("License", model.license)
        Fact("From", model.source.substringBefore('/'))
        Fact("Checksum", model.sha256.take(16).chunked(4).joinToString(" "))
    }
    QuietButton("Remove from this phone", LineIcons.Remove, Modifier.fillMaxWidth(), enabled = !loaded, color = Aurora.colors.bad) { confirm = true }
    if (loaded) Small("Unload it first to remove it.")
    if (confirm) Confirm("Remove ${model.shortName}?", "This frees ${readableSize(model.bytes)}. " + (if (isDefault) "Another installed chat model answers your apps then. " else "") + if (unused != null) "Your other models stay." else "To use it again, you get it again.",
        "Remove", { confirm = false }) { close(); vm.delete(model.id) }
}

@Composable
private fun OfferSheet(model: CatalogModel, free: Boolean, onDownload: () -> Unit) {
    SheetTitle(model.title.substringBefore(" ·"), model.description)
    InputTiles(model.capabilities)
    Column {
        Fact("Size", readableSize(model.expectedBytes))
        Fact("License", model.license)
        Fact("From", model.source.substringBefore('/'))
    }
    Small(model.deviceNote)
    GradientButton("Download", onClick = onDownload, enabled = free, modifier = Modifier.fillMaxWidth())
}
