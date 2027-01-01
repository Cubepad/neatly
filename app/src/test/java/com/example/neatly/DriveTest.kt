package com.example.neatly

import com.example.neatly.data.SyncId
import com.example.neatly.sync.DriveFolder
import com.example.neatly.sync.LocalNote
import com.example.neatly.sync.SyncKey
import com.example.neatly.sync.SyncProblem
import com.example.neatly.sync.SyncStoppedException
import com.example.neatly.sync.Syncer
import com.example.neatly.sync.UnreachableException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** Syncing through Google Drive, with a pretend one. The same tests as Windows'. */
class DriveTest {
    private val drive = FakeDrive()
    private var signedOut = false
    private fun folder() = DriveFolder(drive.http) { renew -> if (signedOut) throw SyncStoppedException(SyncProblem.SignedOut); if (renew) drive.access else "access-1" }.also { it.firstWait = 1 }
    private fun b(s: String) = s.toByteArray()
    private fun DriveFolder.text(path: String, max: Int = 100) = read(path, max)?.decodeToString()

    @Test fun itsAFolderLikeAnyOther() {
        val a = folder(); val b = folder()
        assertTrue(a.folders().isEmpty() && a.files("x/notes").isEmpty()); assertNull(a.read("x/key.json", 100))
        a.write("x/key.json", b("key")); a.write("x/notes/1.nsync", b("one")); a.write("x/notes/2.nsync", b("two")); a.write("y/notes/3.nsync", b("three"))
        assertEquals(listOf("x", "y"), b.folders().sorted())
        assertEquals(listOf("1.nsync" to 3L, "2.nsync" to 3L), b.files("x/notes").map { it.name to it.size }.sortedBy { it.first })
        assertEquals("one", b.text("x/notes/1.nsync")); assertNull(b.text("x/notes/1.nsync", 2))

        // A change is seen by the other, and the file stays one file.
        val before = b.files("x/notes").single { it.name == "1.nsync" }
        a.write("x/notes/1.nsync", b("new")); assertEquals("new", a.text("x/notes/1.nsync"))
        b.folders()
        assertNotEquals(before, b.files("x/notes").single { it.name == "1.nsync" })
        assertEquals("new", b.text("x/notes/1.nsync")); assertEquals(4, drive.files.size)

        a.delete("x/notes/2.nsync"); a.delete("x/notes/2.nsync"); assertEquals(1, a.files("x/notes").size)
        b.folders(); assertEquals(1, b.files("x/notes").size)
        b.delete("x"); assertEquals(listOf("y"), b.folders()); assertEquals(listOf("y"), a.folders()); assertEquals(1, drive.files.size)
        b.delete("y"); a.write("y/notes/3.nsync", b("again")) // It isn't there any more, so it's made again.
        assertEquals("again", folder().run { folders(); text("y/notes/3.nsync") })
        assertEquals("sam@example.com", a.account())
    }

    @Test fun whenNothingsNewItAsksOnce() {
        val a = folder(); a.folders()
        repeat(25) { a.write("x/notes/$it.nsync", b("n$it")) }
        a.write("x/key.json", b("k")); a.read("x/key.json", 100)
        a.folders(); drive.requests.clear()
        a.folders(); a.read("x/key.json", 100)
        assertEquals(listOf("GET /drive/v3/changes"), drive.requests)
    }

    @Test fun manyFilesComeInPages() = runBlocking {
        repeat(25) { drive.put("x/notes/$it.nsync", b("n")) }
        drive.pageSize = 10
        val a = folder(); a.folders(); assertEquals(25, a.files("x/notes").size)
        for (i in 25 until 60) drive.put("x/notes/$i.nsync", b("n"))
        a.folders(); assertEquals(60, a.files("x/notes").size)
        a.expect(List(60) { "x/notes/$it.nsync" } + "x/notes/none.nsync")
        drive.requests.clear()
        repeat(60) { assertEquals("n", a.text("x/notes/$it.nsync")) }
        assertTrue(drive.requests.isEmpty())
        // Drive forgets where this device was up to.
        drive.instead = { if (it.url.encodedPath == "/drive/v3/changes") 400 to "invalid" else null }
        drive.put("x/notes/new.nsync", b("n")); a.folders(); assertEquals(61, a.files("x/notes").size)
    }

