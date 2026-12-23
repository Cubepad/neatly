package com.example.neatly.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM helpers backed by the Android Keystore. Keystore keys never leave secure hardware
 * (where the device has it), so copying the app's files off the phone doesn't reveal anything.
 */
object Crypto {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    /** Key that protects the database passphrase. */
    const val DB_ALIAS = "neatly_db_wrap"

    /** Key that protects the photo key (and encrypts photos saved by older versions, and templates). */
    const val FILE_ALIAS = "neatly_files"

    private val keyStore: KeyStore by lazy { KeyStore.getInstance(KEYSTORE).apply { load(null) } }

    @Synchronized
    fun appKey(alias: String): SecretKey {
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return gen.generateKey()
    }

    /** Returns IV ‖ ciphertext. */
    fun encrypt(key: SecretKey, plain: ByteArray, aad: ByteArray? = null): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        aad?.let(cipher::updateAAD)
        return cipher.iv + cipher.doFinal(plain)
    }

    fun decrypt(key: SecretKey, data: ByteArray, aad: ByteArray? = null): ByteArray {
        require(data.size > IV_LEN) { "Ciphertext too short" }
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, data, 0, IV_LEN))
        aad?.let(cipher::updateAAD)
        return cipher.doFinal(data, IV_LEN, data.size - IV_LEN)
    }

    private const val PREF_PHOTO_KEY = "photo_key"
    @Volatile private var photoKey: SecretKey? = null

    /**
     * The key that encrypts photo files. Keystore keys work inside secure hardware, which is slow
     * for megabytes of photo, so photos use a random key held in memory while the app runs; on disk
     * that key only exists wrapped by the Keystore (the same arrangement as the database passphrase).
     */
    fun photoKey(context: Context): SecretKey = photoKey ?: synchronized(this) {
        photoKey ?: run {
            val prefs = securePrefs(context)
            val stored = prefs.getString(PREF_PHOTO_KEY, null)
            val raw = if (stored != null) decrypt(appKey(FILE_ALIAS), unb64(stored)) else randomBytes(32).also {
                // Must be safely on disk before anything is encrypted with it.
                check(prefs.edit().putString(PREF_PHOTO_KEY, b64(encrypt(appKey(FILE_ALIAS), it))).commit()) { "Couldn't store the photo key" }
            }
            SecretKeySpec(raw, "AES").also { photoKey = it }
        }
    }

    fun randomBytes(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }

    fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
    fun unb64(s: String): ByteArray = Base64.decode(s, Base64.NO_WRAP)

    /** Preferences for key material. Excluded from backups (see data_extraction_rules.xml). */
    fun securePrefs(context: Context) = context.getSharedPreferences("neatly_keys", Context.MODE_PRIVATE)
}

/** The random passphrase SQLCipher uses, stored only in wrapped (encrypted) form. */
object DatabaseKey {
    private const val PREF = "db_passphrase"

    fun get(context: Context): String {
        val prefs = Crypto.securePrefs(context)
        val key = Crypto.appKey(Crypto.DB_ALIAS)
        prefs.getString(PREF, null)?.let { wrapped ->
            return String(Crypto.decrypt(key, Crypto.unb64(wrapped)), Charsets.US_ASCII)
        }
        val pass = Crypto.randomBytes(32).joinToString("") { "%02x".format(it) }
        prefs.edit().putString(PREF, Crypto.b64(Crypto.encrypt(key, pass.toByteArray(Charsets.US_ASCII)))).commit()
        return pass
    }

    /** Throws away the stored passphrase (used only when it can no longer be unwrapped). */
    fun reset(context: Context) {
        Crypto.securePrefs(context).edit().remove(PREF).remove(PREF_RAW).remove(PREF_SALT).commit()
    }

    // ---- Fast key ---------------------------------------------------------------------------
    //
    // SQLCipher stretches a passphrase with 256,000 rounds of PBKDF2 every time it opens a
    // connection. That protects weak, human-chosen passwords; ours is already 256 random bits, so
    // all it did was make opening the app slow. The stretched key is worked out once and kept,
    // wrapped by the same Keystore key as the passphrase. The database file itself doesn't change.

    private const val PREF_RAW = "db_raw_key"
    private const val PREF_SALT = "db_raw_salt"
    private const val SALT_LEN = 16
    private const val ROUNDS = 256_000 // SQLCipher 4 default

    /** SQLCipher keeps the salt in the first 16 bytes of the file. */
    private fun saltOf(db: File): ByteArray? = runCatching {
        db.inputStream().use { input -> ByteArray(SALT_LEN).takeIf { input.read(it) == SALT_LEN } }
    }.getOrNull()

    /** The key ready to use, or null if it hasn't been worked out for this database file yet. */
    fun fast(context: Context, db: File): String? = runCatching {
        val prefs = Crypto.securePrefs(context)
        val salt = saltOf(db) ?: return null
        if (prefs.getString(PREF_SALT, null) != Crypto.b64(salt)) return null
        val wrapped = prefs.getString(PREF_RAW, null) ?: return null
        String(Crypto.decrypt(Crypto.appKey(Crypto.DB_ALIAS), Crypto.unb64(wrapped), salt), Charsets.US_ASCII)
    }.getOrNull()

    /** Works out the fast key and keeps it only if [works] says it really opens the database. */
    fun prepareFast(context: Context, db: File, passphrase: String, works: (String) -> Boolean) {
        val salt = saltOf(db) ?: return
        val raw = derive(passphrase, salt)
        if (!works(raw)) return
        val wrapped = Crypto.encrypt(Crypto.appKey(Crypto.DB_ALIAS), raw.toByteArray(Charsets.US_ASCII), salt)
        Crypto.securePrefs(context).edit().putString(PREF_RAW, Crypto.b64(wrapped)).putString(PREF_SALT, Crypto.b64(salt)).commit()
    }

    /** The same key SQLCipher derives from [passphrase], in its raw-key form: x'64 hex digits'. */
    internal fun derive(passphrase: String, salt: ByteArray): String {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, ROUNDS, 256)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).encoded
        return "x'" + key.joinToString("") { "%02x".format(it) } + "'"
    }
}
