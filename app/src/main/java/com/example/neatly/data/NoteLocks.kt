package com.example.neatly.data

import android.content.Context
import com.example.neatly.security.Vault
import com.example.neatly.security.VaultLockedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.WeakHashMap

/** A note that's open for editing, which may be ahead of what's stored. */
interface OpenNote {
    /** 0 until a new note has been saved. */
    val openId: Long

    /** Every photo the editor could still save, including ones only an undo step knows about. */
    val photos: List<String>

    /** Saves changes still waiting to be saved. Only called while [NoteLocks] is held. */
    suspend fun saveWaiting()

    /** The note was locked or unlocked as [stored]. [renamed] has the new names of its photos by old name. */
    fun lockChanged(stored: Note, renamed: Map<String, String>)

    /** [change] was made to the stored note from somewhere else, such as the list. */
    fun changedElsewhere(change: (Note) -> Note)
}

/**
 * The one place notes are locked and unlocked, whether from the list or the editor, and where the
 * list, widgets and reminders make their other changes. A note can be open in an editor meanwhile,
 * so every editor saves through here too, and is told about the change: otherwise its next save
 * would undo it.
 *
 * Editors belong to the main thread, so [register] and [holding] are for that thread only. [change]
 * and [edit] switch to it themselves.
 */
object NoteLocks {
    /** Editors aren't always closed (another note can take their place), so they're not kept alive here. */
    private val editors: MutableSet<OpenNote> = Collections.newSetFromMap(WeakHashMap())
    private val mutex = Mutex()

    fun register(editor: OpenNote) { editors += editor }

    /** Runs [block] while no note is being locked, unlocked or saved from an editor. */
    suspend fun <T> holding(block: suspend () -> T): T = mutex.withLock { block() }

    /**
     * Locks or unlocks a note and re-encrypts its photos, without touching photos other notes use.
     * False if a photo couldn't be copied or the note can't be read; it then stays as it was.
     */
    suspend fun change(context: Context, repository: NotesRepository, noteId: Long, locked: Boolean): Boolean =
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            holding {
                val open = editors.filter { it.openId == noteId }
                open.forEach { it.saveWaiting() }
                // Read it again: the list can be a moment behind what an editor has saved.
                val note = repository.get(noteId) ?: return@holding true // deleted meanwhile
                if (note.isSealedShut) return@holding false
                // Sealed before anything changes, so the vault closing halfway can't stop it being saved.
                val ready = if (!locked) note else try { Vault.seal(note) } catch (e: VaultLockedException) { return@holding false }
                val names = (note.images + open.flatMap { it.photos }).distinct()
                val all = if (names.isEmpty()) emptyList() else repository.allNotes.first()
                val renamed = NotePhotos.changeLock(context, noteId, names, all, vault = locked) ?: return@holding false
                val changed = note.withLock(locked, renamed)
                repository.update(listOf(ready.withLock(locked, renamed).copy(sealed = ready.sealed)))
                // Anything typed since is still in the editors, and is saved with the new lock state.
                editors.filter { it.openId == noteId }.forEach { it.lockChanged(changed, renamed) }
                true
            }
        }

    /**
     * Makes a change to notes from outside the editor. It's made to each note as it's stored now, not
     * to the caller's copy, which can be behind. An open editor makes the same [change] to its own
     * copy and undo steps, so it should only touch what the action is about, and give the same result
     * if the note already has it. Returns the notes as they were.
     */
    suspend fun edit(repository: NotesRepository, noteIds: Collection<Long>, change: (Note) -> Note): List<Note> =
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            holding {
                val ids = noteIds.toSet()
                editors.filter { it.openId in ids }.forEach { it.saveWaiting() }
                val before = ids.mapNotNull { repository.get(it) }
                if (before.isNotEmpty()) repository.update(before.map(change))
                editors.filter { it.openId in ids }.forEach { it.changedElsewhere(change) }
                before
            }
        }
}

/** This note locked or unlocked, with its photos under their new names. */
fun Note.withLock(locked: Boolean, renamed: Map<String, String>): Note =
    copy(isLocked = locked, isPinned = isPinned && !locked, sealed = null, images = images.map { renamed[it] ?: it })

/** This note with an item ticked or unticked. Unchanged if the item already is, or isn't there. */
fun Note.withTick(itemId: String, checked: Boolean, at: Long): Note =
    if (items.none { it.id == itemId && it.checked != checked }) this
    else copy(items = items.toggled(itemId), updatedAt = at)
