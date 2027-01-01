package com.example.neatly

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import androidx.glance.GlanceId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.neatly.data.ChecklistItem
import com.example.neatly.data.ImageStore
import com.example.neatly.data.Note
import com.example.neatly.data.withTick
import com.example.neatly.data.NoteLocks
import com.example.neatly.data.ReminderRepeat
import com.example.neatly.reminders.ReminderReceiver
import com.example.neatly.reminders.ReminderScheduler
import com.example.neatly.security.Crypto
import com.example.neatly.security.Vault
import com.example.neatly.ui.NeatlyViewModel
import com.example.neatly.ui.editor.EditorViewModel
import com.example.neatly.widget.ToggleItemAction
import com.example.neatly.widget.toggleParams
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Every note's photos must stay readable whatever happens to other notes. */
@RunWith(AndroidJUnit4::class)
class NotePhotosTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val vm by lazy { NeatlyViewModel(app) }
    private val repo get() = vm.repository
    private var ownVault = false

    /** Stands in for the key behind the fingerprint prompt, which a test can't answer. */
    private val wrap = SecretKeySpec(ByteArray(32) { 7 }, "AES")

    @Before fun setUp() {
        // Never touch a vault someone actually uses.
        assumeFalse("This device already has locked notes set up", Vault.isSetUp(app))
        ownVault = true
        openVault()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { vm }
    }

    @After fun tearDown() = runBlocking {
        if (!ownVault) return@runBlocking
        val made = repo.allNotes.first().filter { it.id in created || it.createdAt in stamps }
        repo.deleteForever(made)
        made.flatMap { it.images }.forEach { ImageStore.file(app, it).delete() }
        Vault.lock()
        Crypto.securePrefs(app).edit().remove("vault_wrapped").remove("vault_iv").commit()
        Unit
    }

    private fun openVault() {
        val iv = Crypto.securePrefs(app).getString("vault_iv", null)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (iv == null) cipher.init(Cipher.ENCRYPT_MODE, wrap)
        else cipher.init(Cipher.DECRYPT_MODE, wrap, GCMParameterSpec(128, Crypto.unb64(iv)))
        Vault.completeAuth(app, cipher)
    }

    private val created = mutableSetOf<Long>()
    private val started = System.currentTimeMillis()
    private val stamps get() = started..Long.MAX_VALUE

    private suspend fun photo(color: Int, vault: Boolean = false): String {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ImageStore.importBitmap(app, bitmap, vault)!!
    }

    private suspend fun note(title: String, vararg images: String, locked: Boolean = false): Note {
        val id = repo.save(Note(title = title, images = images.toList(), isLocked = locked))
        created += id
        return repo.get(id)!!
    }

    /** Runs an action and waits for the message that says it's done. */
    private suspend fun doing(action: NeatlyViewModel.() -> Unit): String = withTimeout(15_000) {
        val message = async(Dispatchers.Main, CoroutineStart.UNDISPATCHED) { vm.messages.first() }
        withContext(Dispatchers.Main) { vm.action() }
        message.await().text
    }

    private suspend fun titled(title: String) = repo.allNotes.first().single { it.title == title && it.id != 0L }.also { created += it.id }

    private fun isVault(name: String) = ImageStore.file(app, name).readBytes().copyOf(4).contentEquals("NTV1".toByteArray())

    /** Checks a note's photos show the right pictures, with locked notes closed. */
    private fun assertReadableWhileClosed(note: Note, vararg expected: ByteArray) {
        Vault.lock()
        try {
            assertEquals(expected.size, note.images.size)
            note.images.zip(expected).forEach { (name, bytes) -> assertArrayEquals(bytes, ImageStore.read(app, name)) }
        } finally { openVault() }
    }

    private fun assertLockedAway(note: Note, vararg expected: ByteArray) {
        assertTrue(note.isLocked)
        assertEquals(expected.size, note.images.size)
        note.images.zip(expected).forEach { (name, bytes) ->
            assertTrue("$name should use the vault key", isVault(name))
            assertArrayEquals(bytes, ImageStore.read(app, name))
        }
    }

    @Test fun lockingADuplicateLeavesTheOriginalReadable() = runBlocking {
        val red = photo(Color.RED); val bytes = ImageStore.read(app, red)
        val original = note("Trip", red)
        doing { duplicate(listOf(original)) }
        doing { lockNotes(listOf(runBlocking { titled("Trip (copy)") })) }
        assertReadableWhileClosed(repo.get(original.id)!!, bytes)
    }

    @Test fun lockingACombinedNoteLeavesTheOriginalsReadable() = runBlocking {
        val red = photo(Color.RED); val blue = photo(Color.BLUE)
        val bytes = listOf(red, blue).map { ImageStore.read(app, it) }
        val a = note("First", red); val b = note("Second", blue)
        doing { merge(listOf(a, b)) }
        val merged = repo.allNotes.first().single { it.images.size == 2 }
        doing { lockNotes(listOf(merged)) }
        assertReadableWhileClosed(repo.get(a.id)!!, bytes[0])
        assertReadableWhileClosed(repo.get(b.id)!!, bytes[1])
    }

    @Test fun unlockingOneOfTwoLockedNotesThatShareAPhotoKeepsTheOtherLockedAway() = runBlocking {
        val red = photo(Color.RED, vault = true); val bytes = ImageStore.read(app, red)
        val a = note("A", red, locked = true); val b = note("B", red, locked = true)
        doing { unlockNotes(listOf(a)) }
        assertLockedAway(repo.get(b.id)!!, bytes)
        assertReadableWhileClosed(repo.get(a.id)!!, bytes)
    }

    // ---- Copying a photo ----------------------------------------------------------------------

    @Test fun aCopyKeepsItsKindOfNameAndEncryption() = runBlocking {
        val sketch = photo(Color.RED); val locked = photo(Color.BLUE, vault = true)
        val camera = "cam-" + sketch.removePrefix("sk-"); val picked = sketch.removePrefix("sk-")
        for (name in listOf(camera, picked)) ImageStore.file(app, sketch).copyTo(ImageStore.file(app, name))
        val red = ImageStore.read(app, sketch); val blue = ImageStore.read(app, locked)
        val made = mutableListOf(sketch, locked, camera, picked)
        try {
            Vault.lock() // copying never needs the vault key
            for ((name, prefix) in listOf(sketch to "sk-", locked to "sk-", camera to "cam-", picked to "")) {
                val copy = ImageStore.copy(app, name)!!.also { made += it }
                assertNotEquals(name, copy)
                assertTrue(copy, Regex("$prefix[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.img").matches(copy))
                assertEquals(isVault(name), isVault(copy))
            }
            openVault()
            assertArrayEquals(red, ImageStore.read(app, made[4]))
            assertArrayEquals(blue, ImageStore.read(app, made[5]))
        } finally { made.forEach { ImageStore.file(app, it).delete() } }
    }

    @Test fun aPhotoFromBeforeEncryptionIsCopiedEncrypted() = runBlocking {
        val name = "old-test.img"
        ImageStore.file(app, name).writeBytes(ByteArray(64) { it.toByte() })
        val copy = ImageStore.copy(app, name)!!
        try {
            assertEquals("NTA2", String(ImageStore.file(app, copy).readBytes().copyOf(4)))
            assertArrayEquals(ImageStore.read(app, name), ImageStore.read(app, copy))
        } finally { listOf(name, copy).forEach { ImageStore.file(app, it).delete() } }
    }

    @Test fun aMissingOrEmptyPhotoGivesNoCopyAndLeavesNoFile() = runBlocking {
        val before = ImageStore.dir(app).list()!!.toSet()
        assertNull(ImageStore.copy(app, "gone.img"))
        val empty = ImageStore.file(app, "empty-test.img").apply { createNewFile() }
        try { assertNull(ImageStore.copy(app, empty.name)) } finally { empty.delete() }
        assertEquals(before, ImageStore.dir(app).list()!!.toSet())
    }

    /** Tidying up runs shortly after the app opens, when photos may already be being added or locked. */
    @Test fun tidyingUpLeavesPhotosBeingWrittenAlone() = runBlocking {
        val made = mutableListOf<String?>()
        val tidying = launch(Dispatchers.IO) { while (isActive) ImageStore.cleanup(app, emptySet()) }
        try {
            repeat(60) { made += ImageStore.importBitmap(app, Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)) }
            assertEquals("photos lost", 0, made.count { it == null })
            assertTrue(ImageStore.moveTo(app, made.filterNotNull(), vault = true))
        } finally {
            tidying.cancelAndJoin()
            made.filterNotNull().forEach { ImageStore.file(app, it).delete() }
        }
    }

    @Test fun tidyingUpRemovesOldUnfinishedPhotos() = runBlocking {
        val old = ImageStore.file(app, "old-test.img.tmp").apply { writeText("x"); setLastModified(System.currentTimeMillis() - 2 * 3_600_000L) }
        ImageStore.cleanup(app, emptySet())
        assertFalse(old.exists())
    }

    // ---- Duplicating and combining ------------------------------------------------------------

    @Test fun aDuplicateHasItsOwnPhotosInTheSameOrder() = runBlocking {
        val names = listOf(photo(Color.RED), photo(Color.GREEN), photo(Color.BLUE))
        val bytes = names.map { ImageStore.read(app, it) }.toTypedArray()
        val original = note("Trip", *names.toTypedArray())
        assertEquals("Note duplicated", doing { duplicate(listOf(original)) })
        val copy = titled("Trip (copy)")
        assertTrue(copy.images.none { it in names })
        assertReadableWhileClosed(copy, *bytes)
        assertReadableWhileClosed(repo.get(original.id)!!, *bytes)
    }

    @Test fun aDuplicateOfALockedNoteIsLockedAwayToo() = runBlocking {
        val red = photo(Color.RED, vault = true); val bytes = ImageStore.read(app, red)
        val original = note("Secret", red, locked = true)
        doing { duplicate(listOf(original)) }
        val copy = repo.allNotes.first().map { repo.reveal(it) }.single { it.title == "Secret (copy)" }
        assertFalse(red in copy.images)
        assertLockedAway(copy, bytes)
    }

    @Test fun duplicatingAnOpenLockedNoteAfterItClosesChangesNothing() = runBlocking {
        val red = photo(Color.RED, vault = true)
        val original = note("Secret", red, locked = true)
        val files = ImageStore.dir(app).list()!!.toSet(); val count = repo.allNotes.first().size
        Vault.lock()
        assertEquals("Unlock your locked notes first", doing { duplicate(listOf(original)) })
        assertEquals(count, repo.allNotes.first().size)
        assertEquals(files, ImageStore.dir(app).list()!!.toSet())
        openVault()
    }

    @Test fun aDuplicateLeavesOutAPhotoThatCannotBeCopied() = runBlocking {
        val red = photo(Color.RED); val blue = photo(Color.BLUE)
        val bytes = listOf(red, blue).map { ImageStore.read(app, it) }
        val original = note("Trip", red, "gone.img", blue)
        assertEquals("Note duplicated, but 1 photo couldn't be copied", doing { duplicate(listOf(original)) })
        assertReadableWhileClosed(titled("Trip (copy)"), bytes[0], bytes[1])
        assertEquals(listOf(red, "gone.img", blue), repo.get(original.id)!!.images)
    }

    @Test fun aCombinedNoteHasItsOwnPhotosInOrder() = runBlocking {
        val names = listOf(photo(Color.RED), photo(Color.GREEN), photo(Color.BLUE))
        val bytes = names.map { ImageStore.read(app, it) }
        val a = note("First", names[0], names[1]); val b = note("Second", names[2], names[0])
        val before = repo.allNotes.first().map { it.id }
        assertEquals("2 notes merged", doing { merge(listOf(b, a)) })
        val merged = repo.allNotes.first().single { it.id !in before }
        assertEquals(3, merged.images.size)
        assertTrue(merged.images.none { it in names })
        assertReadableWhileClosed(merged, *bytes.toTypedArray())
    }

    @Test fun combiningSaysWhenAPhotoCannotBeCopied() = runBlocking {
        val red = photo(Color.RED); val bytes = ImageStore.read(app, red)
        val a = note("First", "gone.img", "lost.img"); val b = note("Second", red)
        assertEquals(
            "2 notes merged, but 2 photos couldn't be copied. The originals are in the trash.",
            doing { merge(listOf(a, b)) },
        )
        assertReadableWhileClosed(repo.allNotes.first().single { it.title == "First" && it.id != a.id }, bytes)
    }

    // ---- Notes that already share a photo -----------------------------------------------------

    @Test fun lockingOneOfTwoNotesThatShareAPhotoLeavesTheOtherReadable() = runBlocking {
        val red = photo(Color.RED); val blue = photo(Color.BLUE)
        val bytes = listOf(red, blue).map { ImageStore.read(app, it) }.toTypedArray()
        val a = note("A", red, blue); val b = note("B", red)
        doing { lockNotes(listOf(a)) }
        val locked = repo.get(a.id)!!
        assertLockedAway(locked, *bytes)
        assertEquals("only the shared photo is copied", blue, locked.images[1])
        assertEquals(listOf(red), repo.get(b.id)!!.images)
        assertReadableWhileClosed(repo.get(b.id)!!, bytes[0])
    }

    @Test fun lockingThenUnlockingBothNotesThatShareAPhotoSplitsThem() = runBlocking {
        val red = photo(Color.RED); val bytes = ImageStore.read(app, red)
        val a = note("A", red); val b = note("B", red)
        doing { lockNotes(listOf(a, b)) }
        val locked = listOf(a, b).map { repo.get(it.id)!! }
        locked.forEach { assertLockedAway(it, bytes) }
        assertNotEquals(locked[0].images, locked[1].images)
        doing { unlockNotes(locked) }
        locked.forEach { assertReadableWhileClosed(repo.get(it.id)!!, bytes) }
    }

    /** What the old bug left behind: an unlocked note whose photo is encrypted with the vault key. */
    @Test fun unlockingRepairsANoteThatAnEarlierVersionBroke() = runBlocking {
        val red = photo(Color.RED, vault = true); val bytes = ImageStore.read(app, red)
        val broken = note("A", red); val locked = note("B", red, locked = true)
        doing { unlockNotes(listOf(locked)) }
        assertReadableWhileClosed(repo.get(broken.id)!!, bytes)
        assertReadableWhileClosed(repo.get(locked.id)!!, bytes)
    }

    @Test fun aNoteStaysUnlockedIfItsSharedPhotoCannotBeCopied() = runBlocking {
        val bad = "bad-test.img"
        ImageStore.file(app, bad).writeBytes("NTA2".toByteArray() + ByteArray(64))
        val a = note("A", bad); note("B", bad)
        val files = ImageStore.dir(app).list()!!.toSet()
        assertEquals("1 note couldn't be locked, because a photo couldn't be copied", doing { lockNotes(listOf(a)) })
        assertEquals(a, repo.get(a.id))
        assertEquals(files, ImageStore.dir(app).list()!!.toSet())
    }

    // ---- Locking from the editor --------------------------------------------------------------

    private suspend fun editor(note: Note) = withContext(Dispatchers.Main) { EditorViewModel(repo, note.id, null) }
        .also { vm -> withTimeout(5_000) { vm.loaded.first { it } } }

    private suspend fun EditorViewModel.lock(locked: Boolean) = withContext(Dispatchers.Main) { setLocked(app, locked) }

    @Test fun lockingInTheEditorLeavesOtherNotesReadable() = runBlocking {
        val red = photo(Color.RED); val bytes = ImageStore.read(app, red)
        val a = note("A", red); val b = note("B", red)
        val editor = editor(a)
        assertTrue(editor.lock(true))
        assertLockedAway(repo.get(a.id)!!, bytes) // saved already, not after a pause
        assertReadableWhileClosed(repo.get(b.id)!!, bytes)
        assertTrue(editor.lock(false))
        assertReadableWhileClosed(repo.get(a.id)!!, bytes)
        assertReadableWhileClosed(repo.get(b.id)!!, bytes)
    }

    @Test fun undoingInTheEditorAfterLockingKeepsPhotosLockedAway() = runBlocking {
        val red = photo(Color.RED); val blue = photo(Color.BLUE)
        val bytes = listOf(red, blue).map { ImageStore.read(app, it) }.toTypedArray()
        val a = note("A", red, blue); note("B", red)
        val editor = editor(a)
        withContext(Dispatchers.Main) { editor.removeImage(red) }
        assertTrue(editor.lock(true))
        withContext(Dispatchers.Main) { editor.undo(); editor.flush() }
        assertLockedAway(repo.get(a.id)!!, *bytes)
    }

    @Test fun aClosedLockedNoteIsNotEmptiedByRemovingItsLock() = runBlocking {
        val red = photo(Color.RED, vault = true); val bytes = ImageStore.read(app, red)
        val a = note("Secret", red, locked = true)
        Vault.lock()
        val editor = editor(a)
        assertFalse(editor.lock(false))
        openVault()
        assertEquals("Secret", repo.get(a.id)!!.title)
        assertTrue(editor.lock(false))
        assertEquals("Secret", repo.get(a.id)!!.title)
        assertReadableWhileClosed(repo.get(a.id)!!, bytes)
    }

    // ---- Locking from the list while the note is open beside it -------------------------------

    private suspend fun EditorViewModel.type(edit: EditorViewModel.() -> Unit) = withContext(Dispatchers.Main) { edit() }
    private suspend fun EditorViewModel.save() = withContext(Dispatchers.Main) { flush() }

    /** What's really in the database, before [repo] opens a locked note. */
    private suspend fun stored(id: Long) = repo.allNotes.first().single { it.id == id }

    @Test fun typingAfterLockingFromTheListKeepsTheNoteLocked() = runBlocking {
        val red = photo(Color.RED); val bytes = ImageStore.read(app, red)
        val a = note("A", red)
        val editor = editor(a)
        doing { lockNotes(listOf(a)) }
        assertTrue(editor.note.value.isLocked)
        editor.type { setContent("after") }
        withTimeout(5_000) { editor.saved.first { it } } // saved by itself, after a pause
        val now = repo.get(a.id)!!
        assertEquals("after", now.content)
        assertLockedAway(now, bytes)
        assertEquals("", stored(a.id).content)
        assertTrue(stored(a.id).isSealedShut)
    }

    @Test fun typingAfterUnlockingFromTheListKeepsTheNoteUnlocked() = runBlocking {
        val red = photo(Color.RED, vault = true); val bytes = ImageStore.read(app, red)
        val a = note("A", red, locked = true)
        val editor = editor(a)
        doing { unlockNotes(listOf(a)) }
        assertFalse(editor.note.value.isLocked)
        editor.type { setContent("after") }
        editor.save()
        val now = stored(a.id)
        assertFalse(now.isLocked)
        assertEquals("after", now.content)
        assertReadableWhileClosed(now, bytes)
    }

    @Test fun textStillWaitingToBeSavedIsKeptWhenTheListLocksOrUnlocks() = runBlocking {
        val red = photo(Color.RED); val bytes = ImageStore.read(app, red)
        val a = note("A", red)
        val editor = editor(a)
        editor.type { setContent("before the lock") }
        doing { lockNotes(listOf(a)) }
        assertEquals("before the lock", repo.get(a.id)!!.content)
        assertEquals("before the lock", editor.note.value.content)
        assertLockedAway(repo.get(a.id)!!, bytes)
        editor.type { setContent("before the unlock") }
        doing { unlockNotes(listOf(a)) }
        assertEquals("before the unlock", stored(a.id).content)
        editor.save()
        assertEquals("before the unlock", stored(a.id).content)
        assertReadableWhileClosed(stored(a.id), bytes)
    }

    @Test fun textTypedWhileTheListIsLockingIsKept() = runBlocking {
        val names = List(4) { photo(Color.RED) }; val bytes = names.map { ImageStore.read(app, it) }.toTypedArray()
        val a = note("A", *names.toTypedArray())
        val editor = editor(a)
        doing {
            lockNotes(listOf(a)) // still busy with the photos when this returns
            editor.setContent("typed meanwhile")
        }
        editor.save()
        assertEquals("typed meanwhile", repo.get(a.id)!!.content)
        assertLockedAway(repo.get(a.id)!!, *bytes)
    }

    /** The list can be a moment behind, so the copy of the note it hands over may be old. */
    @Test fun lockingFromTheListKeepsTextTheListHasNotSeenYet() = runBlocking {
        val a = note("A")
        val editor = editor(a)
        editor.type { setContent("saved") }
        editor.save()
        doing { lockNotes(listOf(a)) }
        assertEquals("saved", repo.get(a.id)!!.content)
        assertTrue(stored(a.id).isSealedShut)
    }

    @Test fun anOpenEditorUsesTheNewNamesOfSharedPhotos() = runBlocking {
        val red = photo(Color.RED); val blue = photo(Color.BLUE)
        val bytes = listOf(red, blue).map { ImageStore.read(app, it) }.toTypedArray()
        val a = note("A", red, blue); val b = note("B", red)
        val editor = editor(a)
        editor.type { setTitle("A1"); removeImage(red) }
        doing { lockNotes(listOf(a)) }
        editor.type { undo() }
        editor.save()
        val locked = repo.get(a.id)!!
        assertFalse(red in locked.images)
        assertLockedAway(locked, *bytes)
        assertEquals(listOf(red), repo.get(b.id)!!.images)
        assertReadableWhileClosed(repo.get(b.id)!!, bytes[0])
        editor.type { redo() }
        editor.save()
        assertLockedAway(repo.get(a.id)!!, bytes[1])
        doing { unlockNotes(listOf(locked)) }
        editor.type { undo() }
        editor.save()
        assertReadableWhileClosed(stored(a.id), *bytes)
        assertReadableWhileClosed(repo.get(b.id)!!, bytes[0])
    }

    @Test fun aPhotoNotYetSavedIsLockedAwayToo() = runBlocking {
        val red = photo(Color.RED); val blue = photo(Color.BLUE)
        val bytes = listOf(red, blue).map { ImageStore.read(app, it) }.toTypedArray()
        val a = note("A", red)
        val editor = editor(a)
        editor.type { addImages(listOf(blue)) }
        doing { lockNotes(listOf(a)) }
        editor.save()
        assertLockedAway(repo.get(a.id)!!, *bytes)
    }

    @Test fun aPhotoImportedWhileTheListIsLockingIsLockedAwayToo() = runBlocking {
        val red = photo(Color.RED); val blue = photo(Color.BLUE) // blue was imported before the lock
        val bytes = listOf(red, blue).map { ImageStore.read(app, it) }.toTypedArray()
        val a = note("A", red)
        val editor = editor(a)
        doing { lockNotes(listOf(a)) }
        withContext(Dispatchers.Main) { editor.addPhotos(app, listOf(blue)) }
        editor.save()
        assertLockedAway(repo.get(a.id)!!, *bytes)
    }

    @Test fun aNoteIsNotLockedOnceTheVaultHasClosed() = runBlocking {
        val red = photo(Color.RED); val bytes = ImageStore.read(app, red)
        val a = note("A", red)
        val editor = editor(a)
        Vault.lock()
        assertFalse(editor.lock(true))
        assertFalse(editor.note.value.isLocked)
        assertEquals(a, repo.get(a.id))
        assertReadableWhileClosed(a, bytes)
    }

    @Test fun lockingInTheEditorKeepsTextStillWaitingToBeSaved() = runBlocking {
        val red = photo(Color.RED); val bytes = ImageStore.read(app, red)
        val a = note("A", red)
        val editor = editor(a)
        editor.type { setContent("one") }
        assertTrue(editor.lock(true))
        assertEquals("one", repo.get(a.id)!!.content)
        assertTrue(stored(a.id).isSealedShut)
        editor.type { setContent("two") }
        assertTrue(editor.lock(false))
        assertEquals("two", stored(a.id).content)
        assertReadableWhileClosed(stored(a.id), bytes)
    }

    @Test fun aNewNoteCanBeLockedBeforeAnythingIsTyped() = runBlocking {
        val editor = withContext(Dispatchers.Main) { EditorViewModel(repo, 0L, null) }
        assertTrue(editor.lock(true))
        editor.type { setContent("secret") }
        val id = editor.save()!!.id.also { created += it }
        assertTrue(stored(id).isSealedShut)
        assertEquals("secret", repo.get(id)!!.content)
    }

    /** The same note can be further back too, for example after following links between notes. */
    @Test fun anotherEditorOfTheSameNoteFollowsTheLock() = runBlocking {
        val red = photo(Color.RED); val bytes = ImageStore.read(app, red)
        val a = note("A", red); note("B", red)
        val behind = editor(a); val front = editor(a)
        assertTrue(front.lock(true))
        behind.type { setContent("after") }
        behind.save()
        assertEquals("after", repo.get(a.id)!!.content)
        assertLockedAway(repo.get(a.id)!!, bytes)
    }

    @Test fun closingTheEditorAfterLockingFromTheListKeepsTheNoteLocked() = runBlocking {
        val red = photo(Color.RED); val bytes = ImageStore.read(app, red)
        val a = note("A", red)
        val editor = editor(a)
        doing { lockNotes(listOf(a)) }
        editor.type { setContent("after") }
        withContext(Dispatchers.Main) { editor.close() }
        assertEquals("after", repo.get(a.id)!!.content)
        assertLockedAway(repo.get(a.id)!!, bytes)
        assertEquals("a locked note keeps no readable history", 0, repo.history(a.id).first().size)
    }

    // ---- Other changes from the list while the note is open -----------------------------------

    /** Runs an action that shows no message, and waits until it's done. */
    private suspend fun quietly(id: Long, stored: (Note) -> Boolean, action: NeatlyViewModel.() -> Unit) = withTimeout(15_000) {
        withContext(Dispatchers.Main) { vm.action() }
        repo.allNotes.first { all -> all.any { it.id == id && stored(it) } }
        withContext(Dispatchers.Main) { NoteLocks.holding { } } // open editors hear about it just after it's stored
    }

    @Test fun typingKeepsTheColourLabelAndPinChosenInTheList() = runBlocking {
        val a = note("A")
        val editor = editor(a)
        withTimeout(5_000) { vm.home.first { h -> h.all.any { it.id == a.id } } }
        quietly(a.id, { it.colorKey == "mint" }) { setColor("mint", listOf(a)) }
        quietly(a.id, { 7L in it.labelIds }) { toggleSelect(a.id); toggleLabelOnSelection(7L) }
        doing { togglePin(listOf(a)) }
        editor.type { setContent("after") }
        editor.save()
        val now = stored(a.id)
        assertEquals("after", now.content)
        assertEquals("mint", now.colorKey)
        assertEquals(listOf(7L), now.labelIds)
        assertTrue(now.isPinned)
        assertEquals("the open note shows it too", "mint", editor.note.value.colorKey)
    }

    @Test fun undoingInTheEditorKeepsTheColourChosenInTheList() = runBlocking {
        val a = note("A")
        val editor = editor(a)
        editor.type { setContent("typed") }
        quietly(a.id, { it.colorKey == "mint" }) { setColor("mint", listOf(a)) }
        editor.type { undo() }
        editor.save()
        assertEquals("", stored(a.id).content)
        assertEquals("mint", stored(a.id).colorKey)
    }

    @Test fun aChangeFromTheListKeepsTextTheListHasNotSeenYet() = runBlocking {
        val a = note("A")
        val editor = editor(a)
        editor.type { setContent("saved") }
        editor.save()
        quietly(a.id, { it.colorKey == "mint" }) { setColor("mint", listOf(a)) }
        assertEquals("saved", stored(a.id).content)
        editor.type { setContent("waiting") }
        quietly(a.id, { it.colorKey == "rose" }) { setColor("rose", listOf(a)) }
        assertEquals("waiting", stored(a.id).content)
    }

    @Test fun anItemTickedElsewhereStaysTickedAfterUndo() = runBlocking {
        val id = repo.save(Note(title = "A", isChecklist = true, items = listOf(ChecklistItem("1", "one"), ChecklistItem("2", "two")))).also { created += it }
        val a = repo.get(id)!!
        val editor = editor(a)
        NoteLocks.edit(repo, listOf(id)) { it.withTick("1", true, System.currentTimeMillis()) }
        editor.type { setItemText("2", "changed") }
        editor.save()
        assertEquals(listOf(true to "one", false to "changed"), stored(id).items.map { it.checked to it.text })
        editor.type { undo() }
        editor.save()
        assertEquals(listOf(true to "one", false to "two"), stored(id).items.map { it.checked to it.text })
    }

    @Test fun reorderingPinnedNotesKeepsTheOrderAndTheirText() = runBlocking {
        val a = note("A"); val b = note("B")
        doing { togglePin(listOf(a, b)) }
        val editor = editor(a)
        editor.type { setContent("waiting") }
        quietly(b.id, { it.pinOrder > runBlocking { repo.get(a.id)!!.pinOrder } }) { reorderPinned(listOf(b, a)) }
        editor.type { setContent("after"); undo() }
        editor.save()
        assertTrue(stored(b.id).pinOrder > stored(a.id).pinOrder)
        assertTrue(stored(a.id).isPinned)
        assertEquals("", stored(a.id).content)
    }

    @Test fun undoingACombineBringsBackTheOriginals() = runBlocking {
        val a = note("First"); val b = note("Second")
        val editor = editor(a)
        val message = withTimeout(15_000) {
            val next = async(Dispatchers.Main, CoroutineStart.UNDISPATCHED) { vm.messages.first() }
            withContext(Dispatchers.Main) { vm.merge(listOf(a, b)) }
            next.await()
        }
        assertTrue(stored(a.id).isTrashed && stored(b.id).isTrashed)
        quietly(b.id, { !it.isTrashed }) { message.onUndo!!() }
        editor.type { setContent("after") }
        editor.save()
        assertFalse(stored(a.id).isTrashed)
        assertEquals("after", stored(a.id).content)
        withTimeout(5_000) { repo.allNotes.first { all -> all.none { it.title == "First" && it.id != a.id } } }
        Unit
    }

    /** The list's copy can be from before the note was locked. */
    @Test fun aChangeFromTheListNeverUndoesALock() = runBlocking {
        val red = photo(Color.RED); val bytes = ImageStore.read(app, red)
        val a = note("A", red); note("B", red)
        doing { lockNotes(listOf(a)) }
        doing { archive(listOf(a)) }
        assertTrue(stored(a.id).isArchived)
        assertLockedAway(repo.get(a.id)!!, bytes)
    }

    @Test fun undoingAListActionOnlyPutsBackWhatItChanged() = runBlocking {
        val red = photo(Color.RED); val bytes = ImageStore.read(app, red)
        val a = note("A", red); note("B", red)
        val editor = editor(a)
        val message = withTimeout(15_000) {
            val next = async(Dispatchers.Main, CoroutineStart.UNDISPATCHED) { vm.messages.first() }
            withContext(Dispatchers.Main) { vm.archive(listOf(a)) }
            next.await()
        }
        editor.type { setContent("after") }
        assertTrue(editor.lock(true))
        quietly(a.id, { !it.isArchived }) { undo(message.undo!!) }
        assertEquals("after", repo.get(a.id)!!.content)
        assertLockedAway(repo.get(a.id)!!, bytes)
        assertFalse(editor.note.value.isArchived)
    }

    // ---- Widgets and reminder buttons while the note is open -----------------------------------

    private suspend fun tickInWidget(id: Long, item: String) =
        withContext(Dispatchers.Default) { ToggleItemAction().onAction(app, object : GlanceId {}, toggleParams(id, item)) }

    /** Presses a button on a reminder, or with no [action], lets the reminder go off. */
    private suspend fun reminder(id: Long, action: String?, minutes: Int = 0, stored: (Note) -> Boolean) = quietly(id, stored) {
        app.sendBroadcast(
            Intent(app, ReminderReceiver::class.java).setAction(action)
                .putExtra(ReminderScheduler.EXTRA_NOTE_ID, id).putExtra(ReminderScheduler.EXTRA_SNOOZE_MINUTES, minutes)
        )
    }

    private suspend fun withReminder(at: Long, repeat: ReminderRepeat = ReminderRepeat.None): Note {
        val id = repo.save(Note(title = "A", reminderAt = at, reminderRepeat = repeat.key)).also { created += it }
        return repo.get(id)!!
    }

    private val hour = 3_600_000L

    @Test fun anItemTickedInAWidgetStaysTicked() = runBlocking {
        val id = repo.save(Note(title = "A", isChecklist = true, items = listOf(ChecklistItem("1", "one"), ChecklistItem("2", "two")))).also { created += it }
        val editor = editor(repo.get(id)!!)
        editor.type { setItemText("2", "waiting") }
        tickInWidget(id, "1")
        assertEquals(listOf(true to "one", false to "waiting"), stored(id).items.map { it.checked to it.text })
        editor.type { setItemText("2", "changed") }
        editor.save()
        assertEquals(listOf(true to "one", false to "changed"), stored(id).items.map { it.checked to it.text })
        tickInWidget(id, "1")
        editor.save()
        assertFalse(stored(id).items[0].checked)
    }

    @Test fun aWidgetCannotTickALockedNote() = runBlocking {
        val id = repo.save(Note(title = "A", isChecklist = true, items = listOf(ChecklistItem("1", "one")), isLocked = true)).also { created += it }
        tickInWidget(id, "1")
        assertFalse(repo.get(id)!!.items[0].checked)
        assertTrue(stored(id).isSealedShut)
    }

    @Test fun aReminderMarkedDoneStaysDone() = runBlocking {
        val a = withReminder(System.currentTimeMillis() + hour)
        val editor = editor(a)
        editor.type { setContent("waiting") }
        reminder(a.id, ReminderScheduler.ACTION_DONE) { it.reminderAt == null }
        assertEquals("waiting", stored(a.id).content)
        editor.type { setContent("after") }
        editor.save()
        assertEquals("after", stored(a.id).content)
        assertNull(stored(a.id).reminderAt)
    }

    @Test fun aSnoozedReminderKeepsItsNewTime() = runBlocking {
        val a = withReminder(System.currentTimeMillis() + hour)
        val editor = editor(a)
        reminder(a.id, ReminderScheduler.ACTION_SNOOZE, minutes = 600) { it.reminderAt!! > a.reminderAt!! + hour }
        val snoozed = stored(a.id).reminderAt
        editor.type { setContent("after") }
        editor.save()
        assertEquals(snoozed, stored(a.id).reminderAt)
    }

    @Test fun aRepeatingReminderThatGoesOffKeepsItsNextTime() = runBlocking {
        val a = withReminder(System.currentTimeMillis() - hour, ReminderRepeat.Daily)
        val editor = editor(a)
        reminder(a.id, null) { it.reminderAt!! > a.reminderAt!! }
        val next = stored(a.id).reminderAt
        editor.type { setContent("after") }
        editor.save()
        assertEquals(next, stored(a.id).reminderAt)
        assertEquals("daily", stored(a.id).reminderRepeat)
    }

    /** A reminder can go off, or be snoozed, while locked notes are closed. */
    @Test fun snoozingALockedNoteWorksWhileItIsClosed() = runBlocking {
        val a = note("Secret", locked = true)
        Vault.lock()
        reminder(a.id, ReminderScheduler.ACTION_SNOOZE, minutes = 600) { it.reminderAt != null }
        openVault()
        assertTrue(stored(a.id).isSealedShut)
        assertEquals("Secret", repo.get(a.id)!!.title)
    }

    // ---- Reminders that were missed ----------------------------------------------------------

    private val notifications = app.getSystemService(android.app.NotificationManager::class.java)
    private val alarms = ReminderScheduler(app)

    private fun allowNotifications() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(app.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
    }

    /** As restarting the phone does: the alarm is gone, but Neatly doesn't know that. */
    private fun forgetAlarm(id: Long) = app.getSystemService(android.app.AlarmManager::class.java).cancel(
        android.app.PendingIntent.getBroadcast(
            app, id.toInt(),
            Intent(app, ReminderReceiver::class.java).setAction(ReminderScheduler.ACTION_REMIND).setData(android.net.Uri.parse("neatly://note/$id")),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
        )
    )

    private fun shown(id: Long) = notifications.activeNotifications.firstOrNull { it.id == id.toInt() }?.notification

    private suspend fun waitFor(what: String, ok: suspend () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!ok()) { assertTrue("Never happened: $what", System.currentTimeMillis() < end); kotlinx.coroutines.delay(100) }
    }

    @Test fun aReminderMissedWhileThePhoneWasOffGoesOffAfterwards() = runBlocking {
        allowNotifications()
        val at = System.currentTimeMillis() + 1_500
        val a = withReminder(at); val b = withReminder(at, ReminderRepeat.Daily)
        listOf(a, b).forEach { forgetAlarm(it.id) }
        kotlinx.coroutines.delay(2_500)
        assertNull(shown(a.id))
        repo.rescheduleAllReminders()
        waitFor("the missed reminder") { shown(a.id) != null }
        waitFor("the missed repeating reminder") { shown(b.id) != null }
        assertEquals(at, shown(a.id)!!.`when`) // It says when it was due.
        waitFor("the next day's") { stored(b.id).reminderAt!! > System.currentTimeMillis() }
        assertEquals(at, stored(a.id).reminderAt)
        // Once is enough.
        notifications.cancel(a.id.toInt()); notifications.cancel(b.id.toInt())
        repo.rescheduleAllReminders()
        kotlinx.coroutines.delay(2_000)
        assertNull(shown(a.id)); assertNull(shown(b.id))
    }

    @Test fun anOldReminderStuckInThePastStartsRepeatingAgain() = runBlocking {
        val a = withReminder(System.currentTimeMillis() - 30 * 24 * hour, ReminderRepeat.Daily)
        repo.rescheduleAllReminders()
        waitFor("its next time") { stored(a.id).reminderAt!! > System.currentTimeMillis() }
        notifications.cancel(a.id.toInt())
    }

    @Test fun snoozingARepeatingReminderKeepsItsTimes() = runBlocking {
        allowNotifications()
        val at = System.currentTimeMillis() + hour
        val a = withReminder(at, ReminderRepeat.Daily)
        app.sendBroadcast(Intent(app, ReminderReceiver::class.java).setAction(ReminderScheduler.ACTION_SNOOZE)
            .putExtra(ReminderScheduler.EXTRA_NOTE_ID, a.id).putExtra(ReminderScheduler.EXTRA_SNOOZE_MINUTES, 600))
        waitFor("the snooze") { alarms.snoozedUntil(a.id) != null }
        assertEquals(at, stored(a.id).reminderAt)
        // It shows again when the time comes, and still leaves the note alone.
        alarms.snooze(a.id, System.currentTimeMillis() - 1)
        waitFor("the snoozed reminder") { shown(a.id) != null }
        assertNull(alarms.snoozedUntil(a.id))
        assertEquals(at, stored(a.id).reminderAt)
        assertEquals(at, alarms.waitingFor(a.id))
        notifications.cancel(a.id.toInt())
        // Taking the reminder off forgets a snooze too.
        alarms.snooze(a.id, at)
        NoteLocks.edit(repo, listOf(a.id)) { it.copy(reminderAt = null) }
        assertNull(alarms.snoozedUntil(a.id)); assertNull(alarms.waitingFor(a.id))
    }

    @Test fun duplicatingIncludesWhatWasJustTyped() = runBlocking {
        val a = note("Typed")
        val editor = editor(a)
        editor.type { setContent("in the last moment") }
        doing { duplicate(listOf(a)) }
        assertEquals("in the last moment", titled("Typed (copy)").content)
    }

    @Test fun aSharedPhotoStartsWithYourDefaultColour() = runBlocking {
        val before = vm.settings.value.defaultColor
        try {
            vm.updateSettings { it.copy(defaultColor = "mint") }
            waitFor("the setting") { vm.settings.value.defaultColor == "mint" }
            withContext(Dispatchers.Main) { vm.newNoteWithImages(emptyList(), "shared") }
            waitFor("the note") { withContext(Dispatchers.Main) { (vm.backStack.last() as? com.example.neatly.ui.Screen.Editor)?.initial?.colorKey == "mint" } }
        } finally { vm.updateSettings { it.copy(defaultColor = before) } }
    }
}
