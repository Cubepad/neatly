package com.example.neatly

import com.example.neatly.data.Deletion
import com.example.neatly.data.SyncId
import com.example.neatly.data.ChecklistItem
import com.example.neatly.data.Note
import com.example.neatly.data.withChanges
import com.example.neatly.sync.BadFileException
import com.example.neatly.sync.Content
import com.example.neatly.sync.DiskFolder
import com.example.neatly.sync.FileEntry
import com.example.neatly.sync.Json
import com.example.neatly.sync.LocalChanges
import com.example.neatly.sync.LocalItem
import com.example.neatly.sync.LocalNote
import com.example.neatly.sync.NewerFormatException
import com.example.neatly.sync.StoredLabel
import com.example.neatly.sync.StoredNote
import com.example.neatly.sync.SyncDoc
import com.example.neatly.sync.SyncFolder
import com.example.neatly.sync.SyncKey
import com.example.neatly.sync.SyncPhotos
import com.example.neatly.sync.SyncProblem
import com.example.neatly.sync.SyncStoppedException
import com.example.neatly.sync.SyncStore
import com.example.neatly.sync.Syncer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.TreeMap
import kotlin.random.Random

/**
 * Syncing, without a phone. The merge rules are checked against what the Windows app does
 * (fixtures/sync-merges.json) and by the same random histories as spec/simulate.py. SyncStoreTest
 * runs the engine on the real database.
 */
class SyncTest {
    private val fixtures = File("../fixtures")
    private val idEnd = "-0000-4000-8000-000000000000"
    private fun id(n: Int) = n.toString(16).padStart(8, '0') + idEnd
    private val noteId = id(0xabc)

    // ---- The same answers as Windows -------------------------------------------------------

    private fun write(n: LocalNote): Map<String, Any?> = mapOf(
        "title" to n.title, "text" to n.text, "isChecklist" to n.isChecklist, "color" to n.color, "pinned" to n.pinned, "pinOrder" to n.pinOrder, "archived" to n.archived,
        "items" to n.items.map { mapOf("id" to it.id, "text" to it.text, "checked" to it.checked, "indent" to it.indent.toLong(), "due" to it.due) },
        "trashed" to n.trashed, "trashedAt" to n.trashedAt, "reminderAt" to n.reminderAt, "repeat" to n.repeat, "showLinkPreviews" to n.showLinkPreviews,
        "labels" to n.labels, "photos" to n.photos, "createdAt" to n.createdAt, "updatedAt" to n.updatedAt, "changedAt" to n.changedAt,
    )

    @Suppress("UNCHECKED_CAST")
    private fun readNote(o: Any?): LocalNote = (o as Map<String, Any?>).let { n ->
        LocalNote(
            n["title"] as String, n["text"] as String, n["isChecklist"] as Boolean,
            (n["items"] as List<Map<String, Any?>>).map { LocalItem(it["id"] as String, it["text"] as String, it["checked"] as Boolean, (it["indent"] as Long).toInt(), it["due"] as Long?) },
            n["color"] as String, n["pinned"] as Boolean, n["pinOrder"] as Long, n["archived"] as Boolean, n["trashed"] as Boolean, n["trashedAt"] as Long?, n["reminderAt"] as Long?,
            n["repeat"] as String, n["showLinkPreviews"] as Boolean, n["labels"] as List<String>, n["photos"] as List<String>, n["createdAt"] as Long, n["updatedAt"] as Long, n["changedAt"] as Long,
        )
    }

    private fun pack(d: SyncDoc) = mapOf("record" to d.isRecord, "doc" to d.toJson())
    private fun unpack(v: Any?) = (v as Map<*, *>).let { val doc = it["doc"] as Map<*, *>; SyncDoc.parse(doc, doc["kind"] as String? ?: SyncDoc.NOTE, noteId, it["record"] as Boolean) }

    @Test fun mergesMatchWindows() {
        val cases = Json.parse(File(fixtures, "sync-merges.json").readText().replace("~", idEnd)) as List<*>
        assertTrue(cases.size > 60)
        val knows = { l: String -> l != id(0x901) }
        cases.forEachIndexed { i, c ->
            c as Map<*, *>
            val a = unpack(c["a"])
            val b = unpack(c["b"])
            val lost = mutableListOf<Content>()
            val merged = SyncDoc.merge(a, b, lost)
            // As text, so that the order of everything has to match as well.
            fun check(name: String, mine: Any?) = assertEquals("case $i, $name", Json.write(c[name]), Json.write(mine))
            check("a", pack(a))
            check("merged", pack(merged))
            check("lost", lost.map { it.shown().keys.sorted() })
            check("cleared", pack(merged.clear(listOf(b, merged))))
            check("everyoneCleared", pack(merged.clear(listOf(merged))))
            assertEquals("case $i, view", c["view"], if (merged.gone) null else write(LocalChanges.view(merged, knows)))
            check("edited", pack(LocalChanges.absorb(merged, noteId, readNote(c["edit"]), c["me"] as String, knows)))
            check("deleted", pack(LocalChanges.delete(merged, noteId, SyncDoc.NOTE, 5, c["me"] as String)))
        }
    }

