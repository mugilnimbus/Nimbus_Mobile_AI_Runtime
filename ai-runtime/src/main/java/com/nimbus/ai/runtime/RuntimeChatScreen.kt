package com.nimbus.ai.runtime

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.IconButton
import androidx.compose.ui.graphics.compositeOver

@Composable
internal fun ChatScreen(state: RuntimeUiState, vm: RuntimeViewModel, navigationVisible: Boolean, onModels: () -> Unit) {
    var prompt by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { it?.let { uri -> vm.addAttachment(uri, ModelCapability.VISION) } }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { it?.let { uri -> vm.addAttachment(uri, ModelCapability.AUDIO) } }
    val partialBucket = state.partialText.length / 160

    fun submit() {
        if (prompt.isNotBlank() && state.serving != null && !state.generating) {
            vm.send(prompt)
            prompt = ""
        }
    }

    LaunchedEffect(state.messages.size, partialBucket, state.generating) {
        delay(70)
        val last = listState.layoutInfo.totalItemsCount - 1
        if (last >= 0) listState.scrollToItem(last)
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.serving == null) {
                item(key = "no-model") {
                    RuntimeHeroCard {
                        Text("Choose a model to start", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text("Download a small text model, or Gemma 4 for image and audio chat.", color = Aurora.colors.muted)
                        GradientButton("Open the model library", onClick = onModels, modifier = Modifier.fillMaxWidth())
                    }
                }
            } else if (state.messages.isEmpty() && !state.generating) {
                item(key = "welcome") {
                    RuntimeHeroCard {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            NimbusLogo(28.dp)
                            Text("Private on-device chat", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        }
                        Text("Prompts and attachments stay on this phone. Answers can still be inaccurate, so verify important information.", color = Aurora.colors.muted)
                        Text(
                            if (state.serving.capabilities == setOf(ModelCapability.TEXT)) "${state.serving.name} is text-only. Choose a vision/audio model to attach media."
                            else "This model accepts ${state.serving.capabilities.joinToString { it.name.lowercase() }} input.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
            items(state.messages, key = { it.id }) { message ->
                if (message.fromUser) UserBubble(message) else AssistantBubble(message.text, message.reasoning, false)
            }
            if (state.partialText.isNotEmpty()) item(key = "streaming-response") { StreamingAssistantBubble(state.partialText) }
            else if (state.generating) item(key = "loading-response") { ThinkingIndicator("Loading the model and preparing your answer…") }
        }
        ChatComposer(
            prompt,
            { prompt = it.take(80_000) },
            state,
            navigationVisible,
            { imagePicker.launch("image/*") },
            { audioPicker.launch("audio/*") },
            vm::removeAttachment,
            ::submit,
            vm::stop
        )
    }
}

@Composable
private fun UserBubble(message: ChatMessage) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Column(
            Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp)).background(auroraGradient()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (message.attachments.isNotEmpty()) Text(message.attachments.joinToString(" · ") { "${it.capability.name.lowercase()} ${it.name}" }, style = MaterialTheme.typography.labelMedium, color = Aurora.colors.onGradient.copy(alpha = .8f))
            Text(message.text, color = Aurora.colors.onGradient)
        }
    }
}

@Composable
private fun StreamingAssistantBubble(rawText: String) {
    val presentation = presentModelResponse(rawText)
    if (presentation.hasReasoning && !presentation.reasoningComplete && presentation.answer.isBlank()) ThinkingIndicator("Thinking privately on this phone…")
    else AssistantBubble(presentation.answer, presentation.reasoning, true)
}

