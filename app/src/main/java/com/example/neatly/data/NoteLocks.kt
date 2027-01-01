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

    /** Sync may be about to change the stored note. Only called while [NoteLocks] is held. */
    suspend fun beforeSync()

    /** The note as it's stored now that sync has finished, or null if it's been deleted. */
    suspend fun afterSync(stored: Note?)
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
     * False if a photo couldn't be copied or hasn't arrived yet, or the note can't be read; it then stays as it was.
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
                // Locking takes a note off the other devices, so a photo that's only there has to arrive first.
                if (locked && FolderSync.isOn && note.images.any { !ImageStore.file(context, it).exists() }) return@holding false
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

    /** Lets sync change notes, with everything typed so far saved first. Editors then show what changed. */
    suspend fun syncing(repository: NotesRepository, work: suspend () -> Unit) =
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            holding {
                val open = editors.toList()
                open.forEach { it.beforeSync() }
                work()
                open.forEach { if (it.openId != 0L) it.afterSync(repository.get(it.openId)) }
            }
        }

    /** Notes as they are now, with everything typed so far saved first. */
    suspend fun latest(repository: NotesRepository, noteIds: List<Long>): List<Note> =
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            holding {
                editors.filter { it.openId in noteIds }.forEach { it.saveWaiting() }
                noteIds.mapNotNull { repository.get(it) }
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

/**
 * This note, which was changed from [base], with the changes [new] made to [base] as well. Where both
 * changed the same thing, this one wins.
 */
fun Note.withChanges(base: Note, new: Note): Note {
    fun <T> pick(get: (Note) -> T) = get(if (get(this) == get(base)) new else this)
    val old = base.items.associateBy { it.id }
    val mine = items.associateBy { it.id }
    val merged = new.items.mapNotNull { i -> mine[i.id]?.takeIf { it != old[i.id] } ?: i.takeIf { i.id in mine || i.id !in old } }.toMutableList()
    items.forEachIndexed { n, i -> // ones added here, or changed here and removed there
        if (merged.none { it.id == i.id } && i != old[i.id]) merged.add(merged.indexOfFirst { it.id == items.getOrNull(n - 1)?.id } + 1, i)
    }
    return new.copy(
        title = pick { it.title }, content = pick { it.content }, isChecklist = pick { it.isChecklist },
        items = if (items == base.items) new.items else if (isChecklist != base.isChecklist) items else merged,
        colorKey = pick { it.colorKey }, labelIds = pick { it.labelIds }, images = pick { it.images }, isPinned = pick { it.isPinned }, pinOrder = pick { it.pinOrder },
        reminderAt = pick { it.reminderAt }, reminderRepeat = pick { it.reminderRepeat }, showLinkPreviews = pick { it.showLinkPreviews }, updatedAt = maxOf(updatedAt, new.updatedAt),
    )
}

/** This note with an item ticked or unticked. Unchanged if the item already is, or isn't there. */
fun Note.withTick(itemId: String, checked: Boolean, at: Long): Note =
    if (items.none { it.id == itemId && it.checked != checked }) this
    else copy(items = items.toggled(itemId), updatedAt = at)
