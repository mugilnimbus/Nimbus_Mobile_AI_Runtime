package com.nimbus.ai.runtime

import android.app.Activity
import android.content.Context
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

/** The glow colour, the same six choices as Venusta. */
internal enum class RuntimeColorTheme(val label: String) {
    VENUS("Venus"),
    AURORA("Aurora"),
    PURPLE("Purple"),
    EMERALD("Emerald"),
    OCEAN("Ocean"),
    SUNSET("Sunset")
}

/** Night or Pearl, or follow the phone. */
internal enum class RuntimeBaseTheme(val label: String) {
    SYSTEM("System default"),
    LIGHT("Pearl (light)"),
    DARK("Night (dark)")
}

/** The look the person chose. Kept apart from the engine settings, so "Restore defaults" leaves it alone. */
internal class AppearanceStore(context: Context) {
    private val prefs = context.getSharedPreferences("runtime_appearance", Context.MODE_PRIVATE)
    var base by mutableStateOf(runCatching { RuntimeBaseTheme.valueOf(prefs.getString("base", "SYSTEM")!!) }.getOrDefault(RuntimeBaseTheme.SYSTEM))
        private set
    var color by mutableStateOf(runCatching { RuntimeColorTheme.valueOf(prefs.getString("color", "PURPLE")!!) }.getOrDefault(RuntimeColorTheme.PURPLE))
        private set

    fun choose(base: RuntimeBaseTheme) { this.base = base; prefs.edit().putString("base", base.name).apply() }
    fun choose(color: RuntimeColorTheme) { this.color = color; prefs.edit().putString("color", color.name).apply() }

    fun dark(systemDark: Boolean): Boolean = when (base) {
        RuntimeBaseTheme.SYSTEM -> systemDark
        RuntimeBaseTheme.LIGHT -> false
        RuntimeBaseTheme.DARK -> true
    }
}

internal val LocalAppearance = staticCompositionLocalOf<AppearanceStore> { error("No appearance store") }

/**
 * The Aurora look, shared with Venusta: soft coloured glows behind frosted glass. Cards stay neutral glass;
 * only the one main action on a screen, the AI bars and small status marks carry colour.
 */
internal data class AuroraPalette(
    val dark: Boolean,
    val background: Color,
    val glowA: Color,
    val glowB: Color,
    val glowC: Color,
    val glowAlpha: Float,
    val glass: Color,
    val glassStrong: Color,
    val glassEdge: Color,
    val gradientStart: Color,
    val gradientEnd: Color,
    val onGradient: Color,
    val muted: Color,
    val good: Color,
    val bad: Color
)

/** The three glow colours and the accent tones for one colour choice. Same values as Venusta. */
private data class AuroraAccent(
    val glowA: Color, val glowB: Color, val glowC: Color,
    val lightPrimary: Color, val lightContainer: Color, val lightOnContainer: Color, val lightSecondary: Color,
    val darkPrimary: Color, val darkOnPrimary: Color, val darkContainer: Color, val darkOnContainer: Color, val darkSecondary: Color
)

