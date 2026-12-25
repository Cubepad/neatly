package com.example.neatly.sync

import androidx.room.withTransaction
import com.example.neatly.data.ChecklistItem
import com.example.neatly.data.Deletion
import com.example.neatly.data.Label
import com.example.neatly.data.NeatlyDatabase
import com.example.neatly.data.Note
import com.example.neatly.data.NoteVersion
import com.example.neatly.data.NotesRepository
import com.example.neatly.data.SyncRecord
import java.util.concurrent.TimeUnit

/**
 * The app's database, for [Syncer]. The database is encrypted with a key from the Android Keystore,
 * so sync's own records, including the sync key, are too.
 *
 * [exclusive] wraps each set of changes, so that the app can keep its editors from saving meanwhile.
 */
class RoomSyncStore(private val db: NeatlyDatabase, override val photos: SyncPhotos, private val exclusive: suspend (suspend () -> Unit) -> Unit = { it() }) : SyncStore {
    /** Row ids of notes that were removed, for putting away their notifications. */
    val removedRows = mutableListOf<Long>()

    private val notes get() = db.noteDao()
    private val labels get() = db.labelDao()
    private val versions get() = db.versionDao()
    private val records get() = db.syncDao()

    override suspend fun <T> together(work: suspend () -> T): T {
        var done: Result<T>? = null
        exclusive { done = Result.success(db.withTransaction { work() }) }
        return done!!.getOrThrow()
    }

    override suspend fun records(kind: String) = records.all(kind).associate { it.id to it.data }
    override suspend fun putRecord(kind: String, id: String, data: String) = records.put(SyncRecord(kind, id, data))
    override suspend fun removeRecord(kind: String, id: String) = records.remove(kind, id)
    override suspend fun removeAllRecords() = records.clear()

    override suspend fun notes() = notes.storedNotes()
    override suspend fun labels() = labels.getAll().map { StoredLabel(it.syncId, it.name, it.createdAt, it.changedAt) }
    override suspend fun deletions(): List<Deletion> = notes.deletions()
    override suspend fun madeWith(syncId: String) = notes.madeWith(syncId)

    override suspend fun note(syncId: String): LocalNote? {
        val n = notes.bySyncId(syncId) ?: return null
        val names = if (n.labelIds.isEmpty()) emptyMap() else labels.getAll().associate { it.id to it.syncId }
        return LocalNote(
            title = n.title, text = n.content, isChecklist = n.isChecklist,
            items = if (n.isChecklist) n.items.map { LocalItem(it.id, it.text, it.checked, it.indent, it.due) } else emptyList(),
            color = n.colorKey, pinned = n.isPinned, pinOrder = n.pinOrder, archived = n.isArchived, trashed = n.isTrashed, trashedAt = n.trashedAt,
            reminderAt = n.reminderAt, repeat = n.reminderRepeat, showLinkPreviews = n.showLinkPreviews, labels = n.labelIds.mapNotNull(names::get),
            photos = n.images.map { it.removeSuffix(PHOTO) }.filter(LocalChanges::isPhotoName), createdAt = n.createdAt, updatedAt = n.updatedAt, changedAt = n.changedAt,
        )
    }

    private fun items(content: List<LocalItem>) = content.map { ChecklistItem(it.id, it.text, it.checked, it.indent, it.due) }

    override suspend fun applyNote(syncId: String, now: LocalNote): Long {
        val was = notes.bySyncId(syncId)
        check(was?.isLocked != true) { "Locked notes don't sync" }
        val ids = if (now.labels.isEmpty()) emptyMap() else labels.getAll().associate { it.syncId to it.id }
        val note = (was ?: Note(syncId = syncId)).copy(
            title = now.title, content = now.text, isChecklist = now.isChecklist, items = items(now.items), colorKey = now.color, labelIds = now.labels.mapNotNull(ids::get),
            isPinned = now.pinned, pinOrder = now.pinOrder, isArchived = now.archived, isTrashed = now.trashed, trashedAt = now.trashedAt,
            reminderAt = now.reminderAt, reminderRepeat = now.repeat, showLinkPreviews = now.showLinkPreviews,
            // Any photo whose name can't sync stays on this device.
            images = now.photos.map { it + PHOTO } + was?.images.orEmpty().filterNot { LocalChanges.isPhotoName(it.removeSuffix(PHOTO)) },
            createdAt = now.createdAt, updatedAt = now.updatedAt, changedAt = maxOf(was?.changedAt ?: 0, now.changedAt),
        )
        // Straight to the row: this isn't a change made here, so it mustn't be marked as one.
        if (was != null) notes.updateRows(listOf(note)) else { notes.forgetDeletion(syncId); notes.insertRow(note) }
        return note.changedAt
    }

