package com.example.neatly.ui.editor

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.StickyNote2
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import com.example.neatly.data.ImageStore
import com.example.neatly.data.Label
import com.example.neatly.data.Note
import com.example.neatly.data.RichText
import com.example.neatly.data.groups
import com.example.neatly.ui.components.dueLabel
import com.example.neatly.ui.components.rememberHaptics
import com.example.neatly.ui.components.richColors
import com.example.neatly.ui.theme.BricolageTitle
import com.example.neatly.ui.theme.noteContainerColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Short enough to look good as a picture? Long notes are better shared as text. */
fun Note.fitsInImage(): Boolean {
    if (isSealedShut || isBlank) return false
    return if (isChecklist) items.count { it.text.isNotBlank() } in 1..25
    else RichText.strip(content).let { it.length <= 1_200 && it.lines().size <= 40 }
}

private enum class CardStyle(val label: String) { Gradient("Backdrop"), Plain("Card only") }

/**
 * A preview of the note as a nicely laid-out card, which is then captured and shared as a PNG.
 * The picture is drawn on the device and only leaves it if you share it.
 */
@Composable
fun ShareImageSheet(note: Note, labels: Map<Long, Label>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val layer = rememberGraphicsLayer()
    var style by remember { mutableStateOf(CardStyle.Gradient) }
    var showDate by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("Share as image", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(horizontal = 24.dp))
            Spacer(Modifier.height(12.dp))
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Everything inside this box is recorded into [layer] and becomes the image.
                Box(
                    Modifier
                        .padding(horizontal = 16.dp)
                        .widthIn(max = 420.dp)
                        .fillMaxWidth()
                        .drawWithContent {
                            layer.record { this@drawWithContent.drawContent() }
                            drawLayer(layer)
                        }
                ) {
                    ShareCard(note, labels, style == CardStyle.Gradient, showDate)
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                CardStyle.entries.forEachIndexed { i, s ->
                    ToggleButton(
                        checked = style == s,
                        onCheckedChange = { haptics.tick(); style = s },
                        shapes = if (i == 0) ButtonGroupDefaults.connectedLeadingButtonShapes() else ButtonGroupDefaults.connectedTrailingButtonShapes(),
                    ) { Text(s.label) }
                }
                Spacer(Modifier.width(8.dp))
                FilterChip(
                    selected = showDate,
                    onClick = { haptics.tick(); showDate = !showDate },
                    label = { Text("Date") },
                    leadingIcon = if (showDate) ({ Icon(Icons.Rounded.Check, null, Modifier.size(18.dp)) }) else null,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    if (busy) return@Button
                    busy = true
                    haptics.confirm()
                    scope.launch {
                        val ok = runCatching {
                            val bitmap = layer.toImageBitmap().asAndroidBitmap()
                            shareBitmap(context, bitmap, note.title)
                        }.isSuccess
                        busy = false
                        if (ok) onDismiss()
                    }
                },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.padding(horizontal = 24.dp).fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Icon(Icons.Rounded.Share, null)
                Spacer(Modifier.width(8.dp))
                Text("Share image")
            }
        }
    }
}

@Composable
private fun ShareCard(note: Note, labels: Map<Long, Label>, backdrop: Boolean, showDate: Boolean) {
    val rich = richColors()
    val cardColor = noteContainerColor(note.colorKey)
    val scheme = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (backdrop) scheme.primaryContainer else Color.Transparent, label = "bg")
    val bg2 by animateColorAsState(if (backdrop) scheme.tertiaryContainer else Color.Transparent, label = "bg2")
    val outerPad = if (backdrop) 28.dp else 0.dp

    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(if (backdrop) 36.dp else 28.dp))
            .background(Brush.linearGradient(listOf(bg, bg2)))
            .padding(outerPad)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(cardColor)
        ) {
            note.images.firstOrNull()?.let { name ->
                val ratio = (com.example.neatly.ui.components.ImageRatios.get(name) ?: 4f / 3f).coerceIn(0.8f, 2.4f)
                AsyncImage(
                    ImageStore.model(name), null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().padding(8.dp).aspectRatio(ratio).clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 10.dp, bottomEnd = 10.dp)),
                )
            }
            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = if (note.images.isEmpty()) 24.dp else 12.dp, bottom = 20.dp)) {
                if (note.title.isNotBlank()) {
                    Text(note.title.trim(), style = MaterialTheme.typography.headlineSmall.copy(fontFamily = BricolageTitle), color = scheme.onSurface)
                    Spacer(Modifier.height(10.dp))
                }
                if (note.isChecklist) {
                    val items = note.items.filter { it.text.isNotBlank() }
                    val groups = items.groups()
                    (groups.filterNot { it.root.checked } + groups.filter { it.root.checked }).flatMap { it.all }.forEach { item ->
                        Row(Modifier.padding(start = if (item.indent > 0) 26.dp else 0.dp, top = 3.dp, bottom = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (item.checked) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank, null,
                                tint = if (item.checked) scheme.primary else scheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                item.text,
                                style = MaterialTheme.typography.bodyLarge,
                                color = scheme.onSurface.copy(alpha = if (item.checked) 0.5f else 0.92f),
                                textDecoration = if (item.checked) TextDecoration.LineThrough else null,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            item.due?.takeIf { !item.checked }?.let {
                                Text(dueLabel(it), style = MaterialTheme.typography.labelMedium, color = scheme.tertiary, modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                } else if (note.content.isNotBlank()) {
                    val rendered = remember(note.content, rich) { RichText.render(note.content.trim(), rich, BricolageTitle) }
                    Text(rendered, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface.copy(alpha = 0.9f))
                }

                val noteLabels = note.labelIds.mapNotNull { labels[it] }
                if (noteLabels.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        noteLabels.forEach {
                            Surface(shape = RoundedCornerShape(50), color = scheme.surface.copy(alpha = 0.55f)) {
                                Text(it.name, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val shape = MaterialShapes.Cookie6Sided.toShape()
                    Box(Modifier.size(24.dp).clip(shape).background(scheme.primary), contentAlignment = Alignment.Center) {
                        Icon(androidx.compose.ui.res.painterResource(com.example.neatly.R.drawable.ic_brand_mark), null, tint = scheme.onPrimary, modifier = Modifier.size(13.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("Neatly", style = MaterialTheme.typography.labelLarge.copy(fontFamily = BricolageTitle), color = scheme.primary)
                    Spacer(Modifier.weight(1f))
                    if (showDate) Text(
                        remember(note.updatedAt) { SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(note.updatedAt)) },
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Saves the picture as a short-lived file (cleaned up within an hour) and opens the share sheet. */
private suspend fun shareBitmap(context: Context, bitmap: Bitmap, title: String) {
    val file = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        File(dir, "neatly-note-${System.currentTimeMillis()}.png").also { f ->
            f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = ImageStore.shareIntent(listOf(uri), "image/png")
    if (title.isNotBlank()) send.putExtra(Intent.EXTRA_SUBJECT, title)
    context.startActivity(Intent.createChooser(send, "Share image").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
}