@Composable
private fun AssistantBubble(answer: String, reasoning: String, streaming: Boolean) {
    var showReasoning by remember(reasoning) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
        Surface(
            shape = RoundedCornerShape(22.dp, 22.dp, 22.dp, 6.dp),
            color = Aurora.colors.glass,
            border = BorderStroke(1.dp, Aurora.colors.glassEdge),
            modifier = Modifier.fillMaxWidth(.94f)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (reasoning.isNotBlank()) {
                    Surface(onClick = { showReasoning = !showReasoning }, shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.primary.copy(alpha = .10f)) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.Psychology, null, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(if (showReasoning) "Hide model reasoning" else "Show model reasoning", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Icon(if (showReasoning) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    if (showReasoning) Text(reasoning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (answer.isNotBlank()) RichMarkdown(answer)
                if (streaming) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
                    Text("Generating on device…", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun RichMarkdown(source: String) {
    val blocks = remember(source) { parseMarkdownBlocks(source) }
    SelectionContainer {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            blocks.forEach { block ->
                when (block) {
                    is MarkdownBlock.Heading -> InlineMarkdownText(
                        block.text,
                        style = when (block.level) {
                            1 -> MaterialTheme.typography.headlineSmall
                            2 -> MaterialTheme.typography.titleLarge
                            else -> MaterialTheme.typography.titleMedium
                        },
                        forceBold = true
                    )
                    is MarkdownBlock.Paragraph -> InlineMarkdownText(block.text)
                    is MarkdownBlock.ListItems -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        block.items.forEachIndexed { index, item ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                                Text(if (block.ordered) "${index + 1}." else "•", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                InlineMarkdownText(item, Modifier.weight(1f))
                            }
                        }
                    }
                    is MarkdownBlock.Quote -> Surface(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = .08f),
                        shape = RoundedCornerShape(0.dp, 12.dp, 12.dp, 0.dp),
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = .35f))
                    ) { InlineMarkdownText(block.text, Modifier.padding(12.dp), italic = true) }
                    is MarkdownBlock.Code -> Surface(
                        color = Aurora.colors.background.copy(alpha = .7f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp)) {
                            if (block.language.isNotBlank()) Text(block.language, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            Text(block.text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    is MarkdownBlock.Table -> ResponsiveMarkdownTable(block)
                    MarkdownBlock.Divider -> HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

@Composable
private fun ResponsiveMarkdownTable(table: MarkdownBlock.Table) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        table.rows.forEach { row ->
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = .56f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    row.forEachIndexed { index, cell ->
                        if (cell.isNotBlank()) {
                            table.headers.getOrNull(index)?.takeIf(String::isNotBlank)?.let { header ->
                                Text(readableMathText(header), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            InlineMarkdownText(cell)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineMarkdownText(
    source: String,
    modifier: Modifier = Modifier,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyLarge,
    forceBold: Boolean = false,
    italic: Boolean = false
) {
    val codeColor = MaterialTheme.colorScheme.primary
    val readable = remember(source) { readableMathText(source) }
    val annotated = remember(readable, codeColor) {
        buildAnnotatedString {
            val token = Regex("(\\*\\*.+?\\*\\*|__.+?__|`[^`]+`|(?<!\\*)\\*[^*]+\\*)")
            var cursor = 0
            token.findAll(readable).forEach { match ->
                append(readable.substring(cursor, match.range.first))
                val value = match.value
                when {
                    value.startsWith("**") || value.startsWith("__") -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(value.drop(2).dropLast(2)) }
                    value.startsWith('`') -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = codeColor)) { append(value.drop(1).dropLast(1)) }
                    else -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(value.drop(1).dropLast(1)) }
                }
                cursor = match.range.last + 1
            }
            append(readable.substring(cursor))
        }
    }
    Text(
        annotated,
        modifier = modifier,
        style = style,
        fontWeight = if (forceBold) FontWeight.Bold else null,
        fontStyle = if (italic) FontStyle.Italic else null
    )
}

@Composable
private fun ThinkingIndicator(label: String) {
    Surface(shape = RoundedCornerShape(20.dp), color = Aurora.colors.glass, border = BorderStroke(1.dp, Aurora.colors.glassEdge)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ChatComposer(
    prompt: String,
    onPrompt: (String) -> Unit,
    state: RuntimeUiState,
    navigationVisible: Boolean,
    onImage: () -> Unit,
    onAudio: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onSubmit: () -> Unit,
    onStop: () -> Unit
) {
    val capabilities = state.serving?.capabilities.orEmpty()
    var attachmentMenuOpen by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .padding(bottom = if (navigationVisible) 94.dp else 0.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (state.attachments.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                state.attachments.forEach { attachment ->
                    AssistChip(
                        onClick = { onRemoveAttachment(attachment.path) },
                        label = { Text(attachment.name, maxLines = 1) },
                        leadingIcon = { Icon(if (attachment.capability == ModelCapability.VISION) Icons.Default.AddPhotoAlternate else Icons.Default.AudioFile, null, Modifier.size(18.dp)) },
                        trailingIcon = { Icon(Icons.Default.Close, "Remove attachment", Modifier.size(18.dp)) }
                    )
                }
            }
        }
        val composerShape = RoundedCornerShape(30.dp)
        val aurora = Aurora.colors
        Box(
            Modifier
                .fillMaxWidth()
                .aiGlow(30.dp)
                .clip(composerShape)
                .background(aurora.glassStrong.copy(alpha = .9f).compositeOver(aurora.background))
                .aiEdge(composerShape)
        ) {
            run {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box {
                        IconButton(
                            onClick = { attachmentMenuOpen = true },
                            enabled = !state.generating && capabilities.any { it == ModelCapability.VISION || it == ModelCapability.AUDIO },
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(Icons.Default.Add, "Add image or audio", tint = if (!state.generating && capabilities.any { it == ModelCapability.VISION || it == ModelCapability.AUDIO }) MaterialTheme.colorScheme.onSurface else aurora.muted.copy(alpha = .5f))
                        }
                        DropdownMenu(expanded = attachmentMenuOpen, onDismissRequest = { attachmentMenuOpen = false }) {
                            if (ModelCapability.VISION in capabilities) {
                                DropdownMenuItem(
                                    text = { Text("Add image") },
                                    leadingIcon = { Icon(Icons.Default.AddPhotoAlternate, null) },
                                    onClick = { attachmentMenuOpen = false; onImage() }
                                )
                            }
                            if (ModelCapability.AUDIO in capabilities) {
                                DropdownMenuItem(
                                    text = { Text("Add audio") },
                                    leadingIcon = { Icon(Icons.Default.AudioFile, null) },
                                    onClick = { attachmentMenuOpen = false; onAudio() }
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = onPrompt,
                        modifier = Modifier.weight(1f),
                        placeholder = { Text(if (state.serving == null) "Choose a model first" else "Message ${state.serving.name}") },
                        enabled = state.serving != null && !state.generating,
                        minLines = 1,
                        maxLines = 4,
                        shape = RoundedCornerShape(22.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedBorderColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent,
                            disabledBorderColor = Color.Transparent
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { onSubmit() })
                    )
                    val canSend = state.generating || (state.serving != null && prompt.isNotBlank())
                    Surface(
                        onClick = if (state.generating) onStop else onSubmit,
                        enabled = canSend,
                        modifier = Modifier.size(44.dp),
                        shape = CircleShape,
                        color = Color.Transparent,
                        contentColor = if (canSend) aurora.onGradient else aurora.muted
                    ) {
                        Box(
                            Modifier.fillMaxSize().then(if (canSend) Modifier.background(auroraGradient()) else Modifier.background(aurora.muted.copy(alpha = .16f))),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(if (state.generating) Icons.Default.Stop else Icons.AutoMirrored.Filled.Send, if (state.generating) "Stop generation" else "Send message", Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    }
}