    override suspend fun removeNote(syncId: String, at: Long) {
        val note = notes.bySyncId(syncId) ?: return
        versions.deleteFor(listOf(note.id))
        notes.deleteRows(listOf(note.id))
        removedRows += note.id
        records.putDeletion(Deletion(syncId, Deletion.NOTE, at))
    }

    override suspend fun applyLabel(syncId: String, name: String, createdAt: Long, changedAt: Long): Long {
        val was = labels.holderOf(syncId)?.let { id -> labels.getAll().first { it.id == id } }
        val label = (was ?: Label(name = name, syncId = syncId)).copy(name = name, createdAt = createdAt, changedAt = maxOf(changedAt, was?.changedAt ?: 0))
        if (was != null) labels.updateRow(label) else { labels.forgetDeletion(syncId); labels.insertRow(label) }
        return label.changedAt
    }

    override suspend fun removeLabel(syncId: String, at: Long) {
        labels.deleteRow(labels.holderOf(syncId) ?: return)
        records.putDeletion(Deletion(syncId, Deletion.LABEL, at))
    }

    // ---- Version history ---------------------------------------------------------------------

    private fun NoteVersion.sameTextAs(o: NoteVersion) = title == o.title && content == o.content && isChecklist == o.isChecklist && items == o.items
    private suspend fun add(v: NoteVersion) { versions.insert(v); versions.trim(v.noteId, NotesRepository.MAX_VERSIONS) }

    override suspend fun addConflict(syncId: String, content: Content, from: String): Boolean {
        val note = notes.bySyncId(syncId) ?: return false
        val items = if (!content.isChecklist) emptyList() else content.items.map { i ->
            content.allItems.getValue(i).let { ChecklistItem(i, it.text("text"), it.flag("checked"), if (it.number("indent")!! > 0) 1 else 0, it.number("due")) }
        }
        val version = NoteVersion(noteId = note.id, title = content.title, content = content.text, items = items, isChecklist = content.isChecklist, isConflict = true, writtenOn = from)
        if (versions.get(note.id).any { it.sameTextAs(version) }) return false
        add(version)
        return true
    }

    override suspend fun addVersionBeforeSync(syncId: String, writtenHere: Long) {
        val note = notes.bySyncId(syncId) ?: return
        if (note.isBlank) return
        val all = versions.get(note.id)
        val last = all.filterNot { it.isConflict }.maxOfOrNull { it.savedAt }
        if (last != null && last > System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(10) && last > writtenHere) return
        val version = NoteVersion(noteId = note.id, title = note.title, content = note.content, items = note.items, isChecklist = note.isChecklist)
        if (all.none { it.sameTextAs(version) }) add(version)
    }

    override suspend fun moveVersions(from: String, to: String) {
        val target = notes.holderOf(to) ?: return
        val there = versions.get(target)
        for (v in versions.get(notes.holderOf(from) ?: return)) if (there.none { it.sameTextAs(v) }) add(v.copy(id = 0, noteId = target))
    }

    override suspend fun purgeTrash(days: Int): List<String> = together {
        val ids = notes.trashedIds(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days.toLong()))
        val gone = ids.chunked(500).flatMap { notes.syncRows(it) }.map { it.syncId }
        ids.chunked(500).forEach { versions.deleteFor(it); notes.deleteForever(it) }
        removedRows += ids
        gone
    }

    override val trashDays get() = NotesRepository.trashDays.toInt()

    private companion object {
        /** How stored photos are named here. */
        const val PHOTO = ".img"
    }
}
