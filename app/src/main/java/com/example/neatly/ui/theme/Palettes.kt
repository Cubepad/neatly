package com.example.neatly.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * The colour themes a user can pick. Neatly (the default) matches the app's teal-and-blue logo.
 * Deep Purple is hand-tuned; the rest are generated from a hue in OkLCH so every tone stays
 * perceptually even across light and dark.
 */
enum class ThemePalette(
    val label: String,
    val hue: Float,
    val chroma: Float,
    val tertiaryShift: Float = 60f,
) {
    Neatly("Neatly", 182f, 0.115f, 58f),
    DeepPurple("Deep Purple", 295f, 0.17f),
    Orchid("Orchid", 330f, 0.16f, -50f),
    Ocean("Ocean", 245f, 0.13f, 70f),
    Lagoon("Lagoon", 205f, 0.10f, 45f),
    Forest("Forest", 150f, 0.12f, 80f),
    Ember("Ember", 45f, 0.15f, -40f),
    Rose("Rose", 10f, 0.15f, 50f),
    Graphite("Graphite", 285f, 0.025f, 40f),
    Wallpaper("Wallpaper", 0f, 0f),
    ;

    fun scheme(dark: Boolean): ColorScheme = when (this) {
        DeepPurple -> if (dark) NeatlyDarkColors else NeatlyLightColors
        else -> generateScheme(hue, chroma, tertiaryShift, dark)
    }
}

// ---- OkLCH helpers -------------------------------------------------------------------------

private fun srgbGamma(c: Double): Double =
    if (c <= 0.0031308) 12.92 * c else 1.055 * c.pow(1 / 2.4) - 0.055

private fun oklabToRgb(l: Double, a: Double, b: Double): DoubleArray {
    val l_ = l + 0.3963377774 * a + 0.2158037573 * b
    val m_ = l - 0.1055613458 * a - 0.0638541728 * b
    val s_ = l - 0.0894841775 * a - 1.2914855480 * b
    val ll = l_ * l_ * l_; val mm = m_ * m_ * m_; val ss = s_ * s_ * s_
    return doubleArrayOf(
        4.0767416621 * ll - 3.3077115913 * mm + 0.2309699292 * ss,
        -1.2684380046 * ll + 2.6097574011 * mm - 0.3413193965 * ss,
        -0.0041960863 * ll - 0.7034186147 * mm + 1.7076147010 * ss,
    )
}

/**
 * A colour at Material "tone" [tone] (0–100), with the given hue and chroma. Chroma is reduced
 * until the colour fits in sRGB, so very light / dark tones never clip to odd hues.
 */
fun toneColor(hue: Float, chroma: Float, tone: Float): Color {
    if (tone <= 0f) return Color.Black
    if (tone >= 100f) return Color.White
    // Material tones are CIE L*; OkLab lightness is roughly the cube root of luminance,
    // which works out to (L* + 16) / 116.
    val l = (tone + 16.0) / 116.0
    val h = Math.toRadians(hue.toDouble())
    var c = chroma.toDouble()
    var rgb = oklabToRgb(l, c * cos(h), c * sin(h))
    var i = 0
    while (rgb.any { it < -0.0005 || it > 1.0005 } && i < 24) {
        c *= 0.85
        rgb = oklabToRgb(l, c * cos(h), c * sin(h))
        i++
    }
    fun ch(v: Double) = srgbGamma(v.coerceIn(0.0, 1.0)).toFloat().coerceIn(0f, 1f)
    return Color(ch(rgb[0]), ch(rgb[1]), ch(rgb[2]))
}

/** A theme the user built themselves in Settings. */
@androidx.compose.runtime.Immutable
data class CustomTheme(
    val id: String,
    val name: String,
    val hue: Float,
    val chroma: Float,
    val accentShift: Float,
) {
    fun scheme(dark: Boolean): ColorScheme = generateScheme(hue, chroma, accentShift, dark)
}

fun generateScheme(hue: Float, chroma: Float, tertiaryShift: Float, dark: Boolean): ColorScheme {
    fun p(t: Float) = toneColor(hue, chroma, t)
    fun s(t: Float) = toneColor(hue, chroma * 0.4f, t)
    fun t(t: Float) = toneColor((hue + tertiaryShift + 360f) % 360f, chroma * 0.75f, t)
    fun n(t: Float) = toneColor(hue, (chroma * 0.08f).coerceAtMost(0.012f), t)
    fun nv(t: Float) = toneColor(hue, (chroma * 0.18f).coerceAtMost(0.03f), t)

    return if (!dark) lightColorScheme(
        primary = p(40f), onPrimary = p(100f), primaryContainer = p(90f), onPrimaryContainer = p(10f),
        inversePrimary = p(80f),
        secondary = s(40f), onSecondary = s(100f), secondaryContainer = s(90f), onSecondaryContainer = s(10f),
        tertiary = t(40f), onTertiary = t(100f), tertiaryContainer = t(90f), onTertiaryContainer = t(10f),
        background = n(98f), onBackground = n(10f),
        surface = n(98f), onSurface = n(10f),
        surfaceVariant = nv(90f), onSurfaceVariant = nv(30f),
        surfaceTint = p(40f),
        inverseSurface = n(20f), inverseOnSurface = n(95f),
        outline = nv(50f), outlineVariant = nv(80f),
        surfaceBright = n(98f), surfaceDim = n(87f),
        surfaceContainerLowest = n(100f), surfaceContainerLow = n(96f), surfaceContainer = n(94f),
        surfaceContainerHigh = n(92f), surfaceContainerHighest = n(90f),
    ) else darkColorScheme(
        primary = p(80f), onPrimary = p(20f), primaryContainer = p(30f), onPrimaryContainer = p(90f),
        inversePrimary = p(40f),
        secondary = s(80f), onSecondary = s(20f), secondaryContainer = s(30f), onSecondaryContainer = s(90f),
        tertiary = t(80f), onTertiary = t(20f), tertiaryContainer = t(30f), onTertiaryContainer = t(90f),
        background = n(6f), onBackground = n(90f),
        surface = n(6f), onSurface = n(90f),
        surfaceVariant = nv(30f), onSurfaceVariant = nv(80f),
        surfaceTint = p(80f),
        inverseSurface = n(90f), inverseOnSurface = n(20f),
        outline = nv(60f), outlineVariant = nv(30f),
        surfaceBright = n(24f), surfaceDim = n(6f),
        surfaceContainerLowest = n(4f), surfaceContainerLow = n(10f), surfaceContainer = n(12f),
        surfaceContainerHigh = n(17f), surfaceContainerHighest = n(22f),
    )
}
