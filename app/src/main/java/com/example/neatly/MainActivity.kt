package com.example.neatly

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import android.os.SystemClock
import com.example.neatly.security.Vault
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import android.graphics.Color
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import com.example.neatly.data.ThemeMode
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.neatly.data.FolderSync
import kotlinx.coroutines.launch
import com.example.neatly.ui.NeatlyViewModel
import com.example.neatly.ui.Screen
import com.example.neatly.ui.theme.NeatlyTheme

class MainActivity : FragmentActivity() {

    private var backgroundedAt = 0L

    private val vm: NeatlyViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIntent(intent)
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { FolderSync.whileOpen(this@MainActivity) } }

        setContent {
            val settings by vm.settings.collectAsStateWithLifecycle()
            val dark = when (settings.themeMode) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
            }
            // Re-apply edge-to-edge whenever the app's own light/dark choice changes, so the
            // status & navigation bar icons flip with it (not just with the system setting).
            DisposableEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                )
                onDispose {}
            }
            NeatlyTheme(settings) {
                NeatlyApp(vm)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        backgroundedAt = SystemClock.elapsedRealtime()
        FolderSync.soon(this)
    }

    override fun onStart() {
        super.onStart()
        // Locked notes lock themselves again if you've been away for more than 30 seconds.
        val grace = vm.settings.value.vaultLockSeconds * 1000L
        if (backgroundedAt != 0L && Vault.unlocked.value && SystemClock.elapsedRealtime() - backgroundedAt >= grace) {
            vm.lockVault()
        }
        // App lock uses the same delay.
        if (backgroundedAt != 0L && vm.settings.value.appLock && SystemClock.elapsedRealtime() - backgroundedAt >= grace) {
            vm.appLocked.value = true
        }
        backgroundedAt = 0L
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Launcher shortcuts, share-to-Neatly and reminder notifications all land here. */
    private fun handleIntent(intent: Intent?) {
        intent ?: return
        // Reopening from the recents list hands over the original share again; it's already a note.
        val fromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (fromRecents && intent.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) return
        val openId = intent.getLongExtra(EXTRA_OPEN_NOTE, -1L)
        // Only the few known start actions are accepted; anything else is ignored.
        val start = intent.getStringExtra(EXTRA_START)?.takeIf {
            it in setOf(com.example.neatly.widget.WidgetStart.ADD_ITEM, com.example.neatly.widget.WidgetStart.DICTATE, com.example.neatly.widget.WidgetStart.CAMERA)
        }
        when {
            openId > 0 -> openFresh(Screen.Editor(openId, start = start))
            intent.action == ACTION_NEW_NOTE -> { reset(); vm.newNote(start = start) }
            intent.action == ACTION_NEW_CHECKLIST -> { reset(); vm.newNote(checklist = true, start = start) }
            intent.action == Intent.ACTION_SEND && intent.type?.startsWith("image/") == true -> {
                val uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                reset()
                vm.newNoteWithImages(listOfNotNull(uri), intent.getStringExtra(Intent.EXTRA_TEXT))
            }
            intent.action == Intent.ACTION_SEND_MULTIPLE && intent.type?.startsWith("image/") == true -> {
                val uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                reset()
                vm.newNoteWithImages(uris)
            }
            intent.action == Intent.ACTION_SEND && intent.type == "text/plain" -> {
                val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
                val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty().take(100_000)
                val shared = listOfNotNull(subject?.takeIf { it.isNotBlank() && it !in text }, text).joinToString("\n\n")
                if (shared.isNotBlank()) { reset(); vm.newNote(text = shared) }
            }
        }
    }

    private fun reset() {
        while (vm.backStack.size > 1) vm.backStack.removeAt(vm.backStack.lastIndex)
    }

    private fun openFresh(screen: Screen) {
        reset()
        vm.navigate(screen)
    }

    companion object {
        const val EXTRA_OPEN_NOTE = "open_note"
        const val EXTRA_START = "start"
        const val ACTION_NEW_NOTE = "com.example.neatly.NEW_NOTE"
        const val ACTION_NEW_CHECKLIST = "com.example.neatly.NEW_CHECKLIST"
    }
}
