package com.example.neatly

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.neatly.data.ImageStore
import com.example.neatly.data.Note
import com.example.neatly.security.Crypto
import com.example.neatly.security.Vault
import com.example.neatly.ui.NeatlyViewModel
import com.example.neatly.ui.editor.EditorViewModel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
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
        assertEquals("2 notes merged", doing { merge(listOf(b, a)) })
        val merged = repo.allNotes.first().single { it.images.size == 3 }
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
        assertEquals("Couldn't copy a photo, so 1 note couldn't be locked", doing { lockNotes(listOf(a)) })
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
}