    @Test fun bigFilesAndTwoWithOneName() {
        val a = folder(); a.folders()
        val big = Random.nextBytes(6 * 1024 * 1024)
        a.write("x/photos/p.nsync", big); assertArrayEquals(big, folder().run { folders(); read("x/photos/p.nsync", big.size) })
        big[0]++; a.write("x/photos/p.nsync", big); assertArrayEquals(big, a.read("x/photos/p.nsync", big.size)); assertEquals(1, drive.files.size)
        drive.put("x/notes/1.nsync", b("old")); drive.put("x/notes/1.nsync", b("newer"))
        a.folders(); assertEquals("newer", a.text("x/notes/1.nsync"))
        a.delete("x/notes/1.nsync"); assertEquals(1, drive.files.size)
    }

    @Test fun itTriesAgain() {
        val a = folder(); a.folders(); a.write("x/notes/0.nsync", b("0"))
        val left = AtomicInteger()
        for ((status, reason) in listOf(500 to "backendError", 503 to "", 429 to "rateLimitExceeded", 403 to "userRateLimitExceeded", 403 to "rateLimitExceeded")) {
            left.set(3); drive.instead = { if (left.getAndDecrement() > 0) status to reason else null }
            a.write("x/notes/0.nsync", b("$status$reason")); assertEquals("$status$reason", drive.files.values.single().data.decodeToString())
        }
        left.set(2); drive.instead = { if (left.getAndDecrement() > 0) throw IOException("dropped") else null }
        a.write("x/notes/1.nsync", b("1")); assertEquals(2, drive.files.size)
        // The answer gets lost, but the file was made: still one file.
        drive.instead = { null }
        val lose = AtomicBoolean(true); drive.lose = { it.method == "POST" && lose.getAndSet(false) }
        a.write("x/notes/2.nsync", b("2")); assertEquals(3, drive.files.size)
        a.folders(); assertEquals(3, a.files("x/notes").size)
        // A new access token.
        drive.access = "access-2"; assertEquals("1", a.text("x/notes/1.nsync"))
    }

    @Test fun itSaysWhatsWrong() {
        val a = folder(); a.folders(); a.write("x/notes/0.nsync", b("0"))
        fun stops(p: SyncProblem, work: () -> Unit) = assertEquals(p, assertThrows(SyncStoppedException::class.java) { work() }.problem)
        drive.instead = { 403 to "storageQuotaExceeded" }; stops(SyncProblem.StorageFull) { a.write("x/notes/1.nsync", b("1")) }
        drive.instead = { 403 to "insufficientPermissions" }; stops(SyncProblem.SignedOut) { a.read("x/notes/0.nsync", 9) }
        drive.instead = { 401 to "authError" }; stops(SyncProblem.SignedOut) { a.read("x/notes/0.nsync", 9) }
        drive.instead = { null }; signedOut = true; stops(SyncProblem.SignedOut) { a.folders() }; signedOut = false; a.folders()
        drive.instead = { 403 to "somethingElse" }; assertThrows(IOException::class.java) { a.write("x/notes/1.nsync", b("1")) }
        drive.instead = { null }; drive.offline = true; assertThrows(UnreachableException::class.java) { a.read("x/notes/0.nsync", 9) }
        drive.offline = false; assertThrows(UnreachableException::class.java) { a.read("x/notes/0.nsync", 9) } // Until the next sync, so 500 notes don't each wait.
        a.folders(); assertEquals("0", a.text("x/notes/0.nsync"))
    }

    // ---- Whole devices -------------------------------------------------------------------------

    private fun look(s: SyncTest.Store) = s.notes.map { (id, n) -> listOf(id, n.title, n.text, n.photos) }

