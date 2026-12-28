package com.nimbus.ai.runtime

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.nimbus.ai.api.NimbusPermission
import com.nimbus.ai.runtime.control.RecentRequest
import com.nimbus.ai.runtime.models.ModelCapability

/* The parts that every screen uses. */

/** Space every screen leaves at the bottom, so the dock never covers its last row. */
internal val RuntimeNavigationContentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 112.dp)

@Composable
internal fun ScreenList(content: LazyListScope.() -> Unit) =
    LazyColumn(Modifier.fillMaxSize(), contentPadding = RuntimeNavigationContentPadding, verticalArrangement = Arrangement.spacedBy(12.dp), content = content)

/** A plain frosted card. */
@Composable
internal fun RuntimeCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.fillMaxWidth().glass(RoundedCornerShape(22.dp)).padding(18.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
    content = content
)

/** The first card of a screen: the same glass, a little stronger, with more room. */
@Composable
internal fun RuntimeHeroCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val aurora = Aurora.colors
    Column(
        modifier.fillMaxWidth().glass(RoundedCornerShape(26.dp), aurora.glassStrong, aurora.glassEdge).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content
    )
}

@Composable
internal fun Section(title: String, action: String? = null, onAction: () -> Unit = {}) = Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Aurora.colors.muted)
    if (action != null) Text(action, Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onAction).padding(horizontal = 8.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

/** A card of rows with a thin line between them. */
@Composable
internal fun <T> RowsCard(items: List<T>, row: @Composable (T) -> Unit) = Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(22.dp))) {
    items.forEachIndexed { index, item ->
        if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = Aurora.colors.muted.copy(alpha = .18f))
        row(item)
    }
}

/** What it is on the left, its name and a second line, and its state or action on the right. */
@Composable
internal fun ItemRow(
    title: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null, detail: (@Composable () -> Unit)? = null, trailing: (@Composable RowScope.() -> Unit)? = null
) = Row(
    modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 60.dp).padding(horizontal = 18.dp, vertical = 11.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)
) {
    leading?.invoke()
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        detail?.invoke()
    }
    trailing?.invoke(this)
}

@Composable
internal fun Small(text: String, color: Color = Aurora.colors.muted, modifier: Modifier = Modifier) = Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = color)

@Composable
internal fun LineIcon(icon: ImageVector, description: String?, size: Dp = 22.dp, tint: Color = Aurora.colors.muted) = Icon(icon, description, Modifier.size(size), tint = tint)

/** A thin icon on a round piece of glass. */
@Composable
internal fun IconTile(icon: ImageVector, on: Boolean = false, size: Dp = 40.dp) = Box(
    Modifier.size(size).glass(CircleShape, if (on) MaterialTheme.colorScheme.primaryContainer else Aurora.colors.glass, Aurora.colors.glassEdge), contentAlignment = Alignment.Center
) { LineIcon(icon, null, size / 2, if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface) }

@Composable
internal fun RoundButton(icon: ImageVector, description: String, enabled: Boolean = true, on: Boolean = false, onClick: () -> Unit) = Box(
    Modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, onClickLabel = description, role = Role.Button, onClick = onClick).semantics { contentDescription = description },
    contentAlignment = Alignment.Center
) {
    Box(Modifier.size(40.dp).glass(CircleShape, if (on) MaterialTheme.colorScheme.primaryContainer else Aurora.colors.glass, Aurora.colors.glassEdge), contentAlignment = Alignment.Center) {
        LineIcon(icon, null, 20.dp, if (!enabled) Aurora.colors.muted.copy(alpha = .4f) else if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface)
    }
}

/** A few choices beside each other. */
@Composable
internal fun <T> Choices(options: List<T>, chosen: T?, name: (T) -> String, picture: (@Composable (T, Color) -> Unit)? = null, choose: (T) -> Unit) = Row(
    Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)
) {
    options.forEach { option ->
        val on = option == chosen
        val color = if (on) MaterialTheme.colorScheme.onPrimaryContainer else Aurora.colors.muted
        Column(
            Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(14.dp)).background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                .selectable(on, role = Role.RadioButton) { choose(option) }.padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)
        ) {
            picture?.invoke(option, color)
            Text(name(option), style = MaterialTheme.typography.labelLarge, color = color, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
        }
    }
}

/** An arc that fills up, with its value inside and its icon under it. */
@Composable
internal fun Gauge(icon: ImageVector, value: String, unit: String, part: Float, meaning: String, color: Color, modifier: Modifier = Modifier) {
    val track = Aurora.colors.muted.copy(alpha = .2f)
    Column(modifier.clearAndSetSemantics { contentDescription = meaning }, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(94.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().padding(4.dp)) {
                val stroke = Stroke(5.dp.toPx(), cap = StrokeCap.Round)
                drawArc(track, 135f, 270f, false, style = stroke)
                if (part > 0f) drawArc(color, 135f, 270f * part.coerceIn(.02f, 1f), false, style = stroke)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(unit, style = MaterialTheme.typography.labelSmall, color = Aurora.colors.muted, maxLines = 1)
            }
            Box(Modifier.align(Alignment.BottomCenter)) { LineIcon(icon, null, 17.dp) }
        }
    }
}