private fun accent(theme: RuntimeColorTheme): AuroraAccent = when (theme) {
    RuntimeColorTheme.VENUS -> AuroraAccent(
        Color(0xFFF5A524), Color(0xFFFF7A45), Color(0xFFE0457B),
        Color(0xFFB45309), Color(0xFFFFEBC7), Color(0xFF3D2300), Color(0xFF9A3412),
        Color(0xFFFFC877), Color(0xFF3D2300), Color(0xFF5A3A08), Color(0xFFFFE3B5), Color(0xFFFFB088)
    )
    RuntimeColorTheme.AURORA -> AuroraAccent(
        Color(0xFF6D5BFF), Color(0xFF16C7E8), Color(0xFFFF8A65),
        Color(0xFF5B4BE8), Color(0xFFE7E3FF), Color(0xFF1D1270), Color(0xFF0A7690),
        Color(0xFFB7ADFF), Color(0xFF1D1466), Color(0xFF2B2470), Color(0xFFE4DFFF), Color(0xFF7DDCF0)
    )
    RuntimeColorTheme.PURPLE -> AuroraAccent(
        Color(0xFF8B5CF6), Color(0xFFEC4899), Color(0xFF6366F1),
        Color(0xFF7C3AED), Color(0xFFEDE5FF), Color(0xFF2E1065), Color(0xFFBE185D),
        Color(0xFFD0B8FF), Color(0xFF3A0F7A), Color(0xFF4A2390), Color(0xFFF0E6FF), Color(0xFFF9A8D4)
    )
    RuntimeColorTheme.EMERALD -> AuroraAccent(
        Color(0xFF10B981), Color(0xFF06B6D4), Color(0xFFA3E635),
        Color(0xFF047857), Color(0xFFD1FAE5), Color(0xFF022C22), Color(0xFF0E7490),
        Color(0xFF6EE7B7), Color(0xFF003826), Color(0xFF0D4F3A), Color(0xFFC9F7E4), Color(0xFF67E8F9)
    )
    RuntimeColorTheme.OCEAN -> AuroraAccent(
        Color(0xFF2563EB), Color(0xFF06B6D4), Color(0xFF8B5CF6),
        Color(0xFF1D4ED8), Color(0xFFDBEAFE), Color(0xFF0B2A6B), Color(0xFF0E7490),
        Color(0xFFA9C7FF), Color(0xFF00285E), Color(0xFF123E86), Color(0xFFDBE7FF), Color(0xFF67E8F9)
    )
    RuntimeColorTheme.SUNSET -> AuroraAccent(
        Color(0xFFF97316), Color(0xFFEC4899), Color(0xFFFACC15),
        Color(0xFFC2410C), Color(0xFFFFE4D4), Color(0xFF431400), Color(0xFFBE185D),
        Color(0xFFFFB68F), Color(0xFF4E1A00), Color(0xFF6E2A08), Color(0xFFFFE2D2), Color(0xFFF9A8D4)
    )
}

private val NightBackground = Color(0xFF080A13)
private val PearlBackground = Color(0xFFF3F2F8)

internal fun auroraPalette(theme: RuntimeColorTheme, dark: Boolean): AuroraPalette {
    val tone = accent(theme)
    return if (dark) AuroraPalette(
        dark = true,
        background = NightBackground,
        glowA = tone.glowA, glowB = tone.glowB, glowC = tone.glowC, glowAlpha = .40f,
        glass = Color.White.copy(alpha = .07f),
        glassStrong = Color(0xFF161828).copy(alpha = .62f),
        glassEdge = Color.White.copy(alpha = .13f),
        // White text on the gradient needs deep ends; these keep 4.5:1 or better.
        gradientStart = tone.lightPrimary, gradientEnd = tone.lightSecondary, onGradient = Color.White,
        muted = Color(0xFFA0A5C0),
        good = Color(0xFF5EEAB4), bad = Color(0xFFFF94A8)
    ) else AuroraPalette(
        dark = false,
        background = PearlBackground,
        glowA = lerp(tone.glowA, Color.White, .45f), glowB = lerp(tone.glowB, Color.White, .45f), glowC = lerp(tone.glowC, Color.White, .45f),
        glowAlpha = .70f,
        glass = Color.White.copy(alpha = .58f),
        glassStrong = Color.White.copy(alpha = .70f),
        glassEdge = Color.White.copy(alpha = .92f),
        gradientStart = tone.lightPrimary, gradientEnd = tone.lightSecondary, onGradient = Color.White,
        muted = Color(0xFF5A5E7D),
        good = Color(0xFF0B8A60), bad = Color(0xFFC42B52)
    )
}

