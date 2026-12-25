package com.example.neatly.data

import android.content.Context
import com.example.neatly.security.Vault
import com.example.neatly.security.VaultLockedException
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
}

/**
 * The one place notes are locked and unlocked, whether from the list or the editor. A note can be
 * open in an editor meanwhile, so every editor saves through here too, and is told about the change:
 * otherwise its next save would bring back the old lock state and photo names.
 *
 * Use from the main thread only.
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
        withContext(NonCancellable) {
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
}

/** This note locked or unlocked, with its photos under their new names. */
fun Note.withLock(locked: Boolean, renamed: Map<String, String>): Note =
    copy(isLocked = locked, isPinned = isPinned && !locked, sealed = null, images = images.map { renamed[it] ?: it })
