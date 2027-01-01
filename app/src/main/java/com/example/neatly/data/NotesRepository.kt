package com.example.neatly.data

import android.content.Context
import android.net.Uri
import com.example.neatly.reminders.ReminderScheduler
import com.example.neatly.security.Vault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class NotesRepository(private val context: Context, private val open: () -> NeatlyDatabase = { NeatlyDatabase.get(context) }) {
    // Opened on first use (see NeatlyDatabase.warmUp), so creating a repository never blocks the UI.
    private val db by lazy { open() }
    private val notes by lazy { db.noteDao() }
    private val labelDao by lazy { db.labelDao() }
    private val converters = Converters()
    private val reminders = ReminderScheduler(context)
    private val previewDao by lazy { db.linkPreviewDao() }
    private val versions by lazy { db.versionDao() }

    fun history(noteId: Long): Flow<List<NoteVersion>> = versions.observe(noteId)

    /** Saves what a note looked like before an edit. Locked notes never keep history. */
    suspend fun addVersion(before: Note) {
        if (before.isLocked || before.id == 0L || before.isBlank) return
        versions.insert(NoteVersion(noteId = before.id, title = before.title, content = before.content, items = before.items, isChecklist = before.isChecklist))
        versions.trim(before.id, MAX_VERSIONS)
    }

    suspend fun clearHistory(noteIds: List<Long>) = versions.deleteFor(noteIds)

    fun linkPreviews(urls: List<String>): Flow<List<LinkPreview>> = previewDao.observe(urls)

    val allLinkPreviews: Flow<List<LinkPreview>> = flow { emitAll(previewDao.observeAll()) }.flowOn(Dispatchers.IO)

    /** A note and its card want the same page, and it's only asked for once. */
    private val reading = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

    /** Fetches a preview unless we already have a fresh one (failures retry after a day). */
    suspend fun ensureLinkPreview(url: String) = reading.getOrPut(url) { Mutex() }.withLock {
        val existing = previewDao.get(url)
        val stale = existing == null ||
            (existing.failed && System.currentTimeMillis() - existing.fetchedAt > TimeUnit.DAYS.toMillis(1)) ||
            System.currentTimeMillis() - existing.fetchedAt > TimeUnit.DAYS.toMillis(14)
        if (stale) previewDao.upsert(LinkFetcher.fetch(url))
    }

    val allNotes: Flow<List<Note>> = flow { emitAll(notes.observeAll()) }.flowOn(Dispatchers.IO)
    val labels: Flow<List<Label>> = flow { emitAll(labelDao.observeAll()) }.flowOn(Dispatchers.IO)

    /** Locked notes are written encrypted; this never lets an open locked note hit disk as plain text. */
    private fun stored(note: Note): Note = if (note.isLocked && note.sealed == null) Vault.seal(note) else note

    /** Decrypts a locked note if the vault is open; otherwise returns it still sealed. */
    fun reveal(note: Note): Note =
        if (note.isSealedShut && Vault.unlocked.value) runCatching { Vault.open(note) }.getOrDefault(note) else note

    suspend fun get(id: Long): Note? = notes.get(id)?.let(::reveal)

    suspend fun save(note: Note): Long {
        val id = notes.save(stored(note))
        com.example.neatly.reminders.StickyNotes.refresh(context, note.copy(id = id))
        syncReminder(note.copy(id = id))
        com.example.neatly.widget.NeatlyWidgets.refresh(context)
        return id
    }

    suspend fun update(updated: List<Note>) {
        notes.update(updated.map(::stored))
        updated.forEach { com.example.neatly.reminders.StickyNotes.refresh(context, it) }
        updated.filter { it.isLocked }.map { it.id }.takeIf { it.isNotEmpty() }?.let { versions.deleteFor(it) }
        updated.forEach { syncReminder(it) }
        com.example.neatly.widget.NeatlyWidgets.refresh(context)
    }

    suspend fun restore(snapshot: List<Note>) {
        notes.putBack(snapshot.map(::stored))
        snapshot.forEach { syncReminder(it) }
        com.example.neatly.widget.NeatlyWidgets.refresh(context)
    }

    suspend fun deleteForever(toDelete: List<Note>) {
        toDelete.forEach { reminders.cancel(it.id); reminders.cancelSnooze(it.id); com.example.neatly.reminders.StickyNotes.hide(context, it.id) }
        versions.deleteFor(toDelete.map { it.id })
        notes.deleteForever(toDelete.map { it.id })
        com.example.neatly.widget.NeatlyWidgets.refresh(context)
    }

    suspend fun emptyTrash() = notes.emptyTrash()

    /** Notes stay in the trash for [trashDays] days (Settings), then they're gone for good. */
    suspend fun purgeOldTrash() {
        // With sync on, that's left to it, because another device may keep them longer.
        if (!FolderSync.isOn) notes.purgeTrashedBefore(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(trashDays))
    }

    /** Brings reminders, notifications and widgets into step with notes that sync changed or [removed]. */
    suspend fun synced(changed: Set<String>, removed: List<Long>) {
        changed.mapNotNull { notes.bySyncId(it) }.forEach {
            syncReminder(it)
            com.example.neatly.reminders.StickyNotes.refresh(context, it)
        }
        removed.forEach { reminders.cancel(it); reminders.cancelSnooze(it); com.example.neatly.reminders.StickyNotes.hide(context, it) }
        if (changed.isNotEmpty() || removed.isNotEmpty()) com.example.neatly.widget.NeatlyWidgets.refresh(context)
    }

    suspend fun saveLabel(label: Label): Long = labelDao.save(label)

    suspend fun deleteLabel(label: Label) {
        labelDao.delete(label)
        val affected = notes.getAll().filter { label.id in it.labelIds }
        notes.update(affected.map { n -> n.copy(labelIds = n.labelIds - label.id) })
    }

    fun canScheduleExactReminders() = reminders.canScheduleExact()

    /** Removes image files that no note uses any more. */
    suspend fun cleanupImages() {
        ImageStore.upgradeEncryption(context)
        val used = notes.getAll().flatMap { it.images }.toSet()
        ImageStore.cleanup(context, used)
        com.example.neatly.ui.components.ImageRatios.keepOnly(used)
    }

    /**
     * Sets every alarm again, for after a restart or a force-stop, when Android has forgotten them.
     * Reminders that came due meanwhile go off now.
     */
    suspend fun rescheduleAllReminders() {
        val now = System.currentTimeMillis()
        notes.withReminders().forEach { note ->
            val at = note.reminderAt ?: return@forEach
            // A repeating reminder moves on when it goes off, so one that's in the past never did.
            if (at > now || reminders.waitingFor(note.id) == at || note.repeat != ReminderRepeat.None) reminders.schedule(note.id, at)
            reminders.snoozedUntil(note.id)?.let { reminders.snooze(note.id, it) }
        }
    }

    private fun syncReminder(note: Note) {
        val at = note.reminderAt
        if (at != null && at > System.currentTimeMillis() && !note.isTrashed) {
            reminders.schedule(note.id, at)
        } else if (at == null || note.isTrashed || reminders.waitingFor(note.id) != at) {
            reminders.cancel(note.id)
        } // Otherwise it's due, and about to go off.
        if (at == null || note.isTrashed || note.repeat == ReminderRepeat.None) reminders.cancelSnooze(note.id)
    }

    // ---- Backup -------------------------------------------------------------------------

    /** Thrown when a backup is password-protected and no (or no correct) password was given. */
    class BackupPasswordNeeded : Exception("This backup is protected with a password")

    suspend fun exportTo(uri: Uri): Int = withContext(Dispatchers.IO) {
        val (json, count) = backupJson()
        context.contentResolver.openOutputStream(uri, "wt")?.use {
            it.write(json.toByteArray())
        } ?: error("Couldn't open file")
        count
    }

    /** Every note and label as a backup document, plus how many notes it holds. */
    suspend fun backupJson(): Pair<String, Int> = withContext(Dispatchers.IO) {
        // Locked notes stay locked: they're never written into a backup file.
        val all = notes.getAll().filterNot { it.isLocked }
        val root = JSONObject()
            .put("app", "neatly")
            .put("version", 1)
            .put("exportedAt", System.currentTimeMillis())
            .put("labels", JSONArray().apply {
                labelDao.getAll().forEach { put(JSONObject().put("id", it.id).put("syncId", it.syncId).put("name", it.name).putOpt("color", it.color).putOpt("icon", it.icon)) }
            })
            .put("notes", JSONArray().apply {
                all.forEach { n ->
                    put(
                        JSONObject()
                            .put("syncId", n.syncId)
                            .put("title", n.title)
                            .put("content", n.content)
                            .put("isChecklist", n.isChecklist)
                            .put("items", JSONArray(converters.itemsToJson(n.items)))
                            .put("color", n.colorKey)
                            .put("labels", converters.idsToString(n.labelIds))
                            .put("pinned", n.isPinned)
                            .put("pinOrder", n.pinOrder)
                            .put("archived", n.isArchived)
                            .put("trashed", n.isTrashed)
                            .put("trashedAt", n.trashedAt ?: JSONObject.NULL)
                            .put("reminderAt", n.reminderAt ?: JSONObject.NULL)
                            .put("repeat", n.reminderRepeat)
                            .put("createdAt", n.createdAt)
                            .put("updatedAt", n.updatedAt)
                    )
                }
            })
        root.toString(2) to all.size
    }

    suspend fun importFrom(uri: Uri, password: String? = null): Int = withContext(Dispatchers.IO) {
        // Backups come from outside the app, so treat them as untrusted: cap the size and the
        // number / length of everything we read.
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val limit = 20 * 1024 * 1024
            input.readNBytes(limit + 1).also { require(it.size <= limit) { "Backup file is too large" } }
        } ?: error("Couldn't open file")
        val text = if (com.example.neatly.security.BackupCrypto.isEncrypted(bytes)) {
            if (password == null) throw BackupPasswordNeeded()
            com.example.neatly.security.BackupCrypto.decrypt(bytes, password).decodeToString()
        } else bytes.decodeToString()
        importJson(text)
    }

    /** Adds what a backup has and this device doesn't. Returns how many notes were added or updated. */
    internal suspend fun importJson(text: String): Int = withContext(Dispatchers.IO) {
        val root = JSONObject(text)
        require(root.optString("app") == "neatly") { "This isn't a Neatly backup" }

        // Match labels by id (they may have been renamed), then by name, so importing twice doesn't duplicate them.
        val myLabels = labelDao.getAll()
        val labelsById = myLabels.associateBy { it.syncId }
        val existing = myLabels.associateBy { it.name.lowercase() }
        val idMap = mutableMapOf<Long, Long>()
        val labelArray = root.optJSONArray("labels") ?: JSONArray()
        for (i in 0 until labelArray.length()) {
            val o = labelArray.getJSONObject(i)
            val name = o.getString("name")
            val syncId = SyncId.clean(o.optString("syncId"))
            val newId = (labelsById[syncId] ?: existing[name.lowercase()])?.id 
                ?: labelDao.save(Label(name = name, syncId = syncId, color = o.optString("color").ifEmpty { null }, icon = o.optString("icon").ifEmpty { null }))
            idMap[o.getLong("id")] = newId
        }

        val noteArray = root.optJSONArray("notes") ?: JSONArray()
        require(noteArray.length() <= 20_000) { "Too many notes in backup" }
        val imported = List(noteArray.length()) { i ->
            val o = noteArray.getJSONObject(i)
            Note(
                syncId = SyncId.clean(o.optString("syncId")),
                title = o.optString("title").take(2_000),
                content = o.optString("content").take(1_000_000),
                isChecklist = o.optBoolean("isChecklist"),
                items = converters.jsonToItems(o.optJSONArray("items")?.toString() ?: "[]"),
                colorKey = o.optString("color", NoteColorKeys.DEFAULT),
                labelIds = converters.stringToIds(o.optString("labels")).mapNotNull { idMap[it] },
                isPinned = o.optBoolean("pinned"),
                pinOrder = o.optLong("pinOrder"),
                isArchived = o.optBoolean("archived"),
                isTrashed = o.optBoolean("trashed"),
                trashedAt = if (o.isNull("trashedAt")) null else o.optLong("trashedAt"),
                reminderAt = if (o.isNull("reminderAt")) null else o.optLong("reminderAt"),
                reminderRepeat = o.optString("repeat", "none"),
                createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                updatedAt = o.optLong("updatedAt", System.currentTimeMillis()),
            )
        }
        // Restoring the same backup twice (or one that overlaps) shouldn't duplicate notes:
        // skip any note that's already here with the same creation time and contents.
        fun key(n: Note) = "${n.createdAt}|${n.title}|${n.content}|${n.isChecklist}|${n.items.joinToString("\u0001") { it.text + it.checked }}"
        val mine = notes.getAll()
        val existingKeys = mine.filterNot { it.isLocked }.map(::key).toHashSet()
        val byId = mine.associateBy { it.syncId }.toMutableMap()
        val fresh = imported.filter { existingKeys.add(key(it)) }
        fresh.forEach { n ->
            val current = byId[n.syncId]
            if (current != null && !current.isLocked && n.updatedAt > current.updatedAt) {
                // The same note, edited since (on a computer, say): bring it up to date, keeping what
                // it replaces in the note's history and what backups don't carry.
                addVersion(current)
                val updated = n.copy(id = current.id, images = current.images, showLinkPreviews = current.showLinkPreviews)
                save(updated)
                byId[n.syncId] = updated
            } else {
                // New here, or an older version of a note that has changed since: keep both.
                val id = notes.addFromBackup(n)
                syncReminder(n.copy(id = id))
            }
        }
        if (fresh.isNotEmpty()) com.example.neatly.widget.NeatlyWidgets.refresh(context)
        fresh.size
    }

    companion object {
        const val MAX_VERSIONS = 25
        @Volatile var trashDays = 30L
    }
}
