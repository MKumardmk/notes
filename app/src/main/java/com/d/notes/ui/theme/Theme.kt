package com.d.notes.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

// Fixed "paper note" scheme so the app keeps its identity (no device dynamic color).
private val LightColorScheme = lightColorScheme(
    primary = BrandYellowDark,
    onPrimary = Color_White,
    primaryContainer = BrandYellow,
    onPrimaryContainer = Ink,
    secondary = BrandOrange,
    onSecondary = Color_White,
    secondaryContainer = PaperCream,
    onSecondaryContainer = Ink,
    tertiary = BrandOrange,
    background = PaperCream,
    onBackground = Ink,
    surface = PaperWhite,
    onSurface = Ink,
    surfaceVariant = PaperCream,
    onSurfaceVariant = InkSoft,
    outline = LineGrey,
    outlineVariant = LineGrey,
)

private val DarkColorScheme = darkColorScheme(
    primary = BrandYellow,
    onPrimary = Ink,
    primaryContainer = BrandYellowDark,
    onPrimaryContainer = DarkInk,
    secondary = BrandOrange,
    onSecondary = Ink,
    secondaryContainer = DarkSurface,
    onSecondaryContainer = DarkInk,
    tertiary = BrandOrange,
    background = DarkPaper,
    onBackground = DarkInk,
    surface = DarkSurface,
    onSurface = DarkInk,
    surfaceVariant = DarkSurface,
    onSurfaceVariant = DarkInkSoft,
    outline = DarkInkSoft,
    outlineVariant = DarkInkSoft,
)

@Composable
fun NotesTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
        typography = Typography,
        content = content,
    )
}
