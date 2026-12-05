package com.example.neatly.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.example.neatly.ui.components.rememberHaptics
import com.example.neatly.ui.theme.CustomTheme
import com.example.neatly.ui.theme.toneColor
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.random.Random

/** Picks a friendly default name from the hue. */
fun hueName(hue: Float): String = when (((hue % 360f) + 360f) % 360f) {
    in 0f..20f -> "Ruby"
    in 20f..45f -> "Coral"
    in 45f..75f -> "Amber"
    in 75f..110f -> "Citrus"
    in 110f..150f -> "Fern"
    in 150f..185f -> "Jade"
    in 185f..215f -> "Teal"
    in 215f..255f -> "Ocean"
    in 255f..285f -> "Indigo"
    in 285f..315f -> "Violet"
    in 315f..345f -> "Fuchsia"
    else -> "Ruby"
}

/**
 * Build your own theme from three sliders. The generator keeps every tone within accessible
 * contrast, so any combination you land on stays readable.
 */
@Composable
fun ThemeCreatorSheet(
    initial: CustomTheme?,
    onSave: (CustomTheme) -> Unit,
    onDelete: ((CustomTheme) -> Unit)?,
    onDismiss: () -> Unit,
) {
    val haptics = rememberHaptics()
    var hue by remember { mutableFloatStateOf(initial?.hue ?: 285f) }
    var vibrancy by remember { mutableFloatStateOf(initial?.chroma ?: 0.14f) }
    var accent by remember { mutableFloatStateOf(initial?.accentShift ?: 60f) }
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var nameEdited by remember { mutableStateOf(initial != null) }
    val autoName = "${hueName(hue)}${if (vibrancy < 0.05f) " Mist" else if (vibrancy > 0.17f) " Pop" else ""}"
    val draft = CustomTheme(initial?.id ?: UUID.randomUUID().toString(), if (nameEdited) name else autoName, hue, vibrancy, accent)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(true)) {
        Column(
            Modifier.padding(horizontal = 24.dp).navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (initial == null) "Create a theme" else "Edit theme", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Slide until it feels like yours",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FilledTonalIconButton(
                    onClick = {
                        haptics.confirm()
                        hue = Random.nextInt(0, 360).toFloat()
                        vibrancy = 0.05f + Random.nextFloat() * 0.15f
                        accent = Random.nextInt(-120, 121).toFloat()
                    },
                    shapes = IconButtonDefaults.shapes(),
                ) { Icon(Icons.Rounded.Casino, "Surprise me") }
            }

            Spacer(Modifier.height(16.dp))
            // Live previews in both light and dark.
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MiniPreview(draft, dark = false, Modifier.weight(1f))
                MiniPreview(draft, dark = true, Modifier.weight(1f))
            }

            Spacer(Modifier.height(20.dp))
            SliderLabel("Colour", hueName(hue))
            GradientSlider(
                value = hue,
                range = 0f..360f,
                brush = Brush.horizontalGradient((0..12).map { toneColor(it * 30f, 0.15f, 65f) }),
                onChange = { if ((it / 15).roundToInt() != (hue / 15).roundToInt()) haptics.tick(); hue = it },
            )
            SliderLabel("Vibrancy", when { vibrancy < 0.06f -> "Soft"; vibrancy < 0.13f -> "Balanced"; else -> "Bold" })
            GradientSlider(
                value = vibrancy,
                range = 0.02f..0.2f,
                brush = Brush.horizontalGradient(listOf(toneColor(hue, 0.02f, 60f), toneColor(hue, 0.2f, 60f))),
                onChange = { if ((it * 50).roundToInt() != (vibrancy * 50).roundToInt()) haptics.tick(); vibrancy = it },
            )
            SliderLabel("Accent", if (accent.toInt() == 0) "Matching" else "${if (accent > 0) "+" else ""}${accent.toInt()}°")
            GradientSlider(
                value = accent,
                range = -120f..120f,
                brush = Brush.horizontalGradient((-4..4).map { toneColor((hue + it * 30f + 360f) % 360f, 0.12f, 65f) }),
                onChange = { if ((it / 15).roundToInt() != (accent / 15).roundToInt()) haptics.tick(); accent = it },
            )

            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = if (nameEdited) name else autoName,
                onValueChange = { name = it.take(24); nameEdited = true },
                label = { Text("Theme name") },
                leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                singleLine = true,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (initial != null && onDelete != null) {
                    OutlinedButton(onClick = { haptics.reject(); onDelete(initial) }, shapes = ButtonDefaults.shapes()) {
                        Icon(Icons.Rounded.Delete, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Delete")
                    }
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = {
                        haptics.confirm()
                        onSave(draft.copy(name = draft.name.trim().ifBlank { autoName }))
                    },
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = ButtonDefaults.MediumContentPadding,
                    modifier = Modifier.heightIn(min = ButtonDefaults.MediumContainerHeight),
                ) {
                    Icon(Icons.Rounded.Check, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (initial == null) "Save & use" else "Save")
                }
            }
        }
    }
}

@Composable
private fun SliderLabel(title: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

/** A slider whose track is a colour gradient, with a chunky thumb that grows while dragging. */
@Composable
private fun GradientSlider(value: Float, range: ClosedFloatingPointRange<Float>, brush: Brush, onChange: (Float) -> Unit) {
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val draggedNow by interaction.collectIsDraggedAsState()
    val dragging = pressed || draggedNow
    val thumbScale by animateFloatAsState(if (dragging) 1.25f else 1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy), label = "t")
    val state = remember(range) { SliderState(value, 0, range) }
    state.value = value
    Slider(
        state = state,
        onValueChange = onChange,
        interactionSource = interaction,
        thumb = {
            Box(
                Modifier
                    .size(28.dp)
                    .graphicsLayer { scaleX = thumbScale; scaleY = thumbScale }
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .border(4.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
            )
        },
        track = {
            Box(Modifier.fillMaxWidth().height(18.dp).clip(RoundedCornerShape(50)).background(brush))
        },
    )
}

/** A tiny mock of the home screen painted with the draft theme. */
@Composable
private fun MiniPreview(theme: CustomTheme, dark: Boolean, modifier: Modifier) {
    val scheme = remember(theme.hue, theme.chroma, theme.accentShift, dark) { theme.scheme(dark) }
    MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
        Surface(
            color = scheme.surface,
            shape = RoundedCornerShape(24.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, scheme.outlineVariant),
            modifier = modifier,
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (dark) "Dark" else "Light", style = MaterialTheme.typography.labelSmall, color = scheme.primary)
                Text("Good day", style = MaterialTheme.typography.titleMedium, color = scheme.onSurface)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(scheme.primaryContainer, scheme.secondaryContainer, scheme.tertiaryContainer).forEach {
                        Box(Modifier.weight(1f).height(26.dp).clip(RoundedCornerShape(8.dp)).background(it))
                    }
                }
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(scheme.surfaceContainerHigh).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(Modifier.fillMaxWidth(0.7f).height(7.dp).clip(RoundedCornerShape(50)).background(scheme.onSurface))
                    Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)).background(scheme.onSurfaceVariant.copy(alpha = 0.6f)))
                    Box(Modifier.fillMaxWidth(0.5f).height(5.dp).clip(RoundedCornerShape(50)).background(scheme.onSurfaceVariant.copy(alpha = 0.6f)))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.height(20.dp).width(44.dp).clip(RoundedCornerShape(50)).background(scheme.secondaryContainer))
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.size(30.dp).clip(RoundedCornerShape(10.dp)).background(scheme.primary), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(scheme.onPrimary))
                    }
                }
            }
        }
    }
}
