package com.example.neatly.widget

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.color.ColorProvider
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
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider as GlanceColor
import com.example.neatly.R
import com.example.neatly.data.ChecklistItem
import com.example.neatly.data.Note
import com.example.neatly.data.NoteLocks
import com.example.neatly.data.NotesRepository
import com.example.neatly.data.RichText
import com.example.neatly.data.SettingsStore
import com.example.neatly.data.groups
import com.example.neatly.data.withTick
import com.example.neatly.ui.components.daysUntil
import com.example.neatly.ui.components.dueLabel
import com.example.neatly.ui.theme.noteColorFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val NoteIdKey = longPreferencesKey("note_id")
/** Per widget: leave ticked items out, so a shopping list shows only what's left to get. */
internal val HideDoneKey = booleanPreferencesKey("hide_done")
private val ParamNote = ActionParameters.Key<Long>("note")
private val ParamItem = ActionParameters.Key<String>("item")

/** Keeps every Neatly widget in step with the notes. Batched, so typing doesn't redraw them constantly. */
object NeatlyWidgets {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pending: Job? = null

    fun refresh(context: Context) {
        val app = context.applicationContext
        pending?.cancel()
        pending = scope.launch {
            delay(1_200)
            runCatching { NoteWidget().updateAll(app) }
            runCatching { NotesListWidget().updateAll(app) }
            runCatching { TodayWidget().updateAll(app) }
        }
    }
}

private sealed interface WidgetContent {
    data object Unset : WidgetContent
    data object Missing : WidgetContent
    data class Hidden(val noteId: Long, val title: String) : WidgetContent
    data class Shown(val note: Note) : WidgetContent
}

/** One note or checklist on the home screen. Checklist items can be ticked right there. */
class NoteWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact
    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val repo = NotesRepository(context)
        val settingsFlow = SettingsStore(context).settings
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        provideContent {
            // Read inside composition, so picking a note or editing it updates the widget right away.
            val noteId = currentState(NoteIdKey)
            val hideDone = currentState(HideDoneKey) ?: false
            val notes by repo.allNotes.collectAsState(initial = null)
            val settings by settingsFlow.collectAsState()
            val content = when {
                noteId == null -> WidgetContent.Unset
                notes == null -> null
                else -> {
                    val note = notes!!.firstOrNull { it.id == noteId }
                    when {
                        note == null || note.isTrashed -> WidgetContent.Missing
                        // Locked notes never show on the home screen, and App lock hides everything.
                        note.isLocked -> WidgetContent.Hidden(note.id, "Locked note")
                        settings.appLock -> WidgetContent.Hidden(note.id, note.title.ifBlank { "Note" })
                        else -> WidgetContent.Shown(note)
                    }
                }
            }
            NeatlyGlanceTheme(settings) { if (content != null) WidgetBody(context, appWidgetId, content, hideDone) }
        }
    }
}

class NoteWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = NoteWidget()
}

// ---- Shared widget pieces ------------------------------------------------------------------------

/** True when the note has its own colour (not the default). */
internal fun Note.hasColour() = noteColorFor(colorKey).light != Color.Unspecified

/** The note's own colour, matching its card in the app; [fallback] for uncoloured notes. */
@Composable
internal fun noteBackground(colorKey: String, fallback: GlanceColor = GlanceTheme.colors.secondaryContainer): GlanceColor =
    noteColorFor(colorKey).let { if (it.light == Color.Unspecified) fallback else ColorProvider(it.light, it.dark) }

/** The widget's outer shape: rounded like the launcher's own widgets, with comfortable padding. */
@Composable
internal fun WidgetSurface(background: GlanceColor = GlanceTheme.colors.widgetBackground, content: @Composable () -> Unit) {
    Box(
        GlanceModifier.fillMaxSize().cornerRadius(28.dp).background(background).padding(horizontal = 14.dp, vertical = 12.dp),
        content = { content() },
    )
}

/** A title row: a little tinted badge, the title (and an optional line under it), and actions. */
@Composable
internal fun WidgetHeader(
    icon: Int,
    title: String,
    subtitle: String? = null,
    onTitle: Action? = null,
    actions: @Composable () -> Unit = {},
) {
    Row(GlanceModifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            GlanceModifier.size(32.dp).cornerRadius(12.dp).background(GlanceTheme.colors.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Image(ImageProvider(icon), null, GlanceModifier.size(18.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimaryContainer))
        }
        Spacer(GlanceModifier.width(10.dp))
        Column(GlanceModifier.defaultWeight().let { if (onTitle != null) it.clickable(onTitle) else it }) {
            Text(title, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Bold), maxLines = 1)
            if (subtitle != null) Text(subtitle, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp), maxLines = 1)
        }
        actions()
    }
}

