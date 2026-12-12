package dev.shashinki.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.shashinki.app.R

/**
 * The instrument palette: near-black, hairline rules, one warm accent for the shutter, recording
 * and errors. Dark only: the app is used in the field, often at night (D30).
 */
@Immutable
data class ShashinkiColors(
    val bg: Color = Color(0xFF0C0C0C),
    val surface: Color = Color(0xFF141414),
    val raise: Color = Color(0xFF1C1C1C),
    val fg: Color = Color(0xFFECEBE7),
    val muted: Color = Color(0xFF8F8E89),
    val dim: Color = Color(0xFF55544F),
    val rule: Color = Color(0xFF262625),
    val ruleStrong: Color = Color(0xFF3A3A38),
    val accent: Color = Color(0xFFFF5B38),
    val onAccent: Color = Color(0xFF0C0C0C),
    val ok: Color = Color(0xFF9FD8A4),
    /** The camera-style top LCD: unlit glass, backlight, segment ink. */
    val lcd: Color = Color(0xFFB3BBA9),
    val lcdLit: Color = Color(0xFFF1A83C),
    val lcdInk: Color = Color(0xFF151913),
    val lcdBezel: Color = Color(0xFF1A1A1A),
)

val DepartureMono = FontFamily(Font(R.font.departure_mono, FontWeight.Normal))

/** 14-segment display face for the header LCD's digits (DSEG14 Classic, OFL). `~` lights every segment. */
val Dseg14 = FontFamily(Font(R.font.dseg14_classic_regular, FontWeight.Normal))

/** The type scale from the design (sp): 13, 14, 16, 22, 44, 66. Departure Mono has one weight. */
@Immutable
data class ShashinkiType(
    val xs: TextStyle = style(13.sp),
    val sm: TextStyle = style(14.sp),
    val md: TextStyle = style(16.sp),
    val lg: TextStyle = style(22.sp, lineHeight = 1.3f),
    val xl: TextStyle = style(44.sp, lineHeight = 1.2f),
    val xxl: TextStyle = style(66.sp, lineHeight = 1.1f),
    /** Small uppercase labels: section heads, field labels, metadata. */
    val meta: TextStyle = style(13.sp, spacing = 0.06.em),
)

private fun style(size: TextUnit, lineHeight: Float = 1.5f, spacing: TextUnit = 0.sp) = TextStyle(
    fontFamily = DepartureMono,
    fontWeight = FontWeight.Normal,
    fontSize = size,
    lineHeight = size * lineHeight,
    letterSpacing = spacing,
)

private val LocalColors = staticCompositionLocalOf { ShashinkiColors() }
private val LocalType = staticCompositionLocalOf { ShashinkiType() }

/** Design tokens beyond what Material's scheme carries. */
object Shashinki {
    val colors: ShashinkiColors
        @Composable @ReadOnlyComposable get() = LocalColors.current
    val type: ShashinkiType
        @Composable @ReadOnlyComposable get() = LocalType.current
}

/** Square corners everywhere (2 dp). */
val SquareShape = RoundedCornerShape(2.dp)

@Composable
fun ShashinkiTheme(content: @Composable () -> Unit) {
    val c = ShashinkiColors()
    val t = ShashinkiType()
    // Material components that remain (text fields, switches) pick these up.
    val scheme = darkColorScheme(
        primary = c.fg,
        onPrimary = c.bg,
        primaryContainer = c.raise,
        onPrimaryContainer = c.fg,
        secondary = c.muted,
        onSecondary = c.bg,
        tertiary = c.ok,
        background = c.bg,
        onBackground = c.fg,
        surface = c.bg,
        onSurface = c.fg,
        surfaceVariant = c.surface,
        onSurfaceVariant = c.muted,
        surfaceContainer = c.surface,
        surfaceContainerHigh = c.surface,
        surfaceContainerHighest = c.raise,
        outline = c.ruleStrong,
        outlineVariant = c.rule,
        error = c.accent,
        onError = c.onAccent,
        inverseSurface = c.fg,
        inverseOnSurface = c.bg,
    )
    val typography = Typography(
        displayLarge = t.xxl, displayMedium = t.xl, displaySmall = t.xl,
        headlineLarge = t.xl, headlineMedium = t.lg, headlineSmall = t.lg,
        titleLarge = t.lg, titleMedium = t.md, titleSmall = t.sm,
        bodyLarge = t.md, bodyMedium = t.sm, bodySmall = t.xs,
        labelLarge = t.md, labelMedium = t.sm, labelSmall = t.xs,
    )
    val shapes = Shapes(
        extraSmall = SquareShape, small = SquareShape, medium = SquareShape,
        large = SquareShape, extraLarge = SquareShape,
    )
    MaterialTheme(colorScheme = scheme, typography = typography, shapes = shapes) {
        // Text outside a Surface takes LocalContentColor; default it to the foreground.
        CompositionLocalProvider(
            LocalColors provides c,
            LocalType provides t,
            LocalContentColor provides c.fg,
            LocalTextStyle provides t.md,
            content = content,
        )
    }
}
