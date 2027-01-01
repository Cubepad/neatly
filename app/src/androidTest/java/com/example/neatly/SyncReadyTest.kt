package com.example.neatly

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.neatly.data.ChecklistItem
import com.example.neatly.data.Deletion
import com.example.neatly.data.Label
import com.example.neatly.data.NeatlyDatabase
import com.example.neatly.data.Note
import com.example.neatly.data.NotesRepository
import com.example.neatly.data.SyncId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Uses its own encrypted database file, never the app's. */
@RunWith(AndroidJUnit4::class)
class SyncReadyTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "sync-ready-test.db"
    /** A ready-made key, which skips the slow password stretching each time the file opens. */
    private val key = "x'" + "5a".repeat(32) + "'"
    private lateinit var db: NeatlyDatabase
    private val repo by lazy { NotesRepository(context) { db } }
    private val notes get() = db.noteDao()

    @Before fun setUp() {
        System.loadLibrary("sqlcipher")
        context.deleteDatabase(name)
        db = NeatlyDatabase.room(context, key, name)
    }

    @After fun tearDown() {
        db.close()
        context.deleteDatabase(name)
    }

    private fun valid(id: String) = id.isNotEmpty() && SyncId.clean(id) == id
    private suspend fun row(id: Long) = notes.get(id)!!

    // ---- Upgrade --------------------------------------------------------------------------

    /** The version 6 tables exactly as Room created them. */
    private val version6 = listOf(
        "CREATE TABLE `notes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `content` TEXT NOT NULL, `isChecklist` INTEGER NOT NULL, `items` TEXT NOT NULL, `colorKey` TEXT NOT NULL, `labelIds` TEXT NOT NULL, `isPinned` INTEGER NOT NULL, `isArchived` INTEGER NOT NULL, `isTrashed` INTEGER NOT NULL, `trashedAt` INTEGER, `reminderAt` INTEGER, `reminderRepeat` TEXT NOT NULL DEFAULT 'none', `images` TEXT NOT NULL DEFAULT '', `showLinkPreviews` INTEGER NOT NULL DEFAULT 1, `isLocked` INTEGER NOT NULL DEFAULT 0, `sealed` TEXT, `pinOrder` INTEGER NOT NULL DEFAULT 0, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
        "CREATE TABLE `labels` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        "CREATE TABLE `link_previews` (`url` TEXT NOT NULL, `title` TEXT, `description` TEXT, `imageUrl` TEXT, `siteName` TEXT, `fetchedAt` INTEGER NOT NULL, `failed` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`url`))",
        "CREATE TABLE `note_versions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `noteId` INTEGER NOT NULL, `title` TEXT NOT NULL, `content` TEXT NOT NULL, `items` TEXT NOT NULL, `isChecklist` INTEGER NOT NULL, `savedAt` INTEGER NOT NULL)",
        "CREATE INDEX `index_note_versions_noteId` ON `note_versions` (`noteId`)",
    )

    @Test fun upgradeKeepsEverythingAndAddsIds() = runBlocking {
        db.close()
        context.deleteDatabase(name)
        val count = 1_000
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).path, key, null, null).use { old ->
            version6.forEach { old.execSQL(it) }
            old.beginTransaction()
            for (i in 1..count) old.execSQL(
                "INSERT INTO notes VALUES (?,?,?,?,?,'mint','1,2',1,0,?,?,?,'weekly','a.img|b.img',0,?,?,?,?,?)",
                arrayOf<Any?>(i, "Title 😀 $i", "**Body** $i\nline", i % 2, "[{\"id\":\"x\",\"text\":\"t\",\"checked\":true}]", i % 3 / 2, i.toLong().takeIf { i % 3 == 2 }, 5_000L + i, i % 5 / 4, "sealed-$i", 7L, 1_000L + i, 2_000L + i),
            )
            old.execSQL("INSERT INTO labels VALUES (1, 'Work', 11), (2, 'Home', 12)")
            old.execSQL("INSERT INTO note_versions VALUES (1, 4, 'old', 'older', '[]', 0, 9)")
            old.setTransactionSuccessful(); old.endTransaction()
            old.version = 6
        }
        db = NeatlyDatabase.room(context, key, name) // Room itself checks the upgraded tables' structure.
        val all = notes.getAll()
        assertEquals(count, all.size)
        assertEquals(count, all.map { it.syncId }.toSet().size)
        assertTrue(all.all { valid(it.syncId) })
        all.forEach { n ->
            val i = n.id
            val expected = Note(
                id = i, title = "Title 😀 $i", content = "**Body** $i\nline", isChecklist = i % 2 == 1L, items = listOf(ChecklistItem("x", "t", true)),
                colorKey = "mint", labelIds = listOf(1, 2), isPinned = true, isTrashed = i % 3 == 2L, trashedAt = i.takeIf { i % 3 == 2L }, reminderAt = 5_000 + i,
                reminderRepeat = "weekly", images = listOf("a.img", "b.img"), showLinkPreviews = false, isLocked = i % 5 == 4L, sealed = "sealed-$i", pinOrder = 7,
                createdAt = 1_000 + i, updatedAt = 2_000 + i, syncId = n.syncId, changedAt = 2_000 + i,
            )
            assertEquals(expected, n)
        }
        val labels = db.labelDao().getAll()
        assertEquals(listOf("Work", "Home"), labels.sortedBy { it.id }.map { it.name })
        assertTrue(labels.all { valid(it.syncId) && it.color == null && it.icon == null })
        assertEquals("older", db.versionDao().observe(4).first().single().content)
        assertTrue(notes.deletions().isEmpty())
    }

    // ---- Ids ------------------------------------------------------------------------------

    @Test fun editsKeepTheIdAndCopiesGetTheirOwn() = runBlocking {
        val id = repo.save(Note(title = "One"))
        val first = row(id)
        assertTrue(valid(first.syncId))

        // The editor saves from memory, without ever learning the note's syncId.
        repo.save(Note(id = id, title = "Edited"))
        assertEquals(first.syncId, row(id).syncId)
        assertTrue(row(id).changedAt > first.changedAt)

        val copy = repo.save(row(id).copy(id = 0, title = "Copy"))
        assertNotEquals(first.syncId, row(copy).syncId)

        val before = row(id)
        repo.update(listOf(before.copy(isPinned = true, syncId = "", changedAt = 0)))
        assertEquals(first.syncId, row(id).syncId)
        assertTrue("pinning counts as a change", row(id).changedAt > before.changedAt)
        assertEquals("but not as an edit", before.updatedAt, row(id).updatedAt)
    }

    // ---- Deletions ------------------------------------------------------------------------

    @Test fun everyWayOfDeletingIsRecorded() = runBlocking {
        val kept = repo.save(Note(title = "Kept"))
        val forever = row(repo.save(Note(title = "Forever")))
        val trashed = row(repo.save(Note(title = "Trashed", isTrashed = true, trashedAt = System.currentTimeMillis())))
        val expired = row(repo.save(Note(title = "Expired", isTrashed = true, trashedAt = 1)))

        repo.purgeOldTrash()
        assertEquals(setOf(expired.syncId), notes.deletions().map { it.syncId }.toSet())
        repo.deleteForever(listOf(forever))
        repo.emptyTrash()
        assertEquals(setOf(expired.syncId, forever.syncId, trashed.syncId), notes.deletions().map { it.syncId }.toSet())
        assertEquals(listOf(kept), notes.getAll().map { it.id })
        assertTrue(notes.deletions().single { it.syncId == forever.syncId }.deletedAt > forever.changedAt)
    }

    @Test fun deletingALabelIsRecordedAndUntagsNotes() = runBlocking {
        val label = Label(name = "Work").let { it.copy(id = repo.saveLabel(it)) }
        val stored = db.labelDao().getAll().single()
        repo.saveLabel(label.copy(name = "Job"))
        assertEquals(stored.syncId, db.labelDao().getAll().single().syncId)
        val note = repo.save(Note(title = "Tagged", labelIds = listOf(label.id)))
        val before = row(note)
        repo.deleteLabel(label)
        assertEquals(listOf(stored.syncId to Deletion.LABEL), notes.deletions().map { it.syncId to it.kind })
        assertTrue(row(note).labelIds.isEmpty())
        assertTrue(row(note).changedAt > before.changedAt)
    }

    @Test fun undoBringsANoteBackAndLateUpdatesDoNot() = runBlocking {
        val note = row(repo.save(Note(title = "Back")))
        repo.deleteForever(listOf(note))
        val deletedAt = notes.deletions().single().deletedAt
        repo.update(listOf(note.copy(isPinned = true)))
        assertNull("an update must not revive a deleted note", notes.get(note.id))
        assertEquals(1, notes.deletions().size)

        repo.restore(listOf(note))
        assertEquals(note.syncId, row(note.id).syncId)
        assertTrue(row(note.id).changedAt > deletedAt)
        assertTrue(notes.deletions().isEmpty())

        repo.update(listOf(note.copy(isTrashed = true)))
        repo.restore(listOf(note)) // undo when the note is still there
        assertEquals(false, row(note.id).isTrashed)
        assertEquals(1, notes.getAll().size)
    }

    // ---- Backups --------------------------------------------------------------------------

    private suspend fun backup() = JSONObject(repo.backupJson().first)
    private fun JSONObject.note(i: Int) = getJSONArray("notes").getJSONObject(i)

    @Test fun restoringUpdatesEditedNotesInsteadOfDuplicating() = runBlocking {
        val id = repo.save(Note(title = "Trip", content = "Old", images = listOf("photo.img"), showLinkPreviews = false))
        val original = row(id)
        val file = backup()
        assertEquals(original.syncId, file.note(0).getString("syncId"))
        assertEquals("nothing new", 0, repo.importJson(file.toString()))

        file.note(0).put("content", "Edited on the computer").put("updatedAt", original.updatedAt + 1_000)
        assertEquals(1, repo.importJson(file.toString()))
        val now = notes.getAll().single()
        assertEquals("Edited on the computer", now.content)
        assertEquals(original.syncId, now.syncId)
        assertEquals("photos aren't in backups, so they must survive", listOf("photo.img"), now.images)
        assertEquals(false, now.showLinkPreviews)
        assertEquals("the replaced text is in the history", "Old", db.versionDao().observe(id).first().single().content)
        assertEquals(0, repo.importJson(file.toString()))
    }

    @Test fun restoringAnOlderBackupNeverOverwritesNewerText() = runBlocking {
        val id = repo.save(Note(title = "Trip", content = "Old", updatedAt = 1_000))
        val file = backup().toString()
        repo.save(row(id).copy(content = "New", updatedAt = 2_000))
        assertEquals(1, repo.importJson(file))
        assertEquals("New", row(id).content)
        assertEquals(setOf("New", "Old"), notes.getAll().map { it.content }.toSet())
        assertEquals(2, notes.getAll().map { it.syncId }.toSet().size)
    }

    @Test fun lockedNotesAreNeverOverwritten() = runBlocking {
        val id = repo.save(Note(title = "Secret", content = "Plain", updatedAt = 1_000))
        val file = backup().apply { note(0).put("content", "Changed").put("updatedAt", 9_000) }
        notes.update(listOf(row(id).copy(isLocked = true, sealed = "sealed", title = "", content = "")))
        repo.importJson(file.toString())
        assertEquals("sealed", row(id).sealed)
        assertEquals(2, notes.getAll().size)
    }

    @Test fun restoringADeletedNoteKeepsItsIdAndClearsTheRecord() = runBlocking {
        val label = repo.saveLabel(Label(name = "Work"))
        val note = row(repo.save(Note(title = "Gone", labelIds = listOf(label))))
        val labelId = db.labelDao().getAll().single()
        val file = backup().toString()
        repo.deleteForever(listOf(note)); repo.deleteLabel(labelId)
        assertEquals(2, notes.deletions().size)
        assertEquals(1, repo.importJson(file))
        assertEquals(note.syncId, notes.getAll().single().syncId)
        assertEquals(labelId.syncId, db.labelDao().getAll().single().syncId)
        assertEquals(listOf(db.labelDao().getAll().single().id), notes.getAll().single().labelIds)
        assertTrue(notes.deletions().isEmpty())
    }

    @Test fun oldAndHostileBackupsGetSafeIds() = runBlocking {
        repo.save(Note(title = "A", content = "1")); repo.save(Note(title = "B", content = "2")); repo.save(Note(title = "C", content = "3"))
        val file = backup()
        val shared = file.note(1).getString("syncId")
        file.note(0).remove("syncId") // made by a version without ids
        file.note(2).put("syncId", "../../evil")
        file.getJSONArray("notes").put(JSONObject(file.note(1).toString()).put("title", "Same id twice"))
        repo.deleteForever(notes.getAll())
        assertEquals(4, repo.importJson(file.toString()))
        val ids = notes.getAll().map { it.syncId }
        assertEquals(4, ids.toSet().size)
        assertTrue(ids.all(::valid))
        assertTrue(shared in ids)
        assertEquals("old backups still restore once", 0, repo.importJson(file.toString()))
    }
}