private fun auroraColorScheme(theme: RuntimeColorTheme, dark: Boolean) = accent(theme).let { tone ->
    if (dark) darkColorScheme(
        primary = tone.darkPrimary, onPrimary = tone.darkOnPrimary,
        primaryContainer = tone.darkContainer, onPrimaryContainer = tone.darkOnContainer,
        secondary = tone.darkSecondary, onSecondary = Color(0xFF00313C),
        secondaryContainer = Color(0xFF1E2236), onSecondaryContainer = Color(0xFFE3E5F5),
        tertiary = tone.darkSecondary, onTertiary = Color(0xFF00313C),
        tertiaryContainer = Color(0xFF1E2236), onTertiaryContainer = Color(0xFFE3E5F5),
        background = NightBackground, onBackground = Color(0xFFF3F4FA),
        surface = Color(0xFF0E1020), onSurface = Color(0xFFF3F4FA),
        surfaceVariant = Color(0xFF1E2134), onSurfaceVariant = Color(0xFFA0A5C0),
        surfaceContainerLowest = Color(0xFF0A0C18), surfaceContainerLow = Color(0xFF121526),
        surfaceContainer = Color(0xFF161A2C), surfaceContainerHigh = Color(0xFF1B1F33),
        surfaceContainerHighest = Color(0xFF212539), surfaceBright = Color(0xFF272B40), surfaceDim = Color(0xFF0A0C18),
        inverseSurface = Color(0xFFE6E7F2), inverseOnSurface = Color(0xFF15172A),
        outline = Color(0xFF6B7090), outlineVariant = Color(0xFF2A2E44),
        error = Color(0xFFFFB4AB), onError = Color(0xFF690005)
    ) else lightColorScheme(
        primary = tone.lightPrimary, onPrimary = Color.White,
        primaryContainer = tone.lightContainer, onPrimaryContainer = tone.lightOnContainer,
        secondary = tone.lightSecondary, onSecondary = Color.White,
        secondaryContainer = Color(0xFFE9E8F3), onSecondaryContainer = Color(0xFF15172A),
        tertiary = tone.lightSecondary, onTertiary = Color.White,
        tertiaryContainer = Color(0xFFE9E8F3), onTertiaryContainer = Color(0xFF15172A),
        background = PearlBackground, onBackground = Color(0xFF15172A),
        surface = Color(0xFFFFFFFF), onSurface = Color(0xFF15172A),
        surfaceVariant = Color(0xFFECEBF5), onSurfaceVariant = Color(0xFF5A5E7D),
        surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFFBFAFE),
        surfaceContainer = Color(0xFFF6F5FB), surfaceContainerHigh = Color(0xFFF1F0F8),
        surfaceContainerHighest = Color(0xFFECEBF5), surfaceBright = Color(0xFFFFFFFF), surfaceDim = Color(0xFFE3E2EC),
        inverseSurface = Color(0xFF2A2C40), inverseOnSurface = Color(0xFFF3F4FA),
        outline = Color(0xFF8A8EA8), outlineVariant = Color(0xFFDCDBE8),
        error = Color(0xFFBA1A1A), onError = Color.White
    )
}

internal val LocalAurora = staticCompositionLocalOf { auroraPalette(RuntimeColorTheme.PURPLE, dark = true) }

internal object Aurora {
    val colors: AuroraPalette
        @Composable @ReadOnlyComposable get() = LocalAurora.current
}

private val AuroraShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
internal fun RuntimeTheme(appearance: AppearanceStore, content: @Composable () -> Unit) {
    val dark = appearance.dark(isSystemInDarkTheme())
    val view = LocalView.current
    if (!view.isInEditMode) {
        val window = (view.context as Activity).window
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    CompositionLocalProvider(LocalAppearance provides appearance, LocalAurora provides auroraPalette(appearance.color, dark)) {
        MaterialTheme(colorScheme = auroraColorScheme(appearance.color, dark), shapes = AuroraShapes, content = content)
    }
}

/** The aurora behind every screen: three soft glows on a dark or pearl base. Radial gradients, no blur pass. */
@Composable
internal fun AuroraBackground(modifier: Modifier = Modifier) {
    val aurora = Aurora.colors
    Canvas(modifier.fillMaxSize()) {
        drawRect(aurora.background)
        fun glow(color: Color, center: Offset, radius: Float, alpha: Float) = drawCircle(
            brush = Brush.radialGradient(listOf(color.copy(alpha = alpha), color.copy(alpha = alpha * .35f), Color.Transparent), center = center, radius = radius),
            radius = radius, center = center
        )
        val w = size.width
        val h = size.height
        glow(aurora.glowA, Offset(w * .05f, h * .02f), w * .95f, aurora.glowAlpha)
        glow(aurora.glowB, Offset(w * 1.05f, h * .38f), w * .85f, aurora.glowAlpha * .85f)
        glow(aurora.glowC, Offset(w * .1f, h * 1.02f), w * .8f, aurora.glowAlpha * .6f)
    }
}

/** A frosted card: a light tint and a bright hairline edge over the aurora. */
internal fun Modifier.glass(shape: Shape, fill: Color, edge: Color): Modifier =
    clip(shape).background(fill, shape).border(BorderStroke(1.dp, edge), shape)

@Composable
internal fun Modifier.glass(shape: Shape = RoundedCornerShape(22.dp)): Modifier {
    val aurora = Aurora.colors
    return glass(shape, aurora.glass, aurora.glassEdge)
}

/** The gradient used only for AI and for the one main action on a screen. */
@Composable
internal fun auroraGradient(): Brush {
    val aurora = Aurora.colors
    return Brush.linearGradient(listOf(aurora.gradientStart, aurora.gradientEnd))
}

/** A soft glow around an AI bar. Put it before `clip`; pair it with [aiEdge] after `clip`. */
@Composable
internal fun Modifier.aiGlow(cornerRadius: Dp, spread: Dp = 12.dp): Modifier {
    val aurora = Aurora.colors
    val start = aurora.gradientStart.copy(alpha = .42f).toArgb()
    val end = aurora.gradientEnd.copy(alpha = .42f).toArgb()
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return this
    return drawWithCache {
        val corner = cornerRadius.toPx()
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.LinearGradient(0f, 0f, size.width, size.height, start, end, android.graphics.Shader.TileMode.CLAMP)
            maskFilter = android.graphics.BlurMaskFilter(spread.toPx(), android.graphics.BlurMaskFilter.Blur.NORMAL)
        }
        // The bar is see-through, so the glow shows only around it.
        val bar = android.graphics.Path().apply { addRoundRect(0f, 0f, size.width, size.height, corner, corner, android.graphics.Path.Direction.CW) }
        onDrawBehind {
            drawIntoCanvas {
                val canvas = it.nativeCanvas
                canvas.save()
                canvas.clipOutPath(bar)
                canvas.drawPath(bar, paint)
                canvas.restore()
            }
        }
    }
}

