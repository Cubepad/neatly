package com.example.neatly.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import com.example.neatly.data.Converters
import com.example.neatly.data.Note
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class VaultLockedException : IllegalStateException("Locked notes are locked")

/**
 * Locked notes get a second layer of encryption with a "vault key". That key is stored wrapped by
 * a Keystore key that can only be used right after you authenticate with your fingerprint, face,
 * PIN, pattern or password. Once unwrapped it lives only in memory, and is wiped when you lock
 * the vault or leave the app.
 */
object Vault {
    const val AUTHENTICATORS = BIOMETRIC_STRONG or DEVICE_CREDENTIAL
    private const val WRAP_ALIAS = "neatly_vault_wrap"
    private const val PREF_WRAPPED = "vault_wrapped"
    private const val PREF_IV = "vault_iv"
    private val AAD_NOTE = "neatly-locked-note-v1".toByteArray()

    private var key: SecretKey? = null
    private val _unlocked = MutableStateFlow(false)
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()

    fun isSetUp(context: Context) = Crypto.securePrefs(context).contains(PREF_WRAPPED)

    /** BiometricManager status: BIOMETRIC_SUCCESS when a screen lock / biometric is available. */
    fun availability(context: Context): Int = BiometricManager.from(context).canAuthenticate(AUTHENTICATORS)

    private fun wrapKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(WRAP_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(WRAP_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                // Every use needs a fresh fingerprint/face/PIN confirmation.
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                // Adding a new fingerprint shouldn't lock you out of your own notes.
                .setInvalidatedByBiometricEnrollment(false)
                .build()
        )
        return gen.generateKey()
    }

    /**
     * The cipher to hand to BiometricPrompt. Returns null if the wrapping key was destroyed
     * (e.g. the screen lock was removed), in which case locked notes can't be recovered.
     */
    fun cipherForAuth(context: Context): Cipher? = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val prefs = Crypto.securePrefs(context)
        val iv = prefs.getString(PREF_IV, null)
        if (iv == null) cipher.init(Cipher.ENCRYPT_MODE, wrapKey())
        else cipher.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, Crypto.unb64(iv)))
        cipher
    } catch (e: KeyPermanentlyInvalidatedException) {
        null
    }

    /** Call with the cipher BiometricPrompt authenticated. Sets up the vault on first use. */
    fun completeAuth(context: Context, cipher: Cipher) {
        val prefs = Crypto.securePrefs(context)
        val raw = if (!prefs.contains(PREF_WRAPPED)) {
            val fresh = Crypto.randomBytes(32)
            val wrapped = cipher.doFinal(fresh)
            prefs.edit().putString(PREF_WRAPPED, Crypto.b64(wrapped)).putString(PREF_IV, Crypto.b64(cipher.iv)).commit()
            fresh
        } else {
            cipher.doFinal(Crypto.unb64(prefs.getString(PREF_WRAPPED, null)!!))
        }
        key = SecretKeySpec(raw, "AES")
        raw.fill(0)
        _unlocked.value = true
    }

    fun lock() {
        key = null
        _unlocked.value = false
    }

    private fun requireKey() = key ?: throw VaultLockedException()

    fun encryptBytes(plain: ByteArray, aad: ByteArray? = null): ByteArray = Crypto.encrypt(requireKey(), plain, aad)
    fun decryptBytes(data: ByteArray, aad: ByteArray? = null): ByteArray = Crypto.decrypt(requireKey(), data, aad)

    // ---- Notes ----------------------------------------------------------------------------

    private val converters = Converters()

    /** Stored form: content moves into [Note.sealed], visible fields are blanked. */
    fun seal(note: Note): Note {
        val payload = JSONObject()
            .put("title", note.title)
            .put("content", note.content)
            .put("items", converters.itemsToJson(note.items))
            .toString().toByteArray(Charsets.UTF_8)
        return note.copy(
            title = "", content = "", items = emptyList(),
            sealed = Crypto.b64(encryptBytes(payload, AAD_NOTE)),
        )
    }

    /** Readable form, only possible while unlocked. */
    fun open(note: Note): Note {
        val sealed = note.sealed ?: return note
        val json = JSONObject(String(decryptBytes(Crypto.unb64(sealed), AAD_NOTE), Charsets.UTF_8))
        return note.copy(
            title = json.optString("title"),
            content = json.optString("content"),
            items = converters.jsonToItems(json.optString("items", "[]")),
            sealed = null,
        )
    }
}
