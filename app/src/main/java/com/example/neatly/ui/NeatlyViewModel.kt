package com.example.neatly.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.neatly.data.Label
import com.example.neatly.data.Note
import com.example.neatly.data.NoteLocks
import com.example.neatly.data.NotePhotos
import com.example.neatly.data.NotesRepository
import com.example.neatly.data.Settings
import com.example.neatly.data.SettingsStore
import com.example.neatly.data.withTick
import com.example.neatly.data.SortOrder
import com.example.neatly.data.SwipeAction
import com.example.neatly.reminders.ReminderScheduler
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** Which slice of notes the home screen is showing. */
sealed interface Section {
    data object Notes : Section
    data object Reminders : Section
    data object Archive : Section
    data object Trash : Section
    data object Vault : Section
    data class ByLabel(val labelId: Long) : Section
}

/** Simple back stack based navigation, kept in the ViewModel so it survives rotation. */
sealed interface Screen {
    data object Home : Screen
    data class Editor(
        val noteId: Long,
        /** Starting content for a brand-new note (template, shared text, dropped images…). */
        val initial: Note? = null,
        val openReminder: Boolean = false,
        val sessionKey: Long = System.nanoTime(),
        /** Something to do once it opens (from a widget): add an item, dictate, take a photo. */
        val start: String? = null,
    ) : Screen
    data object Settings : Screen
    data object Sync : Screen
    data object Labels : Screen
    data object About : Screen
    data object Search : Screen
    data object Help : Screen
}

enum class SearchScope(val label: String) { Everywhere("Everywhere"), Archive("Archive"), Trash("Trash") }

@Immutable
data class SearchFilters(
    val scope: SearchScope = SearchScope.Everywhere,
    val type: NoteType = NoteType.All,
    val labels: Set<Long> = emptySet(),
    val colors: Set<String> = emptySet(),
    val pinned: Boolean = false,
    val reminders: Boolean = false,
    val links: Boolean = false,
) {
    val isActive get() = this != SearchFilters()
}

enum class NoteType(val label: String) { All("All"), Text("Notes"), Lists("Lists"), Photos("Photos") }

/** The little "at a glance" numbers on the home screen. */
@Immutable
data class Glance(
    val viewedToday: Int = 0,
    val openTasks: Int = 0,
    val doneTasks: Int = 0,
    val nextReminder: Note? = null,
    val upcoming: List<Note> = emptyList(),
)

@Immutable
data class HomeState(
    val pinned: List<Note> = emptyList(),
    val others: List<Note> = emptyList(),
    val loading: Boolean = true,
) {
    val isEmpty get() = pinned.isEmpty() && others.isEmpty()
    val all get() = pinned + others
}

@Immutable
data class Counts(
    val notes: Int = 0,
    val reminders: Int = 0,
    val locked: Int = 0,
    val archive: Int = 0,
    val trash: Int = 0,
    val byLabel: Map<Long, Int> = emptyMap(),
)

/** Snackbar message, optionally with an undo that restores a snapshot of the affected notes. */
data class UiMessage(val text: String, val undo: List<Note>? = null, val id: Long = System.nanoTime(), val onUndo: (() -> Unit)? = null)

class NeatlyViewModel(app: Application) : AndroidViewModel(app) {
    val repository = NotesRepository(app)
    private val settingsStore = SettingsStore(app)
    val settings: StateFlow<Settings> = settingsStore.settings

    val backStack = mutableStateListOf<Screen>(Screen.Home)

    /** App lock: true while Neatly is waiting for you to confirm it's you. */
    val appLocked = MutableStateFlow(settingsStore.settings.value.appLock)

    /** Plays the cards' entrance once, when the app opens. */
    val entrance = com.example.neatly.ui.components.Entrance()

    private val _section = MutableStateFlow<Section>(Section.Notes)
    val section = _section.asStateFlow()

    private val _type = MutableStateFlow(NoteType.All)
    val type = _type.asStateFlow()

    private val _query = MutableStateFlow("")
    val query = _query.asStateFlow()

    private val _selection = MutableStateFlow<Set<Long>>(emptySet())
    val selection = _selection.asStateFlow()

    private val _messages = MutableSharedFlow<UiMessage>(extraBufferCapacity = 4)
    val messages = _messages.asSharedFlow()

    val labels: StateFlow<List<Label>> =
        repository.labels.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val notes: StateFlow<List<Note>?> =
        repository.allNotes.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val allNotes: StateFlow<List<Note>?> get() = notes