/** A ring around something that works now. */
@Composable
internal fun WorkRing(active: Boolean, color: Color, size: Dp, content: @Composable () -> Unit) = Box(Modifier.size(size), contentAlignment = Alignment.Center) {
    if (active) {
        val turn by rememberInfiniteTransition(label = "work").animateFloat(0f, 360f, infiniteRepeatable(tween(1_400, easing = LinearEasing)), label = "turn")
        Canvas(Modifier.fillMaxSize().padding(1.dp)) { drawArc(color, turn, 100f, false, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round)) }
    } else Canvas(Modifier.fillMaxSize().padding(1.dp)) { drawCircle(color, style = Stroke(2.dp.toPx())) }
    content()
}

/** A bar of parts, each a share of the whole. */
@Composable
internal fun ShareBar(parts: List<Pair<Float, Color>>, modifier: Modifier = Modifier) {
    val track = Aurora.colors.muted.copy(alpha = .2f)
    Canvas(modifier.fillMaxWidth().height(8.dp).clip(CircleShape)) {
        drawRect(track)
        var start = 0f
        parts.forEach { (share, color) ->
            val width = size.width * share.coerceIn(0f, 1f)
            drawRect(color, Offset(start, 0f), Size(width, size.height))
            start += width + 2.dp.toPx()
        }
    }
}

/** The last requests as bars, the newest on the right. A higher bar took longer, and red did not end well. */
@Composable
internal fun RequestBars(requests: List<RecentRequest>, modifier: Modifier = Modifier) {
    val shown = requests.take(BARS).reversed()
    val good = MaterialTheme.colorScheme.primary
    val bad = Aurora.colors.bad
    val empty = Aurora.colors.muted.copy(alpha = .2f)
    val longest = shown.maxOfOrNull { it.durationMs }?.coerceAtLeast(1) ?: 1
    val failed = shown.count { ended(it.ending) == Ended.BAD }
    Canvas(modifier.fillMaxWidth().height(52.dp).semantics { contentDescription = "The last ${shown.size} requests. $failed failed. The longest took ${seconds(longest)}" }) {
        val step = size.width / BARS
        repeat(BARS) { place ->
            val request = shown.getOrNull(place - (BARS - shown.size))
            val height = if (request == null) 3.dp.toPx() else (size.height * request.durationMs / longest).coerceAtLeast(6.dp.toPx())
            drawRoundRect(if (request == null) empty else if (ended(request.ending) == Ended.BAD) bad else good, Offset(place * step + step * .2f, size.height - height), Size(step * .6f, height), CornerRadius(step * .3f))
        }
    }
}

private const val BARS = 24

/** A sheet over the screen for one thing. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(close: () -> Unit, content: @Composable ColumnScope.() -> Unit) = ModalBottomSheet(
    onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    containerColor = MaterialTheme.colorScheme.surfaceContainerLow, contentColor = MaterialTheme.colorScheme.onSurface
) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 22.dp, end = 22.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
}

@Composable
internal fun Fact(label: String, value: String) = Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Aurora.colors.muted)
    Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
}

/** A quiet button with an icon. */
@Composable
internal fun QuietButton(text: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) = Surface(
    onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 48.dp).semantics { role = Role.Button }, shape = CircleShape, color = Aurora.colors.glass, contentColor = if (enabled) color else Aurora.colors.muted,
    border = androidx.compose.foundation.BorderStroke(1.dp, Aurora.colors.muted.copy(alpha = .3f))
) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 11.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(18.dp)); Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

/** The things that a model reads: a small row of icons, or large with names. */
internal enum class Input(val icon: ImageVector, val label: String) { TEXT(LineIcons.Text, "Text"), PICTURES(LineIcons.Image, "Pictures"), SOUND(LineIcons.Sound, "Sound") }

internal fun inputKinds(capabilities: Set<ModelCapability>): List<Input> = listOfNotNull(Input.TEXT, Input.PICTURES.takeIf { ModelCapability.VISION in capabilities }, Input.SOUND.takeIf { ModelCapability.AUDIO in capabilities })

@Composable
internal fun InputIcons(capabilities: Set<ModelCapability>) = inputKinds(capabilities).let { shown ->
    Row(Modifier.clearAndSetSemantics { contentDescription = "Reads " + shown.joinToString { it.label.lowercase() } }, horizontalArrangement = Arrangement.spacedBy(10.dp)) { shown.forEach { LineIcon(it.icon, null, 17.dp) } }
}

@Composable
internal fun InputTiles(capabilities: Set<ModelCapability>) = Tiles(inputKinds(capabilities).map { it.icon to it.label })