    /** Each app must be able to join a folder the other one started. */
    @Test fun foldersFromBothAppsOpen() = runBlocking {
        val temp = Files.createTempDirectory("neatly-folder").toFile()
        try {
            val mine = File(fixtures, "sync-android")
            if (System.getenv("NEATLY_UPDATE_FIXTURES") == "1") {
                mine.deleteRecursively(); mine.mkdirs() // Made here, and only here.
                val s = Store()
                s.labels[id(0x55)] = StoredLabel(id(0x55), "Home", 5, 5, "mint", "home")
                s.write(id(1), LocalNote("Trip 😀", "**Lisbon**\n日本語 \"quotes\" \\ / <b>", color = "mint", pinned = true, pinOrder = 9, createdAt = 1))
                s.write(id(2), LocalNote("Shopping", isChecklist = true, items = listOf(LocalItem("a", "Milk", true), LocalItem("b", "Oat milk", indent = 1), LocalItem("c", "Bread")), labels = listOf(id(0x55)), createdAt = 2))
                s.write(id(3), LocalNote("Deleted")); s.delete(id(3))
                Syncer.start(s, DiskFolder(mine), PASSWORD, "Sample phone", "1.0").sync()
            }
            for (name in listOf("sync-android", "sync-windows")) {
                val copy = File(temp, name)
                File(fixtures, name).copyRecursively(copy) // Joining writes to the folder.
                val s = Store()
                val report = Syncer.join(s, DiskFolder(copy), PASSWORD, "Test", "1.0")!!.sync()
                assertTrue(report.unreadable.isEmpty() && !report.needsUpdate && report.devices.single().name != null)
                assertEquals(listOf("Shopping", "Trip 😀"), s.notes.values.map { it.title }.sorted())
                val (list, trip) = s.notes.values.sortedBy { it.title }
                assertEquals(listOf("**Lisbon**\n日本語 \"quotes\" \\ / <b>", "mint", true), listOf(trip.text, trip.color, trip.pinned))
                assertEquals(listOf(Triple("Milk", true, 0), Triple("Oat milk", false, 1), Triple("Bread", false, 0)), list.items.map { Triple(it.text, it.checked, it.indent) })
                assertEquals(listOf("Home", "mint", "home"), s.labels.getValue(list.labels.single()).let { listOf(it.name, it.color, it.icon) })
            }
        } finally { temp.deleteRecursively() }
    }

    // ---- Random histories of one note ------------------------------------------------------

    private class Log { val texts = ArrayList<String>(); val dropped = HashSet<String>(); var cleared = 0; fun text() = "t${texts.size}.".also(texts::add) }
    private fun textsOf(n: LocalNote) = if (n.isChecklist) n.items.map { it.text } + n.title else listOf(n.title, n.text)

    private inner class Device(val id: String, val clockError: Long, val log: Log) {
        var note: LocalNote? = null
        var doc: SyncDoc? = null
        val history = HashSet<String>()

        fun save(clock: Long, now: LocalNote) {
            note?.let { log.dropped += textsOf(it) - textsOf(now).toSet() }
            val at = maxOf(clock + clockError, (note?.changedAt ?: 0) + 1)
            val n = now.copy(changedAt = at, updatedAt = at)
            val d = LocalChanges.absorb(doc, noteId, n, id) { true }
            val view = LocalChanges.view(d) { true }
            check(n.copy(updatedAt = view.updatedAt, createdAt = view.createdAt).sameAs(view)) { "saved $n shows $view" }
            check(d === LocalChanges.absorb(d, noteId, n, id) { true })
            note = n; doc = d
        }

        fun delete(clock: Long) { log.dropped += textsOf(note!!); doc = LocalChanges.delete(doc, noteId, SyncDoc.NOTE, clock + clockError, id); note = null }

        fun merge(other: SyncDoc) {
            val lost = mutableListOf<Content>()
            var d = doc?.let { SyncDoc.merge(it, other, lost) } ?: other
            lost.forEach { history += it.shown().keys }
            // Half the time it's stored and read back, as it would be.
            if (d.changes().devices.size % 2 == 0) Json.write(d.toJson()).let { text -> d = SyncDoc.parse(Json.parse(text), d.kind, d.id, d.isRecord); check(Json.write(d.toJson()) == text) }
            doc = d
            note = if (d.gone) null else LocalChanges.view(d) { true }
        }

        fun look(): Any? = doc?.let { if (it.gone) "deleted" else note!!.let { n -> n.copy(pinOrder = if (n.pinned) n.pinOrder else 0, createdAt = 0, changedAt = 0, updatedAt = 0, labels = n.labels.sorted()) } }
    }

    private fun act(r: Random, d: Device, clock: Long, log: Log) {
        val n = d.note ?: run {
            // Undoing a deletion puts the note back as it was, over whatever is left of it.
            if (d.doc?.gone == true && r.nextInt(8) == 0) d.save(clock, LocalNote(log.text(), log.text(), createdAt = 1))
            return
        }
        val items = n.items.toMutableList()
        fun new() = LocalItem(id(0x10000 + log.texts.size), log.text(), indent = r.nextInt(2))
        fun any() = r.nextInt(items.size)
        val some = items.isNotEmpty()
        when (r.nextInt(20)) {
            0 -> d.save(clock, n.copy(title = log.text()))
            1, 2, 3, 4 -> if (n.isChecklist) { items.add(r.nextInt(items.size + 1), new()); d.save(clock, n.copy(items = items)) } else d.save(clock, n.copy(text = log.text()))
            5, 6 -> if (some) { any().let { items[it] = items[it].copy(text = log.text()) }; d.save(clock, n.copy(items = items)) }
            7, 8, 9 -> if (some) { any().let { items[it] = items[it].copy(checked = !items[it].checked) }; d.save(clock, n.copy(items = items)) }
            10 -> if (some) { val x = items.removeAt(any()); items.add(r.nextInt(items.size + 1), x); d.save(clock, n.copy(items = items)) }
            11, 12 -> if (some) { items.removeAt(any()); d.save(clock, n.copy(items = items)) }
            13 -> if (some) d.save(clock, n.copy(items = items.filter { !it.checked }))
            14 -> d.save(clock, if (n.isChecklist) n.copy(isChecklist = false, items = emptyList(), text = log.text()) else n.copy(isChecklist = true, text = "", items = listOf(new(), new())))
            15 -> d.save(clock, n.copy(pinned = !n.pinned, pinOrder = clock, color = "c${r.nextInt(5)}"))
            16 -> id(0x900 + r.nextInt(3)).let { l -> d.save(clock, n.copy(labels = if (l in n.labels) n.labels - l else n.labels + l)) }
            17 -> id(0x5000 + r.nextInt(4)).let { p -> d.save(clock, n.copy(photos = if (p in n.photos) n.photos - p else listOf(p) + n.photos)) }
            18 -> d.save(clock, n.copy(trashed = !n.trashed, trashedAt = if (n.trashed) null else clock))
            19 -> if (r.nextDouble() < 0.4) d.delete(clock)
        }
    }

