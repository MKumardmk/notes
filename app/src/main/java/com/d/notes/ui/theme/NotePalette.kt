package com.d.notes.ui.theme

import androidx.compose.ui.graphics.Color

/** Soft "paper" colours for note cards. Index 0 is the default page colour. */
private val LightNoteColors = listOf(
    Color(0xFFFFFDF6), // paper
    Color(0xFFFFF0C2), // yellow
    Color(0xFFFFE0C2), // peach
    Color(0xFFFBD6D2), // pink
    Color(0xFFE7DEFF), // lavender
    Color(0xFFD7EAFF), // blue
    Color(0xFFD6F0DF), // mint
    Color(0xFFECE6DA), // sand
)

private val DarkNoteColors = listOf(
    Color(0xFF2A2721),
    Color(0xFF3B3420),
    Color(0xFF3B2E22),
    Color(0xFF3B2727),
    Color(0xFF2E2A3B),
    Color(0xFF212F3B),
    Color(0xFF223B2E),
    Color(0xFF32302A),
)

val NoteColorCount: Int get() = LightNoteColors.size

fun noteColor(index: Int, dark: Boolean): Color {
    val palette = if (dark) DarkNoteColors else LightNoteColors
    return palette[((index % palette.size) + palette.size) % palette.size]
}
