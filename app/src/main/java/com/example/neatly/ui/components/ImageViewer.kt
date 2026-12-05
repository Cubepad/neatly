package com.example.neatly.ui.components

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.example.neatly.data.ImageStore
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Full-screen photo viewer: swipe left/right between photos, pinch or double-tap to zoom, drag down
 * to close, tap to hide the controls. The thumbnail strip jumps straight to any photo.
 */
@Composable
fun ImageViewer(
    images: List<String>,
    start: Int,
    onDismiss: () -> Unit,
    onDelete: (String) -> Unit,
    onMakeCover: (String) -> Unit,
    onMove: (String, Int) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(start) { images.size }
    var dragY by remember { mutableFloatStateOf(0f) }
    var zoomed by remember { mutableStateOf(false) }
    var chrome by remember { mutableStateOf(true) }
    var menu by remember { mutableStateOf(false) }
    val haptics = rememberHaptics()
    val bgAlpha by animateFloatAsState((1f - abs(dragY) / 900f).coerceIn(0.2f, 1f), label = "bg")

    // Keep the pager on the same photo when it moves (reorder) or neighbours are removed.
    LaunchedEffect(images.size) {
        if (pager.currentPage > images.lastIndex && images.isNotEmpty()) pager.scrollToPage(images.lastIndex)
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = bgAlpha))) {
            HorizontalPager(
                pager,
                userScrollEnabled = !zoomed,
                beyondViewportPageCount = 1,
                pageSpacing = 16.dp,
                key = { images.getOrNull(it) ?: it },
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                var scale by remember { mutableFloatStateOf(1f) }
                var offset by remember { mutableStateOf(Offset.Zero) }
                val animScale by animateFloatAsState(scale, spring(dampingRatio = 0.8f), label = "z")
                // Leaving a page resets its zoom.
                LaunchedEffect(pager.settledPage) {
                    if (pager.settledPage != page) { scale = 1f; offset = Offset.Zero }
                    if (pager.settledPage == page) zoomed = scale > 1.01f
                }
                AsyncImage(
                    model = ImageStore.model(images[page]),
                    contentDescription = "Photo ${page + 1} of ${images.size}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(page) {
                            detectTapGestures(
                                onTap = { chrome = !chrome },
                                onDoubleTap = {
                                    haptics.click()
                                    if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f
                                    zoomed = scale > 1f
                                },
                            )
                        }
                        // Only claims what it needs: pinches, pans while zoomed, and vertical drags
                        // (to close). Plain horizontal swipes are left for the pager.
                        .pointerInput(page) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                var decided = false
                                var vertical = false
                                var total = Offset.Zero
                                do {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    if (pressed.size >= 2 || scale > 1.01f) {
                                        val zoom = event.calculateZoom()
                                        val pan = event.calculatePan()
                                        scale = (scale * zoom).coerceIn(1f, 5f)
                                        val maxX = size.width * (scale - 1f) / 2f
                                        val maxY = size.height * (scale - 1f) / 2f
                                        offset = if (scale > 1f) Offset(
                                            (offset.x + pan.x).coerceIn(-maxX, maxX),
                                            (offset.y + pan.y).coerceIn(-maxY, maxY),
                                        ) else Offset.Zero
                                        zoomed = scale > 1.01f
                                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                                    } else if (pressed.size == 1) {
                                        val change = pressed[0]
                                        val delta = change.positionChange()
                                        if (!decided) {
                                            total += delta
                                            if (total.getDistance() > viewConfiguration.touchSlop) {
                                                decided = true
                                                vertical = abs(total.y) > abs(total.x) * 1.3f
                                            }
                                        }
                                        if (decided && vertical) {
                                            dragY += delta.y
                                            change.consume()
                                        }
                                    }
                                } while (event.changes.any { it.pressed })
                                if (vertical) {
                                    if (abs(dragY) > 280f) { haptics.gestureEnd(); onDismiss() } else dragY = 0f
                                }
                            }
                        }
                        .graphicsLayer {
                            scaleX = animScale; scaleY = animScale
                            translationX = offset.x
                            translationY = offset.y + dragY
                            if (animScale == 1f) {
                                val shrink = 1f - (abs(dragY) / 3000f)
                                scaleX = shrink; scaleY = shrink
                            }
                        },
                )
            }

            val current = images.getOrNull(pager.currentPage)

            // Top bar
            AnimatedVisibility(
                chrome && dragY == 0f,
                enter = fadeIn() + slideInVertically { -it },
                exit = fadeOut() + slideOutVertically { -it },
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent)))
                        .statusBarsPadding()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Color.White.copy(alpha = 0.16f), contentColor = Color.White)
                    FilledTonalIconButton(onClick = { haptics.click(); onDismiss() }, colors = colors) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Close") }
                    Text(
                        "${pager.currentPage + 1} of ${images.size}",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f).padding(start = 12.dp),
                    )
                    if (current != null) {
                        FilledTonalIconButton(onClick = {
                            haptics.click()
                            val uri = runCatching { ImageStore.shareUri(context, current) }.getOrNull() ?: return@FilledTonalIconButton
                            context.startActivity(Intent.createChooser(ImageStore.shareIntent(listOf(uri)), "Share photo"))
                        }, colors = colors) { Icon(Icons.Rounded.Share, "Share") }
                        Box {
                            FilledTonalIconButton(onClick = { haptics.click(); menu = true }, colors = colors) { Icon(Icons.Rounded.MoreVert, "More") }
                            DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(20.dp)) {
                                val i = pager.currentPage
                                if (i > 0) {
                                    DropdownMenuItem(text = { Text("Make cover photo") }, leadingIcon = { Icon(Icons.Rounded.Star, null) }, onClick = {
                                        menu = false; haptics.confirm(); onMakeCover(current); scope.launch { pager.animateScrollToPage(0) }
                                    })
                                    DropdownMenuItem(text = { Text("Move earlier") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.ArrowBack, null) }, onClick = {
                                        menu = false; haptics.tick(); onMove(current, -1); scope.launch { pager.animateScrollToPage(i - 1) }
                                    })
                                }
                                if (i < images.lastIndex) {
                                    DropdownMenuItem(text = { Text("Move later") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.ArrowForward, null) }, onClick = {
                                        menu = false; haptics.tick(); onMove(current, 1); scope.launch { pager.animateScrollToPage(i + 1) }
                                    })
                                }
                                DropdownMenuItem(text = { Text("Remove photo") }, leadingIcon = { Icon(Icons.Rounded.Delete, null) }, onClick = {
                                    menu = false; haptics.reject(); onDelete(current)
                                })
                            }
                        }
                    }
                }
            }

            // Thumbnail strip
            if (images.size > 1) {
                AnimatedVisibility(
                    chrome && dragY == 0f && !zoomed,
                    enter = fadeIn() + slideInVertically { it },
                    exit = fadeOut() + slideOutVertically { it },
                    modifier = Modifier.align(Alignment.BottomCenter),
                ) {
                    val strip = rememberLazyListState()
                    LaunchedEffect(pager.currentPage) { strip.animateScrollToItem((pager.currentPage - 2).coerceAtLeast(0)) }
                    LazyRow(
                        state = strip,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f))))
                            .navigationBarsPadding()
                            .padding(vertical = 16.dp),
                    ) {
                        itemsIndexed(images, key = { _, n -> n }) { i, name ->
                            val selected = i == pager.currentPage
                            val size by animateDpAsState(if (selected) 60.dp else 48.dp, spring(dampingRatio = 0.6f), label = "thumb")
                            AsyncImage(
                                model = ImageStore.model(name),
                                contentDescription = "Go to photo ${i + 1}",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .animateItem()
                                    .size(size)
                                    .clip(RoundedCornerShape(if (selected) 18.dp else 12.dp))
                                    .border(if (selected) 2.dp else 0.dp, Color.White, RoundedCornerShape(if (selected) 18.dp else 12.dp))
                                    .graphicsLayer { alpha = if (selected) 1f else 0.6f }
                                    .clickable { haptics.tick(); scope.launch { pager.animateScrollToPage(i) } },
                            )
                        }
                    }
                }
            }
        }
    }
}