    private fun run(seed: Int, log: Log) {
        val r = Random(seed)
        val devices = List(listOf(2, 2, 3, 4).random(r)) { Device(id(it + 1), listOf(0L, 0, 0, -500, 500, 1_000_000).random(r), log) }
        var clock = 1_000_000_000L
        val files = HashMap<Pair<String, String>, SyncDoc?>()
        devices[0].save(clock, LocalNote(log.text(), isChecklist = true, items = List(3) { LocalItem(id(0x100 + it), log.text()) }, createdAt = clock))
        repeat(r.nextInt(3, 60)) {
            clock += r.nextInt(21)
            val d = devices.random(r)
            val others = devices - d
            val what = r.nextDouble()
            if (what < 0.55) { if (d.doc != null) act(r, d, clock, log) }
            else if (what < 0.8) others.forEach { if (r.nextDouble() < 0.6) files[it.id to d.id] = it.doc }
            else {
                others.shuffled(r).forEach { o -> files[o.id to d.id]?.let(d::merge) }
                d.doc?.let { doc ->
                    val cleared = doc.clear(others.map { files[it.id to d.id] })
                    if (cleared !== doc) log.cleared++
                    val look = d.look()
                    d.doc = cleared
                    if (!cleared.gone) d.note = LocalChanges.view(cleared) { true }
                    check(look == d.look()) { "clearing changed the note from $look to ${d.look()}" }
                }
            }
        }
        for (round in 0..30) {
            check(round < 30) { "never settles" }
            val before = devices.map { it.doc?.toJson() }
            for (d in devices.shuffled(r)) for (o in devices.shuffled(r)) if (o !== d) o.doc?.let(d::merge)
            if (before == devices.map { it.doc?.toJson() }) break
        }
        devices.forEach { check(it.look() == devices[0].look()) { "devices disagree" } }
        val lost = log.texts - log.dropped - (devices[0].note?.let(::textsOf).orEmpty()).toSet() - devices.flatMap { it.history }.toSet()
        check(lost.isEmpty()) { "text lost: $lost" }
    }

    /** NEATLY_RUNS="<first>,<count>" tries more. */
    @Test fun randomHistoriesAgreeAndLoseNothing() {
        val (first, count) = (System.getenv("NEATLY_RUNS") ?: "0,3000").split(',').map { it.toInt() }
        var cleared = 0
        val problems = (first until first + count).mapNotNull { seed ->
            val log = Log()
            runCatching { run(seed, log) }.exceptionOrNull()?.let { "$it (seed $seed)" }.also { cleared += log.cleared }
        }
        assertTrue("${problems.size} problems:\n" + problems.take(5).joinToString("\n"), problems.isEmpty())
        assertTrue(cleared > count / 20)
    }

    // ---- Whole devices ---------------------------------------------------------------------

    /** Notes in memory, with the same promises as the real database: all of a change is kept or none. */
    internal class Store : SyncStore {
        var notes = TreeMap<String, LocalNote>()
        var labels = TreeMap<String, StoredLabel>()
        var deleted = TreeMap<String, Deletion>()
        var records = HashMap<Pair<String, String>, String>()
        var versions = ArrayList<Triple<String, LocalNote, String?>>()
        val locked = HashSet<String>()
        var failAfter = Int.MAX_VALUE
        private var inside = false

        fun write(id: String, n: LocalNote) {
            val at = maxOf(System.currentTimeMillis(), (notes[id]?.changedAt ?: 0) + 1, (deleted.remove(id)?.deletedAt ?: 0) + 1)
            notes[id] = n.copy(changedAt = at, updatedAt = at)
        }
        fun edit(id: String, change: (LocalNote) -> LocalNote) { versions += Triple(id, notes.getValue(id), null); write(id, change(notes.getValue(id))) }
        fun delete(id: String) { val n = notes.remove(id)!!; deleted[id] = Deletion(id, Deletion.NOTE, maxOf(System.currentTimeMillis(), n.changedAt + 1)) }
        fun label(name: String) = labels.values.firstOrNull { it.name == name }?.syncId ?: SyncId.new().also { labels[it] = StoredLabel(it, name, 1, System.currentTimeMillis()) }
        fun dress(id: String, f: (StoredLabel) -> StoredLabel) { val l = labels.getValue(id); labels[id] = f(l).copy(changedAt = maxOf(System.currentTimeMillis(), l.changedAt + 1)) }
        fun deleteLabel(id: String) {
            val l = labels.remove(id)!!; deleted[id] = Deletion(id, Deletion.LABEL, maxOf(System.currentTimeMillis(), l.changedAt + 1))
            notes.filterValues { id in it.labels }.keys.toList().forEach { n -> write(n, notes.getValue(n).let { it.copy(labels = it.labels - id) }) }
        }

