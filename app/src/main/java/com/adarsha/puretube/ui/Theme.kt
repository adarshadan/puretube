package com.adarsha.puretube.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.adarsha.puretube.R

// Calm, neutral dark palette with a single restrained accent.
val Bg = Color(0xFF0E0E10)
val Surface1 = Color(0xFF17171A)
val Surface2 = Color(0xFF222226)
val Stroke = Color(0x1AFFFFFF)
val Accent = Color(0xFF6E8BFF)
val Accent2 = Color(0xFF8FA4FF)
val TextDim = Color(0xFFA1A1AA)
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
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent, secondary = Accent2, background = Bg, surface = Bg,
            surfaceVariant = Surface2, surfaceContainer = Surface1, surfaceContainerHigh = Surface2,
            surfaceContainerLow = Surface1, surfaceContainerHighest = Surface2,
            onBackground = Color.White, onSurface = Color.White, onSurfaceVariant = TextDim,
            secondaryContainer = Surface2, onSecondaryContainer = Color.White, outline = Color(0x33FFFFFF),
            outlineVariant = Stroke, onPrimary = Color.White,
        ),
        typography = AppType,
        content = content
    )
}
