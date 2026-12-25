package com.example.neatly.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.core.content.edit
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.neatly.sync.OtherDevice
import com.example.neatly.sync.RoomSyncStore
import com.example.neatly.sync.SyncKey
import com.example.neatly.sync.SyncProblem
import com.example.neatly.sync.SyncStoppedException
import com.example.neatly.sync.Syncer
import com.example.neatly.sync.TreeFolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

data class SyncState(
    val on: Boolean = false,
    val folderName: String? = null,
    val running: Boolean = false,
    val lastAt: Long = 0,
    /** Syncing has stopped until the person decides something. */
    val problem: SyncProblem? = null,
    /** The last sync didn't finish. It's tried again by itself. */
    val failed: Boolean = false,
    val devices: List<OtherDevice> = emptyList(),
    val photosWaiting: Int = 0,
    val needsUpdate: Boolean = false,
    val tooBig: Int = 0,
    val unreadable: Int = 0,
)

/**
 * Syncs notes with other devices through a folder the person picked, which an app such as Syncthing
 * copies between them. [Syncer] does the work; this decides when, and keeps the rest of the app in step.
 */
object FolderSync {
    private const val PREFS = "neatly_sync"
    private const val WORK = "neatly-sync"
    private const val WORK_SOON = "neatly-sync-soon"
    private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private val _state = MutableStateFlow(SyncState())
    val state: StateFlow<SyncState> = _state.asStateFlow()
    val isOn get() = _state.value.on

    /** Notes also edited on another device (note id to device name), whose other text went to Version history. Cleared once shown. */
    val conflicts = MutableStateFlow<List<Pair<String, String>>>(emptyList())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val oneAtATime = Mutex()
    private var syncer: Syncer? = null
    private var store: RoomSyncStore? = null
    private var watching: Job? = null

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun version(context: Context) = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    private fun deviceName(context: Context) =
        android.provider.Settings.Global.getString(context.contentResolver, android.provider.Settings.Global.DEVICE_NAME)?.trim()?.take(60)?.ifBlank { null } ?: Build.MODEL

    fun load(context: Context) {
        val p = prefs(context)
        _state.value = SyncState(on = p.getBoolean("on", false), folderName = p.getString("folder_name", null), lastAt = p.getLong("last_at", 0))
        if (isOn) watch(context.applicationContext)
    }

    private fun store(context: Context): RoomSyncStore = store ?: NotesRepository(context).let { repository ->
        RoomSyncStore(NeatlyDatabase.get(context), ImageStore.forSync(context)) { work -> NoteLocks.syncing(repository, work) }
    }.also { store = it }

    // ---- Turning it on and off -----------------------------------------------------------------

    enum class Found { /** Nothing's synced here yet. */ Nothing, Notes, /** Another device's files are here, but not all of them. */ StillCopying }

    /** Looks at a folder the person just picked. Throws an [IOException] if it can't be used. */
    suspend fun look(context: Context, tree: Uri): Found = withContext(Dispatchers.IO) {
        try { context.contentResolver.takePersistableUriPermission(tree, ACCESS) } catch (e: SecurityException) { throw IOException("Neatly can't write in that folder", e) }
        val folder = TreeFolder(context.contentResolver, tree)
        when {
            Syncer.keysIn(folder).isNotEmpty() -> Found.Notes
            folder.folders().any { SyncId.clean(it) == it } -> Found.StillCopying
            else -> Found.Nothing
        }
    }

    /** Gives back a folder that was looked at but not used. */
    fun letGo(context: Context, tree: Uri) {
        if (tree.toString() != prefs(context).getString("folder", null) && tree != AutoBackup.state.value.folder)
            runCatching { context.contentResolver.releasePersistableUriPermission(tree, ACCESS) }
    }