        override suspend fun <T> together(work: suspend () -> T): T {
            if (inside) return work()
            val was = listOf(TreeMap(notes), TreeMap(labels), TreeMap(deleted), HashMap(records), ArrayList(versions))
            inside = true
            try { return work() } catch (e: Throwable) {
                @Suppress("UNCHECKED_CAST") run {
                    notes = was[0] as TreeMap<String, LocalNote>; labels = was[1] as TreeMap<String, StoredLabel>; deleted = was[2] as TreeMap<String, Deletion>
                    records = was[3] as HashMap<Pair<String, String>, String>; versions = was[4] as ArrayList<Triple<String, LocalNote, String?>>
                }
                throw e
            } finally { inside = false }
        }

        private fun change() { check(inside); if (failAfter-- <= 0) throw IllegalStateException("disk full") }
        override suspend fun records(kind: String) = records.filterKeys { it.first == kind }.mapKeys { it.key.second }
        override suspend fun putRecord(kind: String, id: String, data: String) { change(); records[kind to id] = data }
        override suspend fun removeRecord(kind: String, id: String) { change(); records.remove(kind to id) }
        override suspend fun removeAllRecords() { change(); records.clear() }
        override suspend fun notes() = notes.map { StoredNote(it.key, it.value.changedAt, it.key in locked) }
        override suspend fun note(syncId: String) = notes[syncId]?.let { n -> n.copy(labels = n.labels.filter { it in labels }) }
        override suspend fun labels() = labels.values.toList()
        override suspend fun deletions() = deleted.values.toList()
        override suspend fun applyNote(syncId: String, now: LocalNote): Long { change(); check(syncId !in locked); deleted.remove(syncId); val at = maxOf(notes[syncId]?.changedAt ?: 0, now.changedAt); notes[syncId] = now.copy(changedAt = at); return at }
        override suspend fun removeNote(syncId: String, at: Long) { change(); check(syncId !in locked); notes.remove(syncId); versions.removeAll { it.first == syncId }; deleted[syncId] = Deletion(syncId, Deletion.NOTE, at) }
        override suspend fun applyLabel(now: StoredLabel): Long { change(); deleted.remove(now.syncId); val at = maxOf(labels[now.syncId]?.changedAt ?: 0, now.changedAt); labels[now.syncId] = now.copy(changedAt = at); return at }
        override suspend fun removeLabel(syncId: String, at: Long) { change(); labels.remove(syncId); deleted[syncId] = Deletion(syncId, Deletion.LABEL, at) }
        override suspend fun madeWith(syncId: String) = notes.filter { it.key != syncId && it.value.createdAt == notes[syncId]?.createdAt }.keys.toList()
        override suspend fun addConflict(syncId: String, content: Content, from: String): Boolean { versions += Triple(syncId, LocalNote(content.title, content.text), from); return true }
        override suspend fun addVersionBeforeSync(syncId: String, writtenHere: Long) { versions += Triple(syncId, notes.getValue(syncId), null) }
        override suspend fun moveVersions(from: String, to: String) { versions.replaceAll { if (it.first == from) it.copy(first = to) else it } }
        override suspend fun purgeTrash(days: Int): List<String> = notes.filterValues { it.trashed && (it.trashedAt ?: 0) < System.currentTimeMillis() - days * 86_400_000L }.keys.toList().onEach(::delete)
        override val trashDays = 30
        val images = TreeMap<String, ByteArray>()
        override val photos = object : SyncPhotos {
            override fun names() = images.keys.toSet()
            override fun read(name: String) = images[name]
            override suspend fun save(name: String, image: ByteArray) { check(!inside); images[name] = image }
        }
        fun addPhoto(id: String) = SyncId.new().also { p -> images[p] = png(); write(id, notes.getValue(id).let { it.copy(photos = it.photos + p) }) }
    }

    /** A folder in memory, that can be made to fail. */
    private class Folder : SyncFolder {
        val files = TreeMap<String, Pair<ByteArray, Long>>()
        var failAfter = Int.MAX_VALUE
        override var exists = true
        override fun folders() = files.keys.map { it.substringBefore('/') }.distinct()
        override fun files(folder: String) = files.filterKeys { it.substringBeforeLast('/') == folder }.map { FileEntry(it.key.substringAfterLast('/'), it.value.first.size.toLong(), it.value.second) }
        override fun read(path: String, max: Int) = files[path]?.first?.takeIf { it.size <= max }
        override fun write(path: String, data: ByteArray) { if (failAfter-- <= 0) throw IOException("full"); files[path] = data to ++clock }
        override fun delete(path: String) { files.keys.filter { it == path || it.startsWith("$path/") }.forEach(files::remove) }
        /** Copies another device's own files here, as Syncthing would: exactly, deletions included. */
        fun copyFrom(o: Folder, device: String, only: () -> Boolean = { true }) {
            files.keys.filter { it.startsWith(device) && it !in o.files && only() }.forEach(files::remove)
            o.files.filter { it.key.startsWith(device) && only() }.forEach { (k, v) -> files[k] = v }
        }
        companion object { var clock = 1L }
    }

    private class Phone(val name: String) {
        val store = Store()
        val folder = Folder()
        lateinit var sync: Syncer
        var skew = 0L
        val now = { System.currentTimeMillis() + skew }
        suspend fun reopen() { sync = Syncer.resume(store, folder, "1.0", now)!! }
        fun look() = store.notes.mapValues { (_, n) -> n.copy(changedAt = 0, updatedAt = 0, pinOrder = 0, labels = n.labels.filter { it in store.labels }.sorted()) } to store.labels.values.map { listOf(it.syncId, it.name, it.color, it.icon) }
    }

    private suspend fun phones(count: Int = 2): List<Phone> {
        val all = List(count) { Phone(listOf("Phone", "Tablet", "Laptop", "Desktop")[it]) }
        all[0].let { it.sync = Syncer.start(it.store, it.folder, PASSWORD, it.name, "1.0", it.now); it.sync.sync() }
        for (p in all.drop(1)) { p.folder.copyFrom(all[0].folder, all[0].sync.deviceId); p.sync = Syncer.join(p.store, p.folder, PASSWORD, p.name, "1.0", p.now)!! }
        settle(all)
        return all
    }

