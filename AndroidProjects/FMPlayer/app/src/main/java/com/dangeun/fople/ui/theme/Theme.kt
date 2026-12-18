package com.dangeun.fople.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// 2000년대 PC MP3 플레이어 느낌: 검은 바탕 + 녹색 LCD
val LcdGreen = Color(0xFF7CF29A)
val AppBg = Color(0xFF0C0F0C)
val PanelBg = Color(0xFF141914)
val TextMain = Color(0xFFE4EAE2)

private val RetroColorScheme = darkColorScheme(
    primary = LcdGreen,
    onPrimary = Color(0xFF06210F),
    secondary = LcdGreen,
    tertiary = LcdGreen,
    background = AppBg,
    onBackground = TextMain,
    surface = AppBg,
    onSurface = TextMain,
    surfaceVariant = PanelBg,
    onSurfaceVariant = Color(0xFFA9B4A8),
    surfaceContainerHigh = PanelBg,
    surfaceContainerHighest = Color(0xFF1C231C),
    outline = Color(0xFF3A463A),
    outlineVariant = Color(0xFF263026)
)

@Composable
fun FMPlayerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RetroColorScheme,
        typography = Typography,
        content = content
    )
}
