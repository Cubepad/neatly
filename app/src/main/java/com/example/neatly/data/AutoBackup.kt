package com.example.neatly.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.neatly.security.BackupCrypto
import com.example.neatly.security.Crypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class BackupFrequency(val label: String, val days: Long) {
    Off("Off", 0), Daily("Every day", 1), Weekly("Every week", 7),
}

data class AutoBackupState(
    val frequency: BackupFrequency = BackupFrequency.Off,
    /** Folder the user picked (a document tree uri we hold a permission for). */
    val folder: Uri? = null,
    val folderName: String? = null,
    val hasPassword: Boolean = false,
    val lastAt: Long = 0,
    val lastError: String? = null,
    val running: Boolean = false,
) {
    val ready get() = folder != null && hasPassword
}

/**
 * Encrypted automatic backups to a folder of your choice (on the device, an SD card, or a cloud
 * drive's folder). Each run writes a new password-protected file and keeps the newest [KEEP].
 * The password is stored on the device wrapped by an Android Keystore key, so backups can run
 * unattended; it is never written into the backup itself.
 */
object AutoBackup {
    private const val PREFS = "neatly_backup"
    private const val WORK = "neatly-auto-backup"
    private const val PW_ALIAS = "neatly_backup_pw"
    private const val PW_PREF = "backup_password"
    const val KEEP = 7
    const val EXTENSION = ".neatly"
    private const val PREFIX = "Neatly backup "

    private val _state = MutableStateFlow(AutoBackupState())
    val state: StateFlow<AutoBackupState> = _state.asStateFlow()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context) {
        val p = prefs(context)
        val folder = p.getString("folder", null)?.let(Uri::parse)
        _state.value = AutoBackupState(
            frequency = runCatching { BackupFrequency.valueOf(p.getString("frequency", "Off")!!) }.getOrDefault(BackupFrequency.Off),
            folder = folder,
            folderName = p.getString("folder_name", null),
            hasPassword = Crypto.securePrefs(context).contains(PW_PREF),
            lastAt = p.getLong("last_at", 0),
            lastError = p.getString("last_error", null),
            running = _state.value.running,
        )
    }

    fun setFolder(context: Context, tree: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(tree, flags)
        // Let go of the previous folder so we don't keep access we no longer need.
        _state.value.folder?.takeIf { it != tree }?.let { old ->
            runCatching { context.contentResolver.releasePersistableUriPermission(old, flags) }
        }
        val name = runCatching { DocumentsContract.getTreeDocumentId(tree).substringAfterLast(':').ifBlank { "Selected folder" } }.getOrNull()
        prefs(context).edit().putString("folder", tree.toString()).putString("folder_name", name).apply()
        load(context); schedule(context)
    }

    fun setFrequency(context: Context, frequency: BackupFrequency) {
        prefs(context).edit().putString("frequency", frequency.name).apply()
        load(context); schedule(context)
    }

    fun setPassword(context: Context, password: String) {
        require(password.length >= 8) { "Use at least 8 characters" }
        val wrapped = Crypto.encrypt(Crypto.appKey(PW_ALIAS), password.toByteArray(Charsets.UTF_8))
        Crypto.securePrefs(context).edit().putString(PW_PREF, Crypto.b64(wrapped)).apply()
        load(context); schedule(context)
    }

    private fun password(context: Context): String? = Crypto.securePrefs(context).getString(PW_PREF, null)?.let {
        runCatching { String(Crypto.decrypt(Crypto.appKey(PW_ALIAS), Crypto.unb64(it)), Charsets.UTF_8) }.getOrNull()
    }

    /** (Re)schedules the periodic job to match the settings, or cancels it. */
    fun schedule(context: Context) {
        val s = _state.value
        val wm = WorkManager.getInstance(context)
        if (s.frequency == BackupFrequency.Off || !s.ready) {
            wm.cancelUniqueWork(WORK)
            return
        }
        val request = PeriodicWorkRequestBuilder<BackupWorker>(s.frequency.days, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** Writes one encrypted backup now. Returns how many notes it contains. */
    suspend fun runNow(context: Context): Result<Int> = withContext(Dispatchers.IO) {
        load(context)
        val s = _state.value
        _state.value = s.copy(running = true)
        val result = runCatching {
            val tree = s.folder ?: error("Choose a folder first")
            val pw = password(context) ?: error("Set a backup password first")
            val (json, count) = NotesRepository(context).backupJson()
            val sealed = BackupCrypto.encrypt(json.toByteArray(Charsets.UTF_8), pw)

            val resolver = context.contentResolver
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val name = PREFIX + SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US).format(Date()) + EXTENSION
            val doc = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name)
                ?: error("Couldn't create a file in that folder")
            resolver.openOutputStream(doc, "wt")?.use { it.write(sealed) } ?: error("Couldn't write the backup")
            prune(context, tree)
            count
        }
        val p = prefs(context).edit()
        result.onSuccess { p.putLong("last_at", System.currentTimeMillis()).remove("last_error") }
            .onFailure { p.putString("last_error", it.message ?: "Backup failed") }
        p.apply()
        load(context)
        _state.value = _state.value.copy(running = false)
        result
    }

    /** Keeps only the newest [KEEP] backups Neatly made in the folder; other files are left alone. */
    private fun prune(context: Context, tree: Uri) {
        val resolver = context.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val ours = mutableListOf<Pair<String, String>>() // id to name
        resolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0); val name = c.getString(1) ?: continue
                if (name.startsWith(PREFIX) && name.endsWith(EXTENSION)) ours += id to name
            }
        }
        ours.sortedByDescending { it.second }.drop(KEEP).forEach { (id, _) ->
            runCatching { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, id)) }
        }
    }
}

class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        AutoBackup.runNow(applicationContext).fold(
            onSuccess = { Result.success() },
            onFailure = { if (runAttemptCount < 3) Result.retry() else Result.failure() },
        )
}
