package com.example.neatly.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.delay
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.foundation.layout.Box
import com.example.neatly.data.SwipeAction
import com.example.neatly.ui.Section
import kotlinx.coroutines.launch

/** What a swipe will actually do, given the section it happens in. */
private data class SwipeVisual(val label: String, val icon: ImageVector, val removes: Boolean)

private fun visualFor(action: SwipeAction, section: Section, pinned: Boolean): SwipeVisual = when (section) {
    Section.Trash ->
        if (action == SwipeAction.Trash) SwipeVisual("Delete forever", Icons.Rounded.DeleteForever, true)
        else SwipeVisual("Restore", Icons.Rounded.RestoreFromTrash, true)
    Section.Archive -> when (action) {
        SwipeAction.Archive -> SwipeVisual("Unarchive", Icons.Rounded.Unarchive, true)
        SwipeAction.Trash -> SwipeVisual("Trash", Icons.Rounded.Delete, true)
        SwipeAction.Pin -> SwipeVisual("Pin", Icons.Rounded.PushPin, true)
        SwipeAction.None -> SwipeVisual("", Icons.Rounded.Block, false)
    }
    else -> when (action) {
        SwipeAction.Archive -> SwipeVisual("Archive", Icons.Rounded.Archive, true)
        SwipeAction.Trash -> SwipeVisual("Trash", Icons.Rounded.Delete, true)
        SwipeAction.Pin -> SwipeVisual(if (pinned) "Unpin" else "Pin", Icons.Rounded.PushPin, false)
        SwipeAction.None -> SwipeVisual("", Icons.Rounded.Block, false)
    }
}

@Composable
fun SwipeableNote(
    section: Section,
    pinned: Boolean,
    swipeRight: SwipeAction,
    swipeLeft: SwipeAction,
    enabled: Boolean,
    onSwipe: (SwipeAction) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    // Deliberately *not* saveable: the grid keeps saved state per note key, so a saveable state
    // would bring an undone note back still swiped off-screen (invisible).
    val state = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled) { it * 0.38f } }
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val right = visualFor(swipeRight, section, pinned)
    val left = visualFor(swipeLeft, section, pinned)

    // Buzz once when the swipe crosses the commit threshold, so it feels physical.
    LaunchedEffect(state.targetValue) {
        if (state.targetValue != SwipeToDismissBoxValue.Settled) haptics.threshold()
    }

    // While a card is being dragged it lifts above its neighbours: drawn on top, with a shadow
    // and a slight tilt that follows your finger.
    val lifted = state.dismissDirection != SwipeToDismissBoxValue.Settled
    val lift by animateFloatAsState(if (lifted) 1f else 0f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium), label = "lift")

    LaunchedEffect(lifted) { if (!lifted && state.currentValue == SwipeToDismissBoxValue.Settled) haptics.gestureEnd() }

    // A stable callback: SwipeToDismissBox re-runs it whenever the lambda instance changes, which
    // would repeat the action (e.g. pin, then unpin) while the card springs back.
    val latest by rememberUpdatedState(Triple(swipeRight to swipeLeft, right to left, onSwipe))
    val dismissHandler: (SwipeToDismissBoxValue) -> Unit = remember(state) {
        { value ->
            val (actions, visuals, swipe) = latest
            val action = if (value == SwipeToDismissBoxValue.StartToEnd) actions.first else actions.second
            val visual = if (value == SwipeToDismissBoxValue.StartToEnd) visuals.first else visuals.second
            swipe(action)
            // Non-destructive swipes (like pin) spring back right away. Removed notes also reset
            // after their exit animation, in case the list keeps them (e.g. a quick undo).
            scope.launch {
                if (visual.removes) delay(700)
                state.reset()
            }
        }
    }

    SwipeToDismissBox(
        state = state,
        modifier = modifier.zIndex(if (lifted || lift > 0.01f) 10f else 0f),
        enableDismissFromStartToEnd = enabled && swipeRight != SwipeAction.None,
        enableDismissFromEndToStart = enabled && swipeLeft != SwipeAction.None,
        onDismiss = dismissHandler,
        backgroundContent = {
            val direction = state.dismissDirection
            // Nothing to show (or set up) until a card is actually being swiped.
            if (direction == SwipeToDismissBoxValue.Settled) return@SwipeToDismissBox
            val armed = state.targetValue != SwipeToDismissBoxValue.Settled
            val action = if (direction == SwipeToDismissBoxValue.StartToEnd) swipeRight else swipeLeft
            val visual = if (direction == SwipeToDismissBoxValue.StartToEnd) right else left
            val destructive = action == SwipeAction.Trash
            val scheme = MaterialTheme.colorScheme
            val bg by animateColorAsState(
                when {
                    direction == SwipeToDismissBoxValue.Settled -> Color.Transparent
                    !armed -> scheme.surfaceContainerHighest
                    destructive -> scheme.error
                    action == SwipeAction.Pin -> scheme.tertiary
                    else -> scheme.primary
                },
                label = "swipeBg",
            )
            val fg by animateColorAsState(
                when {
                    !armed -> scheme.onSurfaceVariant
                    destructive -> scheme.onError
                    action == SwipeAction.Pin -> scheme.onTertiary
                    else -> scheme.onPrimary
                },
                label = "swipeFg",
            )
            val iconScale by animateFloatAsState(
                if (armed) 1.25f else 0.85f,
                spring(dampingRatio = Spring.DampingRatioHighBouncy, stiffness = Spring.StiffnessMedium),
                label = "iconScale",
            )
            Row(
                Modifier
                    .fillMaxSize()
                    .clip(CardShape)
                    .background(bg)
                    .padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (direction == SwipeToDismissBoxValue.EndToStart) Arrangement.End else Arrangement.Start,
            ) {
                if (direction != SwipeToDismissBoxValue.Settled) {
                    if (direction == SwipeToDismissBoxValue.EndToStart) {
                        Text(visual.label, color = fg, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 10.dp))
                    }
                    Icon(
                        visual.icon, null, tint = fg,
                        modifier = Modifier.graphicsLayer {
                            scaleX = iconScale; scaleY = iconScale
                            rotationZ = if (armed) 0f else if (direction == SwipeToDismissBoxValue.StartToEnd) -15f else 15f
                        },
                    )
                    if (direction == SwipeToDismissBoxValue.StartToEnd) {
                        Text(visual.label, color = fg, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 10.dp))
                    }
                }
            }
        },
    ) {
        Box(
            Modifier.graphicsLayer {
                val offset = runCatching { state.requireOffset() }.getOrDefault(0f)
                val frac = (offset / size.width.coerceAtLeast(1f)).coerceIn(-1f, 1f)
                rotationZ = frac * 6f
                val sc = 1f + 0.03f * lift
                scaleX = sc; scaleY = sc
                shadowElevation = 14.dp.toPx() * lift
                shape = CardShape
                clip = false
                ambientShadowColor = androidx.compose.ui.graphics.Color.Black
                spotShadowColor = androidx.compose.ui.graphics.Color.Black
            }
        ) { content() }
    }
}