/** A round icon button for the header. [filled] gives it the primary colour. */
@Composable
internal fun HeaderButton(icon: Int, description: String, action: Action, filled: Boolean = false) {
    Spacer(GlanceModifier.width(4.dp))
    Box(
        GlanceModifier.size(36.dp).cornerRadius(18.dp)
            .background(if (filled) GlanceTheme.colors.primary else GlanceTheme.colors.secondaryContainer)
            .clickable(action),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            ImageProvider(icon), description, GlanceModifier.size(20.dp),
            colorFilter = ColorFilter.tint(if (filled) GlanceTheme.colors.onPrimary else GlanceTheme.colors.onSecondaryContainer),
        )
    }
}

/** Kept for the list widgets' small icons. */
@Composable
internal fun SmallIcon(icon: Int, action: Action, tint: GlanceColor = GlanceTheme.colors.onSurfaceVariant) {
    Box(GlanceModifier.size(36.dp).cornerRadius(18.dp).clickable(action), contentAlignment = Alignment.Center) {
        Image(ImageProvider(icon), null, GlanceModifier.size(20.dp), colorFilter = ColorFilter.tint(tint))
    }
}

/** A checklist row: a round tick you can tap, the text, and its due date. */
@Composable
internal fun WidgetCheckRow(noteId: Long, item: ChecklistItem, trailing: String? = null) {
    val overdue = item.due != null && !item.checked && daysUntil(item.due) < 0
    Row(
        GlanceModifier.fillMaxWidth()
            .padding(start = if (item.indent > 0) 26.dp else 0.dp, top = 5.dp, bottom = 5.dp)
            .clickable(actionRunCallback<ToggleItemAction>(toggleParams(noteId, item.id))),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            ImageProvider(if (item.checked) R.drawable.ic_widget_checked else R.drawable.ic_widget_circle),
            if (item.checked) "Ticked" else "Not ticked",
            GlanceModifier.size(if (item.indent > 0) 20.dp else 22.dp),
            colorFilter = ColorFilter.tint(if (item.checked) GlanceTheme.colors.primary else GlanceTheme.colors.outline),
        )
        Spacer(GlanceModifier.width(10.dp))
        Text(
            item.text,
            style = TextStyle(
                color = if (item.checked) GlanceTheme.colors.onSurfaceVariant else GlanceTheme.colors.onSurface,
                fontSize = if (item.indent > 0) 13.sp else 14.sp,
                textDecoration = if (item.checked) TextDecoration.LineThrough else null,
            ),
            maxLines = 2,
            modifier = GlanceModifier.defaultWeight(),
        )
        val tag = trailing ?: item.due?.takeIf { !item.checked }?.let { if (overdue) "Overdue" else dueLabel(it) }
        if (tag != null) {
            Spacer(GlanceModifier.width(6.dp))
            Box(
                GlanceModifier.cornerRadius(10.dp)
                    .background(if (overdue) GlanceTheme.colors.errorContainer else GlanceTheme.colors.tertiaryContainer)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            ) {
                Text(
                    tag,
                    style = TextStyle(
                        color = if (overdue) GlanceTheme.colors.onErrorContainer else GlanceTheme.colors.onTertiaryContainer,
                        fontSize = 11.sp, fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

// ---- The Note widget -----------------------------------------------------------------------------

@Composable
private fun WidgetBody(context: Context, appWidgetId: Int, content: WidgetContent, hideDone: Boolean) {
    val configure = actionStartActivity(
        android.content.Intent(context, NoteWidgetConfigActivity::class.java)
            .setData(Uri.parse("neatly://widget/$appWidgetId"))
            .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
    )
    val bg = if (content is WidgetContent.Shown && content.note.hasColour()) noteBackground(content.note.colorKey)
    else GlanceTheme.colors.widgetBackground
    WidgetSurface(bg) {
        when (content) {
            WidgetContent.Unset, WidgetContent.Missing -> CenterMessage(
                icon = R.drawable.ic_widget_note,
                title = if (content == WidgetContent.Missing) "This note was deleted" else "Pick a note",
                body = if (content == WidgetContent.Missing) "Tap to choose another one" else "Tap to choose what this widget shows",
                action = configure,
            )
            is WidgetContent.Hidden -> CenterMessage(
                icon = R.drawable.ic_widget_lock,
                title = content.title,
                body = "Open Neatly to see it",
                action = actionStartActivity(openNoteIntent(context, content.noteId)),
            )
            is WidgetContent.Shown -> NoteContent(context, content.note, hideDone)
        }
    }
}

@Composable
internal fun CenterMessage(icon: Int, title: String, body: String, action: Action) {
    Column(
        GlanceModifier.fillMaxSize().clickable(action),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(GlanceModifier.size(48.dp).cornerRadius(18.dp).background(GlanceTheme.colors.primaryContainer), contentAlignment = Alignment.Center) {
            Image(ImageProvider(icon), null, GlanceModifier.size(24.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimaryContainer))
        }
        Spacer(GlanceModifier.height(10.dp))
        Text(title, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 15.sp, fontWeight = FontWeight.Bold), maxLines = 1)
        Text(body, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp), maxLines = 2)
    }
}

@Composable
private fun NoteContent(context: Context, note: Note, hideDone: Boolean) {
    val open = actionStartActivity(openNoteIntent(context, note.id))
    val size = LocalSize.current
    val items = note.items.filter { it.text.isNotBlank() }
    val done = items.count { it.checked }
    val subtitle = when {
        !note.isChecklist -> null
        items.isEmpty() -> "Empty list"
        done == items.size -> "All done"
        else -> "${items.size - done} left of ${items.size}"
    }
    Column(GlanceModifier.fillMaxSize()) {
        WidgetHeader(
            icon = if (note.isChecklist) R.drawable.ic_widget_checklist else R.drawable.ic_widget_note,
            title = note.title.ifBlank { if (note.isChecklist) "Checklist" else "Note" },
            subtitle = subtitle,
            onTitle = open,
        ) {
            if (note.isChecklist) HeaderButton(R.drawable.ic_widget_add, "Add an item", actionStartActivity(openNoteIntent(context, note.id, WidgetStart.ADD_ITEM)), filled = true)
            else if (size.width >= 200.dp) HeaderButton(R.drawable.ic_widget_open, "Open", open)
        }
        if (note.isChecklist) {
            if (items.isNotEmpty() && size.height >= 150.dp) {
                LinearProgressIndicator(
                    progress = done.toFloat() / items.size,
                    color = GlanceTheme.colors.primary,
                    backgroundColor = GlanceTheme.colors.surfaceVariant,
                    modifier = GlanceModifier.fillMaxWidth().height(6.dp).cornerRadius(3.dp),
                )
                Spacer(GlanceModifier.height(6.dp))
            }
            val groups = items.groups()
            val ordered = (groups.filterNot { it.root.checked } + if (hideDone) emptyList() else groups.filter { it.root.checked })
                .flatMap { g -> if (hideDone) g.all.filterNot { it.checked } else g.all }
            if (ordered.isEmpty()) {
                CenterMessage(
                    R.drawable.ic_widget_done,
                    if (items.isEmpty()) "Nothing here yet" else "Everything's ticked off",
                    if (items.isEmpty()) "Tap + to add the first item" else "Nice work",
                    open,
                )
            } else LazyColumn(GlanceModifier.fillMaxSize()) {
                items(ordered, itemId = { it.id.hashCode().toLong() }) { item -> WidgetCheckRow(note.id, item) }
            }
        } else {
            // The text sits on its own soft card, like a page.
            Box(
                GlanceModifier.fillMaxSize().cornerRadius(18.dp)
                    .background(if (note.hasColour()) GlanceTheme.colors.surface else GlanceTheme.colors.secondaryContainer)
                    .padding(12.dp)
                    .clickable(open),
            ) {
                LazyColumn(GlanceModifier.fillMaxSize()) {
                    item {
                        Text(
                            RichText.strip(note.content).trim().ifBlank { "Empty note" },
                            style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = if (size.height >= 160.dp) 14.sp else 13.sp),
                            modifier = GlanceModifier.clickable(open),
                        )
                    }
                }
            }
        }
    }
}

/** Parameters for ticking an item from any widget. */
internal fun toggleParams(noteId: Long, itemId: String) = actionParametersOf(ParamNote to noteId, ParamItem to itemId)

/** Ticks a checklist item from a widget without opening the app. */
class ToggleItemAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val noteId = parameters[ParamNote] ?: return
        val itemId = parameters[ParamItem] ?: return
        if (SettingsStore(context).settings.value.appLock) return
        val repo = NotesRepository(context)
        val note = repo.get(noteId) ?: return
        if (note.isLocked || note.isTrashed) return
        val item = note.items.firstOrNull { it.id == itemId } ?: return
        val at = System.currentTimeMillis()
        // The widgets follow the notes as they change, so they redraw on their own. It may have been
        // locked just now, and a widget can't change a locked note.
        NoteLocks.edit(repo, listOf(noteId)) { if (it.isLocked) it else it.withTick(itemId, !item.checked, at) }
    }
}
