package com.nimbus.ai.runtime

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nimbus.ai.runtime.control.ServerSettings
import com.nimbus.ai.runtime.models.ChatMessage
import com.nimbus.ai.runtime.models.ModelCapability
import com.nimbus.ai.runtime.models.shortName
import kotlinx.coroutines.delay

@Composable
internal fun ChatScreen(state: RuntimeUiState, vm: RuntimeViewModel, onBack: () -> Unit) {
    var prompt by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val partialBucket = (state.partialText.length + state.partialReasoning.length) / 160
    val pickPictures = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { if (it.isNotEmpty()) vm.attach(it) }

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

    var instruction by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(LineIcons.Back, "Back", onClick = onBack)
            Text("Try ${state.serving?.shortName ?: "a model"}", Modifier.weight(1f).padding(horizontal = 10.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            RoundButton(LineIcons.Add, "New chat", state.messages.isNotEmpty(), onClick = vm::clearChat)
            RoundButton(LineIcons.Settings, "Instruction for this chat") { instruction = true }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.messages.isEmpty() && !state.generating) item(key = "welcome") {
                Column(Modifier.fillMaxWidth().padding(top = 72.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    IconTile(LineIcons.Chat, size = 72.dp)
                    Text("See how the model answers", style = MaterialTheme.typography.titleMedium)
                    Small("It stays on this phone. An answer can be wrong.")
                }
            }
            items(state.messages.take(state.leftOut), key = { it.id }) { MessageBubble(it) }
            if (state.leftOut > 0) item(key = "left-out") { LeftOutLine() }
            items(state.messages.drop(state.leftOut), key = { it.id }) { MessageBubble(it) }
            if (state.partialText.isNotEmpty()) item(key = "streaming-response") { StreamingAssistantBubble(state.partialText, state.partialReasoning) }
            else if (state.partialReasoning.isNotEmpty()) item(key = "thinking") { ThinkingIndicator("Thinking: " + state.partialReasoning.takeLast(120).substringAfterLast('\n').trim()) }
            else if (state.generating) item(key = "loading-response") { ThinkingIndicator(state.waitingFor) }
        }
        ChatExtras(state, vm)
        ChatComposer(
            prompt,
            { prompt = it.take(80_000) },
            state,
            { pickPictures.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            { vm.thinkFirst(!state.thinkFirst) },
            ::submit,
            vm::stop
        )
    }
    if (instruction) Sheet({ instruction = false }) { Instruction(state.server.settings.tryItInstructions) { vm.updateSettings(state.server.settings.copy(tryItInstructions = it)); instruction = false } }
}

@Composable
private fun Instruction(saved: String, save: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(saved) }
    SheetTitle("Instruction", "How the model behaves in Try it. Each app sends its own.")
    OutlinedTextField(text, { text = it.take(ServerSettings.MAX_INSTRUCTIONS) }, Modifier.fillMaxWidth(), minLines = 3, maxLines = 10, shape = RoundedCornerShape(18.dp))
    GradientButton("Save", onClick = { save(text) }, enabled = text != saved, modifier = Modifier.fillMaxWidth())
}

/** The pictures of the next message, and how full this chat is. */
@Composable
private fun ChatExtras(state: RuntimeUiState, vm: RuntimeViewModel) = Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    if (state.attached.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        state.attached.forEachIndexed { index, picture ->
            Box(Modifier.clickable(onClickLabel = "Remove this picture") { vm.detach(index) }) {
                Thumbnail(picture, 56.dp)
                Icon(LineIcons.Close, "Remove picture ${index + 1}", Modifier.align(Alignment.TopEnd).size(20.dp).background(Aurora.colors.background.copy(alpha = .8f), CircleShape).padding(2.dp))
            }
        }
    }
    val used = state.usedTokens
    val whole = state.contextTokens
    if (used != null && whole != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ShareBar(listOf(used.toFloat() / whole to MaterialTheme.colorScheme.primary), Modifier.weight(1f))
        Small("%,d / %,d".format(used, whole), modifier = Modifier.semantics { contentDescription = "$used of $whole tokens used" })
    }
}

@Composable
private fun Thumbnail(jpeg: ByteArray, size: Dp) {
    val picture = remember(jpeg) { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = 8 })?.asImageBitmap() } ?: return
    Image(picture, "Picture", Modifier.size(size).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
}

@Composable
private fun MessageBubble(message: ChatMessage) = if (message.fromUser) UserBubble(message) else AssistantBubble(message.text, message.reasoning, false)

/** Marks the end of the messages that the model no longer reads. */
@Composable
private fun LeftOutLine() {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(
            "The model no longer reads the messages above, because this chat became too long.",
            style = MaterialTheme.typography.labelMedium, color = Aurora.colors.muted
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
            if (message.pictures.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { message.pictures.forEach { Thumbnail(it, 64.dp) } }
            SelectionContainer { Text(message.text, color = Aurora.colors.onGradient) }
        }
    }
}

@Composable
private fun StreamingAssistantBubble(rawText: String, reasoning: String) {
    val presentation = presentModelResponse(rawText)
    if (presentation.hasReasoning && !presentation.reasoningComplete && presentation.answer.isBlank()) ThinkingIndicator("Thinking privately on this phone…")
    else AssistantBubble(presentation.answer, reasoning.ifEmpty { presentation.reasoning }, true)
}

@Composable
private fun AssistantBubble(answer: String, reasoning: String, streaming: Boolean) {
    var showReasoning by remember { mutableStateOf(false) }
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
                            Icon(LineIcons.Think, null, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(if (showReasoning) "Hide model reasoning" else "Show model reasoning", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Icon(if (showReasoning) LineIcons.Up else LineIcons.Down, null, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    if (showReasoning) RichMarkdown(reasoning)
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
                    is MarkdownBlock.ListItems -> Column(Modifier.padding(start = (block.level * 16).dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        block.items.forEachIndexed { index, item ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                                Text(if (block.ordered) "${block.first + index}." else "•", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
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
    onPicture: () -> Unit,
    onThink: () -> Unit,
    onSubmit: () -> Unit,
    onStop: () -> Unit
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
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
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (state.serving != null && ModelCapability.VISION in state.serving.capabilities) RoundButton(LineIcons.Image, "Add pictures", !state.generating && state.attached.size < 4, onClick = onPicture)
                    RoundButton(LineIcons.Think, if (state.thinkFirst) "Think first is on" else "Think first is off", !state.generating, on = state.thinkFirst, onClick = onThink)
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = onPrompt,
                        modifier = Modifier.weight(1f),
                        placeholder = { Text(if (state.serving == null) "Choose a model first" else "Ask something") },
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
                            Icon(if (state.generating) LineIcons.Stop else LineIcons.Send, if (state.generating) "Stop generation" else "Send message", Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    }
}
