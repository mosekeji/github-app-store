package com.xingbang.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF12A150),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE3F5EA),
    onPrimaryContainer = Color(0xFF0B7A3B),
    secondary = Color(0xFF2563EB),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEEF4FF),
    onSecondaryContainer = Color(0xFF1D4ED8),
    tertiary = Color(0xFF0BA5EC),
    background = Color(0xFFF6F8FB),
    onBackground = Color(0xFF101828),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF101828),
    surfaceVariant = Color(0xFFF1F4F8),
    onSurfaceVariant = Color(0xFF667085),
    outline = Color(0xFFE4E7EC),
    outlineVariant = Color(0xFFEEF1F5),
    error = Color(0xFFD92D20),
    onError = Color.White,
    errorContainer = Color(0xFFFEECEB),
    onErrorContainer = Color(0xFF912018)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF4ADE80),
    onPrimary = Color(0xFF042713),
    primaryContainer = Color(0xFF123A26),
    onPrimaryContainer = Color(0xFFB9F5CE),
    secondary = Color(0xFF7AB6FF),
    onSecondary = Color(0xFF06182E),
    secondaryContainer = Color(0xFF16263D),
    onSecondaryContainer = Color(0xFFCFE5FF),
    tertiary = Color(0xFF67E3F9),
    background = Color(0xFF0B1220),
    onBackground = Color(0xFFE6EDF7),
    surface = Color(0xFF111A2B),
    onSurface = Color(0xFFE6EDF7),
    surfaceVariant = Color(0xFF1A2538),
    onSurfaceVariant = Color(0xFF97A6BA),
    outline = Color(0xFF243247),
    outlineVariant = Color(0xFF1A2538),
    error = Color(0xFFF97066),
    onError = Color(0xFF2A0603),
    errorContainer = Color(0xFF3A1512),
    onErrorContainer = Color(0xFFFFD5D0)
)

@Composable
fun XingbangTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