    /**
     * Starts syncing in a folder with no notes yet, or joins the devices already there ([join]). Throws
     * [SyncKey.WrongPassword], or an [IOException] if the folder changed meanwhile.
     */
    suspend fun turnOn(context: Context, tree: Uri, password: String, join: Boolean) {
        val app = context.applicationContext
        oneAtATime.withLock {
            withContext(Dispatchers.IO) {
                val folder = TreeFolder(app.contentResolver, tree)
                syncer = if (join) Syncer.join(store(app), folder, password, deviceName(app), version(app)) ?: throw IOException("The other device's files have gone from that folder")
                else try { Syncer.start(store(app), folder, password, deviceName(app), version(app)) } catch (e: IllegalStateException) { throw IOException("Another device has just started syncing there. Choose the folder again.", e) }
                remember(app, tree)
                prefs(app).edit { putBoolean("on", true).remove("last_at") }
            }
        }
        _state.value = SyncState(on = true, folderName = name(tree))
        watch(app)
        WorkManager.getInstance(app).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).build())
        scope.launch { run(app) }
    }

    private fun name(tree: Uri) = DocumentsContract.getTreeDocumentId(tree).substringAfterLast(':').ifBlank { "Selected folder" }
    private fun remember(context: Context, tree: Uri) {
        val old = prefs(context).getString("folder", null)?.let(Uri::parse)
        prefs(context).edit { putString("folder", tree.toString()).putString("folder_name", name(tree)) }
        if (old != null && old != tree) letGo(context, old)
    }

    /** Stops syncing. Notes stay on every device, and this one's files stay in the folder for the others. */
    suspend fun turnOff(context: Context) {
        val app = context.applicationContext
        WorkManager.getInstance(app).run { cancelUniqueWork(WORK); cancelUniqueWork(WORK_SOON) }
        watching?.cancel()
        oneAtATime.withLock {
            withContext(Dispatchers.IO) { store(app).let { it.together { it.removeAllRecords() } } }
            syncer = null
            val old = prefs(app).getString("folder", null)?.let(Uri::parse)
            prefs(app).edit { clear() }
            _state.value = SyncState()
            if (old != null) letGo(app, old)
        }
    }

    /** Points sync at the folder again after it was moved, or after Neatly lost its permission. */
    suspend fun changeFolder(context: Context, tree: Uri) {
        val app = context.applicationContext
        look(app, tree)
        oneAtATime.withLock { remember(app, tree); syncer = null }
        _state.update { it.copy(folderName = name(tree), problem = null) }
        run(app)
    }

    suspend fun changePassword(context: Context, password: String) = change(context) { it.changePassword(password) }
    /** After [SyncProblem.TwoKeys]: takes the key of the devices this one should have joined. */
    suspend fun joinOthers(context: Context, password: String) = change(context) { it.useOtherKey(password) }
    /** After [SyncProblem.OwnFilesMissing]: puts this device's files back. */
    suspend fun writeAgain(context: Context) = change(context) { it.writeAllAgain() }
    suspend fun removeDevice(context: Context, id: String) = change(context) { it.removeDevice(id) }

    private suspend fun change(context: Context, work: suspend (Syncer) -> Unit) {
        val app = context.applicationContext
        oneAtATime.withLock { withContext(Dispatchers.IO) { work(current(app) ?: throw IOException("Sync is off")) } }
        run(app)
    }

    // ---- Syncing -------------------------------------------------------------------------------

    private suspend fun current(context: Context): Syncer? {
        if (!prefs(context).getBoolean("on", false)) return null
        return syncer ?: Syncer.resume(store(context), TreeFolder(context.contentResolver, Uri.parse(prefs(context).getString("folder", null))), version(context)).also { syncer = it }
    }

    /** Syncs now. Returns false if it should be tried again. */
    suspend fun run(context: Context): Boolean = oneAtATime.withLock {
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val s = current(app) ?: return@withContext true
            val store = store(app)
            // Most syncs find nothing and take a moment. Don't flash up a message for those.
            val slow = scope.launch { delay(600); _state.update { it.copy(running = true) } }
            try {
                val report = s.sync { r ->
                    NotesRepository(app).synced(r.changedNotes, store.removedRows.toList())
                    store.removedRows.clear()
                    if (r.conflicts.isNotEmpty()) conflicts.update { (it + r.conflicts).distinct() }
                }
                val now = System.currentTimeMillis()
                prefs(app).edit { putLong("last_at", now) }
                _state.update {
                    it.copy(
                        lastAt = now, problem = null, failed = false, devices = report.devices, photosWaiting = report.photosWaiting,
                        needsUpdate = report.needsUpdate, tooBig = report.tooBig.size, unreadable = report.unreadable.size,
                    )
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: SyncStoppedException) {
                _state.update { it.copy(problem = e.problem) }
                true
            } catch (e: Exception) {
                android.util.Log.w("FolderSync", "Sync failed", e)
                _state.update { it.copy(failed = true) }
                false
            } finally {
                withContext(NonCancellable) { slow.cancelAndJoin() }
                _state.update { it.copy(running = false) }
            }
        }
    }

    /** Syncs a few seconds after notes last changed, wherever in the app that was. */
    @OptIn(FlowPreview::class)
    private fun watch(app: Context) {
        watching?.cancel()
        watching = scope.launch {
            NeatlyDatabase.get(app).invalidationTracker.createFlow("notes", "labels", "deletions", emitInitialState = false).debounce(5_000).collect { scope.launch { run(app) }.join() }
        }
    }

    /**
     * Looks for other devices' changes while the app is on screen. Android can't say when a file in the
     * folder changes, so this checks, less often if it's slow.
     */
    suspend fun whileOpen(context: Context) {
        val app = context.applicationContext
        while (true) {
            val start = System.currentTimeMillis()
            // Not cancelled partway if the app closes.
            if (isOn) scope.launch { run(app) }.join()
            delay(maxOf(20_000, 20 * (System.currentTimeMillis() - start)))
        }
    }

    /** Syncs even if the app is closed straight after. */
    fun soon(context: Context) {
        if (isOn) WorkManager.getInstance(context).enqueueUniqueWork(WORK_SOON, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<SyncWorker>().setInitialDelay(5, TimeUnit.SECONDS).build())
    }
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = if (FolderSync.run(applicationContext) || runAttemptCount >= 3) Result.success() else Result.retry()
}
