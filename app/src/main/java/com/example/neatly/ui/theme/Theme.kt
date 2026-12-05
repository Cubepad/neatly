package com.example.neatly.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.neatly.data.Settings
import com.example.neatly.data.ThemeMode

val LocalDarkTheme = compositionLocalOf { false }

val NeatlyShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

@Composable
fun NeatlyTheme(
    settings: Settings = Settings(),
    content: @Composable () -> Unit,
) {
    val dark = when (settings.themeMode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    val context = LocalContext.current
    val custom = settings.activeCustomTheme
    var scheme = when {
        custom != null -> remember(custom, dark) { custom.scheme(dark) }
        settings.palette == ThemePalette.Wallpaper && dark -> dynamicDarkColorScheme(context)
        settings.palette == ThemePalette.Wallpaper -> dynamicLightColorScheme(context)
        else -> remember(settings.palette, dark) { settings.palette.scheme(dark) }
    }
    if (dark && settings.amoledDark) {
        scheme = scheme.copy(
            background = Color.Black,
            surface = Color.Black,
            surfaceContainerLowest = Color.Black,
            surfaceContainerLow = Color(0xFF0C0A10),
            surfaceContainer = Color(0xFF131118),
            surfaceDim = Color.Black,
        )
    }

    MaterialExpressiveTheme(
        colorScheme = scheme.animated(),
        motionScheme = MotionScheme.expressive(),
        shapes = NeatlyShapes,
        typography = Typography,
    ) {
        CompositionLocalProvider(LocalDarkTheme provides dark, content = content)
    }
}

/** Cross-fade every role so switching theme or dynamic colour feels smooth. */
@Composable
private fun ColorScheme.animated(): ColorScheme {
    @Composable
    fun Color.a(): Color = animateColorAsState(this, tween(450), label = "scheme").value
    return copy(
        primary = primary.a(), onPrimary = onPrimary.a(),
        primaryContainer = primaryContainer.a(), onPrimaryContainer = onPrimaryContainer.a(),
        secondary = secondary.a(), onSecondary = onSecondary.a(),
        secondaryContainer = secondaryContainer.a(), onSecondaryContainer = onSecondaryContainer.a(),
        tertiary = tertiary.a(), onTertiary = onTertiary.a(),
        tertiaryContainer = tertiaryContainer.a(), onTertiaryContainer = onTertiaryContainer.a(),
        background = background.a(), onBackground = onBackground.a(),
        surface = surface.a(), onSurface = onSurface.a(),
        surfaceVariant = surfaceVariant.a(), onSurfaceVariant = onSurfaceVariant.a(),
        outline = outline.a(), outlineVariant = outlineVariant.a(),
        surfaceContainerLowest = surfaceContainerLowest.a(),
        surfaceContainerLow = surfaceContainerLow.a(),
        surfaceContainer = surfaceContainer.a(),
        surfaceContainerHigh = surfaceContainerHigh.a(),
        surfaceContainerHighest = surfaceContainerHighest.a(),
        inverseSurface = inverseSurface.a(), inverseOnSurface = inverseOnSurface.a(),
    )
}

/** Resolves a note's tint for the current theme, falling back to the surface container. */
@Composable
@ReadOnlyComposable
fun noteContainerColor(key: String): Color {
    val c = noteColorFor(key)
    return when {
        c.light == Color.Unspecified -> MaterialTheme.colorScheme.surfaceContainerHigh
        LocalDarkTheme.current -> c.dark
        else -> c.light
    }
}
