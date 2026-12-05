package com.example.neatly.ui.components

import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.mimeTypes
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

/**
 * Accepts images and text dragged in from other apps (split screen, desktop windows, Chromebooks…).
 * [onHover] lets the screen show a drop zone while something is being dragged over it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.noteDropTarget(onHover: (Boolean) -> Unit, onDrop: (images: List<Uri>, text: String?) -> Unit): Modifier {
    val activity = LocalActivity.current
    val hover by rememberUpdatedState(onHover)
    val drop by rememberUpdatedState(onDrop)
    val target = remember(activity) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) = hover(true)
            override fun onExited(event: DragAndDropEvent) = hover(false)
            override fun onEnded(event: DragAndDropEvent) = hover(false)
            override fun onDrop(event: DragAndDropEvent): Boolean {
                hover(false)
                val dragEvent = event.toAndroidDragEvent()
                activity?.requestDragAndDropPermissions(dragEvent)
                val clip = dragEvent.clipData ?: return false
                val resolver = activity?.contentResolver
                val images = mutableListOf<Uri>()
                val texts = mutableListOf<String>()
                for (i in 0 until clip.itemCount) {
                    val item = clip.getItemAt(i)
                    val uri = item.uri
                    val type = uri?.let { resolver?.getType(it) } ?: clip.description.getMimeType(0)
                    when {
                        uri != null && type?.startsWith("image/") == true -> images += uri
                        !item.text.isNullOrBlank() -> texts += item.text.toString()
                    }
                }
                if (images.isEmpty() && texts.isEmpty()) return false
                drop(images, texts.joinToString("\n").ifBlank { null })
                return true
            }
        }
    }
    return dragAndDropTarget(
        shouldStartDragAndDrop = { e -> e.mimeTypes().any { it.startsWith("image/") || it.startsWith("text/") } },
        target = target,
    )
}

/** The glowing drop zone shown while something hovers over a drop target. */
@Composable
fun DropOverlay(visible: Boolean, text: String) {
    AnimatedVisibility(visible, enter = fadeIn() + scaleIn(initialScale = 0.96f), exit = fadeOut() + scaleOut(targetScale = 0.96f)) {
        Box(
            Modifier
                .fillMaxSize()
                .padding(12.dp)
                .clip(RoundedCornerShape(40.dp))
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f))
                .border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(40.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                val shape = MaterialShapes.Cookie12Sided.toShape()
                AnimatedVisibility(visible, enter = scaleIn(spring(dampingRatio = Spring.DampingRatioHighBouncy))) {
                    Box(
                        Modifier.size(120.dp).clip(shape).background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.AddPhotoAlternate, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(48.dp))
                    }
                }
                Spacer(Modifier.height(20.dp))
                Text(text, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
    }
}
