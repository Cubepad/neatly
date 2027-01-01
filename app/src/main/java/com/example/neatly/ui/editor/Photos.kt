package com.example.neatly.ui.editor

import android.content.Intent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import com.example.neatly.data.ImageStore
import com.example.neatly.ui.components.ImageRatios
import com.example.neatly.ui.components.NotePhoto
import com.example.neatly.ui.components.rememberHaptics

enum class PhotoAction { View, Cover, Earlier, Later, Share, Arrange, Remove }

/**
 * The first photo right across the top of a note, with the others small in its corner. Tap one to view it, or
 * long-press for actions. The top bar lies over the first [barHeight] of it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhotoCover(photos: List<String>, barHeight: Dp, onAction: (PhotoAction, Int) -> Unit) {
    val haptics = rememberHaptics()
    // While the last photo is being removed, it's still there to shrink away.
    val kept = remember { arrayOf(photos) }
    if (photos.isNotEmpty()) kept[0] = photos
    val images = kept[0]
    if (images.isEmpty()) return
    var menuFor by remember { mutableStateOf<Int?>(null) }

    @Composable
    fun Photo(i: Int, modifier: Modifier) {
        Box(modifier) {
            // A drawing is shown whole on its paper, under the bar: with its edges cut off it might not make sense.
            val whole = i == 0 && images[i].startsWith("sk-")
            NotePhoto(
                images[i], "Photo ${i + 1}. Long-press for options", if (whole) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (whole) Modifier.background(SketchPaper).padding(top = barHeight) else Modifier)
                    .combinedClickable(
                        onClick = { haptics.click(); onAction(PhotoAction.View, i) },
                        onLongClick = { haptics.longPress(); menuFor = i },
                    ),
            )
            DropdownMenu(menuFor == i, { menuFor = null }, shape = RoundedCornerShape(20.dp)) {
                @Composable
                fun item(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, action: PhotoAction) =
                    DropdownMenuItem(text = { Text(text) }, leadingIcon = { Icon(icon, null) }, onClick = {
                        menuFor = null; haptics.tick(); onAction(action, i)
                    })
                item("View", Icons.Rounded.Fullscreen, PhotoAction.View)
                if (i > 0) item("Make cover photo", Icons.Rounded.Star, PhotoAction.Cover)
                if (i > 0) item("Move earlier", Icons.AutoMirrored.Rounded.ArrowBack, PhotoAction.Earlier)
                if (i < images.lastIndex) item("Move later", Icons.AutoMirrored.Rounded.ArrowForward, PhotoAction.Later)
                if (images.size > 2) item("Arrange photos…", Icons.Rounded.DragIndicator, PhotoAction.Arrange)
                item("Share", Icons.Rounded.Share, PhotoAction.Share)
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                item("Remove", Icons.Rounded.Delete, PhotoAction.Remove)
            }
        }
    }

    val window = LocalWindowInfo.current.containerSize.height
    val most = with(LocalDensity.current) { window.toDp() } * 0.42f
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // In its own shape within reason, and always with room to write under it.
        val ratio = ImageRatios.get(images[0]) ?: (4f / 3f)
        val extra = if (images[0].startsWith("sk-")) barHeight else 0.dp
        val h by animateDpAsState((maxWidth / ratio + extra).coerceAtLeast(240.dp).coerceIn(150.dp, maxOf(150.dp, minOf(most, 460.dp))), label = "photo-h")
        Photo(0, Modifier.fillMaxWidth().height(h).clip(RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)))
        if (images.size > 1) Row(
            Modifier.align(Alignment.BottomEnd).padding(12.dp).widthIn(max = maxWidth * 0.7f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (i in 1..images.lastIndex) key(images[i]) {
                val shape = RoundedCornerShape(16.dp)
                Photo(i, Modifier.size(60.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh).border(2.dp, Color.White, shape).padding(2.dp).clip(RoundedCornerShape(14.dp)))
            }
        }
    }
}

/** Drag photos into the order you want; the first one is the cover. */
@Composable
fun ArrangePhotosSheet(
    images: List<String>,
    onMove: (from: Int, to: Int) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val haptics = rememberHaptics()
    var dragging by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var rowHeight by remember { mutableIntStateOf(1) }
    val latest by rememberUpdatedState(images)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(true)) {
        Column(Modifier.padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 24.dp)) {
            Text("Arrange photos", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Hold and drag to reorder. The first photo is the cover on your note card.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            images.forEachIndexed { index, name ->
                key(name) {
                    val isDragging = dragging == name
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
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .pointerInput(name) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { haptics.longPress(); dragging = name; dragOffset = 0f },
                                    onDragEnd = { dragging = null; dragOffset = 0f },
                                    onDragCancel = { dragging = null; dragOffset = 0f },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        dragOffset += amount.y
                                        val from = latest.indexOf(name)
                                        val step = when {
                                            dragOffset > rowHeight * 0.6f -> 1
                                            dragOffset < -rowHeight * 0.6f -> -1
                                            else -> 0
                                        }
                                        val to = from + step
                                        if (step != 0 && to in latest.indices) {
                                            onMove(from, to)
                                            haptics.tick()
                                            dragOffset -= step * rowHeight
                                        }
                                    },
                                )
                            }
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AsyncImage(
                            model = ImageStore.model(name),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(64.dp).clip(RoundedCornerShape(14.dp)),
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Photo ${index + 1}", style = MaterialTheme.typography.titleSmall)
                            if (index == 0) Text("Cover", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                        IconButton(onClick = { haptics.tick(); onMove(index, index - 1) }, enabled = index > 0) {
                            Icon(Icons.Rounded.KeyboardArrowUp, "Move up")
                        }
                        IconButton(onClick = { haptics.tick(); onMove(index, index + 1) }, enabled = index < images.lastIndex) {
                            Icon(Icons.Rounded.KeyboardArrowDown, "Move down")
                        }
                        IconButton(onClick = { haptics.reject(); onRemove(name) }) { Icon(Icons.Rounded.Delete, "Remove") }
                        Icon(Icons.Rounded.DragIndicator, "Hold to drag", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 6.dp))
                    }
                }
            }
        }
    }
}

fun sharePhoto(context: android.content.Context, name: String) {
    val uri = runCatching { ImageStore.shareUri(context, name) }.getOrNull() ?: return
    context.startActivity(Intent.createChooser(ImageStore.shareIntent(listOf(uri)), "Share photo"))
}
