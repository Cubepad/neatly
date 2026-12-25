package com.example.neatly.ui.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.example.neatly.data.Note
import com.example.neatly.data.RichText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The note as a Markdown document (checklists become task lists). */
fun Note.toMarkdown(): String = buildString {
    if (title.isNotBlank()) append("# ").append(title.trim()).append("\n\n")
    if (isChecklist) {
        items.filter { it.text.isNotBlank() }.forEach { append("  ".repeat(it.indent)).append(if (it.checked) "- [x] " else "- [ ] ").append(it.text).append('\n') }
    } else {
        append(content.trim()).append('\n')
    }
}

/** Facts about a note: when it was made and edited, how long it is. */
@Composable
fun NoteInfoSheet(note: Note, onDismiss: () -> Unit) {
    val fmt = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.getDefault())
    val text = if (note.isChecklist) note.items.joinToString(" ") { it.text } else RichText.strip(note.content)
    val words = (note.title + " " + text).split(Regex("\\s+")).count { it.isNotBlank() }
    val chars = (note.title + text).count { !it.isWhitespace() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(true)) {
        Column(Modifier.padding(horizontal = 24.dp).navigationBarsPadding().padding(bottom = 28.dp)) {
            Text("Note info", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(16.dp))
            val rows = buildList {
                add(Triple(Icons.Rounded.EditCalendar, "Created", fmt.format(Date(note.createdAt))))
                add(Triple(Icons.Rounded.Update, "Last edited", fmt.format(Date(note.updatedAt))))
                add(Triple(Icons.Rounded.Notes, "Words", "$words"))
                add(Triple(Icons.Rounded.TextFields, "Characters", "$chars"))
                add(Triple(Icons.Rounded.Schedule, "Reading time", if (words < 220) "Under a minute" else "${words / 220} min"))
                if (note.isChecklist) {
                    val done = note.items.count { it.checked && it.text.isNotBlank() }
                    add(Triple(Icons.Rounded.Checklist, "Items", "$done of ${note.items.count { it.text.isNotBlank() }} done"))
                }
                if (note.images.isNotEmpty()) add(Triple(Icons.Rounded.PhotoLibrary, "Photos", "${note.images.size}"))
                if (note.isLocked) add(Triple(Icons.Rounded.Lock, "Security", "Locked · extra encryption"))
            }
            rows.forEachIndexed { i, (icon, label, value) ->
                InfoRow(icon, label, value, first = i == 0, last = i == rows.lastIndex)
                if (i != rows.lastIndex) Spacer(Modifier.height(2.dp))
            }
        }
    }
}

@Composable
private fun InfoRow(icon: ImageVector, label: String, value: String, first: Boolean, last: Boolean) {
    val big = 20.dp; val small = 6.dp
    Surface(
        shape = RoundedCornerShape(
            topStart = if (first) big else small, topEnd = if (first) big else small,
            bottomStart = if (last) big else small, bottomEnd = if (last) big else small,
        ),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Earlier versions of the note: tap one to preview it, then restore it (undo still works). */
@Composable
fun HistorySheet(vm: EditorViewModel, onRestore: (com.example.neatly.data.NoteVersion) -> Unit, onDismiss: () -> Unit) {
    val flow = androidx.compose.runtime.remember { vm.history() }
    val versions by flow.collectAsState(initial = emptyList())
    var open by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Long?>(null) }
    val haptics = com.example.neatly.ui.components.rememberHaptics()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(true)) {
        Column(Modifier.padding(horizontal = 24.dp).navigationBarsPadding().padding(bottom = 24.dp)) {
            Text("Version history", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Neatly saves how a note looked before each editing session. The last 25 are kept.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            if (versions.isEmpty()) {
                Text(
                    "No earlier versions yet. They appear after you edit this note and come back later.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            }
            androidx.compose.foundation.lazy.LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.heightIn(max = 520.dp),
            ) {
                items(versions.size, key = { versions[it].id }) { i ->
                    val v = versions[i]
                    val expanded = open == v.id
                    val preview = if (v.isChecklist) v.items.filter { it.text.isNotBlank() }.joinToString("\n") { (if (it.checked) "✓ " else "○ ") + it.text }
                    else RichText.strip(v.content).trim()
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = if (expanded) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth().animateItem(),
                    ) {
                        Column(
                            Modifier
                                .clickable(interactionSource = null, indication = ripple(radius = 1200.dp)) { haptics.tick(); open = if (expanded) null else v.id }
                                .padding(16.dp)
                                .animateContentSizeCompat()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.History, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    com.example.neatly.ui.components.relativeTime(v.savedAt).replaceFirstChar { it.uppercase() } + if (v.isConflict) "  ·  Written on ${v.writtenOn}" else "",
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (v.title.isNotBlank()) Text(v.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp))
                            Text(
                                preview.ifBlank { "Empty" },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = if (expanded) 30 else 2,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            if (expanded) {
                                Spacer(Modifier.height(12.dp))
                                Button(onClick = { haptics.confirm(); onRestore(v) }, shapes = ButtonDefaults.shapes()) {
                                    Icon(Icons.Rounded.Restore, null)
                                    Spacer(Modifier.width(8.dp))
                                    Text("Restore this version")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.animateContentSizeCompat(): Modifier = this.then(Modifier.animateContentSize())
