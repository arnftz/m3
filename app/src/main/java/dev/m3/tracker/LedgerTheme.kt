package dev.m3.tracker

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

internal val cashInk = Color(0xFF201A38)
internal val cashPlum = Color(0xFF40325B)
internal val cashLime = Color(0xFFDFEDAC)
internal val cashLilac = Color(0xFFD7C3FA)

private val light = lightColorScheme(
    primary = Color(0xFF533D86),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEDE5F9),
    onPrimaryContainer = Color(0xFF33235A),
    secondaryContainer = Color(0xFFE8EEDC),
    onSecondaryContainer = Color(0xFF304524),
    tertiaryContainer = Color(0xFFF3E6D0),
    onTertiaryContainer = Color(0xFF634511),
    background = Color(0xFFF8F6F1),
    onBackground = Color(0xFF25212B),
    surface = Color(0xFFFFFDF9),
    onSurface = Color(0xFF25212B),
    surfaceVariant = Color(0xFFECE8E2),
    onSurfaceVariant = Color(0xFF5F5867),
    surfaceContainer = Color(0xFFF2EEE8),
    surfaceContainerHigh = Color(0xFFEDE9E4),
    outlineVariant = Color(0xFFE4DED7),
)

private val dark = darkColorScheme(
    primary = Color(0xFFD9C6FF),
    onPrimary = Color(0xFF342057),
    primaryContainer = Color(0xFF483465),
    onPrimaryContainer = Color(0xFFF0E6FF),
    secondaryContainer = Color(0xFF314426),
    onSecondaryContainer = Color(0xFFD3E8C1),
    tertiaryContainer = Color(0xFF543C19),
    onTertiaryContainer = Color(0xFFFFE0AE),
    background = Color(0xFF1D1A21),
    onBackground = Color(0xFFF2EBF4),
    surface = Color(0xFF28242D),
    onSurface = Color(0xFFF2EBF4),
    surfaceVariant = Color(0xFF403944),
    onSurfaceVariant = Color(0xFFD0C4D2),
    surfaceContainer = Color(0xFF2F2933),
    surfaceContainerHigh = Color(0xFF36303A),
    outlineVariant = Color(0xFF453D48),
)

@Composable
internal fun LedgerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light, content = content)
}
