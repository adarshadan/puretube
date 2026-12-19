package app.puretube.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.puretube.R

/** Light or dark, decided from Settings → Appearance (System follows the phone). */
object ThemeState {
    var light by mutableStateOf(false)
    var mode by mutableStateOf(runCatching { app.puretube.data.Store.themeMode }.getOrDefault("system"))
    fun set(m: String) { mode = m; app.puretube.data.Store.themeMode = m }
}
private val L get() = ThemeState.light

// Calm, neutral palettes with a single restrained accent.
val Bg get() = if (L) Color(0xFFF7F7F9) else Color(0xFF0E0E10)
val Surface1 get() = if (L) Color(0xFFFFFFFF) else Color(0xFF17171A)
val Surface2 get() = if (L) Color(0xFFECECF1) else Color(0xFF222226)
val Stroke get() = if (L) Color(0x1A000000) else Color(0x1AFFFFFF)
val Accent get() = if (L) Color(0xFF4A63E7) else Color(0xFF6E8BFF)
val Accent2 get() = if (L) Color(0xFF6E82EE) else Color(0xFF8FA4FF)
val TextDim get() = if (L) Color(0xFF5F5F6B) else Color(0xFFA1A1AA)
/** Main text and icon colour on app surfaces (not over video). */
val Fg get() = if (L) Color(0xFF111114) else Color.White
val SponsorGreen = Color(0xFF34D399)
val BrandGradient get() = Brush.linearGradient(listOf(Accent, Accent))

@OptIn(ExperimentalTextApi::class)
private fun jakarta(w: Int) = Font(R.font.plus_jakarta, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))

@OptIn(ExperimentalTextApi::class)
val Jakarta = FontFamily(jakarta(400), jakarta(500), jakarta(600), jakarta(700), jakarta(800))

private fun ts(size: Int, w: FontWeight, ls: Double = 0.0, lh: Int? = null) =
    TextStyle(fontFamily = Jakarta, fontSize = size.sp, fontWeight = w, letterSpacing = ls.sp,
        lineHeight = (lh ?: (size * 1.35).toInt()).sp)

private val AppType = Typography(
    displaySmall = ts(26, FontWeight.Bold, -0.5),
    headlineMedium = ts(22, FontWeight.Bold, -0.4),
    headlineSmall = ts(18, FontWeight.SemiBold, -0.2),
    titleLarge = ts(18, FontWeight.SemiBold, -0.2),
    titleMedium = ts(15, FontWeight.Medium, -0.1),
    titleSmall = ts(14, FontWeight.SemiBold),
    bodyLarge = ts(16, FontWeight.Normal),
    bodyMedium = ts(14, FontWeight.Normal),
    bodySmall = ts(12, FontWeight.Normal),
    labelLarge = ts(14, FontWeight.SemiBold),
    labelMedium = ts(12, FontWeight.SemiBold),
    labelSmall = ts(11, FontWeight.Medium),
)

@Composable
fun PureTheme(content: @Composable () -> Unit) {
    val sysDark = isSystemInDarkTheme()
    val light = when (ThemeState.mode) { "light" -> true; "dark" -> false; else -> !sysDark }
    ThemeState.light = light
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(light) {
        (view.context as? android.app.Activity)?.window?.let { w ->
            androidx.core.view.WindowCompat.getInsetsController(w, view).apply {
                isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light
            }
        }
    }
    val scheme = if (light) lightColorScheme(
        primary = Accent, secondary = Accent2, background = Bg, surface = Bg,
        surfaceVariant = Surface2, surfaceContainer = Surface1, surfaceContainerHigh = Surface2,
        surfaceContainerLow = Surface1, surfaceContainerHighest = Surface2,
        onBackground = Fg, onSurface = Fg, onSurfaceVariant = TextDim,
        secondaryContainer = Surface2, onSecondaryContainer = Fg, outline = Color(0x33000000),
        outlineVariant = Stroke, onPrimary = Color.White,
    ) else darkColorScheme(
        primary = Accent, secondary = Accent2, background = Bg, surface = Bg,
        surfaceVariant = Surface2, surfaceContainer = Surface1, surfaceContainerHigh = Surface2,
        surfaceContainerLow = Surface1, surfaceContainerHighest = Surface2,
        onBackground = Color.White, onSurface = Color.White, onSurfaceVariant = TextDim,
        secondaryContainer = Surface2, onSecondaryContainer = Color.White, outline = Color(0x33FFFFFF),
        outlineVariant = Stroke, onPrimary = Color.White,
    )
    MaterialTheme(colorScheme = scheme, typography = AppType, content = content)
}
