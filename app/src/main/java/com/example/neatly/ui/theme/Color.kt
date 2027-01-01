package com.example.neatly.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

// Neatly's deep purple palette. Hand-tuned so the primary stays vivid instead of the washed-out
// lavender you get from a tonal-spot scheme.

val NeatlyLightColors = lightColorScheme(
    primary = Color(0xFF5E35B1),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE9DDFF),
    onPrimaryContainer = Color(0xFF21005E),
    inversePrimary = Color(0xFFD0BCFF),
    secondary = Color(0xFF6750A4),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE3D7FB),
    onSecondaryContainer = Color(0xFF22134A),
    tertiary = Color(0xFF8E3F8A),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFD7F5),
    onTertiaryContainer = Color(0xFF3A003A),
    background = Color(0xFFFDF7FF),
    onBackground = Color(0xFF1D1A24),
    surface = Color(0xFFFDF7FF),
    onSurface = Color(0xFF1D1A24),
    surfaceVariant = Color(0xFFE7DFF0),
    onSurfaceVariant = Color(0xFF494453),
    surfaceTint = Color(0xFF5E35B1),
    inverseSurface = Color(0xFF322E3A),
    inverseOnSurface = Color(0xFFF6EEFA),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF7A7484),
    outlineVariant = Color(0xFFCBC3D5),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFDF7FF),
    surfaceDim = Color(0xFFDED6E6),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF8F1FC),
    surfaceContainer = Color(0xFFF2EBF8),
    surfaceContainerHigh = Color(0xFFECE4F3),
    surfaceContainerHighest = Color(0xFFE6DEED),
)

val NeatlyDarkColors = darkColorScheme(
    primary = Color(0xFFD0BCFF),
    onPrimary = Color(0xFF3A1693),
    primaryContainer = Color(0xFF5232AE),
    onPrimaryContainer = Color(0xFFEDE3FF),
    inversePrimary = Color(0xFF5E35B1),
    secondary = Color(0xFFCDBEF5),
    onSecondary = Color(0xFF34265C),
    secondaryContainer = Color(0xFF4A3B74),
    onSecondaryContainer = Color(0xFFE9DDFF),
    tertiary = Color(0xFFF5B0EC),
    onTertiary = Color(0xFF561D56),
    tertiaryContainer = Color(0xFF72366F),
    onTertiaryContainer = Color(0xFFFFD7F5),
    background = Color(0xFF131118),
    onBackground = Color(0xFFE7DFEC),
    surface = Color(0xFF131118),
    onSurface = Color(0xFFE7DFEC),
    surfaceVariant = Color(0xFF494453),
    onSurfaceVariant = Color(0xFFCBC3D5),
    surfaceTint = Color(0xFFD0BCFF),
    inverseSurface = Color(0xFFE7DFEC),
    inverseOnSurface = Color(0xFF322E3A),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF958E9F),
    outlineVariant = Color(0xFF494453),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF3A3640),
    surfaceDim = Color(0xFF131118),
    surfaceContainerLowest = Color(0xFF0E0C13),
    surfaceContainerLow = Color(0xFF1C1921),
    surfaceContainer = Color(0xFF201D26),
    surfaceContainerHigh = Color(0xFF2B2731),
    surfaceContainerHighest = Color(0xFF36323C),
)

/**
 * A colour a note can be tinted with. Both variants come from the same hue: a soft pastel for
 * light mode, and a deeper, gently saturated tone for dark mode that keeps text easy to read
 * while still standing out from the background.
 */
@Immutable
data class NoteColor(val key: String, val name: String, val light: Color, val dark: Color, val hue: Float = 0f, val chroma: Float = 0f)

private fun noteColor(key: String, name: String, hue: Float, chroma: Float) = NoteColor(
    key, name,
    light = toneColor(hue, chroma, 91f),
    dark = toneColor(hue, chroma * 0.75f, 27f),
    hue = hue, chroma = chroma,
)

val NoteColors = listOf(
    NoteColor("default", "Default", Color.Unspecified, Color.Unspecified),
    noteColor("lavender", "Lavender", 305f, 0.06f),
    noteColor("grape", "Grape", 303f, 0.12f),
    noteColor("orchid", "Orchid", 330f, 0.08f),
    noteColor("rose", "Rose", 10f, 0.08f),
    noteColor("peach", "Peach", 50f, 0.08f),
    noteColor("butter", "Butter", 95f, 0.08f),
    noteColor("mint", "Mint", 160f, 0.07f),
    noteColor("sky", "Sky", 240f, 0.07f),
    noteColor("storm", "Storm", 260f, 0.025f),
)

fun noteColorFor(key: String): NoteColor = NoteColors.firstOrNull { it.key == key } ?: NoteColors[0]

// A label's colour has to show on a note of the same colour, so these are stronger than the notes' own. The same on Windows.

/** For a label's icon, or null if it has no colour. */
fun labelTint(key: String?, dark: Boolean): Color? =
    noteColorFor(key ?: "default").takeIf { it.chroma > 0f }?.let { toneColor(it.hue, maxOf(it.chroma * 1.6f, 0.04f), if (dark) 78f else 44f) }

/** Behind a label's name, or null if it has no colour. */
fun labelContainer(key: String?, dark: Boolean): Color? =
    noteColorFor(key ?: "default").takeIf { it.chroma > 0f }?.let { toneColor(it.hue, it.chroma * if (dark) 0.9f else 1.1f, if (dark) 36f else 83f) }
