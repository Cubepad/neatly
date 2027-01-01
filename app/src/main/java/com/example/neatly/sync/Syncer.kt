package com.example.neatly.sync

import com.example.neatly.data.Deletion
import com.example.neatly.data.ReminderRepeat
import com.example.neatly.data.SyncId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.Base64

enum class SyncProblem {
    /** The sync folder isn't there, or Neatly may no longer open it. */
    FolderMissing,
    /** This device's part of the folder is missing or empty. Nothing is written until the person says to put it back. */
    OwnFilesMissing,
    /** Sync was started separately on two devices. */
    TwoKeys,
    /** The person has to sign in to Google again. */
    SignedOut,
    /** There's no room left in the Google account. */
    StorageFull,
}

/** Syncing stopped without changing anything, because the person needs to decide something. */
class SyncStoppedException(val problem: SyncProblem) : Exception(problem.name)

/** Another device in the folder. The details are null if its device file is missing or can't be read. */
data class OtherDevice(val id: String, val name: String?, val trashDays: Int?, val lastWrote: Long?)

/** What a sync did, for the app to show. */
class SyncReport {
    /** The syncIds of notes that were added, changed or removed here. */
    val changedNotes = mutableSetOf<String>()
    var labelsChanged = false
    /** Notes with text now in Version history because it couldn't be merged, and the device it's from. */
    val conflicts = mutableListOf<Pair<String, String>>()
    /** Files that have failed to open for over a day. */
    val unreadable = mutableListOf<String>()
    /** Some notes need a newer version of Neatly. */
    var needsUpdate = false
    /** Notes too big to sync. */
    val tooBig = mutableListOf<String>()
    var devices = emptyList<OtherDevice>()
    var written = 0
    /** Names of photos that arrived. */
    val photosArrived = mutableListOf<String>()
    /** Photos that notes here have but that haven't arrived in the folder yet. */
    var photosWaiting = 0
}

/** What the [Syncer] needs to know about every stored note, without reading them all. */
data class StoredNote(val syncId: String, val changedAt: Long, val locked: Boolean)

/** [color] and [icon] are null until they're chosen. */
data class StoredLabel(val syncId: String, val name: String, val createdAt: Long, val changedAt: Long, val color: String? = null, val icon: String? = null)

/** The notes on this device. */
interface SyncStore {
    /** Everything in [work] is saved, or none of it is. */
    suspend fun <T> together(work: suspend () -> T): T

    // Sync's own records, stored with the notes.
    suspend fun records(kind: String): Map<String, String>
    suspend fun putRecord(kind: String, id: String, data: String)
    suspend fun removeRecord(kind: String, id: String)
    suspend fun removeAllRecords()

    suspend fun notes(): List<StoredNote>
    suspend fun note(syncId: String): LocalNote?
    suspend fun labels(): List<StoredLabel>
    suspend fun deletions(): List<Deletion>

    /** Makes a note exactly like [now], adding it if it isn't here. Returns its changedAt. */
    suspend fun applyNote(syncId: String, now: LocalNote): Long
    suspend fun removeNote(syncId: String, at: Long)
    /** The same for a label. */
    suspend fun applyLabel(now: StoredLabel): Long
    suspend fun removeLabel(syncId: String, at: Long)
    /** Other unlocked notes made in the same millisecond. */
    suspend fun madeWith(syncId: String): List<String>

    /** Keeps text another device changed at the same time. [from] is where it was written. False if it's already there. */
    suspend fun addConflict(syncId: String, content: Content, from: String): Boolean
    /**
     * Keeps what a note says before another device's newer text replaces it, but not on every sync while
     * someone types there. Text written here at [writtenHere] is always kept once.
     */
    suspend fun addVersionBeforeSync(syncId: String, writtenHere: Long)
    suspend fun moveVersions(from: String, to: String)

    /** Deletes notes that have been in the trash for [days] days, and returns their ids. */
    suspend fun purgeTrash(days: Int): List<String>
    val trashDays: Int

    val photos: SyncPhotos
}

/** The photos on this device, by the names in spec/sync.md. */
interface SyncPhotos {
    fun names(): Set<String>
    /** The JPEG or PNG, or null if it can't be read. */
    fun read(name: String): ByteArray?
    suspend fun save(name: String, image: ByteArray)

    companion object {
        const val MAX_BYTES = 32 * 1024 * 1024
        private const val MAX_SIDE = 4096
        private val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        /** A JPEG or PNG of a sensible size, going by its first bytes. Checked before anything tries to decode it. */
        fun isPhoto(d: ByteArray): Boolean {
            fun byte(i: Int) = d[i].toInt() and 0xFF
            fun short(i: Int) = byte(i) shl 8 or byte(i + 1)
            fun fits(w: Int, h: Int) = w in 1..MAX_SIDE && h in 1..MAX_SIDE
            if (d.size > MAX_BYTES) return false
            if (d.size > 24 && d.copyOf(8).contentEquals(PNG))
                return d.copyOfRange(12, 16).contentEquals("IHDR".toByteArray()) && fits(short(16) shl 16 or short(18), short(20) shl 16 or short(22))
            if (d.size < 4 || short(0) != 0xFFD8) return false
            var i = 2
            while (i + 9 < d.size) {
                if (byte(i) != 0xFF) return false
                val marker = byte(i + 1)
                if (marker == 0xFF) { i++; continue } // Padding.
                if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) return fits(short(i + 7), short(i + 5))
                val length = short(i + 2)
                if (length < 2 || marker == 0xD9 || marker == 0xDA) return false
                i += 2 + length
            }
            return false
        }
    }
}

