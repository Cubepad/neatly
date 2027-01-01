package com.example.neatly.ui.editor

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.neatly.data.ChecklistItem
import com.example.neatly.data.asText
import com.example.neatly.data.groups
import com.example.neatly.data.itemsFromText
import com.example.neatly.data.moved
import com.example.neatly.data.without
import com.example.neatly.data.toggled
import com.example.neatly.data.Note
import com.example.neatly.data.ImageStore
import com.example.neatly.data.NoteLocks
import com.example.neatly.data.NotesRepository
import com.example.neatly.data.OpenNote
import com.example.neatly.data.withChanges
import com.example.neatly.data.withLock
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Holds one note while it's being edited. Changes are auto-saved after a short pause, and a
 * coalescing history gives the editor undo / redo.
 */
class EditorViewModel(
    val repository: NotesRepository,
    private val noteId: Long,
    initial: Note?,
    /** The note as the list already has it, so it's on screen from the very first frame. */
    cached: Note? = null,
) : ViewModel(), OpenNote {

    private val _note = MutableStateFlow(initial ?: cached ?: Note())
    val note: StateFlow<Note> = _note.asStateFlow()

    /** Bumped whenever the text changes from somewhere other than typing (undo, dictation…). */
    private val _revision = MutableStateFlow(0)
    val revision = _revision.asStateFlow()

    private val _loaded = MutableStateFlow(noteId == 0L || cached != null)
    val loaded = _loaded.asStateFlow()

    private val _saved = MutableStateFlow(initial == null || initial.isBlank)
    val saved = _saved.asStateFlow()

    /** Item to focus after it's been added (e.g. pressing enter on a checklist row). */
    private val _focusItem = MutableStateFlow<String?>(null)
    val focusItem = _focusItem.asStateFlow()

    private val undoStack = ArrayDeque<Note>()
    private val redoStack = ArrayDeque<Note>()
    private val _canUndo = MutableStateFlow(false)
    val canUndo = _canUndo.asStateFlow()
    private val _canRedo = MutableStateFlow(false)
    val canRedo = _canRedo.asStateFlow()
    private var lastHistoryPush = 0L

    private var saveJob: Job? = null

    /** The note as it was when this editing session started, kept for version history. */
    private var original: Note? = cached
    private var dirty = initial != null && !initial.isBlank

    init {
        NoteLocks.register(this)
        // A note that starts with content (shared text, photos, a template) is saved straight away, so
        // it isn't lost if the app is closed before anything is typed.
        if (dirty) saveJob = viewModelScope.launch { persist() }
        if (noteId != 0L) {
            viewModelScope.launch {
                val stored = NoteLocks.holding { repository.get(noteId) }
                // Usually identical to the cached copy. If you've already started typing, keep that.
                if (stored != null && (cached == null || (stored != cached && _note.value === cached))) {
                    _note.value = stored
                    original = stored
                    if (cached != null) _revision.value++
                }
                if (cached == null) _revision.value++
                _loaded.value = true
            }
        }
    }

    private fun edit(coalesce: Boolean = true, f: (Note) -> Note) {
        val before = _note.value
        val after = f(before).copy(updatedAt = System.currentTimeMillis())
        if (after.copy(updatedAt = 0) == before.copy(updatedAt = 0)) return
        val t = System.currentTimeMillis()
        // Typing bursts collapse into a single undo step; discrete actions are always a step.
        if (!coalesce || t - lastHistoryPush > 900) {
            undoStack.addLast(before)
            if (undoStack.size > 100) undoStack.removeFirst()
            redoStack.clear()
        }
        lastHistoryPush = t
        _note.value = after
        syncHistoryFlags()
        scheduleSave()
    }

    private fun syncHistoryFlags() {
        _canUndo.value = undoStack.isNotEmpty()
        _canRedo.value = redoStack.isNotEmpty()
    }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(_note.value)
        _note.value = prev.copy(id = _note.value.id)
        _revision.value++
        lastHistoryPush = 0
        syncHistoryFlags()
        scheduleSave()
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(_note.value)
        _note.value = next.copy(id = _note.value.id)
        _revision.value++
        lastHistoryPush = 0
        syncHistoryFlags()
        scheduleSave()
    }

    private fun scheduleSave() {
        dirty = true
        _saved.value = false
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(600)
            persist()
        }
    }

    /**
     * One save at a time, and never abandoned halfway: a new note only gets its id once it's been
     * saved, so a save cut short by more typing could otherwise store the note twice. It also waits
     * for the note to be locked or unlocked, so it can't be saved the way it was before.
     */
    private suspend fun persist() = NoteLocks.holding { withContext(NonCancellable) { write() } }

    private suspend fun write() {
        val n = _note.value
        if (n.isBlank && n.id == 0L) return
        if (n.isSealedShut) return // can't edit what we can't read
        val id = try {
            // If the note was archived / trashed / merged from the list while open here, keep that.
            val current = if (n.id != 0L) repository.get(n.id) else null
            repository.save(
                if (current == null) n
                else n.copy(isTrashed = current.isTrashed, trashedAt = current.trashedAt, isArchived = current.isArchived)
            )
        } catch (e: com.example.neatly.security.VaultLockedException) {
            return // vault locked mid-edit: keep the last saved version
        }
        val latest = _note.value
        if (n.id == 0L) _note.value = latest.copy(id = id)
        // Anything typed while this was saving still needs its own save (already scheduled).
        if (latest === n) {
            dirty = false
            _saved.value = true
        }
    }

    // ---- Text ----------------------------------------------------------------------------

    fun setTitle(v: String) = edit { it.copy(title = v) }
    fun setContent(v: String) = edit { it.copy(content = v) }

    // ---- Checklist -----------------------------------------------------------------------

    fun toggleChecklistMode() {
        convertMode()
        _revision.value++
    }

    private fun convertMode() = edit(coalesce = false) { n ->
        if (n.isChecklist) {
            n.copy(
                isChecklist = false,
                content = n.items.asText(),
                items = emptyList(),
            )
        } else {
            n.copy(
                isChecklist = true,
                items = itemsFromText(n.content).ifEmpty { listOf(ChecklistItem()) },
                content = "",
            )
        }
    }

    fun setItemText(id: String, text: String) {
        // Pasting multiple lines splits them into separate items.
        if ('\n' in text) {
            val parts = text.split('\n')
            edit(coalesce = false) { n ->
                val idx = n.items.indexOfFirst { it.id == id }
                if (idx < 0) return@edit n
                val first = n.items[idx].copy(text = parts.first())
                val extra = parts.drop(1).map { ChecklistItem(text = it) }
                _focusItem.value = extra.lastOrNull()?.id
                n.copy(items = n.items.toMutableList().apply {
                    set(idx, first)
                    addAll(idx + 1, extra)
                })
            }
        } else {
            edit { n -> n.copy(items = n.items.map { if (it.id == id) it.copy(text = text) else it }) }
        }
    }

    /** Ticking a parent ticks its sub-items too; unticking it leaves them as they were. */
    fun toggleItem(id: String) = edit(coalesce = false) { n -> n.copy(items = n.items.toggled(id)) }

    /** Makes an item a sub-item of the one above it (or back into a normal item). */
    fun setIndent(id: String, indent: Int) = edit(coalesce = false) { n ->
        val idx = n.items.indexOfFirst { it.id == id }
        if (idx <= 0 && indent > 0) return@edit n // the first item can't be a sub-item
        n.copy(items = n.items.map { if (it.id == id) it.copy(indent = indent.coerceIn(0, 1)) else it })
    }

    fun setDue(id: String, due: Long?) = edit(coalesce = false) { n ->
        n.copy(items = n.items.map { if (it.id == id) it.copy(due = due) else it })
    }

    fun addItem(afterId: String? = null) {
        // A new item after a sub-item is a sub-item too, so you can keep listing steps.
        val indent = afterId?.let { id -> _note.value.items.firstOrNull { it.id == id }?.indent } ?: 0
        val item = ChecklistItem(indent = indent)
        edit(coalesce = false) { n ->
            val idx = afterId?.let { id -> n.items.indexOfFirst { it.id == id } } ?: -1
            val list = n.items.toMutableList()
            if (idx >= 0) list.add(idx + 1, item) else {
                // New items go after the last unchecked item so they don't land among done ones.
                val lastOpen = list.indexOfLast { !it.checked }
                list.add(lastOpen + 1, item)
            }
            n.copy(items = list)
        }
        _focusItem.value = item.id
    }

    /** Removes an item; returns the id of the item that should take focus instead. */
    fun removeItem(id: String): String? {
        val items = _note.value.items
        val idx = items.indexOfFirst { it.id == id }
        val focus = items.getOrNull(idx - 1)?.id ?: items.getOrNull(idx + 1)?.id
        edit(coalesce = false) { n -> n.copy(items = n.items.without { it.id == id }) }
        _focusItem.value = focus
        return focus
    }

    /** Swaps an item (with its sub-items) with the one shown above or below it. False if it can't go further. */
    fun moveItem(id: String, down: Boolean): Boolean {
        val items = _note.value.items
        val moved = items.moved(id, down)
        if (moved == items) return false
        edit(coalesce = false) { it.copy(items = moved) }
        return true
    }

    fun sortItems() = edit(coalesce = false) { n ->
        // Sorts the top-level items; sub-items travel with their parent.
        val (open, done) = n.items.groups().partition { !it.root.checked }
        n.copy(items = open.sortedBy { it.root.text.lowercase() }.flatMap { it.all } + done.flatMap { it.all })
    }

    fun clearChecked() = edit(coalesce = false) { n -> n.copy(items = n.items.without { it.checked }) }
    fun uncheckAll() = edit(coalesce = false) { n -> n.copy(items = n.items.map { it.copy(checked = false) }) }
    fun focusConsumed() { _focusItem.value = null }

    // ---- Metadata --------------------------------------------------------------------------

    fun setColor(key: String) = edit(coalesce = false) { it.copy(colorKey = key) }
    fun togglePin() = edit(coalesce = false) { it.copy(isPinned = !it.isPinned, pinOrder = if (!it.isPinned) System.currentTimeMillis() else it.pinOrder) }
    /** Re-reads the note, e.g. after the vault was unlocked. */
    fun reload() {
        if (openId == 0L) return
        viewModelScope.launch {
            NoteLocks.holding { repository.get(openId)?.let { _note.value = it } }
            _revision.value++
        }
    }

    // ---- Locking -----------------------------------------------------------------------------

    override val openId: Long get() = _note.value.id.takeIf { it != 0L } ?: noteId
    override val photos: List<String> get() = (undoStack + redoStack + _note.value).flatMap { it.images }

    override suspend fun saveWaiting() {
        if (!dirty) return
        saveJob?.cancel()
        write()
    }

    /**
     * Undo steps change with the note: going back to one must not bring back the old lock state, or
     * photos encrypted for it. Locking isn't a step itself.
     */
    override fun lockChanged(stored: Note, renamed: Map<String, String>) {
        undoStack.indices.forEach { undoStack[it] = undoStack[it].withLock(stored.isLocked, renamed) }
        redoStack.indices.forEach { redoStack[it] = redoStack[it].withLock(stored.isLocked, renamed) }
        if (_note.value.isSealedShut) { // opened while it couldn't be read
            _note.value = stored
            _revision.value++
        } else {
            _note.value = _note.value.withLock(stored.isLocked, renamed)
        }
        lastHistoryPush = 0
    }

    /** Undo steps get the change too, so undoing something typed here doesn't also undo it. */
    override fun changedElsewhere(change: (Note) -> Note) {
        val id = openId // steps from before a new note was saved don't have it yet
        undoStack.indices.forEach { undoStack[it] = change(undoStack[it].copy(id = id)) }
        redoStack.indices.forEach { redoStack[it] = change(redoStack[it].copy(id = id)) }
        _note.value = change(_note.value.copy(id = id))
    }

    /** The note here, and as it was stored, when sync started. */
    private var synced: Pair<Note, Note>? = null
    /** Another device deleted the note. */
    private val _gone = MutableStateFlow(false)
    val gone = _gone.asStateFlow()

    override suspend fun beforeSync() {
        saveWaiting()
        synced = if (openId == 0L) null else repository.get(openId)?.let { _note.value to it }
    }

    /** Undo steps are from before the change, so going back to one would undo it everywhere. They're dropped. */
    override suspend fun afterSync(stored: Note?) {
        val (base, before) = synced ?: return
        val now = _note.value
        if (stored == null) {
            if (now === base) _gone.value = true // otherwise it's been typed in since, and is saved again
            return
        }
        if (now.isLocked || stored.isLocked || stored == before) return
        if (now.content != base.content && stored.content != base.content) repository.addVersion(stored)
        if (!changedSinceOpen(base)) original = stored
        _note.value = if (now === base) stored else now.withChanges(base, stored)
        undoStack.clear(); redoStack.clear(); syncHistoryFlags()
        lastHistoryPush = 0
        _revision.value++
    }

    /** Locks or unlocks the note. False if a photo couldn't be copied; the note then stays as it was. */
    suspend fun setLocked(context: Context, locked: Boolean): Boolean = withContext(NonCancellable) {
        NoteLocks.holding { saveWaiting() } // so a new note has its id
        if (openId == 0L) { // still empty, so there's nothing stored to change
            NoteLocks.holding {
                ImageStore.moveTo(context, photos, vault = locked) // ones an undo step would bring back
                lockChanged(_note.value.copy(isLocked = locked), emptyMap())
            }
            return@withContext true
        }
        if (!NoteLocks.change(context, repository, openId, locked)) return@withContext false
        _note.value = _note.value.copy(updatedAt = System.currentTimeMillis())
        scheduleSave()
        flush()
        true
    }

    fun setShowLinkPreviews(show: Boolean) = edit(coalesce = false) { it.copy(showLinkPreviews = show) }
    fun setReminder(at: Long?, repeat: com.example.neatly.data.ReminderRepeat = com.example.neatly.data.ReminderRepeat.None) =
        edit(coalesce = false) { it.copy(reminderAt = at, reminderRepeat = if (at == null) "none" else repeat.key) }

    // ---- Images & quick input ---------------------------------------------------------------

    /** Adds photos that were just imported, even if the note was locked or unlocked in the meantime. */
    suspend fun addPhotos(context: Context, names: List<String>) = NoteLocks.holding {
        ImageStore.moveTo(context, names, vault = _note.value.isLocked)
        addImages(names)
    }

    fun addImages(names: List<String>) {
        if (names.isEmpty()) return
        edit(coalesce = false) { it.copy(images = it.images + names) }
    }

    fun removeImage(name: String) = edit(coalesce = false) { it.copy(images = it.images - name) }

    fun moveImage(from: Int, to: Int) = edit(coalesce = false) { n ->
        if (from !in n.images.indices || to !in n.images.indices) n
        else n.copy(images = n.images.toMutableList().apply { add(to, removeAt(from)) })
    }

    fun moveImage(name: String, delta: Int) {
        val i = _note.value.images.indexOf(name)
        if (i >= 0) moveImage(i, i + delta)
    }

    fun makeCover(name: String) = edit(coalesce = false) { it.copy(images = listOf(name) + (it.images - name)) }

    /** Appends text (dictation, a drop…) to the note, as a new item for checklists. */
    fun appendText(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        edit(coalesce = false) { n ->
            if (n.isChecklist) {
                n.copy(items = n.items.filter { it.text.isNotBlank() || it.checked } + t.lines().filter { it.isNotBlank() }.map { ChecklistItem(text = it) })
            } else {
                n.copy(content = if (n.content.isBlank()) t else n.content.trimEnd() + "\n" + t)
            }
        }
        _revision.value++
    }
    fun toggleLabel(id: Long) = edit(coalesce = false) { n ->
        n.copy(labelIds = if (id in n.labelIds) n.labelIds - id else n.labelIds + id)
    }

    /** Saves right now (used before pinning a shortcut, which needs a real id). */
    suspend fun flush(): Note? {
        saveJob?.cancel()
        val n = _note.value
        if (n.isBlank) return null
        persist()
        return _note.value
    }

    /** Called when leaving the editor: flush pending changes, and drop notes left empty. */
    private fun changedSinceOpen(n: Note): Boolean {
        val o = original ?: return false
        return o.title != n.title || o.content != n.content || o.items != n.items || o.isChecklist != n.isChecklist
    }

    fun history() = repository.history(_note.value.id)

    fun restoreVersion(v: com.example.neatly.data.NoteVersion) {
        edit(coalesce = false) { it.copy(title = v.title, content = v.content, items = v.items, isChecklist = v.isChecklist) }
        _revision.value++
    }

    suspend fun close(): Note? = withContext(NonCancellable) {
        saveJob?.cancel()
        // Lets a save in progress finish, so a new note has its id. A note being locked keeps no history.
        val n = NoteLocks.holding {
            _note.value.also { n -> original?.let { o -> if (!n.isLocked && changedSinceOpen(n)) repository.addVersion(o) } }
        }
        when {
            n.isSealedShut -> n
            n.isBlank && n.id != 0L -> { repository.deleteForever(listOf(n)); null }
            n.isBlank -> null
            dirty -> { persist(); _note.value }
            else -> n
        }
    }
}
