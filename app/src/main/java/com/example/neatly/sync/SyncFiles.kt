package com.example.neatly.sync

import com.example.neatly.data.SyncId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** The key that encrypts everything in the sync folder, and how it's locked with the sync password in key.json. */
class SyncKey(val id: String, val bytes: ByteArray) {
    class WrongPassword : Exception("That isn't the sync password")

    /** The contents of key.json. */
    fun lock(password: String): String {
        val clean = Normalizer.normalize(password, Normalizer.Form.NFC)
        require(clean.length >= MIN_PASSWORD) { "Use at least $MIN_PASSWORD characters" }
        val salt = random(16)
        val iv = random(IV)
        val sealed = cipher(Cipher.ENCRYPT_MODE, fromPassword(clean, salt, ROUNDS), iv, about(id, ROUNDS)).doFinal(bytes)
        fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)
        return Json.write(linkedMapOf("app" to APP, "format" to 1L, "keyId" to id, "kdf" to KDF, "rounds" to ROUNDS.toLong(), "salt" to b64(salt), "iv" to b64(iv), "key" to b64(sealed)))
    }

    /** Encrypts a file. [path] is authenticated, so a moved or renamed file won't open. */
    fun seal(path: String, plain: ByteArray): ByteArray {
        val key = UUID.fromString(id)
        val header = ByteBuffer.allocate(HEADER).put(MAGIC).put(1).putLong(key.mostSignificantBits).putLong(key.leastSignificantBits).array()
        val iv = random(IV)
        return header + iv + cipher(Cipher.ENCRYPT_MODE, bytes, iv, header + path.toByteArray()).doFinal(plain)
    }

    /** Throws [BadFileException] if the file isn't whole, isn't ours or isn't where it was written. */
    fun open(path: String, data: ByteArray): ByteArray {
        if (data.size < HEADER + IV + TAG || !data.copyOf(MAGIC.size).contentEquals(MAGIC)) throw BadFileException("Not a sync file")
        if (data[8] != 1.toByte()) throw NewerFormatException()
        val key = ByteBuffer.wrap(data, 9, 16).let { UUID(it.long, it.long) }
        if (key != UUID.fromString(id)) throw BadFileException("Encrypted with another key")
        val iv = data.copyOfRange(HEADER, HEADER + IV)
        return try {
            cipher(Cipher.DECRYPT_MODE, bytes, iv, data.copyOf(HEADER) + path.toByteArray()).doFinal(data, HEADER + IV, data.size - HEADER - IV)
        } catch (e: AEADBadTagException) {
            throw BadFileException("Damaged or half-copied", e)
        }
    }

    companion object {
        const val MIN_PASSWORD = 10
        private const val APP = "neatly-sync"
        private const val KDF = "PBKDF2-SHA256"
        private const val ROUNDS = 600_000
        private const val IV = 12
        private const val TAG = 16
        private const val HEADER = 25
        private val MAGIC = "NEATLYSN".toByteArray(Charsets.US_ASCII)

        private fun random(n: Int) = ByteArray(n).also(SecureRandom()::nextBytes)
        fun new() = SyncKey(SyncId.new(), random(32))

        private fun about(id: String, rounds: Int) = "neatly-sync-key|1|$id|$rounds".toByteArray()

        private fun cipher(mode: Int, key: ByteArray, iv: ByteArray, about: ByteArray): Cipher =
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG * 8, iv)); updateAAD(about) }

        private fun fromPassword(password: String, salt: ByteArray, rounds: Int): ByteArray {
            val spec = PBEKeySpec(password.toCharArray(), salt, rounds, 256)
            try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword() }
        }

        private class Locked(val id: String, val rounds: Int, val salt: ByteArray, val iv: ByteArray, val key: ByteArray)

        private fun read(json: String): Locked {
            val o = try { Json.parse(json) } catch (e: Json.Invalid) { throw BadFileException("This isn't a sync key", e) } as? Map<*, *>
            if (o?.get("app") != APP) throw BadFileException("This isn't a sync key")
            if (o["format"] != 1L || o["kdf"] != KDF) throw NewerFormatException()
            fun damaged(): Nothing = throw BadFileException("The sync key is damaged")
            fun bytes(name: String, size: Int) = try { Base64.getDecoder().decode(o[name] as? String ?: damaged()) } catch (e: IllegalArgumentException) { damaged() }.also { if (it.size != size) damaged() }
            // Bounds stop a crafted file from making us spin for minutes.
            val rounds = (o["rounds"] as? Long)?.takeIf { it in 100_000..2_000_000 } ?: damaged()
            val id = SyncId.clean(o["keyId"] as? String ?: "").ifEmpty { damaged() }
            return Locked(id, rounds.toInt(), bytes("salt", 16), bytes("iv", IV), bytes("key", 32 + TAG))
        }

        /** Which key a key.json holds. Throws [BadFileException] if it isn't one. */
        fun idIn(json: String) = read(json).id

        fun unlock(json: String, password: String): SyncKey {
            val k = read(json)
            val key = fromPassword(Normalizer.normalize(password, Normalizer.Form.NFC), k.salt, k.rounds)
            return try { SyncKey(k.id, cipher(Cipher.DECRYPT_MODE, key, k.iv, about(k.id, k.rounds)).doFinal(k.key)) } catch (e: AEADBadTagException) { throw WrongPassword() }
        }
    }
}