/**
 * Keeps a [SyncStore] in step with a sync folder, by the rules in spec/sync.md. The Windows app has
 * the same in Syncer.cs. Run one sync at a time, away from the main thread.
 */
class Syncer private constructor(
    private val store: SyncStore, private val folder: SyncFolder, private var state: State, private val version: String, private val clock: () -> Long,
) {
    private class Entry(var doc: SyncDoc, /** The folder has this version. */ var written: Boolean = false, /** The note's own changedAt when it last matched. */ var localAt: Long? = null)
    /** A file of another device's, as it was when last read. [failed] is when it first wouldn't open. */
    private data class FileState(val size: Long, val modified: Long, val failed: Long?)
    private data class State(val deviceId: String, val key: SyncKey, val keyJson: String, val writes: Long, val wroteAt: Long, val fullAt: Long, val name: String, val started: Boolean)

    private val docs = LinkedHashMap<String, Entry>()
    private val files = HashMap<String, FileState>()

    /** Notes to leave alone for now, such as one that's open. Their changes wait for a later sync. */
    var isHeld: (String) -> Boolean = { false }
    val deviceId get() = state.deviceId
    val keyId get() = state.key.id

    /** Stops syncing for good. The notes stay here, and this device's files stay in the folder. */
    suspend fun stop() = store.together { store.removeAllRecords() }

    /** Changes the password on this device. The old one keeps working until every device has changed. */
    suspend fun changePassword(password: String) = save(state.copy(keyJson = state.key.lock(password), wroteAt = 0))

    /** Switches to another device's key, after [SyncProblem.TwoKeys], and writes everything again with it. */
    suspend fun useOtherKey(password: String) {
        val key = openAny(keysIn(folder).values.filter { SyncKey.idIn(it) != keyId }, password)
        // These were locked with the old key. The next sync writes them again.
        for (name in photosIn(deviceId)) folder.delete(photoPath(deviceId, name) + EXTENSION)
        save(state.copy(key = key, keyJson = key.lock(password), wroteAt = 0), writeAll = true)
    }

    /** Puts this device's files back after [SyncProblem.OwnFilesMissing]. */
    suspend fun writeAllAgain() = save(state.copy(started = false), writeAll = true)

    /**
     * Takes a device that's no longer used out of the folder, after merging everything it wrote. This is
     * the only time a device touches another's files. If that device is still in use, it notices.
     */
    suspend fun removeDevice(id: String) {
        require(id != deviceId && isId(id))
        sync()
        folder.delete(id)
        sync()
    }

    private suspend fun save(new: State, writeAll: Boolean = false) = safely {
        state = new
        saveState()
        if (writeAll) for ((id, e) in docs) { e.written = false; saveDoc(id, e) }
    }

    // ---- What this device remembers --------------------------------------------------------

    private suspend fun saveState() = store.putRecord(STATE, "main", Json.write(linkedMapOf(
        "deviceId" to state.deviceId, "keyId" to state.key.id, "key" to Base64.getEncoder().encodeToString(state.key.bytes), "keyJson" to state.keyJson,
        "writes" to state.writes, "wroteAt" to state.wroteAt, "fullAt" to state.fullAt, "name" to state.name, "started" to state.started,
    )))

    private suspend fun saveDoc(id: String, e: Entry) = store.putRecord(DOC, id, Json.write(linkedMapOf(
        "kind" to e.doc.kind, "record" to e.doc.isRecord, "written" to e.written, "localAt" to e.localAt, "doc" to e.doc.toJson(),
    )))

    private suspend fun saveFile(path: String, f: FileState) {
        if (files[path] == f) return
        files[path] = f
        store.putRecord(FILE, path, Json.write(linkedMapOf("size" to f.size, "modified" to f.modified, "failed" to f.failed)))
    }

    private suspend fun load() {
        docs.clear(); files.clear()
        state = readState(store.records(STATE).getValue("main"))
        for ((id, text) in store.records(DOC)) {
            val o = Json.parse(text) as Map<*, *>
            docs[id] = Entry(SyncDoc.parse(o["doc"], o["kind"] as String, id, o["record"] as Boolean), o["written"] as Boolean, o["localAt"] as Long?)
        }
        for ((path, text) in store.records(FILE)) (Json.parse(text) as Map<*, *>).let { files[path] = FileState(it["size"] as Long, it["modified"] as Long, it["failed"] as Long?) }
    }

    /** All of it is saved, or none of it is and memory goes back to match. */
    private suspend fun safely(work: suspend () -> Unit) {
        try { store.together(work) } catch (e: Throwable) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { load() }
            throw e
        }
    }

    // ---- 1. Reading the folder -------------------------------------------------------------

    private class Found(val path: String, val device: String, val id: String, val size: Long, val modified: Long, val doc: SyncDoc?, val newer: Boolean)

    private class Scan(
        val devices: List<OtherDevice>, val files: List<Found>,
        /** For notes that may have something to clear, every other device's version of them. */
        val others: Map<String, List<SyncDoc?>>,
        val own: Set<String>, val full: Boolean, val idInUse: Boolean,
        /** Which other devices' subfolders have each photo. */
        val photos: Map<String, List<String>>, val ownPhotos: Set<String>,
    )

    private fun open(path: String): ByteArray? = folder.read(path + EXTENSION, MAX_BYTES + 1024)?.let { state.key.open(path, it) }

    private fun parse(data: ByteArray): Map<*, *> = try {
        // Refuse text that isn't UTF-8 instead of guessing at it.
        Json.parse(Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(data)).toString()) as? Map<*, *>
    } catch (e: Json.Invalid) { null } catch (e: java.nio.charset.CharacterCodingException) { null } ?: throw BadFileException("Not a sync file")

    private fun readDoc(device: String, where: String, id: String): SyncDoc {
        val o = parse(open("$device/$where/$id") ?: throw BadFileException("Missing or too big"))
        val kind = when (where) { DELETED -> o["kind"]; LABELS -> SyncDoc.LABEL; else -> SyncDoc.NOTE }
        if (kind != SyncDoc.LABEL && kind != SyncDoc.NOTE) throw BadFileException("Unknown kind")
        return SyncDoc.parse(o, kind as String, id, where == DELETED)
    }

    private fun list(device: String): List<Triple<String, String, FileEntry>> = FOLDERS.flatMap { f ->
        folder.files("$device/$f").mapNotNull { e -> e.name.removeSuffix(EXTENSION).takeIf { it.length < e.name.length && isId(it) }?.let { Triple(f, it, e) } }
    }

    private fun photoPath(device: String, name: String) = "$device/$PHOTOS/$name"
    private fun photosIn(device: String) = folder.files("$device/$PHOTOS").filter { it.name.endsWith(EXTENSION) }.map { it.name.removeSuffix(EXTENSION) }.filter(LocalChanges::isPhotoName)

    private class Details(val name: String? = null, val trashDays: Int? = null, val writes: Long? = null, val wroteAt: Long? = null)
    private fun details(device: String): Details = try {
        open("$device/device")?.let(::parse)?.let { Details(it["name"] as? String, (it["trashDays"] as? Long)?.toInt(), it["writes"] as? Long, it["wroteAt"] as? Long) }
    } catch (e: IOException) { null } catch (e: NewerFormatException) { null } ?: Details()

    private suspend fun read(everything: Boolean): Scan {
        if (!folder.exists) throw SyncStoppedException(SyncProblem.FolderMissing)
        val devices = folder.folders().filter(::isId)
        if (keysIn(folder, devices).any { (d, json) -> d != deviceId && SyncKey.idIn(json) != keyId }) throw SyncStoppedException(SyncProblem.TwoKeys)

        // This device's own files.
        val own = list(deviceId).mapTo(HashSet()) { "${it.first}/${it.second}" }
        if (state.started && (deviceId !in devices || own.isEmpty() && docs.values.any { it.written })) throw SyncStoppedException(SyncProblem.OwnFilesMissing)
        val idInUse = (details(deviceId).writes ?: 0) > state.writes

        val full = everything || state.fullAt < clock() - 7 * DAY || state.fullAt > clock()
        // If a copy of this app has the same id, what's there under it isn't this device's any more.
        val others = devices.filter { it != deviceId || idInUse }
        val changed = ArrayList<Changed>()
        val listed = HashSet<String>()
        val about = others.map { d -> details(d).let { OtherDevice(d, it.name, it.trashDays, it.wroteAt) } }
        for (d in others) for ((where, id, f) in list(d)) {
            val path = "$d/$where/$id"
            listed += path
            val was = files[path]
            if (full || was == null || was.failed != null || was.size != f.size || was.modified != f.modified) changed += Changed(path, d, where, id, f)
        }
        val found = ArrayList<Found>()
        for (some in changed.chunked(100)) {
            folder.expect(some.map { it.path + EXTENSION })
            for (c in some) {
                var newer = false
                // If it won't open, it's still copying, or damaged.
                val doc = try { readDoc(c.device, c.where, c.id) } catch (e: NewerFormatException) { newer = true; null } catch (e: IOException) { null }
                found += Found(c.path, c.device, c.id, c.file.size, c.file.modified, doc, newer)
            }
        }

        // While a file is being swapped for a deletion record, or back, both can be there: both count.
        val read = found.associateBy { it.path }
        fun theirs(device: String, id: String): SyncDoc? {
            var all: SyncDoc? = null
            for (path in FOLDERS.map { "$device/$it/$id" }.filter { it in listed }) {
                val doc = read[path].let { f ->
                    if (f != null) f.doc else try { readDoc(device, path.split('/')[1], id) } catch (e: IOException) { null } catch (e: NewerFormatException) { null }
                }
                if (doc == null || all != null && all.kind != doc.kind) return null
                all = all?.let { SyncDoc.merge(it, doc) } ?: doc
            }
            return all
        }
        // Something can be cleared only when the last device catches up, so only look when a file has changed.
        val leftovers = found.filter { it.doc != null }.groupBy { it.id }
            .filter { (id, same) -> docs[id]?.doc?.hasLeftovers == true || same.any { it.doc!!.hasLeftovers || it.doc.isRecord } }
            .mapValues { (id, _) -> others.map { theirs(it, id) } }
        val photos = others.flatMap { d -> photosIn(d).map { it to d } }.groupBy({ it.first }, { it.second })
        return Scan(about, found, leftovers, own, full, idInUse, photos, if (idInUse) emptySet() else photosIn(deviceId).toSet())
    }

    // ---- 2. Merging it with the store ------------------------------------------------------

    private class Changed(val path: String, val device: String, val where: String, val id: String, val file: FileEntry)
    private class ToWrite(val where: String, val id: String, val doc: SyncDoc, val json: ByteArray)
    private class Changes(val files: List<ToWrite>, val unwanted: List<Pair<String, String>>, val device: ByteArray?) {
        /** Every photo that belongs to a note, and what this device should take out of the folder. */
        val photos = HashSet<String>()
        val unwantedPhotos = ArrayList<String>()
    }

    private suspend fun set(id: String, doc: SyncDoc): Entry {
        val e = docs.getOrPut(id) { Entry(doc) }
        e.doc = doc; e.written = false
        saveDoc(id, e)
        return e
    }

    private var stored = HashMap<String, StoredNote>()
    private var labels = HashMap<String, StoredLabel>()

    private suspend fun look() {
        stored = store.notes().associateByTo(HashMap()) { it.syncId }
        labels = store.labels().associateByTo(HashMap()) { it.syncId }
    }

    /** Locked notes stay on this device, so nothing from elsewhere touches them. */
    private fun waits(id: String) = stored[id]?.locked == true || isHeld(id)

    /** Stamps everything that's changed here since last time. Do this soon after a change, so its time is right. */
    suspend fun takeChanges() = safely { look(); absorb() }

    private suspend fun absorb() {
        for (l in labels.values) take(l.syncId, SyncDoc.LABEL, l.changedAt) { was -> LocalChanges.absorbLabel(was, l, deviceId) }
        for (n in stored.values) if (!n.locked) take(n.syncId, SyncDoc.NOTE, n.changedAt) { was ->
            store.note(n.syncId)!!.let { note ->
                if (was == null && isBlank(note)) null
                else LocalChanges.absorb(was, n.syncId, notMovedOn(was, note), deviceId) { it in labels || it in docs }
            }
        }
        // Locking a note takes it out of sync: to the other devices, it's deleted. Unlocking it brings it back.
        for (n in stored.values) if (n.locked) docs[n.syncId]?.doc?.let { was -> if (!was.gone) set(n.syncId, LocalChanges.delete(was, n.syncId, SyncDoc.NOTE, n.changedAt, deviceId)) }
        for (d in store.deletions()) {
            if (d.kind != Deletion.NOTE && d.kind != Deletion.LABEL) continue
            val was = docs[d.syncId]?.doc
            val doc = LocalChanges.delete(was, d.syncId, d.kind, d.deletedAt, deviceId)
            if (doc !== was) set(d.syncId, doc)
        }
    }

    private fun isBlank(n: LocalNote) = n.title.isBlank() && n.text.isBlank() && n.items.all { it.text.isBlank() } && n.photos.isEmpty()

    private suspend fun take(id: String, kind: String, at: Long, absorb: suspend (SyncDoc?) -> SyncDoc?) {
        val e = docs[id]
        if (e != null && (e.localAt == at && !e.doc.gone || e.doc.kind != kind)) return
        val doc = absorb(e?.doc) ?: return
        if (doc !== e?.doc) docs.getOrPut(id) { Entry(doc) }.let { it.doc = doc; it.written = false }
        docs.getValue(id).localAt = at
        saveDoc(id, docs.getValue(id))
    }

    /** For each merged note, how it was here before, and text it no longer shows, to go in Version history. */
    private val merged = HashMap<String, Pair<Content?, MutableList<Content>>>()

    /** Merges files into this device's versions. Returns the ones that changed. */
    private suspend fun mergeAll(files: List<Found>, report: SyncReport): MutableSet<String> {
        merged.clear()
        val changed = mutableSetOf<String>()
        for (f in files) {
            val theirs = f.doc!!
            // Not marked as read, so it's here again next time. Agreeing that a locked note is gone from sync is fine, though.
            if (theirs.kind == SyncDoc.NOTE && waits(f.id) && !(theirs.gone && docs[f.id]?.doc?.gone == true)) continue
            if (f.size > MAX_NOTE) { report.tooBig += f.id; continue }
            val mine = docs[f.id]?.doc
            if (mine != null && mine.kind != theirs.kind) continue
            val lost = mutableListOf<Content>()
            val doc = if (mine == null) theirs else SyncDoc.merge(mine, theirs, lost)
            if (f.size > MAX_NOTE / 4 && Json.write(doc.toJson()).toByteArray().size > MAX_NOTE) { report.tooBig += f.id; continue }
            if (mine == null || doc.toJson() != mine.toJson()) {
                merged.getOrPut(f.id) { mine?.content to mutableListOf() }.second += lost
                set(f.id, doc)
                changed += f.id
            }
            saveFile(f.path, FileState(f.size, f.modified, null))
        }
        return changed
    }

    private suspend fun merge(scan: Scan, report: SyncReport): Changes {
        var changes: Changes? = null
        report.devices = scan.devices
        safely {
            val own = if (scan.idInUse) emptySet() else scan.own
            if (scan.idInUse) {
                state = state.copy(deviceId = SyncId.new(), writes = 0, wroteAt = 0, started = false)
                for ((id, e) in docs) if (e.written) { e.written = false; saveDoc(id, e) }
            }
            look()
            absorb()
            // A colour can have arrived before this app knew what it was.
            for (l in labels.values.toList()) if (docs[l.syncId]?.doc?.let { it.kind == SyncDoc.LABEL && !it.gone && looks(it, l) != l } == true) showLabel(l.syncId, report)
            val changedLabels = mergeAll(scan.files.filter { it.doc?.kind == SyncDoc.LABEL }, report)
            changedLabels.toList().forEach { showLabel(it, report) }
            joinSameNames(changedLabels, report)
            val changedNotes = mergeAll(scan.files.filter { it.doc?.kind == SyncDoc.NOTE }, report)
            for ((id, e) in docs.entries.toList()) if (e.doc.kind == SyncDoc.NOTE && (id in changedNotes || changedLabels.any { "labels/$it" in e.doc.parts })) show(id, e, report)
            joinCopies(changedNotes, report)
            moveToSameName(report)
            for (f in scan.files) {
                if (f.doc != null) continue
                if (f.newer) { report.needsUpdate = true; continue }
                val since = files[f.path]?.failed ?: clock()
                saveFile(f.path, FileState(f.size, f.modified, since))
                if (since < clock() - DAY) report.unreadable += f.path
            }
            for ((id, e) in docs.entries.toList()) {
                // Clearing doesn't change what anyone sees, only what's kept.
                val others = scan.others[id] ?: if (scan.devices.isEmpty()) emptyList() else continue
                if (e.doc.hasLeftovers) e.doc.clear(others).let { if (it !== e.doc) set(id, it) }
            }
            if (scan.full) {
                state = state.copy(fullAt = clock())
                for (path in files.keys - scan.files.mapTo(HashSet()) { it.path }) { files.remove(path); store.removeRecord(FILE, path) }
            }
            changes = plan(own, report).also { planPhotos(if (scan.idInUse) emptySet() else scan.ownPhotos, it) }
            saveState()
        }

        // The longest time any device wants. If one can't be read, wait.
        if (scan.devices.all { it.trashDays != null }) report.changedNotes += store.purgeTrash((scan.devices.map { it.trashDays!! } + store.trashDays).max())
        return changes!!
    }

    // ---- Repeating reminders ---------------------------------------------------------------

    /**
     * When a repeating reminder goes off, this app moves the note on to the next time. That isn't a
     * change, or it could undo someone changing the reminder on another device. The doc keeps the time
     * that was chosen, and each device works out the next one from it.
     */
    private fun notMovedOn(doc: SyncDoc?, note: LocalNote): LocalNote {
        val reminder = doc?.parts?.map("reminder") ?: return note
        val chosen = reminder["at"] as Long? ?: return note
        return if (note.repeat == reminder["repeat"] && movedOn(chosen, note.reminderAt, note.repeat)) note.copy(reminderAt = chosen) else note
    }

    private fun movedOn(from: Long, to: Long?, repeat: String): Boolean {
        var at = from
        if (to == null || ReminderRepeat.from(repeat) == ReminderRepeat.None) return false
        while (at < to) at = ReminderRepeat.from(repeat).next(at, now = at) ?: return false
        return at == to && to != from
    }

    // ---- Showing merged notes in the app ---------------------------------------------------

    private suspend fun show(id: String, e: Entry, report: SyncReport) {
        if (waits(id)) return
        val was = store.note(id)
        if (e.doc.gone) {
            if (was == null) return
            store.removeNote(id, e.doc.deletedAt ?: clock())
            stored.remove(id)
            report.changedNotes += id
            return
        }
        var now = LocalChanges.view(e.doc) { it in labels }
        val chosen = now.reminderAt
        if (chosen != null && chosen <= clock()) {
            val next = if (was != null && was.repeat == now.repeat && movedOn(chosen, was.reminderAt, now.repeat)) was.reminderAt else ReminderRepeat.from(now.repeat).next(chosen, clock())
            now = now.copy(reminderAt = next ?: chosen)
        }
        if (was != null) {
            val (before, lost) = merged[id] ?: Pair<Content?, List<Content>>(null, emptyList())
            var kept = 0
            for (c in lost) {
                val from = replaced(c, e.doc.content!!).maxOrNull()?.device
                val name = if (from == deviceId) state.name else report.devices.firstOrNull { it.id == from }?.name ?: ""
                if (!store.addConflict(id, c, name)) continue
                kept++
                report.conflicts += id to name
            }
            if (kept == 0 && !sameText(was, now)) store.addVersionBeforeSync(id, before?.let { b -> replaced(b, e.doc.content!!).filter { it.device == deviceId }.maxOfOrNull { it.time } } ?: 0)
        }
        if (was == null || !was.sameAs(now)) {
            e.localAt = store.applyNote(id, now)
            stored[id] = StoredNote(id, e.localAt!!, false)
            report.changedNotes += id
        } else e.localAt = stored.getValue(id).changedAt
        saveDoc(id, e)
    }

    private fun sameText(a: LocalNote, b: LocalNote) = a.title == b.title && a.text == b.text && a.isChecklist == b.isChecklist && a.items.map { it.id to it.text } == b.items.map { it.id to it.text }

    /** The stamps of text that was showing and isn't now. */
    private fun replaced(before: Content, now: Content): Collection<Stamp> = now.shown().let { shown -> before.shown().filterKeys { it !in shown }.values }

    /** The label with the name, colour and icon that [doc] gives it. */
    private fun looks(doc: SyncDoc, label: StoredLabel) = label.copy(
        name = doc.parts.text("name"), color = doc.parts["color"]?.value as? String ?: label.color, icon = doc.parts["icon"]?.value as? String ?: label.icon,
    )

    private suspend fun showLabel(id: String, report: SyncReport) {
        val e = docs.getValue(id)
        val label = labels[id]
        if (e.doc.gone) {
            if (label != null) { store.removeLabel(id, e.doc.deletedAt ?: clock()); labels.remove(id); report.labelsChanged = true }
            return
        }
        val now = looks(e.doc, label ?: StoredLabel(id, "", 0, 0))
        if (now != label) {
            val next = now.copy(createdAt = e.doc.createdAt ?: 0, changedAt = e.doc.everything().latest!!)
            labels[id] = next.copy(changedAt = store.applyLabel(next))
            report.labelsChanged = true
        }
        e.localAt = labels.getValue(id).changedAt
        saveDoc(id, e)
    }

    /**
     * The same old backup restored on two devices gives its notes different ids. Two notes made in the
     * same millisecond that say exactly the same are one note, so keep the one with the lower id.
     */
    private suspend fun joinCopies(changed: Set<String>, report: SyncReport) {
        fun ready(id: String) = id in stored && id in docs && !waits(id)
        fun key(n: LocalNote) = listOf(n.title, n.text, n.isChecklist, n.items.map { it.text to it.checked }, n.trashed, n.photos)
        for (id in changed.sorted()) {
            if (!ready(id)) continue
            for (other in store.madeWith(id)) {
                if (!ready(id) || !ready(other) || key(store.note(id)!!) != key(store.note(other)!!)) continue
                val (keep, extra) = if (id < other) id to other else other to id
                store.moveVersions(extra, keep)
                merged.remove(extra)
                show(extra, set(extra, LocalChanges.delete(docs.getValue(extra).doc, extra, SyncDoc.NOTE, clock(), deviceId)), report)
            }
        }
    }

    // ---- Labels with the same name ---------------------------------------------------------

    private fun plain(name: String) = name.trim().uppercase(java.util.Locale.ROOT)

    /** Two devices made a label with the same name: keep the one with the lower id. */
    private suspend fun joinSameNames(changed: MutableSet<String>, report: SyncReport) {
        for (same in labels.values.groupBy { plain(it.name) }.values) for (extra in same.sortedBy { it.syncId }.drop(1)) {
            set(extra.syncId, LocalChanges.delete(docs.getValue(extra.syncId).doc, extra.syncId, SyncDoc.LABEL, clock(), deviceId))
            changed += extra.syncId
            showLabel(extra.syncId, report)
        }
    }

    /**
     * Moves notes from a deleted label to one with the same name. Deleting a label by hand takes it off
     * every note first, so this only finds notes that had it when two labels became one.
     */
    private suspend fun moveToSameName(report: SyncReport) {
        val live = labels.values.groupBy { plain(it.name) }.mapValues { (_, same) -> same.minOf { it.syncId } }
        val moves = docs.values.map { it.doc }.filter { it.kind == SyncDoc.LABEL && !it.isRecord && it.gone }.mapNotNull { d -> live[plain(d.parts.text("name"))]?.let { "labels/${d.id}" to "labels/$it" } }
        if (moves.isEmpty()) return
        for ((id, e) in docs.entries.toList()) {
            if (e.doc.kind != SyncDoc.NOTE || e.doc.gone || waits(id) || id !in stored || moves.none { e.doc.parts.flag(it.first) }) continue
            val parts = e.doc.parts.copy()
            val stamp = Stamp(e.doc.nextTime(clock()), deviceId)
            for ((from, to) in moves) if (parts.flag(from)) {
                parts[from] = Part(stamp, false)
                if (!parts.flag(to)) parts[to] = Part(stamp, true)
            }
            merged.remove(id)
            show(id, set(id, e.doc.with(parts = parts)), report)
        }
    }

    // ---- 3. Writing this device's files ----------------------------------------------------

    private fun plan(own: Set<String>, report: SyncReport): Changes {
        val write = ArrayList<ToWrite>()
        val unwanted = ArrayList<Pair<String, String>>()
        for ((id, e) in docs.entries.sortedBy { it.value.doc.kind }) { // Labels go before notes.
            val where = when { e.doc.isRecord -> DELETED; e.doc.kind == SyncDoc.LABEL -> LABELS; else -> NOTES }
            FOLDERS.forEach { if (it != where && "$it/$id" in own) unwanted += id to "$it/$id" }
            if (e.written && "$where/$id" in own) continue
            val json = Json.write(e.doc.toJson()).toByteArray()
            if (json.size > MAX_BYTES) report.tooBig += id else write += ToWrite(where, id, e.doc, json)
        }
        // Writing it every time would set every device off writing in turn, forever.
        if (write.isEmpty() && unwanted.isEmpty() && Math.abs(clock() - state.wroteAt) <= DAY) return Changes(write, unwanted, null)
        // Remembered before it's written: the file must never be ahead unless another copy of the app wrote it.
        state = state.copy(writes = state.writes + 1, wroteAt = clock())
        return Changes(write, unwanted, Json.write(linkedMapOf(
            "format" to 1L, "name" to state.name, "app" to "android", "appVersion" to version, "trashDays" to store.trashDays.toLong(), "writes" to state.writes, "wroteAt" to state.wroteAt,
        )).toByteArray())
    }

    private suspend fun write(changes: Changes, written: MutableList<ToWrite>) {
        if (changes.device == null) return
        if (!folder.exists) throw SyncStoppedException(SyncProblem.FolderMissing)
        val keyJson = state.keyJson.toByteArray()
        if (folder.read("$deviceId/key.json", KEY_MAX)?.contentEquals(keyJson) != true) folder.write("$deviceId/key.json", keyJson)
        folder.write("$deviceId/device$EXTENSION", state.key.seal("$deviceId/device", changes.device))
        val failed = HashSet<String>()
        // Labels go first, because notes name them.
        for (kind in changes.files.groupBy { it.where }.values) together(kind, folder.atOnce) { f ->
            val path = "$deviceId/${f.where}/${f.id}"
            try { folder.write(path + EXTENSION, state.key.seal(path, f.json)); synchronized(written) { written += f } } catch (e: IOException) { synchronized(failed) { failed += f.id } }
        }
        together(changes.unwanted.filter { it.first !in failed }, folder.atOnce) { (_, path) -> try { folder.delete("$deviceId/$path$EXTENSION") } catch (e: IOException) { /* Next time. */ } }
    }

    // ---- 4. Photos -------------------------------------------------------------------------

    private suspend fun planPhotos(own: Set<String>, changes: Changes) {
        val known = HashSet<String>()
        for (e in docs.values) if (e.doc.kind == SyncDoc.NOTE) {
            val gone = e.doc.gone
            for (part in e.doc.parts.names) {
                if (!part.startsWith("photos/")) continue
                val name = part.substringAfter('/')
                if (!LocalChanges.isPhotoName(name)) continue
                known += name
                if (!gone && e.doc.parts.number(part) != null) changes.photos += name
            }
        }
        val unused = store.records(PHOTO).mapValues { it.value.toLong() }.toMutableMap()
        for (name in own - changes.photos) {
            val since = unused[name]?.takeIf { it <= clock() } ?: clock()
            // If no note mentions it at all, every device knows its note was deleted. Otherwise a device
            // that hasn't synced yet could still bring it back.
            if (name !in known || since < clock() - 30 * DAY) { changes.unwantedPhotos += name; continue }
            if (unused.remove(name) == null) store.putRecord(PHOTO, name, since.toString())
        }
        for (name in unused.keys) store.removeRecord(PHOTO, name)
    }

    /** Fetches photos that notes here are missing, and writes ones that no device's subfolder has. */
    private suspend fun copyPhotos(changes: Changes, scan: Scan, report: SyncReport) {
        if (!folder.exists) throw SyncStoppedException(SyncProblem.FolderMissing)
        val here = store.photos.names()
        val own = if (scan.idInUse) emptySet() else scan.ownPhotos
        val saving = Mutex()
        together(changes.photos, folder.atOnce) { name ->
            val there = scan.photos[name].orEmpty()
            try {
                if (name in here) {
                    if (name !in own && there.isEmpty()) store.photos.read(name)?.takeIf(SyncPhotos::isPhoto)?.let { photoPath(deviceId, name).let { path -> folder.write(path + EXTENSION, state.key.seal(path, it)) } }
                } else {
                    val image = (if (name in own) there + deviceId else there).firstNotNullOfOrNull { fetch(it, name) }
                    saving.withLock { if (image != null) { store.photos.save(name, image); report.photosArrived += name } else report.photosWaiting++ }
                }
            } catch (e: IOException) { /* Next time. */ }
        }
        together(changes.unwantedPhotos, folder.atOnce) { name -> try { folder.delete(photoPath(deviceId, name) + EXTENSION) } catch (e: IOException) { /* Next time. */ } }
    }

    private fun fetch(device: String, name: String): ByteArray? = try {
        folder.read(photoPath(device, name) + EXTENSION, SyncPhotos.MAX_BYTES + 1024)?.let { state.key.open(photoPath(device, name), it) }?.takeIf(SyncPhotos::isPhoto)
    } catch (e: BadFileException) { null } catch (e: NewerFormatException) { null } // Still copying, or damaged.

    /**
     * A whole sync. [everything] reads every file again, not just those that look changed. Photos come
     * last, so that a lot of them doesn't hold up the notes. [notesDone] is called once notes here have changed.
     */
    suspend fun sync(everything: Boolean = false, notesDone: suspend (SyncReport) -> Unit = {}): SyncReport {
        takeChanges()
        val report = SyncReport()
        val scan = read(everything)
        val changes = merge(scan, report)
        notesDone(report)
        val written = ArrayList<ToWrite>()
        try { write(changes, written) } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                safely {
                    for (f in written) docs[f.id]?.let { if (it.doc === f.doc) { it.written = true; saveDoc(f.id, it) } }
                    if (changes.device != null && !state.started) { state = state.copy(started = true); saveState() }
                }
            }
        }
        report.written = written.size
        copyPhotos(changes, scan, report)
        return report
    }

    companion object {
        private const val DAY = 24 * 60 * 60_000L
        private const val KEY_MAX = 64 * 1024
        /** The largest JSON file to read or write. */
        private const val MAX_BYTES = 8 * 1024 * 1024
        /** Android can't read a stored row over 2 MB, so a bigger note from Windows would stop the whole list from loading. */
        private const val MAX_NOTE = 1_500_000
        private const val EXTENSION = ".nsync"
        private const val NOTES = "notes"
        private const val LABELS = "labels"
        private const val DELETED = "deleted"
        private const val PHOTOS = "photos"
        private val FOLDERS = listOf(LABELS, NOTES, DELETED)
        private const val STATE = "state"
        private const val DOC = "doc"
        private const val FILE = "file"
        /** Since when a photo of this device's in the folder hasn't been needed. */
        private const val PHOTO = "photo"

        private fun isId(s: String) = s.isNotEmpty() && SyncId.clean(s) == s

        /** The key files already in a folder, by device. */
        fun keysIn(folder: SyncFolder): Map<String, String> = keysIn(folder, folder.folders())

        private fun keysIn(folder: SyncFolder, devices: List<String>): Map<String, String> = devices.filter(::isId).mapNotNull { d ->
            val json = folder.read("$d/key.json", KEY_MAX)?.decodeToString() ?: return@mapNotNull null
            try { SyncKey.idIn(json); d to json } catch (e: BadFileException) { null /* Still copying. */ }
        }.toMap()

        /** Makes a new key. Only for a folder with none: otherwise use [join]. */
        suspend fun start(store: SyncStore, folder: SyncFolder, password: String, deviceName: String, version: String, clock: () -> Long = System::currentTimeMillis): Syncer {
            check(keysIn(folder).isEmpty()) { "This folder already has synced notes" }
            return SyncKey.new().let { turnOn(store, folder, it, it.lock(password), deviceName, version, clock) }
        }

        /** Uses the key that's in the folder. Null if there's none yet, which means it hasn't finished copying. */
        suspend fun join(store: SyncStore, folder: SyncFolder, password: String, deviceName: String, version: String, clock: () -> Long = System::currentTimeMillis): Syncer? {
            val keys = keysIn(folder).values.ifEmpty { return null }
            val key = openAny(keys, password)
            return turnOn(store, folder, key, key.lock(password), deviceName, version, clock)
        }

        /** Devices can have different passwords for a while after one is changed, and any of them will do. */
        private fun openAny(keys: Collection<String>, password: String): SyncKey =
            keys.firstNotNullOfOrNull { try { SyncKey.unlock(it, password) } catch (e: SyncKey.WrongPassword) { null } } ?: throw SyncKey.WrongPassword()

        /** Working out a key from the password takes a while on purpose, so tests share one. */
        internal suspend fun turnOn(store: SyncStore, folder: SyncFolder, key: SyncKey, keyJson: String, name: String, version: String, clock: () -> Long = System::currentTimeMillis): Syncer {
            val s = Syncer(store, folder, State(SyncId.new(), key, keyJson, 0, 0, 0, name, false), version, clock)
            store.together { store.removeAllRecords(); s.saveState() }
            return s
        }

        /** Carries on with sync if it was turned on, or null. */
        suspend fun resume(store: SyncStore, folder: SyncFolder, version: String, clock: () -> Long = System::currentTimeMillis): Syncer? {
            val saved = store.records(STATE)["main"] ?: return null
            return Syncer(store, folder, readState(saved), version, clock).apply { load() }
        }

        private fun readState(text: String): State = (Json.parse(text) as Map<*, *>).let {
            State(
                it["deviceId"] as String, SyncKey(it["keyId"] as String, Base64.getDecoder().decode(it["key"] as String)), it["keyJson"] as String,
                it["writes"] as Long, it["wroteAt"] as Long, it["fullAt"] as Long, it["name"] as String, it["started"] as Boolean,
            )
        }
    }
}
