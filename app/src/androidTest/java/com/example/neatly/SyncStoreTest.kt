package com.example.neatly

import android.content.Context
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.neatly.data.ChecklistItem
import com.example.neatly.data.ImageStore
import com.example.neatly.data.Label
import com.example.neatly.data.NeatlyDatabase
import com.example.neatly.data.Note
import com.example.neatly.data.NoteLocks
import com.example.neatly.data.NotesRepository
import com.example.neatly.data.SyncId
import com.example.neatly.data.SyncRecord
import com.example.neatly.sync.DiskFolder
import com.example.neatly.sync.RoomSyncStore
import com.example.neatly.sync.SyncKey
import com.example.neatly.sync.SyncPhotos
import com.example.neatly.sync.Syncer
import com.example.neatly.ui.editor.EditorViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Two devices with real encrypted databases and one folder. The rules themselves are tested in SyncTest. */
@RunWith(AndroidJUnit4::class)
class SyncStoreTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val key = "x'" + "5a".repeat(32) + "'"
    private val shared = File(context.cacheDir, "sync-store-test")

    private inner class Device(val name: String) {
        private val file = "sync-store-$name.db"
        lateinit var db: NeatlyDatabase
        /** Both devices are this one, so photos have to be kept apart. */
        val images = HashMap<String, ByteArray>()
        val photos = object : SyncPhotos {
            override fun names() = images.keys.toSet()
            override fun read(name: String) = images[name]
            override suspend fun save(name: String, image: ByteArray) { images[name] = image }
        }
        lateinit var sync: Syncer
        val repo by lazy { NotesRepository(context) { db } }
        val notes get() = db.noteDao()
        init { context.deleteDatabase(file); open() }
        fun open() { db = NeatlyDatabase.room(context, key, file) }
        suspend fun reopen() { db.close(); open(); sync = Syncer.resume(RoomSyncStore(db, photos), DiskFolder(shared), "1.0")!! }
        fun close() { db.close(); context.deleteDatabase(file) }
        suspend fun only() = notes.getAll().single()
        suspend fun versions(id: Long) = db.versionDao().get(id)
    }

    private lateinit var a: Device
    private lateinit var b: Device

    @Before fun setUp() = runBlocking {
        System.loadLibrary("sqlcipher")
        shared.deleteRecursively(); shared.mkdirs()
        a = Device("a"); b = Device("b")
        a.sync = Syncer.turnOn(RoomSyncStore(a.db, a.photos), DiskFolder(shared), syncKey, keyJson, "Phone", "1.0"); a.sync.sync()
        b.sync = Syncer.turnOn(RoomSyncStore(b.db, b.photos), DiskFolder(shared), syncKey, keyJson, "Tablet", "1.0"); b.sync.sync()
        Unit
    }

    @After fun tearDown() { a.close(); b.close(); shared.deleteRecursively() }

    private suspend fun settle() { repeat(6) { if (a.sync.sync().written + b.sync.sync().written == 0) return }; throw AssertionError("never settles") }
    private fun Note.plain() = copy(id = 0, labelIds = emptyList(), changedAt = 0)

    @Test fun everythingAboutANoteArrives() = runBlocking {
        // Different row ids on each device.
        b.repo.saveLabel(Label(name = "Other")); b.repo.save(Note(title = "Already here"))
        val label = a.repo.saveLabel(Label(name = "Home", color = "mint", icon = "home"))
        val photo = SyncId.new() + ".img"
        val id = a.repo.save(Note(title = "Trip 😀", isChecklist = true, items = listOf(ChecklistItem("x", "Milk", true, 0, 86_400_000), ChecklistItem("y", "Oat", false, 1)), colorKey = "mint", labelIds = listOf(label),
            isPinned = true, pinOrder = 7, reminderAt = System.currentTimeMillis() + 9_000_000, images = listOf(photo, "old-name.img"), showLinkPreviews = false))
        settle()
        val mine = a.notes.get(id)!!
        val there = b.notes.bySyncId(mine.syncId)!!
        assertEquals(mine.plain().copy(images = listOf(photo)), there.plain())
        val home = b.db.labelDao().getAll().single { it.id == there.labelIds.single() }
        assertEquals(listOf("Home", "mint", "home"), listOf(home.name, home.color, home.icon))
        b.repo.saveLabel(home.copy(icon = "heart")); settle()
        assertEquals(listOf("Home", "mint", "heart"), a.db.labelDao().getAll().single { it.id == label }.let { listOf(it.name, it.color, it.icon) })
        assertEquals(listOf(photo, "old-name.img"), mine.images)

        b.repo.save(there.copy(title = "Changed there", images = emptyList()))
        a.reopen(); b.reopen(); settle()
        assertEquals("Changed there", a.notes.get(id)!!.title)
        assertEquals("a photo that can't sync stays", listOf("old-name.img"), a.notes.get(id)!!.images)
        assertEquals("Trip 😀", a.versions(id).single().title)
        assertEquals(0, a.sync.sync(everything = true).written)
    }

    @Test fun clashingTextIsKeptAndOutlivesOrdinaryVersions() = runBlocking {
        val id = a.repo.save(Note(title = "Plan", content = "start")); settle()
        val there = b.only()
        a.repo.save(a.only().copy(content = "from the phone")); Thread.sleep(5)
        b.repo.save(there.copy(content = "from the tablet"))
        a.sync.sync()
        assertEquals(listOf(there.syncId to "Phone"), b.sync.sync().conflicts)
        settle()
        assertEquals("from the tablet", a.notes.get(id)!!.content)
        assertEquals(listOf("from the phone" to "Phone"), b.versions(there.id).filter { it.isConflict }.map { it.content to it.writtenOn })
        repeat(40) { b.repo.addVersion(b.only().copy(content = "ordinary $it")) }
        assertEquals(25, b.versions(there.id).size)
        assertEquals(1, b.versions(there.id).count { it.isConflict })
        assertTrue(b.versions(there.id).any { it.content == "ordinary 39" })
    }

    @Test fun deletingAndPuttingBack() = runBlocking {
        a.repo.save(Note(title = "Note")); val label = a.repo.saveLabel(Label(name = "L")); settle()
        val note = a.only()
        a.repo.deleteForever(listOf(note)); a.repo.deleteLabel(a.db.labelDao().getAll().single { it.id == label }); settle()
        assertTrue(b.notes.getAll().isEmpty() && b.db.labelDao().getAll().isEmpty())
        assertEquals(2, b.notes.deletions().size)
        a.repo.restore(listOf(note)); settle()
        assertEquals("Note", b.only().title)
        assertEquals(note.syncId, b.only().syncId)
        assertEquals(1, b.notes.deletions().size)
    }

    @Test fun lockedNotesStayPrivateAndUnchanged() = runBlocking {
        a.repo.save(Note(title = "Diary")); settle()
        a.notes.update(listOf(a.only().copy(isLocked = true, sealed = "sealed", title = "")))
        val before = a.only()
        b.repo.save(b.only().copy(content = "more")); b.repo.deleteForever(emptyList()); settle()
        assertEquals(before, a.only())
        a.notes.save(Note(title = "", isLocked = true, sealed = "secret")); settle()
        assertEquals(1, b.notes.getAll().size)
        b.repo.deleteForever(listOf(b.only())); settle()
        assertEquals(2, a.notes.getAll().size)
    }

    @Test fun lockingRemovesItElsewhereAndUnlockingBringsItBack() = runBlocking {
        a.repo.save(Note(title = "Diary")); settle()
        val open = a.only()
        a.notes.update(listOf(open.copy(isLocked = true, sealed = "sealed", title = ""))); settle()
        assertTrue(b.notes.getAll().isEmpty())
        assertEquals("sealed", a.only().sealed)
        assertTrue(File(shared, "${a.sync.deviceId}/notes").listFiles().orEmpty().isEmpty())
        a.notes.update(listOf(a.only().copy(isLocked = false, sealed = null, title = "Diary 2"))); settle()
        assertEquals("Diary 2", b.only().title)
    }

    @Test fun photosAreStoredEncryptedAndLoadedAgainWhenTheyArrive() = runBlocking {
        val photos = ImageStore.forSync(context)
        val image = java.io.ByteArrayOutputStream().also { android.graphics.Bitmap.createBitmap(30, 20, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        assertTrue(SyncPhotos.isPhoto(image))
        val name = SyncId.new(); val before = ImageStore.model("$name.img")
        assertFalse(name in photos.names())
        photos.save(name, image)
        assertTrue(name in photos.names())
        assertTrue(photos.read(name).contentEquals(image))
        val file = ImageStore.file(context, "$name.img")
        assertFalse(file.readBytes().decodeToString().contains("PNG"))
        assertFalse("so whatever is showing it tries again", before == ImageStore.model("$name.img"))
        file.delete()
        assertNull(photos.read(name))
        Unit
    }

    /** Sync goes through the same lock as the app's own changes, with the note open. */
    private suspend fun syncWithEditors(during: () -> Unit = {}) {
        val store = RoomSyncStore(a.db, a.photos) { work -> NoteLocks.syncing(a.repo) { work(); withContext(Dispatchers.Main) { during() } } }
        Syncer.resume(store, DiskFolder(shared), "1.0")!!.sync()
    }

    @Test fun anOpenNoteShowsWhatSyncChangedAndKeepsWhatsBeingTyped() = runBlocking {
        val id = a.repo.save(Note(title = "Plan", content = "one", isChecklist = false)); settle()
        val editor = withContext(Dispatchers.Main) { EditorViewModel(a.repo, id, null) }
        withTimeout(5_000) { while (!editor.loaded.value) delay(20) }
        b.repo.save(b.only().copy(content = "two", colorKey = "mint")); b.sync.sync()
        syncWithEditors()
        assertEquals("two" to "mint", editor.note.value.let { it.content to it.colorKey })

        // Typed just before, and while it was syncing.
        withContext(Dispatchers.Main) { editor.setContent("two, and more") }
        b.repo.save(b.only().copy(title = "Plan B")); b.sync.sync()
        var typed = false
        syncWithEditors { if (!typed) { typed = true; editor.setContent("two, and more still") } }
        assertEquals("Plan B" to "two, and more still", editor.note.value.let { it.title to it.content })
        withContext(Dispatchers.Main) { editor.close() }
        assertEquals("Plan B" to "two, and more still", a.only().let { it.title to it.content })
        settle()
        assertEquals("Plan B" to "two, and more still", b.only().let { it.title to it.content })

        b.repo.deleteForever(listOf(b.only())); b.sync.sync()
        syncWithEditors()
        assertTrue(editor.gone.value)
        assertTrue(a.notes.getAll().isEmpty())
    }

    @Test fun aFailureChangesNothing() = runBlocking {
        repeat(3) { a.repo.save(Note(title = "Note $it")) }; settle()
        a.notes.getAll().forEach { a.repo.save(it.copy(title = it.title + "!")) }; a.repo.save(Note(title = "New")); a.sync.sync()
        val before = b.notes.getAll()
        b.db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail BEFORE INSERT ON sync_records WHEN NEW.kind = 'state' BEGIN SELECT RAISE(ABORT, 'disk full'); END")
        assertThrows(Exception::class.java) { runBlocking { b.sync.sync() } }
        assertEquals(before, b.notes.getAll())
        b.db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail")
        settle()
        assertEquals(a.notes.getAll().map { it.title }.sorted(), b.notes.getAll().map { it.title }.sorted())
    }

    /** Android can't read a row over 2 MB, so one that big would stop the app from opening. */
    @Test fun bigNotesAreSkippedAndBigRecordsStillLoad() = runBlocking {
        val big = List(9_000) { ChecklistItem(SyncId.new(), "An item with some words in it, number $it, é") }
        a.repo.save(Note(title = "Big list", isChecklist = true, items = big))
        a.sync.sync()
        val report = b.sync.sync()
        assertEquals(1, report.tooBig.size)
        assertTrue(b.notes.getAll().isEmpty())
        a.reopen()
        assertEquals(0, a.sync.sync().written)

        val dao = a.db.syncDao(); val text = buildString { while (length < 3_000_000) append("é12345678\n") }
        dao.put(SyncRecord("test", "x", text)); dao.put(SyncRecord("test", "y", "short"))
        assertEquals(mapOf("x" to text, "y" to "short"), dao.all("test").associate { it.id to it.data })
    }

    @Test fun oldTrashIsEmptiedOnceEveryDeviceAgrees() = runBlocking {
        a.repo.save(Note(title = "Old", isTrashed = true, trashedAt = System.currentTimeMillis() - 40L * 86_400_000))
        val gone = a.only().syncId
        assertTrue(gone in a.sync.sync().changedNotes)
        assertNull(a.notes.bySyncId(gone))
        settle()
        assertFalse(b.notes.getAll().any { it.syncId == gone })
    }

    /** Shows in the log how long the slow parts take. */
    @Test fun times() = runBlocking {
        fun <T> time(what: String, work: suspend () -> T): T { val at = System.nanoTime(); return runBlocking { work() }.also { android.util.Log.i("SyncTimes", "$what: ${(System.nanoTime() - at) / 1_000_000} ms") } }
        time("unlocking with the password") { SyncKey.unlock(keyJson, PASSWORD) }
        a.db.withTransaction { repeat(1_000) { a.notes.save(if (it % 3 == 0) Note(title = "List $it", isChecklist = true, items = List(20) { i -> ChecklistItem(text = "Item $i") }) else Note(title = "Note $it", content = "Some words. ".repeat(60))) } }
        time("sending 1,000 notes") { a.sync.sync() }
        time("receiving them") { b.sync.sync() }
        time("nothing new") { a.sync.sync() }
        a.repo.save(a.notes.getAll().first().copy(title = "Changed"))
        time("sending one note") { a.sync.sync() }
        time("receiving it") { b.sync.sync() }
        time("starting again") { a.reopen() }
        assertEquals(1_000, b.notes.getAll().size)
    }

    private companion object {
        const val PASSWORD = "a sample password"
        val syncKey = SyncKey.new()
        val keyJson by lazy { syncKey.lock(PASSWORD) }
    }
}
