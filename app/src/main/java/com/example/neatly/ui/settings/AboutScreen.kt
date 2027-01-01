package com.example.neatly.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.StickyNote2
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.toPath
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.neatly.data.RichText
import com.example.neatly.ui.NeatlyViewModel
import com.example.neatly.ui.components.rememberHaptics
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AboutScreen(vm: NeatlyViewModel) {
    val haptics = rememberHaptics()
    val all by vm.allNotes.collectAsStateWithLifecycle()
    val labels by vm.labels.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val stats = remember(all) {
        val notes = all.orEmpty().filter { !it.isTrashed }
        Stats(
            notes = notes.size,
            words = notes.sumOf { n ->
                val text = if (n.isChecklist) n.items.joinToString(" ") { it.text } else RichText.strip(n.content)
                (n.title + " " + text).split(Regex("\\s+")).count { it.isNotBlank() }
            },
            ticked = notes.sumOf { n -> n.items.count { it.checked } },
            photos = notes.sumOf { it.images.size },
            since = notes.minOfOrNull { it.createdAt },
        )
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                windowInsets = com.example.neatly.ui.components.readableBarInsets(),
                title = { Text("About") },
                navigationIcon = { IconButton(onClick = { haptics.click(); vm.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        val side = 16.dp + com.example.neatly.ui.components.readableInset()
        LazyColumn(
            contentPadding = PaddingValues(start = side, end = side, top = padding.calculateTopPadding(), bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    var taps by remember { mutableIntStateOf(0) }
                    MorphingLogo(Modifier.size(148.dp).clickable(interactionSource = null, indication = null) { taps++; haptics.confirm() }, spinBoost = taps)
                    Spacer(Modifier.height(18.dp))
                    Text("Neatly", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
                    Text("Version 1.0 · Your thoughts, tidied", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            item {
                Text("Your Neatly in numbers", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 8.dp, top = 8.dp))
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    StatTile("${stats.notes}", if (stats.notes == 1) "Note" else "Notes", MaterialShapes.Cookie9Sided, Modifier.weight(1f).fillMaxHeight(),
                        MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                    StatTile(compact(stats.words), "Words written", MaterialShapes.Clover4Leaf, Modifier.weight(1f).fillMaxHeight(),
                        MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    StatTile("${stats.ticked}", "Tasks ticked off", MaterialShapes.Sunny, Modifier.weight(1f).fillMaxHeight(),
                        MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                    StatTile("${stats.photos}", if (stats.photos == 1) "Photo" else "Photos", MaterialShapes.Flower, Modifier.weight(1f).fillMaxHeight(),
                        MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurface)
                    StatTile("${labels.size}", if (labels.size == 1) "Label" else "Labels", MaterialShapes.Pentagon, Modifier.weight(1f).fillMaxHeight(),
                        MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurface)
                }
            }
            stats.since?.let { since ->
                item {
                    Text(
                        "Writing with Neatly since " + SimpleDateFormat("d MMMM yyyy", Locale.getDefault()).format(Date(since)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            item { Spacer(Modifier.height(4.dp)) }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    InfoCard(Icons.Rounded.Lock, "Private by design",
                        "Every note, photo and label is encrypted, and stays on this device unless you turn on sync. Locked notes need your fingerprint, face or screen lock. No tracking, and no account needed. Neatly only goes online for link previews, which you can switch off, and to sync if you sign in with Google.", first = true)
                    InfoCard(Icons.Rounded.Gesture, "Tips",
                        "Swipe cards to archive or delete (change it in Settings). Long-press to select several. " +
                            "Drag photos in from other apps, or add the Neatly tile to Quick Settings to jot a note from anywhere.")
                    InfoCard(Icons.Rounded.Palette, "Design",
                        "Built with Material 3 Expressive and Jetpack Compose. Type set in Bricolage Grotesque and Figtree, both under the SIL Open Font License.")
                    InfoCard(Icons.Rounded.Code, "Open source libraries",
                        "AndroidX (Compose, Room, Lifecycle, Activity, Core) · Material Components for Compose · Coil for images.", last = true)
                }
            }
            item {
                Text(
                    "Made with care for people who like their thoughts tidy.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
            }
        }
    }
}

private data class Stats(val notes: Int, val words: Int, val ticked: Int, val photos: Int, val since: Long?)

private fun compact(n: Int) = when {
    n >= 1_000_000 -> String.format(Locale.getDefault(), "%.1fM", n / 1_000_000f)
    n >= 10_000 -> "${n / 1000}k"
    n >= 1_000 -> String.format(Locale.getDefault(), "%.1fk", n / 1000f)
    else -> "$n"
}

/** The logo endlessly morphs between expressive shapes; tapping it gives it a spin. */
@Composable
private fun MorphingLogo(modifier: Modifier, spinBoost: Int) {
    val shapes = remember {
        listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Sunny, MaterialShapes.Clover4Leaf, MaterialShapes.Flower, MaterialShapes.SoftBurst, MaterialShapes.Cookie6Sided)
    }
    val morphs = remember { shapes.indices.map { i -> Morph(shapes[i], shapes[(i + 1) % shapes.size]) } }
    val transition = rememberInfiniteTransition(label = "logo")
    val phase by transition.animateFloat(
        0f, shapes.size.toFloat(),
        infiniteRepeatable(tween(shapes.size * 2400, easing = LinearEasing)),
        label = "phase",
    )
    val spin by animateFloatAsState(spinBoost * 360f, spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessLow), label = "spin")
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val path = remember { android.graphics.Path() }
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val idx = phase.toInt() % morphs.size
            // Hold on each shape for a moment, then morph with an ease.
            val local = phase - phase.toInt()
            val p = FastOutSlowInEasing.transform(((local - 0.45f) / 0.55f).coerceIn(0f, 1f))
            path.rewind()
            morphs[idx].toPath(p, path)
            val composePath: Path = path.asComposePath()
            rotate(phase * 30f + spin, pivot = center) {
                scale(size.minDimension, size.minDimension, pivot = Offset.Zero) {
                    drawPath(composePath, primary)
                }
            }
        }
        Icon(androidx.compose.ui.res.painterResource(com.example.neatly.R.drawable.ic_brand_mark), null, tint = onPrimary, modifier = Modifier.size(52.dp))
    }
}

@Composable
private fun StatTile(value: String, label: String, shape: androidx.graphics.shapes.RoundedPolygon, modifier: Modifier, container: androidx.compose.ui.graphics.Color, content: androidx.compose.ui.graphics.Color) {
    val blob = shape.toShape()
    Box(modifier.clip(RoundedCornerShape(28.dp)).background(container)) {
        Box(
            Modifier.align(Alignment.TopEnd).offset(x = 22.dp, y = (-22).dp).size(72.dp).clip(blob).background(content.copy(alpha = 0.1f))
        )
        Column(Modifier.padding(16.dp)) {
            Text(value, style = MaterialTheme.typography.headlineLarge, color = content)
            Text(label, style = MaterialTheme.typography.labelLarge, color = content)
        }
    }
}

@Composable
private fun InfoCard(icon: ImageVector, title: String, body: String, first: Boolean = false, last: Boolean = false) {
    val big = 28.dp; val small = 6.dp
    Surface(
        shape = RoundedCornerShape(
            topStart = if (first) big else small, topEnd = if (first) big else small,
            bottomStart = if (last) big else small, bottomEnd = if (last) big else small,
        ),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(18.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(16.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
