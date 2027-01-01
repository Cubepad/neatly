package com.example.neatly.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.example.neatly.data.ImageStore
import com.example.neatly.data.Label
import com.example.neatly.data.ChecklistItem
import com.example.neatly.data.Note
import com.example.neatly.data.NotesRepository
import com.example.neatly.data.ReminderRepeat
import com.example.neatly.data.RichColors
import com.example.neatly.data.RichText
import com.example.neatly.data.groups
import com.example.neatly.ui.theme.BricolageTitle
import com.example.neatly.ui.theme.noteContainerColor
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

val CardShape = RoundedCornerShape(28.dp)

@Composable
fun richColors(): RichColors {
    val s = MaterialTheme.colorScheme
    return remember(s) {
        RichColors(
            marker = s.onSurfaceVariant.copy(alpha = 0.35f),
            highlight = s.tertiaryContainer,
            quote = s.onSurfaceVariant,
            code = s.onSurface.copy(alpha = 0.08f),
            link = s.primary,
        )
    }
}

/** Adds a search highlight on top of already-styled text. */
fun AnnotatedString.withHighlight(query: String, color: Color): AnnotatedString {
    val q = query.trim()
    if (q.isEmpty()) return this
    val base = this
    return buildAnnotatedString {
        append(base)
        var i = base.text.indexOf(q, ignoreCase = true)
        while (i >= 0) {
            addStyle(SpanStyle(background = color, fontWeight = FontWeight.Bold), i, i + q.length)
            i = base.text.indexOf(q, i + q.length, ignoreCase = true)
        }
    }
}

/**
 * The short entrance the first screenful of notes makes when the app opens. Notes you scroll to
 * later are simply there: making each one wait and fade in made scrolling feel slow.
 */
class Entrance {
    private var openedAt = 0L
    private val seen = mutableSetOf<Any>()

    fun plays(key: Any): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        if (openedAt == 0L) openedAt = now
        return now - openedAt < 400 && seen.add(key)
    }
}

