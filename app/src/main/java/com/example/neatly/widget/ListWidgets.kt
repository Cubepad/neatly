package com.example.neatly.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.GridCells
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.LazyVerticalGrid
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.example.neatly.MainActivity
import com.example.neatly.R
import com.example.neatly.data.ChecklistItem
import com.example.neatly.data.Note
import com.example.neatly.data.NotesRepository
import com.example.neatly.data.RichText
import com.example.neatly.data.SettingsStore
import com.example.neatly.ui.components.daysUntil
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
private fun LockedWidget(context: Context) = CenterMessage(
    icon = R.drawable.ic_widget_lock,
    title = "Neatly is locked",
    body = "Open the app to see your notes",
    action = actionStartActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)),
)

private fun Note.previewText(): String = when {
    isChecklist -> {
        val items = items.filter { it.text.isNotBlank() }
        val open = items.filterNot { it.checked }
        if (items.isNotEmpty() && open.isEmpty()) "All done" else open.take(4).joinToString("\n") { "○ " + it.text }
    }
    else -> RichText.strip(content).lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(4).joinToString("\n")
}

// ---- Notes (pinned / recent) ---------------------------------------------------------------------

private val ListModeKey = stringPreferencesKey("list_mode")

/** Pinned or recent notes as little cards. Tap the title (or the swap button) to switch. */
class NotesListWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact
    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val repo = NotesRepository(context)
        val settingsFlow = SettingsStore(context).settings
        provideContent {
            val mode = currentState(ListModeKey) ?: "pinned"
            val notes by repo.allNotes.collectAsState(initial = null)
            val settings by settingsFlow.collectAsState()
            NeatlyGlanceTheme(settings) {
                WidgetSurface {
                    if (settings.appLock) LockedWidget(context) else NotesList(context, notes, mode)
                }
            }
        }
    }
}

class NotesListWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = NotesListWidget()
}

@Composable
private fun NotesList(context: Context, notes: List<Note>?, mode: String) {
    val visible = notes.orEmpty().filter { !it.isTrashed && !it.isLocked && !it.isArchived && !it.isBlank }
    val pinned = visible.filter { it.isPinned }.sortedByDescending { it.pinOrder }
    // With nothing pinned, "Pinned" quietly shows recent notes instead of an empty widget.
    val showPinned = mode == "pinned" && pinned.isNotEmpty()
    val shown = if (showPinned) pinned else visible.sortedByDescending { it.updatedAt }.take(30)
    val size = LocalSize.current
    val switchMode = actionRunCallback<SwitchListModeAction>()
    // Switching only means something when there are pinned notes to switch to.
    val canSwitch = pinned.isNotEmpty()
    Column(GlanceModifier.fillMaxSize()) {
        WidgetHeader(
            icon = if (showPinned) R.drawable.ic_widget_pin else R.drawable.ic_widget_note,
            title = if (showPinned) "Pinned" else "Recent",
            subtitle = if (size.height >= 200.dp) "${shown.size} ${if (shown.size == 1) "note" else "notes"}" + (if (canSwitch) " · tap to switch" else "") else null,
            onTitle = if (canSwitch) switchMode else null,
        ) {
            if (canSwitch && size.width >= 220.dp) HeaderButton(R.drawable.ic_widget_swap, "Switch between pinned and recent", switchMode)
            HeaderButton(R.drawable.ic_widget_add, "New note", actionStartActivity(newNoteIntent(context, MainActivity.ACTION_NEW_NOTE)), filled = true)
        }
        if (notes == null) return@Column
        if (shown.isEmpty()) {
            CenterMessage(R.drawable.ic_widget_note, "No notes yet", "Tap + to write your first", actionStartActivity(newNoteIntent(context, MainActivity.ACTION_NEW_NOTE)))
            return@Column
        }
        // Two columns of cards when there's room, a single list when the widget is narrow.
        if (size.width >= 300.dp) {
            LazyVerticalGrid(GridCells.Fixed(if (size.width >= 460.dp) 3 else 2), GlanceModifier.fillMaxSize()) {
                items(shown, itemId = { it.id }) { n -> Box(GlanceModifier.padding(4.dp)) { NoteTile(context, n, tall = true) } }
            }
        } else {
            LazyColumn(GlanceModifier.fillMaxSize()) {
                items(shown, itemId = { it.id }) { n -> Box(GlanceModifier.padding(bottom = 6.dp)) { NoteTile(context, n, tall = false) } }
            }
        }
    }
}

@Composable
private fun NoteTile(context: Context, n: Note, tall: Boolean) {
    val items = n.items.filter { it.text.isNotBlank() }
    Column(
        // Grid tiles share one height so rows line up neatly.
        GlanceModifier.fillMaxWidth().let { if (tall) it.height(118.dp) else it }
            .cornerRadius(18.dp).background(noteBackground(n.colorKey))
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .clickable(actionStartActivity(openNoteIntent(context, n.id))),
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                n.title.ifBlank { if (n.isChecklist) "Checklist" else "Untitled" },
                style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Bold),
                maxLines = if (tall) 2 else 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            if (n.reminderAt != null && n.reminderAt > System.currentTimeMillis()) {
                Spacer(GlanceModifier.width(4.dp))
                Image(ImageProvider(R.drawable.ic_widget_bell), "Has a reminder", GlanceModifier.size(14.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.tertiary))
            }
        }
        val preview = n.previewText()
        if (preview.isNotBlank()) {
            Spacer(GlanceModifier.height(3.dp))
            Text(preview, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp), maxLines = if (tall) 3 else 2)
        }
        if (n.isChecklist && items.isNotEmpty()) {
            Spacer(GlanceModifier.height(4.dp))
            Text(
                "${items.count { it.checked }}/${items.size} done",
                style = TextStyle(color = GlanceTheme.colors.primary, fontSize = 11.sp, fontWeight = FontWeight.Medium),
            )
        }
    }
}

class SwitchListModeAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        updateAppWidgetState(context, glanceId) { prefs ->
            prefs[ListModeKey] = if ((prefs[ListModeKey] ?: "pinned") == "pinned") "recent" else "pinned"
        }
        NotesListWidget().update(context, glanceId)
    }
}

// ---- Today ---------------------------------------------------------------------------------------

private sealed interface TodayRow {
    data class Reminder(val note: Note, val at: Long) : TodayRow
    data class Task(val note: Note, val item: ChecklistItem) : TodayRow
}

/** What needs you today: reminders due today (or missed) and checklist items due today or overdue. */
class TodayWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val repo = NotesRepository(context)
        val settingsFlow = SettingsStore(context).settings
        provideContent {
            val notes by repo.allNotes.collectAsState(initial = null)
            val settings by settingsFlow.collectAsState()
            NeatlyGlanceTheme(settings) {
                WidgetSurface {
                    if (settings.appLock) LockedWidget(context) else Today(context, notes)
                }
            }
        }
    }
}

class TodayWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = TodayWidget()
}

private fun endOfToday(): Long = Calendar.getInstance().apply {
    set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59)
}.timeInMillis

@Composable
private fun Today(context: Context, notes: List<Note>?) {
    val visible = notes.orEmpty().filter { !it.isTrashed && !it.isLocked }
    val end = endOfToday()
    // Today's reminders, including ones already missed today (not old ones from past days).
    val start = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    val reminders = visible.mapNotNull { n -> n.reminderAt?.takeIf { it in start..end }?.let { TodayRow.Reminder(n, it) } }.sortedBy { it.at }
    val tasks = visible.filter { it.isChecklist }.flatMap { n ->
        n.items.filter { !it.checked && it.text.isNotBlank() && it.due != null && daysUntil(it.due) <= 0 }.map { TodayRow.Task(n, it) }
    }.sortedBy { it.item.due }
    val next = visible.mapNotNull { n -> n.reminderAt?.takeIf { it > end }?.let { n to it } }.minByOrNull { it.second }
    val now = Date()
    val openApp = actionStartActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val count = reminders.size + tasks.size

    Column(GlanceModifier.fillMaxSize()) {
        // A big date, like a page from a desk calendar.
        Row(GlanceModifier.fillMaxWidth().padding(bottom = 8.dp).clickable(openApp), verticalAlignment = Alignment.CenterVertically) {
            Column(
                GlanceModifier.size(48.dp).cornerRadius(16.dp).background(GlanceTheme.colors.primary),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    SimpleDateFormat("EEE", Locale.getDefault()).format(now).uppercase(),
                    style = TextStyle(color = GlanceTheme.colors.onPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold),
                )
                Text(SimpleDateFormat("d", Locale.getDefault()).format(now), style = TextStyle(color = GlanceTheme.colors.onPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold))
            }
            Spacer(GlanceModifier.width(12.dp))
            Column(GlanceModifier.defaultWeight()) {
                Text("Today", style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Bold))
                Text(
                    when (count) { 0 -> "Nothing due"; 1 -> "1 thing to do"; else -> "$count things to do" },
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
                )
            }
            HeaderButton(R.drawable.ic_widget_add, "New note", actionStartActivity(newNoteIntent(context, MainActivity.ACTION_NEW_NOTE)), filled = true)
        }
        if (notes == null) return@Column
        if (count == 0) {
            CenterMessage(
                R.drawable.ic_widget_done,
                "You're all clear",
                next?.let { (n, at) -> "Next: " + n.title.ifBlank { "a reminder" } + ", " + SimpleDateFormat("EEE h:mm a", Locale.getDefault()).format(Date(at)) }
                    ?: "Reminders and due items show up here",
                next?.let { actionStartActivity(openNoteIntent(context, it.first.id)) } ?: openApp,
            )
            return@Column
        }
        val nowMs = System.currentTimeMillis()
        LazyColumn(GlanceModifier.fillMaxSize()) {
            items(reminders, itemId = { it.note.id * 31 }) { r ->
                val missed = r.at < nowMs
                Row(
                    GlanceModifier.fillMaxWidth().padding(vertical = 5.dp).clickable(actionStartActivity(openNoteIntent(context, r.note.id))),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        ImageProvider(R.drawable.ic_widget_bell), null, GlanceModifier.size(22.dp),
                        colorFilter = ColorFilter.tint(if (missed) GlanceTheme.colors.error else GlanceTheme.colors.tertiary),
                    )
                    Spacer(GlanceModifier.width(10.dp))
                    Text(
                        r.note.title.ifBlank { r.note.previewText().lineSequence().firstOrNull()?.removePrefix("○ ") ?: "Reminder" },
                        style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 14.sp),
                        maxLines = 1,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                    Box(
                        GlanceModifier.cornerRadius(10.dp)
                            .background(if (missed) GlanceTheme.colors.errorContainer else GlanceTheme.colors.tertiaryContainer)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        Text(
                            if (missed) "Missed" else SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(r.at)),
                            style = TextStyle(
                                color = if (missed) GlanceTheme.colors.onErrorContainer else GlanceTheme.colors.onTertiaryContainer,
                                fontSize = 11.sp, fontWeight = FontWeight.Medium,
                            ),
                        )
                    }
                }
            }
            items(tasks, itemId = { it.item.id.hashCode().toLong() }) { t ->
                WidgetCheckRow(t.note.id, t.item.copy(indent = 0))
            }
        }
    }
}