    private suspend fun settle(all: List<Phone>, looksTheSame: (Phone) -> Boolean = { true }) {
        repeat(12) {
            var wrote = 0
            for (p in all) { for (o in all) if (o !== p) p.folder.copyFrom(o.folder, o.sync.deviceId); wrote += p.sync.sync().written }
            if (wrote == 0) { all.filter(looksTheSame).let { same -> same.forEach { assertEquals(same[0].look(), it.look()) } }; return }
        }
        throw AssertionError("never settles")
    }

    @Test fun labelsKeepTheirLooks() = runBlocking {
        val all = phones(); val (a, b) = all; val l = a.store.label("Home"); settle(all)
        // Different changes to one label both count, and only what was chosen is written.
        a.store.dress(l) { it.copy(color = "mint") }; b.store.dress(l) { it.copy(icon = "home", name = "House") }; settle(all)
        for (p in all) assertEquals(listOf("House", "mint", "home"), p.store.labels.getValue(l).let { listOf(it.name, it.color, it.icon) })
        // An app from before colours keeps one it's sent, even if the label is renamed there, and shows it once it's updated.
        b.store.labels[l] = b.store.labels.getValue(l).copy(color = null, icon = null); b.store.dress(l) { it.copy(name = "Home") }; b.reopen(); settle(all)
        for (p in all) assertEquals(listOf("Home", "mint", "home"), p.store.labels.getValue(l).let { listOf(it.name, it.color, it.icon) })
        a.store.dress(l) { it.copy(color = "default") }; settle(all)
        assertEquals("default", b.store.labels.getValue(l).color)
        // An icon only a newer app knows is kept, and one that makes no sense is ignored.
        a.store.dress(l) { it.copy(icon = "spaceship") }; settle(all)
        assertEquals("spaceship", b.store.labels.getValue(l).icon)
    }

    @Test fun changesMergeAndClashesAreKept() = runBlocking {
        val all = phones(); val (a, b) = all; val n = id(1)
        a.store.write(n, LocalNote("Shopping", isChecklist = true, items = listOf(LocalItem("a", "Milk"), LocalItem("b", "Eggs")), labels = listOf(a.store.label("Home")), createdAt = 1)); settle(all)
        assertEquals("Home", b.store.labels.values.single().name)
        a.store.edit(n) { it.copy(items = it.items.map { i -> if (i.id == "a") i.copy(checked = true) else i }) }
        b.store.edit(n) { it.copy(items = it.items + LocalItem("c", "Tea"), pinned = true) }
        settle(all)
        assertEquals(listOf("Milk" to true, "Eggs" to false, "Tea" to false), a.store.notes.getValue(n).items.map { it.text to it.checked })
        assertTrue(a.store.notes.getValue(n).pinned && a.store.versions.none { it.third != null })

        a.store.edit(n) { it.copy(title = "From the phone") }; Thread.sleep(3); b.store.edit(n) { it.copy(title = "From the tablet") }
        a.sync.sync(); b.folder.copyFrom(a.folder, a.sync.deviceId)
        assertEquals(listOf(n to "Phone"), b.sync.sync().conflicts)
        settle(all)
        assertEquals("From the tablet", a.store.notes.getValue(n).title)
        assertEquals("From the phone", b.store.versions.single { it.third == "Phone" }.second.title)
    }

    @Test fun deletingSticksUnlessTheNoteWasEdited() = runBlocking {
        val all = phones(3); val (a, b) = all
        a.store.write(id(1), LocalNote("Gone")); a.store.write(id(2), LocalNote("Kept")); settle(all)
        a.store.delete(id(1)); a.store.delete(id(2)); b.store.edit(id(2)) { it.copy(text = "still needed") }
        settle(all)
        for (p in all) {
            assertEquals(setOf(id(2)), p.store.notes.keys)
            assertEquals(1, p.folder.files("${p.sync.deviceId}/deleted").size)
            assertEquals(1, p.folder.files("${p.sync.deviceId}/notes").size)
        }
    }

    @Test fun lockedAndOpenNotesAreLeftAlone() = runBlocking {
        val all = phones(); val (a, b) = all; val n = id(1)
        a.store.write(n, LocalNote("Diary")); settle(all)
        a.sync.isHeld = { it == n }
        b.store.edit(n) { it.copy(color = "mint") }; b.sync.sync(); a.folder.copyFrom(b.folder, b.sync.deviceId); a.sync.sync()
        assertEquals("default", a.store.notes.getValue(n).color)
        a.sync.isHeld = { false }; settle(all)
        assertEquals("mint", a.store.notes.getValue(n).color)

        a.store.locked += n
        a.store.write(id(2), LocalNote("Secret")); a.store.locked += id(2)
        b.store.edit(n) { it.copy(text = "from b") }
        b.sync.sync(); a.folder.copyFrom(b.folder, b.sync.deviceId); a.sync.sync(); b.folder.copyFrom(a.folder, a.sync.deviceId); b.sync.sync()
        assertEquals("", a.store.notes.getValue(n).text)
        assertFalse(id(2) in b.store.notes)
        // Changed there before the lock was known, so that device keeps its copy. Once unlocked they merge, and both texts are kept.
        assertEquals("from b", b.store.notes.getValue(n).text)
        a.store.edit(n) { it.copy(text = "from a") }
        a.store.locked.clear(); settle(all)
        assertEquals("from a", b.store.notes.getValue(n).text)
        assertTrue(all.any { p -> p.store.versions.any { it.first == n && it.second.text == "from b" } })
        assertTrue(id(2) in b.store.notes)
    }

