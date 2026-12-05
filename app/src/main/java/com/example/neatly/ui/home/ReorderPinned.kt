package com.example.neatly.ui.home

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import com.example.neatly.data.ImageStore
import com.example.neatly.data.Note
import com.example.neatly.data.RichText
import com.example.neatly.ui.components.rememberHaptics
import com.example.neatly.ui.theme.noteContainerColor

/**
 * Put pinned notes in the order you want them in the carousel. Hold a row and drag it, or use
 * the arrows. Nothing is saved until you tap Done (closing the sheet any other way keeps it too).
 */
@Composable
fun ReorderPinnedSheet(pinned: List<Note>, onDone: (List<Note>) -> Unit, onDismiss: () -> Unit) {
    val haptics = rememberHaptics()
    val order = remember { pinned.toMutableStateList() }
    var dragging by remember { mutableStateOf<Long?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var rowHeight by remember { mutableIntStateOf(1) }
    var changed by remember { mutableStateOf(false) }

    fun move(from: Int, to: Int) {
        if (from !in order.indices || to !in order.indices || from == to) return
        order.add(to, order.removeAt(from))
        changed = true
        haptics.tick()
    }

    ModalBottomSheet(
        onDismissRequest = { if (changed) onDone(order.toList()) else onDismiss() },
        sheetState = rememberModalBottomSheetState(true),
    ) {
        Column(Modifier.padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Reorder pinned", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Hold and drag, or use the arrows. The top note comes first.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(onClick = { haptics.confirm(); onDone(order.toList()) }, shapes = ButtonDefaults.shapes()) { Text("Done") }
            }
            Spacer(Modifier.height(16.dp))
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                order.forEachIndexed { index, note ->
                    key(note.id) {
                        val isDragging = dragging == note.id
                        val elevation by animateDpAsState(if (isDragging) 10.dp else 0.dp, label = "e")
                        Row(
                            Modifier
                                .padding(vertical = 3.dp)
                                .onSizeChanged { if (it.height > 0) rowHeight = it.height }
                                .zIndex(if (isDragging) 1f else 0f)
                                .graphicsLayer {
                                    translationY = if (isDragging) dragOffset else 0f
                                    shadowElevation = elevation.toPx()
                                    shape = RoundedCornerShape(20.dp)
                                    val s = if (isDragging) 1.03f else 1f
                                    scaleX = s; scaleY = s
                                }
                                .clip(RoundedCornerShape(20.dp))
                                .background(noteContainerColor(note.colorKey))
                                .pointerInput(note.id) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { haptics.longPress(); dragging = note.id; dragOffset = 0f },
                                        onDragEnd = { haptics.gestureEnd(); dragging = null; dragOffset = 0f },
                                        onDragCancel = { dragging = null; dragOffset = 0f },
                                        onDrag = { change, amount ->
                                            change.consume()
                                            dragOffset += amount.y
                                            val from = order.indexOfFirst { it.id == note.id }
                                            val step = when {
                                                dragOffset > rowHeight * 0.6f -> 1
                                                dragOffset < -rowHeight * 0.6f -> -1
                                                else -> 0
                                            }
                                            if (step != 0 && from + step in order.indices) {
                                                move(from, from + step)
                                                dragOffset -= step * rowHeight
                                            }
                                        },
                                    )
                                }
                                .padding(start = 8.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val image = note.images.firstOrNull()
                            Box(
                                Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (image != null) {
                                    AsyncImage(ImageStore.model(image), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                } else {
                                    Text("${index + 1}", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    note.title.ifBlank { if (note.isChecklist) "Checklist" else "Untitled" },
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                val preview = if (note.isChecklist) note.items.filter { it.text.isNotBlank() }.joinToString(" · ") { it.text }
                                else RichText.strip(note.content).replace('\n', ' ')
                                if (preview.isNotBlank()) Text(
                                    preview, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = { move(index, index - 1) }, enabled = index > 0) {
                                Icon(Icons.Rounded.KeyboardArrowUp, "Move up")
                            }
                            IconButton(onClick = { move(index, index + 1) }, enabled = index < order.lastIndex) {
                                Icon(Icons.Rounded.KeyboardArrowDown, "Move down")
                            }
                            Icon(Icons.Rounded.DragIndicator, "Hold to drag", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 6.dp))
                        }
                    }
                }
            }
        }
    }
}
