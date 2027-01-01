package dev.m3.tracker

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Bright green is only ever a fill with [onAccent] on top: it is too pale for text or thin lines on white.
 * Material's `primary` is a darker green, so stock text buttons and focus rings stay readable.
 */
@Immutable
internal data class LedgerColors(
    val accent: Color, val onAccent: Color, val accentSoft: Color, val onAccentSoft: Color,
    /** Money coming in. Always shown with a "+" too. */
    val income: Color,
    /** Bars and other marks that are not selected, and days still to come. */
    val mark: Color, val markFaint: Color,
    /** The balance chart when part of the money is somebody else's. */
    val ownArea: Color, val owedArea: Color,
    /** Fills for amounts from largest to smallest. Text on them is always [onAccent]. */
    val scale: List<Color>,
)

private val ink = Color(0xFF1B1B1F)
private val greens = listOf(0xFF1FC263, 0xFF74DD9B, 0xFF9CE8B7, 0xFFB9EFCB, 0xFFD0F4DC, 0xFFE2F7E8).map { Color(it) }

private val lightLedger = LedgerColors(
    accent = Color(0xFF22D36F), onAccent = ink, accentSoft = Color(0xFFDDF9E6), onAccentSoft = ink,
    income = Color(0xFF00753A), mark = ink, markFaint = Color(0xFFE3E5E7),
    ownArea = Color(0xFF9CE8B7), owedArea = Color(0xFFC6CACE), scale = greens,
)
private val darkLedger = LedgerColors(
    accent = Color(0xFF22D36F), onAccent = ink, accentSoft = Color(0xFF173D28), onAccentSoft = Color(0xFFF2F3F4),
    income = Color(0xFF4FE08A), mark = Color(0xFFD5D8DB), markFaint = Color(0xFF34373A),
    ownArea = Color(0xFF1F7A48), owedArea = Color(0xFF55595E), scale = greens,
)

private val light = lightColorScheme(
    primary = Color(0xFF00753A), onPrimary = Color.White,
    primaryContainer = Color(0xFFDDF9E6), onPrimaryContainer = ink,
    secondary = ink, onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDF9E6), onSecondaryContainer = ink,
    tertiaryContainer = Color(0xFFDDF9E6), onTertiaryContainer = ink,
    background = Color.White, onBackground = ink, surface = Color.White, onSurface = ink,
    surfaceVariant = Color(0xFFEFF0F2), onSurfaceVariant = Color(0xFF5E6266),
    surfaceTint = Color.White,
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color(0xFFF6F7F8),
    surfaceContainerHigh = Color(0xFFEFF0F2), surfaceContainerHighest = Color(0xFFE8EAEC),
    outline = Color(0xFF7C8186), outlineVariant = Color(0xFFE3E5E7),
    error = Color(0xFFB3261E), onError = Color.White,
)

private val dark = darkColorScheme(
    primary = Color(0xFF4FE08A), onPrimary = ink,
    primaryContainer = Color(0xFF173D28), onPrimaryContainer = Color(0xFFF2F3F4),
    secondary = Color(0xFFF2F3F4), onSecondary = ink,
    secondaryContainer = Color(0xFF173D28), onSecondaryContainer = Color(0xFFF2F3F4),
    tertiaryContainer = Color(0xFF173D28), onTertiaryContainer = Color(0xFFF2F3F4),
    background = Color(0xFF161719), onBackground = Color(0xFFF2F3F4), surface = Color(0xFF161719), onSurface = Color(0xFFF2F3F4),
    surfaceVariant = Color(0xFF2A2C2F), onSurfaceVariant = Color(0xFFABB0B5),
    surfaceTint = Color(0xFF161719),
    surfaceContainerLowest = Color(0xFF111214), surfaceContainerLow = Color(0xFF1D1F21), surfaceContainer = Color(0xFF222427),
    surfaceContainerHigh = Color(0xFF2A2C2F), surfaceContainerHighest = Color(0xFF34373A),
    outline = Color(0xFF8A8F94), outlineVariant = Color(0xFF34373A),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
)

@OptIn(ExperimentalTextApi::class)
private val familjen = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map {
        Font(R.font.familjen_grotesk, it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight)))
    },
)

private fun style(size: Int, line: Int, weight: FontWeight, spacing: Double = 0.0) =
    TextStyle(fontFamily = familjen, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = spacing.sp)

/** Digits in this typeface are already equal width, so amounts line up without extra settings. */
private val type = Typography(
    displayLarge = style(72, 74, FontWeight.Bold, -2.5),
    displayMedium = style(60, 62, FontWeight.Bold, -2.0),
    displaySmall = style(44, 48, FontWeight.Bold, -1.0),
    headlineLarge = style(34, 40, FontWeight.Bold, -0.5),
    headlineMedium = style(28, 34, FontWeight.Bold, -0.3),
    headlineSmall = style(24, 30, FontWeight.Bold),
    titleLarge = style(20, 26, FontWeight.SemiBold),
    titleMedium = style(18, 24, FontWeight.SemiBold),
    titleSmall = style(16, 22, FontWeight.SemiBold),
    bodyLarge = style(17, 24, FontWeight.Normal),
    bodyMedium = style(16, 22, FontWeight.Normal),
    bodySmall = style(14, 19, FontWeight.Normal),
    labelLarge = style(16, 20, FontWeight.SemiBold),
    labelMedium = style(14, 18, FontWeight.Medium),
    labelSmall = style(13, 16, FontWeight.Medium),
)

private val LocalLedgerColors = staticCompositionLocalOf { lightLedger }

internal val MaterialTheme.ledger: LedgerColors
    @Composable get() = LocalLedgerColors.current

@Composable
internal fun LedgerTheme(content: @Composable () -> Unit) {
    val darkMode = isSystemInDarkTheme()
    CompositionLocalProvider(LocalLedgerColors provides if (darkMode) darkLedger else lightLedger) {
        MaterialTheme(colorScheme = if (darkMode) dark else light, typography = type, content = content)
    }
}
