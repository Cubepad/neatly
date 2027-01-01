package com.example.neatly.ui.editor

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.neatly.ui.components.rememberHaptics

/** One pen stroke. Points are in canvas pixels; the path is built once and reused for drawing. */
private class InkStroke(val points: List<Offset>, val color: Color, val width: Float) {
    val path: Path = Path().apply {
        if (points.isEmpty()) return@apply
        moveTo(points[0].x, points[0].y)
        // Smooth the line by curving through the midpoints between samples.
        for (i in 1 until points.size) {
            val p = points[i - 1]; val q = points[i]
            quadraticTo(p.x, p.y, (p.x + q.x) / 2f, (p.y + q.y) / 2f)
        }
        lineTo(points.last().x, points.last().y)
    }
}

private val Inks = listOf(
    Color(0xFF1C1B1F), Color(0xFF6750A4), Color(0xFF1E66D0), Color(0xFF1B8A5A),
    Color(0xFFE8710A), Color(0xFFD93025), Color(0xFFF2C200),
)
private val Widths = listOf(3f, 7f, 16f)

private fun DrawScope.drawInk(stroke: InkStroke) {
    if (stroke.points.size == 1) {
        drawCircle(stroke.color, stroke.width / 2f, stroke.points[0])
    } else {
        drawPath(stroke.path, stroke.color, style = Stroke(width = stroke.width, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/**
 * A full-screen sketch pad. The drawing is saved as a photo in the note (encrypted like any other
 * photo), so it shows on the note card and in the photo viewer.
 */
@Composable
fun SketchPad(onSave: (android.graphics.Bitmap) -> Unit, onDismiss: () -> Unit) {
    val haptics = rememberHaptics()
    val strokes = remember { mutableStateListOf<InkStroke>() }
    val redo = remember { mutableStateListOf<InkStroke>() }
    val live = remember { mutableStateListOf<Offset>() }
    var ink by remember { mutableStateOf(Inks[0]) }
    var widthIndex by remember { mutableIntStateOf(1) }
    var erasing by remember { mutableStateOf(false) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val paper = SketchPaper
    val strokeWidth = with(density) { Widths[widthIndex].dp.toPx() }

    fun close() { if (strokes.isEmpty()) onDismiss() else confirmDiscard = true }

    fun save() {
        if (strokes.isEmpty() || canvasSize.width == 0) { onDismiss(); return }
        // Crop to the drawing (plus a margin) so a small doodle doesn't come out as a tall white page.
        val margin = with(density) { 24.dp.toPx() }
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = 0f; var maxY = 0f
        strokes.forEach { s -> s.points.forEach { p ->
            minX = minOf(minX, p.x - s.width); minY = minOf(minY, p.y - s.width)
            maxX = maxOf(maxX, p.x + s.width); maxY = maxOf(maxY, p.y + s.width)
        } }
        val left = (minX - margin).coerceAtLeast(0f); val top = (minY - margin).coerceAtLeast(0f)
        val right = (maxX + margin).coerceAtMost(canvasSize.width.toFloat()); val bottom = (maxY + margin).coerceAtMost(canvasSize.height.toFloat())
        val w = (right - left).toInt().coerceAtLeast(1); val h = (bottom - top).toInt().coerceAtLeast(1)
        val image = ImageBitmap(w, h)
        CanvasDrawScope().draw(density, layoutDirection, Canvas(image), Size(w.toFloat(), h.toFloat())) {
            drawRect(paper)
            translate(-left, -top) { strokes.forEach { drawInk(it) } }
        }
        haptics.confirm()
        onSave(image.asAndroidBitmap())
    }

    Dialog(
        onDismissRequest = ::close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { haptics.click(); close() }) { Icon(Icons.Rounded.Close, "Close") }
                    Text("Sketch", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 4.dp).weight(1f))
                    IconButton(
                        onClick = { haptics.click(); strokes.removeLastOrNull()?.let { redo.add(it) } },
                        enabled = strokes.isNotEmpty(),
                    ) { Icon(Icons.AutoMirrored.Rounded.Undo, "Undo") }
                    IconButton(
                        onClick = { haptics.click(); redo.removeLastOrNull()?.let { strokes.add(it) } },
                        enabled = redo.isNotEmpty(),
                    ) { Icon(Icons.AutoMirrored.Rounded.Redo, "Redo") }
                    Button(onClick = ::save, enabled = strokes.isNotEmpty(), shapes = ButtonDefaults.shapes(), modifier = Modifier.padding(start = 4.dp)) {
                        Text("Add to note")
                    }
                }

                // The paper.
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .clip(RoundedCornerShape(28.dp))
                        .background(paper)
                        .onSizeChanged { canvasSize = it }
                        .pointerInput(erasing, ink, strokeWidth) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                down.consume()
                                if (erasing) {
                                    val radius = 18.dp.toPx()
                                    var pos = down.position
                                    do {
                                        val hit = strokes.indexOfLast { s -> s.points.any { (it - pos).getDistance() < radius + s.width / 2 } }
                                        if (hit >= 0) { redo.clear(); strokes.removeAt(hit); haptics.tick() }
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull() ?: break
                                        pos = change.position
                                        change.consume()
                                    } while (change.pressed)
                                } else {
                                    live.clear(); live.add(down.position)
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull() ?: break
                                        if (change.positionChange() != Offset.Zero) live.add(change.position)
                                        change.consume()
                                        if (!change.pressed) break
                                    }
                                    if (live.isNotEmpty()) {
                                        strokes.add(InkStroke(live.toList(), ink, strokeWidth))
                                        redo.clear()
                                    }
                                    live.clear()
                                }
                            }
                        },
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        strokes.forEach { drawInk(it) }
                        if (live.isNotEmpty()) drawInk(InkStroke(live.toList(), ink, strokeWidth))
                    }
                    if (strokes.isEmpty() && live.isEmpty()) {
                        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Rounded.Gesture, null, tint = Color(0xFF9A93A6), modifier = Modifier.size(40.dp))
                            Spacer(Modifier.height(8.dp))
                            Text("Draw anything", style = MaterialTheme.typography.bodyLarge, color = Color(0xFF6E6878))
                        }
                    }
                }

                // Tools.
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Inks.forEach { c ->
                        val selected = !erasing && ink == c
                        val ring by animateDpAsState(if (selected) 3.dp else 0.dp, spring(dampingRatio = 0.5f), label = "ring")
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .then(if (ring > 0.5.dp) Modifier.border(ring, MaterialTheme.colorScheme.primary, CircleShape) else Modifier)
                                .padding(if (selected) 6.dp else 4.dp)
                                .clip(CircleShape)
                                .background(c)
                                .clickable { haptics.tick(); ink = c; erasing = false },
                        )
                    }
                    VerticalDivider(Modifier.height(28.dp).padding(horizontal = 4.dp))
                    Widths.forEachIndexed { i, w ->
                        val selected = !erasing && widthIndex == i
                        val bg by animateColorAsState(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent, label = "w")
                        Box(
                            Modifier.size(40.dp).clip(CircleShape).background(bg).clickable { haptics.tick(); widthIndex = i; erasing = false },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size((w + 3).dp.coerceAtMost(20.dp)).clip(CircleShape).background(if (erasing) MaterialTheme.colorScheme.onSurfaceVariant else ink))
                        }
                    }
                    VerticalDivider(Modifier.height(28.dp).padding(horizontal = 4.dp))
                    FilledIconToggleButton(checked = erasing, onCheckedChange = { haptics.toggle(it); erasing = it }, shapes = IconButtonDefaults.toggleableShapes()) {
                        Icon(Icons.Rounded.AutoFixNormal, "Eraser")
                    }
                    IconButton(onClick = { haptics.reject(); redo.clear(); redo.addAll(strokes.reversed()); strokes.clear() }, enabled = strokes.isNotEmpty()) {
                        Icon(Icons.Rounded.DeleteSweep, "Clear")
                    }
                }
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard sketch?") },
            text = { Text("Your drawing won't be added to the note.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onDismiss() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep drawing") } },
        )
    }
}

/** What sketches are drawn on, in dark as well. */
internal val SketchPaper = Color(0xFFFFFCF7)
