package com.example.neatly.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.lifecycle.lifecycleScope
import com.example.neatly.data.Note
import com.example.neatly.data.NotesRepository
import com.example.neatly.data.RichText
import com.example.neatly.data.SettingsStore
import com.example.neatly.security.SecureWindow
import com.example.neatly.security.authenticateUser
import com.example.neatly.ui.theme.NeatlyTheme
import com.example.neatly.ui.theme.noteContainerColor
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

/**
 * Picks which note a Note widget shows. Runs when the widget is added (or reconfigured).
 * With App lock on it asks you to confirm it's you first, since it lists your notes.
 */
class NoteWidgetConfigActivity : FragmentActivity() {
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Cancelled unless a note is picked, so backing out doesn't leave an empty widget.
        setResult(Activity.RESULT_CANCELED)
        appWidgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // This activity can be started by other apps, so only accept one of our own widgets.
        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(appWidgetId)
        if (info == null || info.provider.packageName != packageName) { finish(); return }

        val settings = SettingsStore(this).settings.value
        enableEdgeToEdge()
        setContent {
            NeatlyTheme(settings) {
                SecureWindow(settings.secureApp)
                var unlocked by remember { mutableStateOf(!settings.appLock) }
                LaunchedEffect(Unit) {
                    if (!unlocked) authenticateUser(
                        this@NoteWidgetConfigActivity, "Unlock Neatly", "Confirm it's you to choose a note",
                        onSuccess = { unlocked = true },
                        onError = { finish() },
                    )
                }
                var notes by remember { mutableStateOf<List<Note>?>(null) }
                LaunchedEffect(unlocked) {
                    if (unlocked) notes = NotesRepository(this@NoteWidgetConfigActivity).allNotes.first().filter { !it.isTrashed && !it.isLocked && !it.isBlank }
                        .sortedWith(compareByDescending<Note> { it.isPinned }.thenByDescending { it.updatedAt })
                }
                var hideDone by remember { mutableStateOf(false) }
                Picker(if (unlocked) notes else emptyList(), hideDone, { hideDone = it }, onPick = { pick(it, hideDone) }, onCancel = ::finish)
            }
        }
    }

    private fun pick(note: Note, hideDone: Boolean) {
        lifecycleScope.launch {
            val glanceId = GlanceAppWidgetManager(this@NoteWidgetConfigActivity).getGlanceIdBy(appWidgetId)
            updateAppWidgetState(this@NoteWidgetConfigActivity, glanceId) {
                it[NoteIdKey] = note.id
                it[HideDoneKey] = hideDone && note.isChecklist
            }
            NoteWidget().update(this@NoteWidgetConfigActivity, glanceId)
            setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
            finish()
        }
    }
}

@Composable
private fun Picker(notes: List<Note>?, hideDone: Boolean, onHideDone: (Boolean) -> Unit, onPick: (Note) -> Unit, onCancel: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Choose a note") },
                navigationIcon = { IconButton(onClick = onCancel) { Icon(Icons.Rounded.Close, "Cancel") } },
            )
        },
    ) { padding ->
        when {
            notes == null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { LoadingIndicator() }
            notes.isEmpty() -> Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), contentAlignment = Alignment.Center) {
                Text("No notes to show yet. Write one in Neatly first.", style = MaterialTheme.typography.bodyLarge)
            }
            else -> LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 4.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Text(
                        "The widget shows this note on your home screen and stays up to date. Checklists can be ticked right from the widget. Locked notes can't be shown.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                    )
                }
                if (notes.any { it.isChecklist }) item {
                    Surface(
                        onClick = { onHideDone(!hideDone) },
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    ) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.RemoveDone, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Hide ticked items", style = MaterialTheme.typography.titleSmall)
                                Text("For checklists: show only what's left to do", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = hideDone, onCheckedChange = onHideDone)
                        }
                    }
                }
                items(notes, key = { it.id }) { n ->
                    Surface(
                        onClick = { onPick(n) },
                        shape = RoundedCornerShape(24.dp),
                        color = noteContainerColor(n.colorKey),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (n.isChecklist) Icons.Rounded.Checklist else Icons.Rounded.Description, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(n.title.ifBlank { if (n.isChecklist) "Checklist" else "Untitled" }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val preview = if (n.isChecklist) n.items.filter { it.text.isNotBlank() }.joinToString(" · ") { it.text } else RichText.strip(n.content).replace('\n', ' ')
                                if (preview.isNotBlank()) Text(preview, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (n.isPinned) Icon(Icons.Rounded.PushPin, "Pinned", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}
