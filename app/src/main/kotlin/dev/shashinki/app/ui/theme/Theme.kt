package dev.shashinki.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

// Brand fallback when dynamic color isn't available (API < 31): a warm "Nikon yellow" accent.
private val Amber = Color(0xFFF2B705)
private val Ink = Color(0xFF1B1B1F)

private val LightColors = lightColorScheme(
    primary = Color(0xFF6B5800),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE07A),
    onPrimaryContainer = Color(0xFF211B00),
    secondary = Color(0xFF665E40),
    tertiary = Color(0xFF43664E),
)

private val DarkColors = darkColorScheme(
    primary = Amber,
    onPrimary = Color(0xFF382E00),
    primaryContainer = Color(0xFF514300),
    onPrimaryContainer = Color(0xFFFFE07A),
    secondary = Color(0xFFD2C6A1),
    tertiary = Color(0xFFA9D0B3),
    background = Ink,
    surface = Ink,
)

@Composable
fun ShashinkiTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colors = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colors, content = content)
}