/** The bright gradient hairline of an AI bar, so it stands out from the plain glass cards. */
@Composable
internal fun Modifier.aiEdge(shape: Shape): Modifier {
    val aurora = Aurora.colors
    return border(1.5.dp, Brush.linearGradient(listOf(aurora.gradientStart.copy(alpha = .9f), aurora.gradientEnd.copy(alpha = .9f))), shape)
}

/** The one main action of a screen. */
@Composable
internal fun GradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
    leading: @Composable (RowScope.() -> Unit)? = null
) {
    val aurora = Aurora.colors
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(minHeight = 44.dp),
        shape = RoundedCornerShape(50),
        color = Color.Transparent,
        contentColor = aurora.onGradient
    ) {
        Box(
            Modifier.background(if (enabled) auroraGradient() else Brush.linearGradient(listOf(aurora.muted.copy(alpha = .4f), aurora.muted.copy(alpha = .4f))))
                .padding(contentPadding),
            contentAlignment = Alignment.Center
        ) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    leading?.invoke(this)
                    Text(text)
                }
            }
        }
    }
}

/**
 * Frosted glass without a library: the screen content is recorded once into a graphics layer, and a glass
 * element draws that layer again, blurred, behind itself. Blur needs Android 12; older phones get a tinted fill.
 * Never write Compose state while drawing here: that redraws the screen in a loop.
 */
internal class BackdropState(internal val layer: GraphicsLayer) {
    internal var origin by mutableStateOf(Offset.Zero)
}

@Composable
internal fun rememberBackdropState(): BackdropState {
    val layer = rememberGraphicsLayer()
    return remember(layer) { BackdropState(layer) }
}

/** Marks the content that glass elements blur. */
internal fun Modifier.backdropSource(state: BackdropState): Modifier =
    onGloballyPositioned { state.origin = it.positionInRoot() }
        .drawWithContent {
            state.layer.record { this@drawWithContent.drawContent() }
            drawLayer(state.layer)
        }

/** Draws the blurred content behind this element, then the tint. Clip the element first. */
@Composable
internal fun Modifier.backdropBlur(state: BackdropState, radius: Dp, tint: Color, fallback: Color): Modifier {
    val blurLayer = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { origin = it.positionInRoot() }.drawBehind {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val px = radius.toPx()
            blurLayer.renderEffect = BlurEffect(px, px, TileMode.Clamp)
            blurLayer.record { translate(state.origin.x - origin.x, state.origin.y - origin.y) { drawLayer(state.layer) } }
            drawLayer(blurLayer)
            drawRect(tint)
        } else {
            drawRect(fallback)
        }
    }
}

/** The Nimbus planet from branding/nimbus-logo.webp: the app's one brand mark. */
@Composable
internal fun NimbusLogo(size: Dp, modifier: Modifier = Modifier, description: String? = null) {
    androidx.compose.foundation.Image(
        painter = androidx.compose.ui.res.painterResource(R.drawable.nimbus_planet),
        contentDescription = description,
        modifier = modifier.size(size)
    )
}
