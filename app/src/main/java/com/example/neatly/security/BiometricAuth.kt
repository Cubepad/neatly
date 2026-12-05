package com.example.neatly.security

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Shows the system biometric / screen-lock prompt bound to the vault's Keystore key. The vault
 * key can only be unwrapped with the cipher this prompt authorises, so there's no way around it
 * in software.
 */
fun authenticateVault(
    activity: FragmentActivity,
    onSuccess: () -> Unit,
    onError: (String) -> Unit,
) {
    val firstTime = !Vault.isSetUp(activity)
    val cipher = Vault.cipherForAuth(activity) ?: run {
        onError("Locked notes can't be opened because this phone's screen lock was removed or reset.")
        return
    }
    val prompt = BiometricPrompt(
        activity,
        ContextCompat.getMainExecutor(activity),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val c = result.cryptoObject?.cipher
                if (c == null) { onError("Couldn't verify it's you"); return }
                runCatching { Vault.completeAuth(activity, c) }
                    .onSuccess { onSuccess() }
                    .onFailure { onError("Couldn't unlock your locked notes") }
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val cancelled = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_CANCELED
                if (!cancelled) onError(errString.toString())
            }
        },
    )
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle(if (firstTime) "Set up Locked notes" else "Unlock Locked notes")
        .setSubtitle(if (firstTime) "Confirm it's you to create your private space" else "Use your fingerprint, face or screen lock")
        .setAllowedAuthenticators(Vault.AUTHENTICATORS)
        .build()
    prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
}

/** A plain "confirm it's you" prompt (used by App lock). Cancelling just leaves things locked. */
fun authenticateUser(
    activity: FragmentActivity,
    title: String,
    subtitle: String,
    onSuccess: () -> Unit,
    onError: (String) -> Unit = {},
) {
    val prompt = BiometricPrompt(
        activity,
        ContextCompat.getMainExecutor(activity),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val cancelled = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_CANCELED
                if (!cancelled) onError(errString.toString())
            }
        },
    )
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setSubtitle(subtitle)
        .setAllowedAuthenticators(Vault.AUTHENTICATORS)
        .build()
    runCatching { prompt.authenticate(info) }.onFailure { onError("Set up a screen lock on this device first") }
}

/** Counts screens that want FLAG_SECURE so overlapping transitions don't clear it early. */
private object SecureFlag {
    var count = 0
}

/**
 * While [enabled], the window is marked secure: no screenshots, no screen recording, and a blank
 * thumbnail in Recents, so locked notes don't leak through the app switcher.
 */
@Composable
fun SecureWindow(enabled: Boolean) {
    val activity = LocalActivity.current ?: return
    DisposableEffect(enabled) {
        if (enabled) {
            SecureFlag.count++
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {
            if (enabled) {
                SecureFlag.count = (SecureFlag.count - 1).coerceAtLeast(0)
                if (SecureFlag.count == 0) activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }
}