/** Notes fade and float up into place when the app opens. */
@Composable
fun Modifier.enterAnimation(key: Any, index: Int, entrance: Entrance): Modifier {
    val first = remember(key) { entrance.plays(key) }
    if (!first) return this
    val progress = remember(key) { Animatable(0f) }
    LaunchedEffect(key) {
        if (progress.value == 0f) {
            delay(index.coerceAtMost(6) * 20L)
            progress.animateTo(1f, spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMedium))
        }
    }
    return graphicsLayer {
        val p = progress.value
        alpha = p.coerceIn(0f, 1f)
        translationY = (1f - p) * 24.dp.toPx()
        val sc = 0.92f + 0.08f * p
        scaleX = sc; scaleY = sc
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NoteCard(
    note: Note,
    labels: Map<Long, Label>,
    query: String,
    selected: Boolean,
    selectionMode: Boolean,
    previewLines: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    /** The note that's open in the side pane. */
    highlighted: Boolean = false,
) {
    val container by animateColorAsState(noteContainerColor(note.colorKey), label = "card")
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        when { selected -> 0.93f; pressed -> 0.97f; else -> 1f },
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "scale",
    )
    // The corners stay put while selecting: rounder corners would crop photos and look off.
    val shape = remember { RoundedCornerShape(28.dp) }
    val borderWidth by animateDpAsState(if (selected) 3.dp else if (highlighted) 2.dp else 0.dp, label = "border")
    val highlightColor = MaterialTheme.colorScheme.tertiaryContainer
    val primary = MaterialTheme.colorScheme.primary
    val rich = richColors()
    val context = LocalContext.current

    Box(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .noteSharedBounds(note.id, shape)
            .clip(shape)
            .background(container)
            .then(if (borderWidth > 0.dp) Modifier.border(borderWidth, primary, shape) else Modifier)
            .combinedClickable(interactionSource = interaction, indication = androidx.compose.foundation.LocalIndication.current, onClick = onClick, onLongClick = onLongClick)
    ) {
        val page = rememberPage(note)
        // With nothing to write under it, the photo fills the card, with the same edge all round.
        val photoOnly = note.images.isNotEmpty() && !note.isSealedShut && note.title.isBlank() && note.content.isBlank() &&
            note.items.none { it.text.isNotBlank() } && (compact || !hasMeta(note, labels))
        Column(Modifier.scaledInFlight().fillMaxWidth()) {
            note.images.firstOrNull()?.takeIf { !note.isSealedShut }?.let { name ->
                Box {
                    // Width ÷ height of the photo, remembered once it has loaded so cards don't jump
                    // while scrolling. Very tall or very wide photos are trimmed a little to keep the
                    // grid tidy.
                    val known = ImageRatios.get(name)
                    val ratio = (known ?: 4f / 3f).coerceIn(if (compact) 1.6f else if (photoOnly) 0.62f else 0.8f, 2.4f)
                    NotePhoto(
                        name, null, ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(6.dp)
                            .aspectRatio(ratio)
                            .animateContentSize()
                            .clip(if (photoOnly) RoundedCornerShape(22.dp) else RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 10.dp, bottomEnd = 10.dp)),
                    )
                    if (photoOnly && note.isPinned) {
                        Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.55f), contentColor = Color.White, modifier = Modifier.align(Alignment.TopStart).padding(14.dp)) {
                            Icon(Icons.Rounded.PushPin, "Pinned", Modifier.padding(6.dp).size(14.dp).graphicsLayer { rotationZ = 35f })
                        }
                    }
                    if (note.images.size > 1) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = Color.Black.copy(alpha = 0.55f),
                            contentColor = Color.White,
                            modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp),
                        ) {
                            Row(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(13.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("${note.images.size}", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }

            page?.picture?.let { picture ->
                PagePicture(
                    picture,
                    Modifier.fillMaxWidth().padding(6.dp).aspectRatio(1.91f)
                        .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 10.dp, bottomEnd = 10.dp))
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
                )
            }

            if (note.isSealedShut) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Lock, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text("Locked note", style = MaterialTheme.typography.titleMedium.copy(fontFamily = BricolageTitle))
                }
                if (!compact) Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) { NoteMetaRow(note, labels) }
            } else if (!photoOnly)
            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = if (note.images.isEmpty() && page?.picture == null) 16.dp else 6.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // A note that's only a link is called after the page.
                val title = note.title.ifBlank { if (page?.bare == true) (if (page.picture != null) page.title else page.host) else "" }
                if (title.isNotBlank()) {
                    Row(verticalAlignment = Alignment.Top) {
                        Text(
                            AnnotatedString(title).withHighlight(query, highlightColor),
                            style = MaterialTheme.typography.titleMedium.copy(fontFamily = BricolageTitle),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (note.isPinned) PinBadge()
                    }
                } else if (note.isPinned) {
                    Row { Spacer(Modifier.weight(1f)); PinBadge() }
                }

                if (note.isChecklist) {
                    ChecklistPreview(note, query, highlightColor, compact)
                } else if ((page?.rest ?: note.content).isNotBlank()) {
                    val text = page?.rest ?: note.content
                    val rendered = remember(text, previewLines, rich) { RichText.preview(text, previewLines, rich, BricolageTitle) }
                    Text(
                        rendered.withHighlight(query, highlightColor),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                        maxLines = previewLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (page?.picture != null) {
                    if (title != page.title) Text(page.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(page.site, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else if (page != null && !compact) PageRow(page)

                if (!compact) NoteMetaRow(note, labels, showLink = page == null)
            }
        }

        // Selection check that pops in with a spring.
        AnimatedVisibility(
            visible = selected,
            enter = scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy)),
            exit = scaleOut(),
            modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
        ) {
            Box(
                Modifier.size(28.dp).clip(CircleShape).background(primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun PinBadge() {
    Icon(
        Icons.Rounded.PushPin,
        contentDescription = "Pinned",
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 6.dp).size(18.dp).graphicsLayer { rotationZ = 35f },
    )
}

/** One item, as shown on a card. */
@Composable
fun ChecklistLine(item: ChecklistItem, query: String = "", highlightColor: Color = Color.Unspecified) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(start = if (item.indent > 0) 18.dp else 0.dp, top = 2.dp, bottom = 2.dp),
    ) {
        Icon(
            if (item.checked) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
            contentDescription = if (item.checked) "Checked" else "Unchecked",
            tint = if (item.checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Text(
            if (item.checked) buildAnnotatedString {
                pushStyle(StrikeThrough); append(item.text); pop()
            } else AnnotatedString(item.text).withHighlight(query, highlightColor),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (item.checked) 0.45f else 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 8.dp).weight(1f, fill = false),
        )
        item.due?.takeIf { !item.checked }?.let { due ->
            val overdue = daysUntil(due) < 0
            Text(
                dueLabel(due),
                style = MaterialTheme.typography.labelSmall,
                color = if (overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                maxLines = 1,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

@Composable
private fun ChecklistPreview(
    note: Note,
    query: String,
    highlightColor: Color,
    compact: Boolean,
) {
    val items = remember(note.items) { note.items.filter { it.text.isNotBlank() } }
    if (items.isEmpty()) return
    val done = remember(items) { items.count { it.checked } }
    // Same order as the editor: open groups (with their sub-items) first, then completed ones.
    val shown = remember(items, compact) {
        val groups = items.groups()
        (groups.filterNot { it.root.checked } + groups.filter { it.root.checked }).flatMap { it.all }.take(if (compact) 3 else 5)
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        shown.forEach { item ->
            ChecklistLine(item, query, highlightColor)
        }
        if (items.size > shown.size) {
            Text(
                "+${items.size - shown.size} more",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 26.dp, top = 2.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        val progress by animateFloatAsState(done.toFloat() / items.size, spring(dampingRatio = 0.6f), label = "progress")
        Row(verticalAlignment = Alignment.CenterVertically) {
            LinearWavyProgressIndicator(
                progress = { progress },
                // The wave holds still: moving it on every card redrew the whole list all the time.
                waveSpeed = 0.dp,
                modifier = Modifier.weight(1f).height(10.dp),
            )
            Text(
                if (done == items.size) "Done!" else "$done/${items.size}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

/** Whether a card has chips to show, other than for a link in its text. */
private fun hasMeta(note: Note, labels: Map<Long, Label>) = note.reminderAt != null || note.isTrashed || note.labelIds.any { it in labels }

@Composable
fun NoteMetaRow(note: Note, labels: Map<Long, Label>, showLink: Boolean = true) {
    val now = remember { System.currentTimeMillis() }
    val noteLabels = note.labelIds.mapNotNull { labels[it] }
    val firstLink = remember(note.content, showLink) { if (note.isChecklist || !showLink) null else RichText.firstLink(note.content) }
    if (firstLink == null && !hasMeta(note, labels)) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(top = 4.dp),
    ) {
        note.reminderAt?.let { at ->
            val overdue = at < now
            MetaChip(
                text = reminderLabel(at),
                icon = {
                    Icon(if (note.repeat != ReminderRepeat.None) Icons.Rounded.Repeat else Icons.Rounded.Alarm, null, Modifier.size(14.dp))
                },
                container = if (overdue) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer,
                content = if (overdue) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
        if (note.isTrashed) {
            val left = note.trashedAt?.let {
                NotesRepository.trashDays - TimeUnit.MILLISECONDS.toDays(now - it)
            }?.coerceAtLeast(0) ?: NotesRepository.trashDays
            MetaChip(
                text = if (left <= 1) "Deletes tomorrow" else "Deletes in $left days",
                icon = { Icon(Icons.Rounded.DeleteOutline, null, Modifier.size(14.dp)) },
                container = MaterialTheme.colorScheme.errorContainer,
                content = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
        firstLink?.let { url ->
            MetaChip(
                text = com.example.neatly.data.hostOf(url),
                icon = { Icon(Icons.Rounded.Link, null, Modifier.size(14.dp)) },
                container = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                content = MaterialTheme.colorScheme.primary,
            )
        }
        noteLabels.take(3).forEach { LabelChip(it) }
        if (noteLabels.size > 3) MetaChip(text = "+${noteLabels.size - 3}")
    }
}

@Composable
fun MetaChip(
    text: String,
    icon: (@Composable () -> Unit)? = null,
    container: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
    content: Color = MaterialTheme.colorScheme.onSurface,
    onClick: (() -> Unit)? = null,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = container,
        contentColor = content,
        modifier = if (onClick != null) Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick) else Modifier,
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            icon?.invoke()
            Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