    @Test fun lockingTakesANoteOutOfSyncAndUnlockingBringsItBack() = runBlocking {
        val all = phones(3); val (a, b) = all; val n = id(1)
        a.store.write(n, LocalNote("Diary", "secret", labels = listOf(a.store.label("Home")))); val photo = a.store.addPhoto(n); settle(all); settle(all)
        assertTrue(all.all { photo in it.store.images })
        val before = a.store.notes.getValue(n)
        a.store.locked += n
        settle(all) { n !in it.store.locked }
        assertEquals(before, a.store.notes.getValue(n))
        assertTrue(all.drop(1).all { n !in it.store.notes })
        settle(all) { n !in it.store.locked }
        for (p in all) {
            assertEquals("nothing left in the folder", emptyList<FileEntry>(), listOf("notes", "photos").flatMap { p.folder.files("${a.sync.deviceId}/$it") })
            assertEquals(1, p.folder.files("${p.sync.deviceId}/deleted").size)
        }
        b.store.images.clear()
        a.store.edit(n) { it.copy(text = "written while locked") }; a.reopen(); settle(all) { n !in it.store.locked }
        a.store.locked.clear(); settle(all); settle(all)
        assertEquals("written while locked", b.store.notes.getValue(n).text)
        assertEquals("Home", b.store.labels.getValue(b.store.notes.getValue(n).labels.single()).name)
        assertTrue(photo in b.store.images)
    }

    @Test fun photosAreStoredOnceWaitedForAndCleanedUp() = runBlocking {
        val all = phones(3); val (a, b, c) = all; val n = id(1)
        fun files(p: Phone, of: Phone = p) = p.folder.files("${of.sync.deviceId}/photos").size
        a.store.write(n, LocalNote("Beach")); val photo = a.store.addPhoto(n); a.sync.sync()
        b.folder.copyFrom(a.folder, a.sync.deviceId); val path = "${a.sync.deviceId}/photos/$photo.nsync"
        b.folder.files[path] = byteArrayOf(1, 2, 3) to 1L
        assertEquals(1, b.sync.sync().photosWaiting)
        b.folder.copyFrom(a.folder, a.sync.deviceId)
        assertEquals(listOf(photo), b.sync.sync().photosArrived)
        settle(all); settle(all)
        assertEquals(listOf(1, 0, 0), all.map { files(c, it) })
        // The device that wrote it is gone for good.
        for (p in listOf(b, c)) p.folder.files.keys.filter { it.startsWith(a.sync.deviceId) }.forEach(p.folder.files::remove)
        b.sync.sync(); c.folder.copyFrom(b.folder, b.sync.deviceId); c.sync.sync()
        assertEquals(listOf(1, 0), listOf(files(b), files(c)))

        b.store.edit(n) { it.copy(photos = emptyList()) }
        val pair = listOf(b, c); settle(pair)
        assertEquals(1, files(b))
        b.skew = 29 * 86_400_000L; b.sync.sync(); assertEquals(1, files(b))
        b.skew = 31 * 86_400_000L; b.reopen(); b.sync.sync(); assertEquals(0, files(b))
    }

    @Test fun aDeviceThatIsntUsedAnyMoreCanBeRemoved() = runBlocking {
        val all = phones(3); val (a, b, c) = all
        b.store.write(id(1), LocalNote("Beach")); val photo = b.store.addPhoto(id(1)); b.sync.sync()
        a.folder.copyFrom(b.folder, b.sync.deviceId)
        a.sync.removeDevice(b.sync.deviceId)
        assertEquals(listOf("Beach"), a.store.notes.values.map { it.title })
        assertTrue(a.folder.files.keys.none { it.startsWith(b.sync.deviceId) })
        assertTrue("${a.sync.deviceId}/photos/$photo.nsync" in a.folder.files)
        c.folder.copyFrom(a.folder, a.sync.deviceId); c.folder.copyFrom(a.folder, b.sync.deviceId); c.sync.sync()
        assertEquals("Beach", c.store.notes.getValue(id(1)).title)
        // It was still in use after all. It says so, rather than deleting anything.
        b.folder.files.clear(); b.folder.files.putAll(a.folder.files)
        assertEquals(SyncProblem.OwnFilesMissing, assertThrows(SyncStoppedException::class.java) { runBlocking { b.sync.sync() } }.problem)
        b.sync.writeAllAgain(); settle(all)
        assertEquals(1, b.store.notes.size)
    }

    @Test fun typingWhileSyncingKeepsBoth() {
        fun item(id: String, text: String = id, checked: Boolean = false) = ChecklistItem(id, text, checked)
        val base = Note(title = "T", isChecklist = true, items = listOf(item("a"), item("b"), item("c"), item("d")))
        val synced = base.copy(colorKey = "mint", items = listOf(item("x"), item("a"), item("b", checked = true), item("d")))
        val typed = base.copy(title = "T2", items = listOf(item("a", "A!"), item("n"), item("b"), item("c", "C!")))
        val both = typed.withChanges(base, synced)
        assertEquals("T2" to "mint", both.title to both.colorKey)
        assertEquals(listOf("x", "A!", "n", "b", "C!"), both.items.map { it.text })
        assertTrue(both.items[3].checked)
        assertEquals(synced, base.withChanges(base, synced))
        assertEquals(typed, typed.withChanges(base, base))
    }

