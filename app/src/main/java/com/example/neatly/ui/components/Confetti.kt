package com.example.neatly.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.graphics.shapes.toPath
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private class Particle(
    val angle: Float,
    val speed: Float,
    val spin: Float,
    val size: Float,
    val shape: Int,
    val color: Int,
    val delay: Float,
)

/**
 * A celebratory burst of little Material shapes. Every time [trigger] changes (and is > 0)
 * a fresh burst plays from [origin] (fractions of the canvas size).
 */
@Composable
fun ConfettiBurst(trigger: Int, modifier: Modifier = Modifier, origin: Offset = Offset(0.5f, 0.35f)) {
    val scheme = MaterialTheme.colorScheme
    val colors = remember(scheme) {
        listOf(scheme.primary, scheme.tertiary, scheme.secondary, scheme.primaryContainer, scheme.tertiaryContainer, Color(0xFFFFC857))
    }
    val paths = remember {
        listOf(
            MaterialShapes.Sunny, MaterialShapes.Cookie4Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Heart,
            MaterialShapes.Flower, MaterialShapes.Pill, MaterialShapes.Triangle, MaterialShapes.Gem, MaterialShapes.Circle,
        ).map { it.toPath().asComposePath() }
    }
    val progress = remember { Animatable(1f) }
    val particles = remember(trigger) {
        val r = Random(trigger)
        List(42) {
            Particle(
                angle = (r.nextFloat() * 300f - 240f) * (Math.PI.toFloat() / 180f),
                speed = 0.45f + r.nextFloat() * 0.75f,
                spin = r.nextFloat() * 720f - 360f,
                size = 9f + r.nextFloat() * 14f,
                shape = r.nextInt(paths.size),
                color = r.nextInt(colors.size),
                delay = r.nextFloat() * 0.12f,
            )
        }
    }
    LaunchedEffect(trigger) {
        if (trigger > 0) {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(1600, easing = LinearEasing))
        }
    }
    Canvas(modifier) {
        val t0 = progress.value
        if (t0 >= 1f) return@Canvas
        val cx = size.width * origin.x
        val cy = size.height * origin.y
        val reach = size.minDimension * 0.7f
        particles.forEach { p ->
            val t = ((t0 - p.delay) / (1f - p.delay)).coerceIn(0f, 1f)
            if (t <= 0f) return@forEach
            // Fast start, drag, then gravity takes over.
            val travel = (1f - (1f - t) * (1f - t)) * p.speed * reach
            val x = cx + cos(p.angle) * travel
            val y = cy + sin(p.angle) * travel + t * t * size.height * 0.45f
            val alpha = if (t < 0.75f) 1f else (1f - t) / 0.25f
            val s = p.size.dp2px(density)
            translate(x - s / 2, y - s / 2) {
                rotate(p.spin * t, pivot = Offset(s / 2, s / 2)) {
                    scale(s, s, pivot = Offset.Zero) {
                        drawPath(paths[p.shape], colors[p.color].copy(alpha = alpha))
                    }
                }
            }
        }
    }
}

private fun Float.dp2px(density: Float) = this * density
