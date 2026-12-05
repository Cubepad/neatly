package com.example.neatly.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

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

    /** Key that encrypts photo files. */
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
        Crypto.securePrefs(context).edit().remove(PREF).commit()
    }
}