    @Test fun onlyPhotosOfASensibleSizeAreAccepted() {
        fun jpeg(w: Int, h: Int) = listOf(0xFF, 0xD8, 0xFF, 0xE0, 0, 4, 1, 2, 0xFF, 0xC0, 0, 11, 8, h shr 8, h and 255, w shr 8, w and 255, 1, 1, 0x11, 0, 0xFF, 0xDA).map { it.toByte() }.toByteArray()
        assertTrue(SyncPhotos.isPhoto(png()) && SyncPhotos.isPhoto(png(4096)) && SyncPhotos.isPhoto(jpeg(4096, 10)))
        for (bad in listOf(png(4097), png(0), jpeg(4097, 10), jpeg(10, 0), "<html></html>".toByteArray(), ByteArray(0)) + (0..16).map { jpeg(10, 10).copyOf(it) }) assertFalse(SyncPhotos.isPhoto(bad))
    }

    @Test fun aRepeatingReminderMovingOnIsntAChange() = runBlocking {
        val all = phones(); val (a, b) = all; val n = id(1); val day = 86_400_000L
        val chosen = System.currentTimeMillis() - 2 * day - 1000
        a.store.write(n, LocalNote("Pills", reminderAt = chosen, repeat = "daily"))
        a.sync.sync(); b.folder.copyFrom(a.folder, a.sync.deviceId); b.sync.sync()
        val next = com.example.neatly.data.ReminderRepeat.Daily.next(chosen)!!
        assertEquals("a new device starts at the next time", next, b.store.notes.getValue(n).reminderAt)
        a.store.write(n, a.store.notes.getValue(n).copy(reminderAt = next)) // It went off, and moved on.
        assertEquals(0, a.sync.sync().written)
        // Changing the time does count, even though the phone's own copy moved on later.
        b.store.write(n, b.store.notes.getValue(n).copy(reminderAt = next + 3_600_000)); Thread.sleep(3)
        a.store.write(n, a.store.notes.getValue(n).copy(reminderAt = com.example.neatly.data.ReminderRepeat.Daily.next(next, next)))
        settle(all)
        assertEquals(next + 3_600_000, a.store.notes.getValue(n).reminderAt)
    }

    @Test fun itStopsInsteadOfGuessing() = runBlocking {
        val all = phones(); val (a, b) = all
        a.store.write(id(1), LocalNote("Note")); settle(all)
        fun stops(p: SyncProblem) = assertEquals(p, assertThrows(SyncStoppedException::class.java) { runBlocking { a.sync.sync() } }.problem)
        a.folder.exists = false; stops(SyncProblem.FolderMissing); a.folder.exists = true
        val other = Phone("Other"); other.sync = Syncer.start(other.store, other.folder, "another password", "Other", "1.0"); other.sync.sync()
        a.folder.copyFrom(other.folder, other.sync.deviceId); stops(SyncProblem.TwoKeys)
        a.folder.files.keys.filter { it.startsWith(other.sync.deviceId) || it.startsWith(a.sync.deviceId) }.forEach { a.folder.files.remove(it) }
        stops(SyncProblem.OwnFilesMissing)
        a.sync.writeAllAgain(); assertEquals(1, a.sync.sync().written); settle(all)

        assertNull(Syncer.join(Store(), Folder(), PASSWORD, "x", "1.0"))
        assertThrows(SyncKey.WrongPassword::class.java) { runBlocking { Syncer.join(Store(), b.folder, "not the password", "x", "1.0") } }
        assertThrows(IllegalStateException::class.java) { runBlocking { Syncer.start(Store(), b.folder, PASSWORD, "x", "1.0") } }
        // The same password, typed with a separate accent.
        assertEquals(a.sync.keyId, SyncKey.unlock(Syncer.keysIn(b.folder).values.first(), java.text.Normalizer.normalize(PASSWORD, java.text.Normalizer.Form.NFD)).id)
    }

    @Test fun aCopyOfTheAppTakesItsOwnId() = runBlocking {
        val all = phones(); val (a, b) = all
        a.store.write(id(1), LocalNote("Note")); settle(all)
        val c = Phone("Copy")
        c.store.notes.putAll(a.store.notes); c.store.records.putAll(a.store.records); c.folder.copyFrom(a.folder, ""); c.reopen()
        a.store.edit(id(1)) { it.copy(title = "First") }; a.sync.sync()
        c.store.edit(id(1)) { it.copy(text = "copy") }
        c.folder.copyFrom(a.folder, a.sync.deviceId); c.sync.sync()
        assertNotEquals(a.sync.deviceId, c.sync.deviceId)
        settle(listOf(a, b, c))
        assertEquals("First" to "copy", b.store.notes.getValue(id(1)).let { it.title to it.text })
    }