    @Test fun devicesSyncThroughIt() = runBlocking {
        val s1 = SyncTest.Store(); val s2 = SyncTest.Store()
        repeat(240) { i -> val n = SyncId.new(); s1.write(n, LocalNote("Note $i", "Text")); if (i % 40 == 0) s1.addPhoto(n) }
        val a = Syncer.start(s1, folder(), "correct horse", "Phone", "1"); assertEquals(240, a.sync().written)
        assertEquals(248, drive.files.size) // Its key and details too.
        assertThrows(SyncKey.WrongPassword::class.java) { runBlocking { Syncer.join(s2, folder(), "wrong password", "Tablet", "1") } }
        val b = Syncer.join(s2, folder(), "correct horse", "Tablet", "1")!!; b.sync(); a.sync()
        assertEquals(look(s1), look(s2)); assertEquals(6, s2.images.size); s1.images.forEach { (p, image) -> assertArrayEquals(image, s2.images[p]) }

        // Nothing new: one question each.
        a.sync(); b.sync(); drive.requests.clear(); a.sync(); assertEquals(1, drive.requests.size)

        folder().run { folders(); delete(a.deviceId) }
        assertEquals(SyncProblem.OwnFilesMissing, assertThrows(SyncStoppedException::class.java) { runBlocking { a.sync() } }.problem); assertEquals(240, s1.notes.size)
        a.writeAllAgain(); a.sync(); b.sync(); assertEquals(look(s1), look(s2))
        b.removeDevice(a.deviceId); assertTrue(drive.files.values.none { it.name.startsWith(a.deviceId) })
    }

    /** NEATLY_SEEDS="<first>,<count>" tries more. */
    @Test fun itSurvivesABadConnection() {
        val (first, count) = (System.getenv("NEATLY_SEEDS") ?: "1,12").split(',').map { it.toInt() }
        for (seed in first until first + count) try { runBlocking { badConnection(seed) } } catch (e: Throwable) { throw AssertionError("Seed $seed: $e", e) }
    }

    private suspend fun badConnection(seed: Int) {
        val r = Random(seed)
        val luck = Random(seed + 1_000_000)
        var trouble = 0.0
        fun now(chance: Double) = synchronized(luck) { luck.nextDouble() < chance }
        val drive = FakeDrive()
        fun folder() = DriveFolder(drive.http) { "access-1" }.also { it.firstWait = 1 }
        drive.instead = { if (!now(trouble)) null else if (now(0.5)) throw IOException("dropped") else (if (now(0.5)) 503 else 429) to "" }
        drive.lose = { now(trouble / 2) }
        val stores = List(3) { SyncTest.Store() }
        val syncs = ArrayList<Syncer>()
        val key = SyncKey.new(); val keyJson = key.lock("correct horse")
        for ((i, s) in stores.withIndex()) syncs += Syncer.turnOn(s, folder(), key, keyJson, "$i", "1").also { it.sync() }
        val typed = HashSet<String>()
        repeat(60) { step ->
            val at = r.nextInt(3); val s = stores[at]
            trouble = 0.0
            val any = s.notes.keys.toList().randomOrNull(r)
            val what = r.nextInt(6)
            if (what == 0 || any == null) { val n = SyncId.new(); s.write(n, LocalNote("T$step", "start")); if (r.nextInt(3) == 0) s.addPhoto(n); typed += n }
            else if (what in 1..2) s.edit(any) { it.copy(text = it.text + " $step") }
            else if (what == 3 && r.nextInt(3) == 0) { s.delete(any); typed -= any }
            trouble = 0.12
            if (r.nextBoolean()) try { syncs[at].sync() } catch (e: UnreachableException) { }
            if (r.nextInt(12) == 0) syncs[at] = Syncer.resume(s, folder(), "1")!!
        }
        trouble = 0.0
        var round = 0
        while (syncs.sumOf { it.sync().written } > 0) check(++round < 12) { "never settles" }
        for (s in stores) { assertEquals(look(stores[0]), look(s)); assertTrue(s.notes.values.flatMap { it.photos }.all { it in s.images }) }
        assertTrue(stores[0].notes.keys.containsAll(typed))
        assertEquals(drive.files.size, drive.files.values.map { it.name }.distinct().size)
    }
}
