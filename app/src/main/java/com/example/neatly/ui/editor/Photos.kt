package com.example.neatly.ui.editor

import android.content.Intent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.carousel.HorizontalMultiBrowseCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import com.example.neatly.data.ImageStore
import com.example.neatly.ui.components.rememberHaptics

enum class PhotoAction { View, Cover, Earlier, Later, Share, Arrange, Remove }

/** Photos at the top of a note: tap to view, long-press for actions. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhotoStrip(images: List<String>, onAction: (PhotoAction, Int) -> Unit) {
    val haptics = rememberHaptics()
    var menuFor by remember { mutableStateOf<Int?>(null) }

    @Composable
    fun Photo(i: Int, modifier: Modifier) {
        Box(modifier) {
            AsyncImage(
                model = ImageStore.model(images[i]),
                contentDescription = "Photo ${i + 1}. Long-press for options",
                contentScale = ContentScale.Crop,
                onSuccess = { s ->
                    val sz = s.painter.intrinsicSize
                    if (sz.width > 0f && sz.height > 0f && sz.width.isFinite() && sz.height.isFinite()) com.example.neatly.ui.components.ImageRatios.put(images[i], sz.width / sz.height)
                },
                modifier = Modifier
                    .fillMaxSize()
                    .combinedClickable(
                        onClick = { haptics.click(); onAction(PhotoAction.View, i) },
                        onLongClick = { haptics.longPress(); menuFor = i },
                    ),
            )
            if (i == 0 && images.size > 1) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
                ) {
                    Row(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Star, null, Modifier.size(12.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Cover", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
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

    if (images.size == 1) {
        // One photo is shown in its own shape (within reason) rather than cropped to a strip.
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            val ratio = com.example.neatly.ui.components.ImageRatios.get(images[0]) ?: (4f / 3f)
            val h by animateDpAsState((maxWidth / ratio).coerceIn(180.dp, 440.dp), label = "photo-h")
            Photo(0, Modifier.fillMaxWidth().height(h).clip(RoundedCornerShape(32.dp)))
        }
    } else {
        val state = rememberCarouselState { images.size }
        HorizontalMultiBrowseCarousel(
            state = state,
            preferredItemWidth = 260.dp,
            itemSpacing = 8.dp,
            contentPadding = PaddingValues(horizontal = 12.dp),
            modifier = Modifier.fillMaxWidth().height(240.dp),
        ) { i ->
            Photo(i, Modifier.fillMaxSize().maskClip(RoundedCornerShape(32.dp)))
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