    /** NEATLY_SEEDS="<first>,<count>" tries more. */
    @Test fun randomPhonesAgree() = runBlocking {
        val (first, count) = (System.getenv("NEATLY_SEEDS") ?: "1,10").split(',').map { it.toInt() }
        for (seed in first until first + count) try {
            val r = Random(seed); var texts = 0
            fun text() = "t${texts++}."
            val all = phones(r.nextInt(2, 5))
            all.forEach { if (r.nextInt(4) == 0) it.skew = r.nextLong(-5000, 5000) }
            repeat(200) {
                val p = all.random(r); val s = p.store
                val n = s.notes.keys.randomOrNull(r)
                when (r.nextInt(20)) {
                    0, 1 -> s.write(SyncId.new(), if (r.nextBoolean()) LocalNote(text(), text(), createdAt = texts.toLong()) else LocalNote(text(), isChecklist = true, items = List(3) { LocalItem(SyncId.new(), text()) }, createdAt = texts.toLong()))
                    2 -> if (n != null) s.edit(n) { it.copy(title = text()) }
                    3, 4, 5 -> if (n != null) s.edit(n) { x ->
                        if (!x.isChecklist) x.copy(text = text()) else x.items.toMutableList().let { i ->
                            when (r.nextInt(4)) {
                                0 -> i.add(r.nextInt(i.size + 1), LocalItem(SyncId.new(), text()))
                                1 -> if (i.isNotEmpty()) i.removeAt(r.nextInt(i.size))
                                2 -> if (i.isNotEmpty()) r.nextInt(i.size).let { k -> i[k] = i[k].copy(checked = !i[k].checked) }
                                3 -> if (i.isNotEmpty()) r.nextInt(i.size).let { k -> i[k] = i[k].copy(text = text()) }
                            }
                            x.copy(items = i)
                        }
                    }
                    6 -> if (n != null) s.edit(n) { it.copy(labels = (it.labels + s.label("L${r.nextInt(3)}")).distinct()) }
                    7 -> if (r.nextInt(3) == 0) s.labels.keys.firstOrNull()?.let(s::deleteLabel)
                        else s.labels.values.randomOrNull(r)?.let { l -> s.dress(l.syncId) { if (r.nextBoolean()) it.copy(color = "c${texts++}") else it.copy(icon = "i${texts++}") } }
                    8 -> if (n != null) s.edit(n) { it.copy(trashed = !it.trashed, trashedAt = if (it.trashed) null else System.currentTimeMillis()) }
                    9 -> if (n != null && r.nextBoolean()) s.delete(n)
                    10 -> if (r.nextInt(3) == 0) p.reopen() else if (n != null) { if (r.nextInt(3) == 0) s.edit(n) { it.copy(photos = it.photos.drop(1)) } else s.addPhoto(n) }
                    11, 12, 13, 14 -> all.forEach { o -> if (o !== p && r.nextBoolean()) p.folder.copyFrom(o.folder, o.sync.deviceId) { r.nextInt(5) > 0 } }
                    15 -> { p.folder.failAfter = r.nextInt(6); try { p.sync.sync() } catch (e: IOException) { }; p.folder.failAfter = Int.MAX_VALUE }
                    16 -> { s.failAfter = r.nextInt(12); try { p.sync.sync() } catch (e: IllegalStateException) { }; s.failAfter = Int.MAX_VALUE }
                    else -> p.sync.sync()
                }
            }
            settle(all); settle(all)
            for (p in all) assertEquals(emptyList<String>(), p.store.notes.values.flatMap { it.photos } - p.store.images.keys)
            for (p in all) { val was = p.look(); p.reopen(); p.sync.sync(everything = true); assertEquals(was, p.look()) }
        } catch (e: Throwable) { throw AssertionError("seed $seed: $e", e) }
    }

    // ---- Files -----------------------------------------------------------------------------

    @Test fun damagedFilesAreRefused() {
        val key = SyncKey.new(); val data = key.seal("a/notes/b", "hello there".toByteArray())
        assertEquals("hello there", key.open("a/notes/b", data).decodeToString())
        fun refuses(path: String, d: ByteArray, k: SyncKey = key) = assertThrows(BadFileException::class.java) { k.open(path, d) }
        refuses("a/notes/c", data); refuses("a/notes/b", data, SyncKey.new())
        for (i in listOf(0, 10, 30, 45, data.size - 1)) refuses("a/notes/b", data.clone().also { it[i] = (it[i] + 1).toByte() })
        for (n in data.indices step 7) refuses("a/notes/b", data.copyOf(n))
        assertThrows(NewerFormatException::class.java) { key.open("a/notes/b", data.clone().also { it[8] = 2 }) }
        for (junk in listOf("", "{}", "[]", "{\"app\":\"neatly-sync\",\"format\":1,\"kdf\":\"PBKDF2-SHA256\"}", "\u0000")) assertThrows(BadFileException::class.java) { SyncKey.idIn(junk) }

        val good = LocalChanges.absorb(null, noteId, LocalNote("a", isChecklist = true, items = listOf(LocalItem("x", "y")), labels = listOf(id(3)), changedAt = 5), id(1)) { true }.toJson()
        fun parse(vararg change: Pair<String, Any?>) = SyncDoc.parse(good + change, SyncDoc.NOTE, noteId, false)
        parse()
        for (c in listOf("syncId" to id(9), "color" to null, "pinned" to "yes", "devices" to listOf("x"), "stamps" to mapOf("" to listOf(5L, 7L)), "stamps" to emptyMap<String, Any?>(), "stamps" to mapOf("" to listOf(-1L, 0L)),
            "labels" to mapOf("../x" to true), "trash" to emptyMap<String, Any?>(), "reminder" to null, "deleted" to 5L, "a/b" to 1L)) assertThrows("$c", BadFileException::class.java) { parse(c) }
        assertThrows(NewerFormatException::class.java) { parse("format" to 2L) }
        assertThrows(NewerFormatException::class.java) { parse("locked" to true) }
    }

    @Test fun jsonIsStrictAndRoundTrips() {
        val text = "{\"a\":[1,-2,1.50,true,false,null,\"é \\\"\\\\\\n\\ud83d\\ude00\"],\"b\":{}}"
        assertEquals(text, Json.write(Json.parse(text)))
        assertEquals(text, Json.write(Json.parse(text.replace(",", " ,\n "))))
        for (bad in listOf("", "{", "[1,]", "{\"a\":1,\"a\":2}", "{a:1}", "01", "1 2", "\"\\x\"", "\"\\u12\"", "tru", "\"a\nb\"", "[".repeat(100) + "]".repeat(100), "{\"a\"}", "+1", "'a'")) assertThrows(bad, Json.Invalid::class.java) { Json.parse(bad) }
    }

    private companion object {
        /** The start of a PNG, which is all that's checked before it's decoded. */
        fun png(width: Int = 40) = Random.nextBytes(100).also { d ->
            (listOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13) + "IHDR".map { it.code } + listOf(0, 0, width shr 8, width and 255, 0, 0, 0, 30)).forEachIndexed { i, b -> d[i] = b.toByte() }
        }
        /** Protects sample data only. */
        const val PASSWORD = "sample-påssword"
    }
}