@Composable
private fun Tiles(tiles: List<Pair<ImageVector, String>>) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
    tiles.forEach { (icon, label) -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) { IconTile(icon, size = 52.dp); Small(label) } }
}

internal fun permissionIcon(permission: String): ImageVector = when (permission) {
    NimbusPermission.CHAT -> LineIcons.Chat
    NimbusPermission.IMAGES -> LineIcons.Image
    NimbusPermission.AUDIO -> LineIcons.Sound
    else -> LineIcons.Search
}

@Composable
internal fun PermissionIcons(permissions: Set<String>) = NimbusPermission.ALL.filter { it in permissions }.let { shown ->
    Row(Modifier.clearAndSetSemantics { contentDescription = shown.joinToString { permissionText(it) } }, horizontalArrangement = Arrangement.spacedBy(10.dp)) { shown.forEach { LineIcon(permissionIcon(it), null, 17.dp) } }
}

/** What an app may do, in one word each. The person read the whole sentence when they allowed it. */
@Composable
internal fun PermissionTiles(permissions: Set<String>) = Tiles(NimbusPermission.ALL.filter { it in permissions }.map {
    permissionIcon(it) to when (it) { NimbusPermission.CHAT -> "Ask"; NimbusPermission.IMAGES -> "Pictures"; NimbusPermission.AUDIO -> "Sound"; else -> "Search" }
})

@Composable
internal fun PermissionLine(permission: String, muted: Boolean = false) = Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
    IconTile(permissionIcon(permission), size = 38.dp)
    Text(permissionText(permission), color = if (muted) Aurora.colors.muted else MaterialTheme.colorScheme.onSurface)
}

/** The app's own icon, as on the home screen of the phone. Try it has a chat icon. */
@Composable
internal fun AppIcon(packageName: String, size: Dp = 40.dp) {
    val context = LocalContext.current
    if (packageName == context.packageName) return IconTile(LineIcons.Chat, size = size)
    val picture = remember(packageName) { runCatching { context.packageManager.getApplicationIcon(packageName).toBitmap(144, 144).asImageBitmap() }.getOrNull() }
    if (picture == null) IconTile(LineIcons.Apps, size = size) else Image(picture, null, Modifier.size(size).clip(RoundedCornerShape(size * .26f)))
}

internal fun appName(context: Context, packageName: String): String = if (packageName == context.packageName) "Try it" else runCatching {
    context.packageManager.run { getApplicationLabel(getApplicationInfo(packageName, 0)).toString() }
}.getOrDefault(packageName)

internal enum class Ended { GOOD, STOPPED, BAD }

internal fun ended(ending: String): Ended = when (ending) {
    "stop", "tool_calls", RecentRequest.EMBEDDED -> Ended.GOOD
    "length", "cancelled", RecentRequest.APP_LEFT -> Ended.STOPPED
    else -> Ended.BAD
}

/** A finish reason or an error code, in words. */
internal fun endingText(ending: String): String = when (ending) {
    "stop" -> "Answered"
    RecentRequest.EMBEDDED -> "Search data made"
    "length" -> "Cut off"
    "tool_calls" -> "Asked for a tool"
    "cancelled" -> "Stopped"
    RecentRequest.APP_LEFT -> "App closed"
    else -> ending.lowercase().replace('_', ' ').replaceFirstChar(Char::uppercase)
}

@Composable
internal fun EndingIcon(ending: String) = when (ended(ending)) {
    Ended.GOOD -> LineIcon(if (ending == RecentRequest.EMBEDDED) LineIcons.Search else LineIcons.Check, endingText(ending), 19.dp, Aurora.colors.good)
    Ended.STOPPED -> LineIcon(LineIcons.Stop, endingText(ending), 19.dp)
    Ended.BAD -> LineIcon(LineIcons.Alert, endingText(ending), 19.dp, Aurora.colors.bad)
}

internal fun seconds(ms: Long): String = if (ms < 60_000) "%.1f s".format(ms / 1_000.0) else "${ms / 60_000} min ${ms / 1_000 % 60} s"

internal fun ago(time: Long): String = System.currentTimeMillis().let { now ->
    if (now - time < DateUtils.MINUTE_IN_MILLIS) "now" else DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
}
internal fun idleText(minutes: Int): String = if (minutes == 0) "Never" else "$minutes min"
internal fun contextText(tokens: Int): String = "${tokens / 1024}K"

@Composable
internal fun SheetTitle(title: String, detail: String?) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Aurora.colors.muted) }
}

@Composable
internal fun SmallButton(text: String, onClick: () -> Unit) = Surface(onClick = onClick, shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.labelLarge)
}

/** Asks once more before something that cannot be undone here. */
@Composable
internal fun Confirm(title: String, text: String, action: String, close: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = close, title = { Text(title) }, text = { Text(text) },
    confirmButton = { TextButton(onClick = onConfirm) { Text(action, color = Aurora.colors.bad) } },
    dismissButton = { TextButton(onClick = close) { Text("Keep") } }
)
