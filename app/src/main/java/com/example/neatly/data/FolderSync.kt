package com.example.neatly.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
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
import com.example.neatly.sync.UnreachableException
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
    /** The folder's name, or the Google account's email address. */
    val place: String? = null,
    val google: Boolean = false,
    val running: Boolean = false,
    val lastAt: Long = 0,
    /** Syncing has stopped until the person decides something. */
    val problem: SyncProblem? = null,
    /** The last sync didn't finish. It's tried again by itself. */
    val failed: Boolean = false,
    /** It didn't finish because Google can't be reached. */
    val offline: Boolean = false,
    val devices: List<OtherDevice> = emptyList(),
    val photosWaiting: Int = 0,
    val needsUpdate: Boolean = false,
    val tooBig: Int = 0,
    val unreadable: Int = 0,
)

/** Where the devices leave their files for each other. */
sealed interface SyncPlace {
    /** A folder the person picked, which an app such as Syncthing copies between devices. */
    data class Folder(val tree: Uri) : SyncPlace
    /** The hidden folder in a Google account's Drive. */
    data class Google(val email: String) : SyncPlace
}

/**
 * Syncs notes with other devices through a [SyncPlace]. [Syncer] does the work; this decides when, and keeps the rest of the app in step.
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
        val email = p.getString("google", null)
        _state.value = SyncState(on = p.getBoolean("on", false), place = email ?: p.getString("folder_name", null), google = email != null, lastAt = p.getLong("last_at", 0))
        if (isOn) watch(context.applicationContext)
    }

    private fun store(context: Context): RoomSyncStore = store ?: NotesRepository(context).let { repository ->
        RoomSyncStore(NeatlyDatabase.get(context), ImageStore.forSync(context)) { work -> NoteLocks.syncing(repository, work) }
    }.also { store = it }

    // ---- Turning it on and off -----------------------------------------------------------------

    enum class Found { /** Nothing's synced here yet. */ Nothing, Notes, /** Another device's files are here, but not all of them. */ StillCopying }

    private fun open(context: Context, place: SyncPlace) = when (place) {
        is SyncPlace.Folder -> TreeFolder(context.contentResolver, place.tree)
        is SyncPlace.Google -> GoogleDrive.folder(context, place.email)
    }

    /** Looks at a place the person just picked. Throws an [IOException] if it can't be used. */
    suspend fun look(context: Context, place: SyncPlace): Found = withContext(Dispatchers.IO) {
        if (place is SyncPlace.Folder)
            try { context.contentResolver.takePersistableUriPermission(place.tree, ACCESS) } catch (e: SecurityException) { throw IOException("Neatly can't write in that folder", e) }
        val folder = open(context, place)
        when {
            Syncer.keysIn(folder).isNotEmpty() -> Found.Notes
            folder.folders().any { SyncId.clean(it) == it } -> Found.StillCopying
            else -> Found.Nothing
        }
    }

    /** Gives back a folder that was looked at but not used. */
    fun letGo(context: Context, place: SyncPlace) {
        val tree = (place as? SyncPlace.Folder)?.tree ?: return
        if (tree.toString() != prefs(context).getString("folder", null) && tree != AutoBackup.state.value.folder)
            runCatching { context.contentResolver.releasePersistableUriPermission(tree, ACCESS) }
    }

    /**
     * Starts syncing in a place with no notes yet, or joins the devices already there ([join]). Throws
     * [SyncKey.WrongPassword], or an [IOException] if it changed meanwhile.
     */
    suspend fun turnOn(context: Context, place: SyncPlace, password: String, join: Boolean) {
        val app = context.applicationContext
        oneAtATime.withLock {
            withContext(Dispatchers.IO) {
                val folder = open(app, place)
                syncer = if (join) Syncer.join(store(app), folder, password, deviceName(app), version(app)) ?: throw IOException("The other device's files have gone")
                else try { Syncer.start(store(app), folder, password, deviceName(app), version(app)) } catch (e: IllegalStateException) { throw IOException("Another device has just started syncing there. Try again.", e) }
                remember(app, place)
                prefs(app).edit { putBoolean("on", true).remove("last_at") }
            }
        }
        _state.value = SyncState(on = true, place = name(place), google = place is SyncPlace.Google)
        watch(app)
        WorkManager.getInstance(app).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(needs()).build())
        scope.launch { run(app) }
    }

    /** A folder can be used without the internet. */
    private fun needs() = Constraints(requiredNetworkType = if (_state.value.google) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED)

    private fun name(place: SyncPlace) = when (place) {
        is SyncPlace.Folder -> DocumentsContract.getTreeDocumentId(place.tree).substringAfterLast(':').ifBlank { "Selected folder" }
        is SyncPlace.Google -> place.email
    }

    private fun remembered(context: Context): SyncPlace? = prefs(context).let { p ->
        p.getString("google", null)?.let(SyncPlace::Google) ?: p.getString("folder", null)?.let { SyncPlace.Folder(Uri.parse(it)) }
    }

    private fun remember(context: Context, place: SyncPlace) {
        val old = remembered(context)
        prefs(context).edit {
            remove("folder").remove("folder_name").remove("google")
            when (place) {
                is SyncPlace.Folder -> putString("folder", place.tree.toString()).putString("folder_name", name(place))
                is SyncPlace.Google -> putString("google", place.email)
            }
        }
        if (old != null && old != place) letGo(context, old)
    }

    /** Stops syncing. Notes stay on every device, and this one's files stay where they are for the others. */
    suspend fun turnOff(context: Context) {
        val app = context.applicationContext
        WorkManager.getInstance(app).run { cancelUniqueWork(WORK); cancelUniqueWork(WORK_SOON) }
        watching?.cancel()
        oneAtATime.withLock {
            withContext(Dispatchers.IO) { store(app).let { it.together { it.removeAllRecords() } } }
            syncer = null
            val old = remembered(app)
            prefs(app).edit { clear() }
            _state.value = SyncState()
            if (old != null) letGo(app, old)
        }
    }

    /** Points sync at the folder again after it was moved or Neatly lost its permission, or at the Google account after signing in again. */
    suspend fun changeFolder(context: Context, place: SyncPlace) {
        val app = context.applicationContext
        // Another account would have none of the other devices, and look as if this device's files had gone.
        val was = remembered(app)
        if (place is SyncPlace.Google && was is SyncPlace.Google && !place.email.equals(was.email, ignoreCase = true))
            throw IOException("That was ${place.email}. Sign in as ${was.email}, or turn off sync to use another account.")
        look(app, place)
        oneAtATime.withLock { remember(app, place); syncer = null }
        _state.update { it.copy(place = name(place), problem = null) }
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
        return syncer ?: Syncer.resume(store(context), open(context, remembered(context) ?: throw IOException("Sync isn't set up")), version(context)).also { syncer = it }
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
                        lastAt = now, problem = null, failed = false, offline = false, devices = report.devices, photosWaiting = report.photosWaiting,
                        needsUpdate = report.needsUpdate, tooBig = report.tooBig.size, unreadable = report.unreadable.size,
                    )
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: SyncStoppedException) {
                _state.update { it.copy(problem = e.problem) }
                true
            } catch (e: UnreachableException) {
                _state.update { it.copy(failed = true, offline = true) }
                false
            } catch (e: Exception) {
                android.util.Log.w("FolderSync", "Sync failed", e)
                _state.update { it.copy(failed = true, offline = false) }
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
     * Looks for other devices' changes while the app is on screen. Neither Android nor Google says when a
     * file changes, so this checks, less often if it's slow.
     */
    suspend fun whileOpen(context: Context) {
        val app = context.applicationContext
        while (true) {
            val start = System.currentTimeMillis()
            // Not cancelled partway if the app closes.
            if (isOn) scope.launch { run(app) }.join()
            delay(maxOf(if (_state.value.google) 30_000 else 20_000, 20 * (System.currentTimeMillis() - start)))
        }
    }

    /** Syncs even if the app is closed straight after. */
    fun soon(context: Context) {
        if (isOn) WorkManager.getInstance(context).enqueueUniqueWork(WORK_SOON, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(needs()).setInitialDelay(5, TimeUnit.SECONDS).build())
    }
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = if (FolderSync.run(applicationContext) || runAttemptCount >= 3) Result.success() else Result.retry()
}
