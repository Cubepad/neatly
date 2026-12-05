package com.example.neatly.security

import java.nio.ByteBuffer
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-protected backup files. The key is derived from your password with PBKDF2-SHA256
 * (310,000 rounds, random salt) and the backup is sealed with AES-256-GCM, so a backup file is
 * useless without the password and any tampering is detected.
 *
 * Layout: "NEATLYBK" | version (1) | rounds (4) | salt (16) | iv (12) | ciphertext+tag
 * The header is authenticated too.
 */
object BackupCrypto {
    private val MAGIC = "NEATLYBK".toByteArray(Charsets.US_ASCII)
    private const val VERSION: Byte = 1
    private const val ROUNDS = 310_000
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val HEADER = 8 + 1 + 4 + SALT_LEN

    class WrongPassword : Exception("Wrong password, or the backup file is damaged")

    fun isEncrypted(bytes: ByteArray): Boolean =
        bytes.size > HEADER + IV_LEN && bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)

    private fun key(password: String, salt: ByteArray, rounds: Int): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, rounds, 256)
        try {
            val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(raw, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    fun encrypt(plain: ByteArray, password: String): ByteArray {
        require(password.isNotEmpty()) { "A password is needed" }
        val salt = Crypto.randomBytes(SALT_LEN)
        val header = ByteBuffer.allocate(HEADER).put(MAGIC).put(VERSION).putInt(ROUNDS).put(salt).array()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(password, salt, ROUNDS))
        cipher.updateAAD(header)
        val body = cipher.doFinal(plain)
        return header + cipher.iv + body
    }

    fun decrypt(data: ByteArray, password: String): ByteArray {
        require(isEncrypted(data)) { "This isn't an encrypted Neatly backup" }
        val buf = ByteBuffer.wrap(data)
        buf.position(MAGIC.size)
        val version = buf.get()
        require(version == VERSION) { "This backup was made by a newer version of Neatly" }
        val rounds = buf.int
        // Bounds stop a crafted file from making us spin for minutes.
        require(rounds in 100_000..2_000_000) { "Backup file is damaged" }
        val salt = ByteArray(SALT_LEN).also { buf.get(it) }
        val iv = ByteArray(IV_LEN).also { buf.get(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(password, salt, rounds), GCMParameterSpec(128, iv))
        cipher.updateAAD(data, 0, HEADER)
        return try {
            cipher.doFinal(data, HEADER + IV_LEN, data.size - HEADER - IV_LEN)
        } catch (e: AEADBadTagException) {
            throw WrongPassword()
        }
    }
}
