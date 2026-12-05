package com.example.neatly.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.graphics.shapes.RoundedPolygon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Friendly empty state: a slowly spinning expressive shape with an icon on top. */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    polygon: RoundedPolygon = MaterialShapes.Cookie9Sided,
) {
    val transition = rememberInfiniteTransition(label = "empty")
    val rotation by transition.animateFloat(
        0f, 360f, infiniteRepeatable(tween(24_000, easing = LinearEasing)), label = "rot",
    )
    val bob by transition.animateFloat(
        -6f, 6f, infiniteRepeatable(tween(2_200), RepeatMode.Reverse), label = "bob",
    )
    val shape = polygon.toShape()
    // Shrinks to fit when there's little room (a keyboard, a landscape phone) and scrolls if it must.
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    val roomy = maxHeight == Dp.Infinity || maxHeight >= 440.dp
    val tight = maxHeight != Dp.Infinity && maxHeight < 240.dp
    val art = if (roomy) 168.dp else 96.dp
    Column(
        Modifier.fillMaxWidth()
            // Only scroll itself when it has a bounded height (it may sit inside another scroller).
            .then(if (maxHeight != Dp.Infinity) Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()) else Modifier)
            .padding(horizontal = 40.dp, vertical = if (roomy) 48.dp else 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (!tight) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.graphicsLayer { translationY = bob }) {
                Box(
                    Modifier
                        .size(art)
                        .graphicsLayer { rotationZ = rotation }
                        .clip(shape)
                        .background(MaterialTheme.colorScheme.primaryContainer)
                )
                Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(art * 0.38f))
            }
            Spacer(Modifier.height(if (roomy) 28.dp else 16.dp))
        }
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
    }
}