data class FileEntry(val name: String, val size: Long, val modified: Long)

/** The sync folder can't be reached at all, so the whole sync has to wait. Not an [IOException], which is about one file. */
class UnreachableException(cause: Throwable? = null) : Exception("Google Drive can't be reached. Check your internet connection.", cause)

/** Does something to each of them, a few at a time. The first thing to go wrong stops the rest and is thrown. */
internal suspend fun <T> together(items: Collection<T>, atOnce: Int, work: suspend (T) -> Unit) {
    if (atOnce <= 1 || items.size <= 1) {
        for (i in items) { currentCoroutineContext().ensureActive(); work(i) }
        return
    }
    val left = ConcurrentLinkedQueue(items.map { listOf(it) }) // In lists, because a queue can't hold null.
    coroutineScope { repeat(minOf(atOnce, items.size)) { launch(Dispatchers.IO) { while (true) { ensureActive(); work((left.poll() ?: break)[0]) } } } }
}

/**
 * The folder that's kept in step between devices. Paths use "/". Everything may throw [IOException], and
 * folders that need the internet can also throw [UnreachableException] or [SyncStoppedException].
 */
interface SyncFolder {
    /** How many files to read or write at the same time. */
    val atOnce: Int get() = 1
    /** These files are about to be read, for folders that are quicker if they know. */
    suspend fun expect(paths: Collection<String>) {}
    val exists: Boolean
    fun folders(): List<String>
    /** Empty if there's no such folder. */
    fun files(folder: String): List<FileEntry>
    /** Null if there's no such file, or it's bigger than [max]. */
    fun read(path: String, max: Int): ByteArray?
    /** Replaces the file whole, or leaves it alone. */
    fun write(path: String, data: ByteArray)
    /** Deletes a file, or a folder and everything in it. */
    fun delete(path: String)
}

/** A folder that ordinary file access reaches. */
class DiskFolder(private val root: File) : SyncFolder {
    override val exists get() = root.isDirectory
    override fun folders() = root.listFiles()?.filter { it.isDirectory }?.map { it.name } ?: throw IOException("The folder can't be read")
    override fun files(folder: String): List<FileEntry> {
        val dir = File(root, folder)
        if (!dir.exists()) return emptyList()
        return dir.listFiles()?.filter { it.isFile }?.map { FileEntry(it.name, it.length(), it.lastModified()) } ?: throw IOException("The folder can't be read")
    }

    override fun read(path: String, max: Int): ByteArray? = File(root, path).takeIf { it.isFile && it.length() <= max }?.readBytes()

    override fun write(path: String, data: ByteArray) {
        val file = File(root, path)
        file.parentFile!!.let { if (!it.isDirectory && !it.mkdirs() && !it.isDirectory) throw IOException("Couldn't make a folder") }
        val temp = File(file.path + ".tmp")
        FileOutputStream(temp).use { it.write(data); it.fd.sync() }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    override fun delete(path: String) {
        val file = File(root, path)
        if (file.isDirectory) { if (!file.deleteRecursively()) throw IOException("Couldn't delete a folder") } else Files.deleteIfExists(file.toPath())
    }
}