    val counts: StateFlow<Counts> = notes.map { all ->
        val list = all.orEmpty()
        val live = list.filter { !it.isTrashed && !it.isArchived && !it.isLocked }
        Counts(
            notes = live.size,
            reminders = list.count { it.reminderAt != null && !it.isTrashed && !it.isLocked },
            locked = list.count { it.isLocked && !it.isTrashed },
            archive = list.count { it.isArchived && !it.isTrashed && !it.isLocked },
            trash = list.count { it.isTrashed },
            byLabel = live.flatMap { it.labelIds }.groupingBy { it }.eachCount(),
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, Counts())

    // Which notes were opened today, so the home screen can say "3 viewed today".
    private val viewPrefs = app.getSharedPreferences("neatly_views", android.content.Context.MODE_PRIVATE)
    private fun todayKey() = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
    private val _viewed = MutableStateFlow(
        if (viewPrefs.getString("day", null) == todayKey()) viewPrefs.getStringSet("ids", emptySet()).orEmpty()
            .mapNotNull { it.toLongOrNull() }.toSet() else emptySet()
    )

    private fun markViewed(id: Long) {
        if (id == 0L) return
        val today = todayKey()
        val current = if (viewPrefs.getString("day", null) == today) _viewed.value else emptySet()
        val next = current + id
        _viewed.value = next
        viewPrefs.edit().putString("day", today).putStringSet("ids", next.map { it.toString() }.toSet()).apply()
    }

    val glance: StateFlow<Glance> = combine(notes, _viewed) { all, viewed ->
        val live = all.orEmpty().filter { !it.isTrashed && !it.isArchived && !it.isLocked }
        val now = System.currentTimeMillis()
        val startOfDay = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val tasks = live.filter { it.isChecklist }.flatMap { it.items }.filter { it.text.isNotBlank() }
        val withReminders = all.orEmpty().filter { it.reminderAt != null && !it.isTrashed && !it.isLocked }.sortedBy { it.reminderAt }
        Glance(
            viewedToday = live.count { it.id in viewed || it.createdAt >= startOfDay },
            openTasks = tasks.count { !it.checked },
            doneTasks = tasks.count { it.checked },
            nextReminder = withReminders.firstOrNull { it.reminderAt!! >= now },
            upcoming = withReminders.filter { it.reminderAt!! >= now - 86_400_000L }.take(8),
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, Glance())

    private val filters = combine(_section, _query, _type) { a, b, c -> Triple(a, b, c) }

    val vaultUnlocked: StateFlow<Boolean> = com.example.neatly.security.Vault.unlocked

    private val notesWithVault = combine(notes, vaultUnlocked) { all, _ -> all }

    val home: StateFlow<HomeState> = combine(notesWithVault, filters, settings, labels) { all, (section, query, type), s, labels ->
        if (all == null) return@combine HomeState(loading = true)
        val labelNames = labels.associate { it.id to it.name }
        val inSection = all.filter { n ->
            when (section) {
                Section.Notes -> !n.isTrashed && !n.isArchived && !n.isLocked
                Section.Reminders -> n.reminderAt != null && !n.isTrashed && !n.isLocked
                Section.Archive -> n.isArchived && !n.isTrashed && !n.isLocked
                Section.Trash -> n.isTrashed
                // Locked notes only ever appear decrypted, and only while the vault is open.
                Section.Vault -> n.isLocked && !n.isTrashed && vaultUnlocked.value
                is Section.ByLabel -> section.labelId in n.labelIds && !n.isTrashed && !n.isLocked
            }
        }.map { if (section == Section.Vault) repository.reveal(it) else it }.filter { n -> query.isBlank() || n.matches(query, labelNames) }
            .filter { n ->
                when (type) {
                    NoteType.All -> true
                    NoteType.Text -> !n.isChecklist
                    NoteType.Lists -> n.isChecklist
                    NoteType.Photos -> n.images.isNotEmpty()
                }
            }

        val sorted = when {
            section == Section.Reminders -> inSection.sortedBy { it.reminderAt }
            section == Section.Trash -> inSection.sortedByDescending { it.trashedAt }
            s.sortOrder == SortOrder.Edited -> inSection.sortedByDescending { it.updatedAt }
            s.sortOrder == SortOrder.Created -> inSection.sortedByDescending { it.createdAt }
            else -> inSection.sortedBy { it.title.ifBlank { it.content }.lowercase() }
        }
        val pinnable = section == Section.Notes || section is Section.ByLabel
        if (pinnable) {
            val (pinned, others) = sorted.partition { it.isPinned }
            HomeState(pinned.sortedByDescending { it.pinOrder }, others, loading = false)
        } else {
            HomeState(emptyList(), sorted, loading = false)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, HomeState())

    init {
        viewModelScope.launch {
            com.example.neatly.data.FolderSync.state.map { it.problem }.distinctUntilChanged().collect {
                if (it != null && current != Screen.Sync) post("Sync has stopped. Settings › Sync says why.")
            }
        }
        viewModelScope.launch {
            val conflicts = com.example.neatly.data.FolderSync.conflicts
            conflicts.collect { all ->
                if (all.isEmpty()) return@collect
                conflicts.update { it - all.toSet() }
                val ids = all.map { it.first }.distinct()
                val title = notes.value?.find { it.syncId == ids.singleOrNull() }?.takeIf { !it.isLocked }?.title?.trim().orEmpty()
                post(
                    if (ids.size > 1) "${ids.size} notes were also edited on another device. The other text is in each note's Version history."
                    else "${if (title.isEmpty()) "A note" else "\"${title.take(40)}\""} was also edited on ${all.first().second}. The other text is in Version history."
                )
            }
        }
        // Housekeeping waits until the notes are on screen and the app has settled.
        viewModelScope.launch(Dispatchers.IO) {
            com.example.neatly.data.UserTemplates.load(app)
            ReminderScheduler.ensureChannel(app)
            delay(1_500)
            repository.rescheduleAllReminders()
            delay(2_500)
            com.example.neatly.data.NotesRepository.trashDays = settings.value.trashDays.toLong()
            repository.purgeOldTrash()
            repository.cleanupImages()
        }
    }

    // ---- Navigation -----------------------------------------------------------------------

    val current: Screen get() = backStack.last()

    /** Set by the UI: notes open beside the list instead of on top of it. */
    var twoPane = false

    /** The note open beside the list, once it has an id (new notes get one on first save). */
    var paneNoteId by androidx.compose.runtime.mutableStateOf<Long?>(null)

    /** Tablets: the open note fills the whole content area instead of sitting beside the list. */
    var editorExpanded by androidx.compose.runtime.mutableStateOf(false)

    fun navigate(screen: Screen) {
        clearSelection()
        // In list-detail, opening another note swaps the one in the side pane.
        if (twoPane && screen is Screen.Editor && backStack.last() is Screen.Editor) {
            backStack[backStack.lastIndex] = screen
        } else {
            backStack.add(screen)
        }
    }

    fun back(): Boolean {
        if (backStack.size <= 1) return false
        backStack.removeAt(backStack.lastIndex)
        if (backStack.last() !is Screen.Editor) editorExpanded = false
        return true
    }

    /** Back to the notes list (used by the sidebar). A note open beside the list stays open. */
    fun goHome() {
        val keepEditor = twoPane && backStack.last() is Screen.Editor && backStack.size == 2
        // From a full-page note, the sidebar brings the list back with the note beside it.
        editorExpanded = false
        if (keepEditor) return
        while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

    fun openNote(id: Long) {
        markViewed(id)
        navigate(Screen.Editor(id))
    }

    fun newNote(checklist: Boolean? = null, text: String? = null, openReminder: Boolean = false, start: String? = null) {
        val asList = checklist ?: (settings.value.defaultChecklist && text == null)
        newNoteInternal(asList, text, openReminder, start)
    }

    private fun newNoteInternal(checklist: Boolean, text: String?, openReminder: Boolean, start: String? = null) = navigate(
        Screen.Editor(
            0L,
            initial = Note(
                isLocked = _section.value == Section.Vault,
                colorKey = settings.value.defaultColor,
                isChecklist = checklist,
                content = if (checklist) "" else text.orEmpty(),
                items = if (checklist) listOf(com.example.neatly.data.ChecklistItem()) else emptyList(),
                labelIds = listOfNotNull((_section.value as? Section.ByLabel)?.labelId),
            ),
            openReminder = openReminder,
            start = start,
        )
    )

    /**
     * Opens the note a [[link]] points to (matched by title), or creates it if there isn't one yet.
     * [from] is the note the link is in, so a note never opens itself.
     */
    fun openLinkedNote(title: String, from: Long) {
        viewModelScope.launch {
            val all = repository.allNotes.first()
            val target = all.firstOrNull { !it.isTrashed && !it.isLocked && it.title.trim().equals(title.trim(), ignoreCase = true) }
            when {
                target?.id == from -> Unit
                target != null -> { if (target.isArchived) post("Opening an archived note"); openNote(target.id) }
                else -> {
                    val id = repository.save(Note(title = title.trim().take(200), colorKey = settings.value.defaultColor))
                    post("Created \"${title.trim()}\"")
                    openNote(id)
                }
            }
        }
    }

    val userTemplates = com.example.neatly.data.UserTemplates.all

    fun saveAsTemplate(name: String, note: Note) {
        runCatching { com.example.neatly.data.UserTemplates.add(getApplication(), name, note) }
            .onSuccess { post("Saved as a template. Find it under New › From template.") }
            .onFailure { post("Couldn't save the template") }
    }

    fun deleteTemplate(t: com.example.neatly.data.UserTemplate) {
        val index = userTemplates.value.orEmpty().indexOfFirst { it.id == t.id }
        com.example.neatly.data.UserTemplates.remove(getApplication(), t.id)
        _messages.tryEmit(UiMessage("Template \"${t.name}\" deleted", onUndo = {
            com.example.neatly.data.UserTemplates.restore(getApplication(), t, index)
        }))
    }

    fun newFromTemplate(note: Note) = navigate(
        Screen.Editor(0L, initial = note.copy(createdAt = now(), updatedAt = now()))
    )

    private val _importing = MutableStateFlow(false)
    val importing = _importing.asStateFlow()

    /** Copies images (from the picker, a drop or a share) and opens a new note with them. */
    fun newNoteWithImages(uris: List<Uri>, text: String? = null) {
        if (uris.isEmpty() && text.isNullOrBlank()) return
        viewModelScope.launch {
            _importing.value = true
            val inVault = _section.value == Section.Vault && vaultUnlocked.value
            val names = uris.mapNotNull { com.example.neatly.data.ImageStore.import(getApplication(), it, vault = inVault) }
            _importing.value = false
            if (uris.isNotEmpty() && names.isEmpty() && text.isNullOrBlank()) {
                _messages.emit(UiMessage("Couldn't read that image"))
                return@launch
            }
            navigate(Screen.Editor(0L, initial = Note(
                content = text.orEmpty().take(100_000), images = names, isLocked = inVault, colorKey = settings.value.defaultColor,
                labelIds = listOfNotNull((_section.value as? Section.ByLabel)?.labelId),
            )))
        }
    }

    fun setType(t: NoteType) { _type.value = t }

    // ---- Search -------------------------------------------------------------------------------

    private val _searchQuery = MutableStateFlow("")
    val searchQuery = _searchQuery.asStateFlow()
    private val _searchFilters = MutableStateFlow(SearchFilters())
    val searchFilters = _searchFilters.asStateFlow()

    private val searchPrefs = app.getSharedPreferences("neatly_search", android.content.Context.MODE_PRIVATE)
    private val _recent = MutableStateFlow(searchPrefs.getString("recent", "").orEmpty().split('\n').filter { it.isNotBlank() })
    val recentSearches = _recent.asStateFlow()

    fun openSearch() {
        clearSelection()
        _searchQuery.value = ""
        _searchFilters.value = SearchFilters()
        navigate(Screen.Search)
    }

    fun setSearchQuery(q: String) { _searchQuery.value = q.take(200) }
    fun setSearchFilters(f: SearchFilters) { _searchFilters.value = f }

    fun rememberSearch() {
        val q = _searchQuery.value.trim()
        if (q.length < 2) return
        val list = (listOf(q) + _recent.value.filterNot { it.equals(q, true) }).take(8)
        _recent.value = list
        searchPrefs.edit().putString("recent", list.joinToString("\n")).apply()
    }

    fun clearRecentSearches() {
        _recent.value = emptyList()
        searchPrefs.edit().remove("recent").apply()
    }

    val searchResults: StateFlow<List<Note>> = combine(notes, _searchQuery, _searchFilters, labels) { all, query, f, labels ->
        findNotes(all ?: return@combine emptyList(), query, f, labels.associate { it.id to it.name })
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // ---- Locked notes (vault) ------------------------------------------------------------

    /** Asks the UI to show the biometric / screen-lock prompt, then runs the action. */
    private val _authRequests = MutableSharedFlow<() -> Unit>(extraBufferCapacity = 1)
    val authRequests = _authRequests.asSharedFlow()

    /** Set by the editor while it's showing a locked note, so auto-lock can close it. */
    val editingLocked = MutableStateFlow(false)

    fun requireVault(action: () -> Unit = {}) {
        if (vaultUnlocked.value) action() else _authRequests.tryEmit(action)
    }

    fun lockVault() {
        com.example.neatly.security.Vault.lock()
        // Forget any decrypted photos held in memory.
        runCatching { coil3.SingletonImageLoader.get(getApplication()).memoryCache?.clear() }
        if (editingLocked.value && current is Screen.Editor) back()
        editingLocked.value = false
        clearSelection()
    }

    /** With sync on, says what locking does to the note's other copies before doing it. */
    val lockWarning = MutableStateFlow<(() -> Unit)?>(null)
    fun beforeLocking(action: () -> Unit) {
        if (com.example.neatly.data.FolderSync.isOn) lockWarning.value = { requireVault(action) } else requireVault(action)
    }
    fun photoProblem() = if (com.example.neatly.data.FolderSync.isOn) "hasn't arrived yet or couldn't be copied" else "couldn't be copied"

    /** Moves notes into the vault (encrypting them with the vault key). */
    fun lockNotes(targets: List<Note> = selectedNotes()) = beforeLocking {
        if (targets.isEmpty()) return@beforeLocking
        viewModelScope.launch {
            val done = changeLock(targets, locked = true)
            clearSelection()
            _messages.emit(UiMessage(
                if (done == targets.size) "${plural(done, "Note")} moved to Locked notes"
                else "${plural(targets.size - done, "1 note")} couldn't be locked, because a photo ${photoProblem()}"
            ))
        }
    }

    /** Takes notes out of the vault. Only possible while it's unlocked. */
    fun unlockNotes(targets: List<Note> = selectedNotes()) = requireVault {
        val open = targets.map { repository.reveal(it) }.filter { !it.isSealedShut }
        if (open.isEmpty()) return@requireVault
        viewModelScope.launch {
            val done = changeLock(open, locked = false)
            clearSelection()
            _messages.emit(UiMessage(
                if (done == open.size) "${plural(done, "Note")} unlocked"
                else "Couldn't copy a photo, so ${plural(open.size - done, "1 note")} couldn't be unlocked"
            ))
        }
    }

    /** Returns how many notes were changed; a note whose photo couldn't be copied stays as it was. */
    private suspend fun changeLock(targets: List<Note>, locked: Boolean): Int =
        targets.count { NoteLocks.change(getApplication(), repository, it.id, locked) }

    fun selectSection(section: Section) {
        _section.value = section
        clearSelection()
        _query.value = ""
        _type.value = NoteType.All
    }

    fun setQuery(q: String) { _query.value = q }

    // ---- Selection ------------------------------------------------------------------------

    fun toggleSelect(id: Long) = _selection.update { if (id in it) it - id else it + id }
    fun selectAll() { _selection.value = home.value.all.map { it.id }.toSet() }
    fun clearSelection() { _selection.value = emptySet() }

    private fun selectedNotes(): List<Note> {
        val ids = _selection.value
        return home.value.all.filter { it.id in ids }
    }

    // ---- Note actions ---------------------------------------------------------------------

    private fun now() = System.currentTimeMillis()

    /** Makes the change [f] to notes; see [NoteLocks.edit] for what it may do. */
    private fun mutate(targets: List<Note>, message: String?, undoable: Boolean = true, keepSelection: Boolean = false, f: (Note) -> Note) {
        if (targets.isEmpty()) return
        viewModelScope.launch {
            val before = try {
                NoteLocks.edit(repository, targets.map { it.id }, f)
            } catch (e: com.example.neatly.security.VaultLockedException) {
                _messages.emit(UiMessage("Unlock your locked notes first"))
                return@launch
            }
            if (!keepSelection) clearSelection()
            if (message != null) _messages.emit(UiMessage(message, if (undoable) before else null))
        }
    }

    private fun plural(n: Int, one: String) = if (n == 1) one else "$n notes"

    /** Closes the note beside the list if it was just moved out of view (archived, trashed…). */
    private fun closePaneFor(targets: List<Note>) {
        if (!twoPane) return
        val open = backStack.lastOrNull() as? Screen.Editor ?: return
        if (targets.any { it.id == open.noteId || it.id == paneNoteId }) back()
    }

    fun archive(targets: List<Note> = selectedNotes()) {
        closePaneFor(targets)
        mutate(targets, "${plural(targets.size, "Note")} archived") {
            it.copy(isArchived = true, isPinned = false)
        }
    }

    fun unarchive(targets: List<Note> = selectedNotes()) =
        mutate(targets, "${plural(targets.size, "Note")} unarchived") { it.copy(isArchived = false) }

    fun trash(targets: List<Note> = selectedNotes()) {
        closePaneFor(targets)
        val at = now()
        mutate(targets, "${plural(targets.size, "Note")} moved to trash") {
            it.copy(isTrashed = true, trashedAt = at, isPinned = false)
        }
    }

    fun restore(targets: List<Note> = selectedNotes()) =
        mutate(targets, "${plural(targets.size, "Note")} restored") {
            it.copy(isTrashed = false, trashedAt = null)
        }

    fun togglePin(targets: List<Note> = selectedNotes()) {
        val pin = targets.any { !it.isPinned }
        val at = now()
        mutate(targets, if (pin) "Pinned" else "Unpinned", undoable = false) {
            it.copy(isPinned = pin, isArchived = if (pin) false else it.isArchived, pinOrder = if (pin && !it.isPinned) at else it.pinOrder)
        }
    }

    /** Saves the order of pinned notes, first in [ordered] shown first. */
    fun reorderPinned(ordered: List<Note>) {
        val base = now()
        val order = ordered.withIndex().associate { (i, n) -> n.id to base - i }
        viewModelScope.launch { NoteLocks.edit(repository, order.keys) { it.copy(pinOrder = order[it.id] ?: it.pinOrder) } }
    }

    fun setColor(key: String, targets: List<Note> = selectedNotes()) =
        mutate(targets, null) { it.copy(colorKey = key) }

    fun toggleLabelOnSelection(labelId: Long) {
        val targets = selectedNotes()
        val add = targets.any { labelId !in it.labelIds }
        // The label sheet stays open, so keep the notes selected and its ticks stay in step.
        mutate(targets, null, keepSelection = true) {
            it.copy(labelIds = if (add) (it.labelIds + labelId).distinct() else it.labelIds - labelId)
        }
    }

    fun duplicate(targets: List<Note> = selectedNotes()) {
        viewModelScope.launch {
            var missed = 0
            // As they are now, with anything typed in the last moment.
            val latest = NoteLocks.latest(repository, targets.map { it.id })
            if (latest.any { it.isSealedShut }) { _messages.emit(UiMessage("Unlock your locked notes first")); return@launch }
            latest.forEach {
                val photos = NotePhotos.copyAll(getApplication(), it.images, vault = it.isLocked)
                missed += photos.missed
                try {
                    repository.save(
                        it.copy(
                            id = 0, title = it.title.takeIf(String::isNotBlank)?.let { t -> "$t (copy)" } ?: "",
                            images = photos.names,
                            isPinned = false, reminderAt = null, createdAt = now(), updatedAt = now(),
                        )
                    )
                } catch (e: com.example.neatly.security.VaultLockedException) {
                    NotePhotos.delete(getApplication(), photos.names)
                    _messages.emit(UiMessage("Unlock your locked notes first"))
                    return@launch
                }
            }
            clearSelection()
            _messages.emit(UiMessage("${plural(targets.size, "Note")} duplicated" + if (missed > 0) ", but ${photosNotCopied(missed)}" else ""))
        }
    }

    private fun photosNotCopied(n: Int) = if (n == 1) "1 photo couldn't be copied" else "$n photos couldn't be copied"

    /**
     * Combines notes into one new note (oldest first) and moves the originals to the trash.
     * Checklists stay a checklist; anything else becomes text with a heading per note.
     */
    fun merge(targets: List<Note> = selectedNotes()) {
        if (targets.size < 2) return
        viewModelScope.launch {
            val ordered = NoteLocks.latest(repository, targets.map { it.id }).sortedBy { it.createdAt }
            if (ordered.any { it.isSealedShut }) { _messages.emit(UiMessage("Unlock your locked notes first")); return@launch }
            if (ordered.size < 2) return@launch
            val photos = NotePhotos.copyAll(getApplication(), ordered.flatMap { it.images }.distinct(), vault = false)
            val merged = mergeNotes(ordered).copy(images = photos.names)
            val id = try { repository.save(merged) } catch (e: com.example.neatly.security.VaultLockedException) {
                NotePhotos.delete(getApplication(), photos.names)
                _messages.emit(UiMessage("Unlock your locked notes first")); return@launch
            }
            val at = now()
            val before = NoteLocks.edit(repository, ordered.map { it.id }) { it.copy(isTrashed = true, trashedAt = at, isPinned = false) }
            clearSelection()
            // If one of them was open beside the list, show the merged note there instead.
            val open = backStack.lastOrNull() as? Screen.Editor
            if (twoPane && open != null && ordered.any { it.id == open.noteId || it.id == paneNoteId }) openNote(id)
            val problem = if (photos.missed > 0) ", but ${photosNotCopied(photos.missed)}. The originals are in the trash." else ""
            _messages.emit(UiMessage("${ordered.size} notes merged$problem", onUndo = {
                viewModelScope.launch {
                    putBack(before)
                    repository.get(id)?.let { repository.deleteForever(listOf(it)) }
                }
            }))
        }
    }

    fun deleteForever(targets: List<Note> = selectedNotes()) {
        viewModelScope.launch {
            repository.deleteForever(targets)
            clearSelection()
            _messages.emit(UiMessage("${plural(targets.size, "Note")} deleted forever"))
        }
    }

    fun emptyTrash() {
        viewModelScope.launch {
            repository.emptyTrash()
            _messages.emit(UiMessage("Trash emptied"))
        }
    }

    fun undo(snapshot: List<Note>) {
        viewModelScope.launch { putBack(snapshot) }
    }

    /** Undoes a list action. Only what those change is put back, so text or a lock changed since is kept. */
    private suspend fun putBack(snapshot: List<Note>) {
        val olds = snapshot.associateBy { it.id }
        val found = NoteLocks.edit(repository, olds.keys) {
            val old = olds.getValue(it.id)
            it.copy(
                isArchived = old.isArchived, isTrashed = old.isTrashed, trashedAt = old.trashedAt,
                isPinned = old.isPinned && !it.isLocked, pinOrder = old.pinOrder,
                reminderAt = old.reminderAt, reminderRepeat = old.reminderRepeat,
            )
        }
        val deleted = olds.keys - found.map { it.id }.toSet()
        if (deleted.isNotEmpty()) repository.restore(deleted.map(olds::getValue))
    }

    /** Runs the user's configured swipe action, adapting it to the current section. */
    fun onSwipe(note: Note, action: SwipeAction) {
        when (_section.value) {
            Section.Trash -> if (action == SwipeAction.Trash) deleteForever(listOf(note)) else restore(listOf(note))
            Section.Archive -> if (action == SwipeAction.Archive) unarchive(listOf(note)) else perform(note, action)
            else -> perform(note, action)
        }
    }

    private fun perform(note: Note, action: SwipeAction) = when (action) {
        SwipeAction.Archive -> archive(listOf(note))
        SwipeAction.Trash -> trash(listOf(note))
        SwipeAction.Pin -> togglePin(listOf(note))
        SwipeAction.None -> Unit
    }

    fun clearReminder(note: Note) = mutate(listOf(note), "Reminder removed") { it.copy(reminderAt = null) }

    fun toggleChecklistItem(note: Note, itemId: String) {
        val item = note.items.firstOrNull { it.id == itemId } ?: return
        val at = now()
        // Sets the tick to what was tapped, rather than flipping whatever each copy has.
        mutate(listOf(note), null) { it.withTick(itemId, !item.checked, at) }
    }

    // ---- Labels ---------------------------------------------------------------------------

    fun saveLabel(label: Label) = viewModelScope.launch {
        val name = label.name.trim()
        if (name.isEmpty()) return@launch
        if (labels.value.any { it.name.equals(name, true) && it.id != label.id }) {
            _messages.emit(UiMessage("A label called \"$name\" already exists"))
            return@launch
        }
        repository.saveLabel(label.copy(name = name))
    }

    suspend fun createLabel(name: String): Long? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        labels.value.firstOrNull { it.name.equals(trimmed, true) }?.let { return it.id }
        return repository.saveLabel(Label(name = trimmed))
    }

    fun deleteLabel(label: Label) = viewModelScope.launch {
        repository.deleteLabel(label)
        if ((_section.value as? Section.ByLabel)?.labelId == label.id) _section.value = Section.Notes
        _messages.emit(UiMessage("Label \"${label.name}\" deleted"))
    }

    // ---- Settings & backup ------------------------------------------------------------------

    fun updateSettings(f: (Settings) -> Settings) {
        settingsStore.update(f)
        val days = settings.value.trashDays.toLong()
        if (days != com.example.neatly.data.NotesRepository.trashDays) {
            com.example.neatly.data.NotesRepository.trashDays = days
            viewModelScope.launch { repository.purgeOldTrash() }
        }
    }

    fun export(uri: Uri) = viewModelScope.launch {
        val msg = runCatching { repository.exportTo(uri) }
            .fold({ "Exported $it notes" }, { "Export failed: ${it.message}" })
        _messages.emit(UiMessage(msg))
    }

    /** A password-protected backup waiting for its password (Settings shows the prompt). */
    val backupNeedingPassword = MutableStateFlow<Uri?>(null)

    fun import(uri: Uri, password: String? = null) = viewModelScope.launch {
        runCatching { repository.importFrom(uri, password) }.fold(
            onSuccess = {
                backupNeedingPassword.value = null
                _messages.emit(UiMessage(when (it) { 0 -> "Everything in that backup is already here"; 1 -> "Restored 1 note"; else -> "Restored $it notes" }))
            },
            onFailure = { e ->
                when (e) {
                    is com.example.neatly.data.NotesRepository.BackupPasswordNeeded -> backupNeedingPassword.value = uri
                    is com.example.neatly.security.BackupCrypto.WrongPassword -> {
                        _messages.emit(UiMessage("That password didn't work"))
                        backupNeedingPassword.value = uri
                    }
                    else -> { backupNeedingPassword.value = null; _messages.emit(UiMessage("Import failed: ${e.message}")) }
                }
            },
        )
    }

    fun backupNow() = viewModelScope.launch {
        val r = com.example.neatly.data.AutoBackup.runNow(getApplication())
        _messages.emit(UiMessage(r.fold({ "Encrypted backup saved ($it notes)" }, { "Backup failed: ${it.message}" })))
    }

    /** Runs something to do with sync, which carries on if its screen is closed. */
    fun runSync(work: suspend () -> Unit, done: (Throwable?) -> Unit) = viewModelScope.launch {
        done(try { work(); null } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { e })
    }

    fun post(text: String) { _messages.tryEmit(UiMessage(text)) }
}

/** What a search finds, best first. Windows has the same rules: fixtures/finding.json holds these answers. */
fun findNotes(all: List<Note>, query: String, f: SearchFilters, labelNames: Map<Long, String>): List<Note> {
    val q = query.trim()
    if (q.isEmpty() && !f.isActive) return emptyList()
    return all.asSequence()
        .filter { !it.isLocked } // locked notes are only searchable inside Locked
        .filter {
            when (f.scope) {
                SearchScope.Everywhere -> !it.isTrashed
                SearchScope.Archive -> it.isArchived && !it.isTrashed
                SearchScope.Trash -> it.isTrashed
            }
        }
        .filter {
            when (f.type) {
                NoteType.All -> true
                NoteType.Text -> !it.isChecklist
                NoteType.Lists -> it.isChecklist
                NoteType.Photos -> it.images.isNotEmpty()
            }
        }
        .filter { f.labels.isEmpty() || it.labelIds.any { id -> id in f.labels } }
        .filter { f.colors.isEmpty() || it.colorKey in f.colors }
        .filter { !f.pinned || it.isPinned }
        .filter { !f.reminders || it.reminderAt != null }
        .filter { !f.links || com.example.neatly.data.RichText.links(it.content).isNotEmpty() }
        .filter { q.isEmpty() || it.matches(q, labelNames) }
        // Title hits first, then most recently edited.
        .sortedWith(compareByDescending<Note> { q.isNotEmpty() && it.title.contains(q, true) }.thenByDescending { it.updatedAt })
        .toList()
}

fun Note.matches(query: String, labelNames: Map<Long, String>): Boolean {
    val q = query.trim()
    return title.contains(q, true) ||
        content.contains(q, true) ||
        items.any { it.text.contains(q, true) } ||
        labelIds.any { labelNames[it]?.contains(q, true) == true }
}

/**
 * One note with everything in [ordered], oldest first. Checklists stay a checklist; anything else becomes
 * text with a heading per note. Windows has the same rules: fixtures/finding.json holds these answers.
 */
fun mergeNotes(ordered: List<Note>): Note {
    val allLists = ordered.all { it.isChecklist }
    val title = ordered.firstOrNull { it.title.isNotBlank() }?.title?.trim().orEmpty()
    val body = if (allLists) "" else ordered.mapIndexed { i, n ->
        val text = if (n.isChecklist) n.items.filter { it.text.isNotBlank() }.joinToString("\n") { "- " + it.text }
        else n.content.trim()
        val heading = n.title.trim().takeIf { it.isNotBlank() && !(i == 0 && it == title) }
        listOfNotNull(heading?.let { "## $it" }, text.takeIf { it.isNotBlank() }).joinToString("\n")
    }.filter { it.isNotBlank() }.joinToString("\n\n")
    // A list and its duplicate have items with the same ids. They're still different items.
    val ids = HashSet<String>()
    val items = if (!allLists) emptyList() else ordered.flatMap { it.items }.filter { it.text.isNotBlank() }
        .map { if (ids.add(it.id)) it else it.copy(id = java.util.UUID.randomUUID().toString()) }
    return Note(
        title = title,
        content = body,
        isChecklist = allLists,
        items = items,
        colorKey = ordered.first().colorKey,
        labelIds = ordered.flatMap { it.labelIds }.distinct(),
        isPinned = ordered.any { it.isPinned },
        pinOrder = ordered.maxOf { it.pinOrder },
    )
}
