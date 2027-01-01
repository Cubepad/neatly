package com.example.neatly.sync

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * The hidden folder Google Drive gives Neatly, by the rules in spec/sync.md. What's in it is remembered,
 * and [folders], which is how every sync starts, asks only for what's changed.
 *
 * [token] gives an access token, or a new one if the last was refused.
 */
class DriveFolder(private val http: OkHttpClient, private val token: (renew: Boolean) -> String) : SyncFolder {
    private class Item(val id: String, val path: String, val size: Long, val modified: Long)
    private class Kept(val of: Item, val data: ByteArray) { fun data(i: Item) = data.takeIf { of.id == i.id && of.modified == i.modified } }

    private val lock = Any()
    private val items = HashMap<String, Item>() // By id.
    private var shown = HashMap<String, HashMap<String, Item>>() // By folder, then name.
    private val ready = ConcurrentHashMap<String, Kept>()
    private val small = ConcurrentHashMap<String, Kept>()
    private val newIds = ArrayDeque<String>()
    private var changesFrom: String? = null
    private var listedAt = 0L
    @Volatile private var down = false

    /** Milliseconds to wait before the first retry. It doubles each time. */
    var firstWait = 1_000L

    override val atOnce get() = 4
    /** It's always there. If it can't be reached, [folders] says so. */
    override val exists get() = true

    // ---- What's in it --------------------------------------------------------------------------

    override fun folders(): List<String> {
        down = false
        val age = System.currentTimeMillis() - listedAt
        if (changesFrom == null || age !in 0..6 * 60 * 60_000L || !update()) listAll()
        synchronized(lock) {
            shown = HashMap()
            items.values.forEach(::show)
            return shown.keys.map { it.substringBefore('/') }.distinct()
        }
    }

    override fun files(folder: String): List<FileEntry> = synchronized(lock) { shown[folder]?.map { (name, i) -> FileEntry(name, i.size, i.modified) }.orEmpty() }

    /** Two files can have one name. The one changed last counts. */
    private fun show(i: Item) {
        val folder = i.path.substringBeforeLast('/', "").ifEmpty { return }
        shown.getOrPut(folder) { HashMap() }.merge(i.path.substringAfterLast('/'), i) { a, b -> maxOf(a, b, compareBy<Item> { it.modified }.thenBy { it.id }) }
    }

    private fun find(path: String): Item? = synchronized(lock) { shown[path.substringBeforeLast('/', "")]?.get(path.substringAfterLast('/')) }

    private fun item(file: Any?, id: String? = null): Item? {
        val f = file as? Map<*, *> ?: return null
        val modified = try { Instant.parse(f["modifiedTime"] as? String ?: "").toEpochMilli() } catch (e: java.time.DateTimeException) { 0 }
        return Item(id ?: f["id"] as? String ?: return null, f["name"] as? String ?: return null, (f["size"] as? String)?.toLongOrNull() ?: 0, modified)
    }

    private fun listAll() {
        // The token comes first, so a change made while listing is seen next time.
        val from = get("drive/v3/changes/startPageToken").json()["startPageToken"] as? String ?: throw strange()
        val all = ArrayList<Item>()
        var page: String? = null
        do {
            val o = get("drive/v3/files", "spaces" to HIDDEN, "pageSize" to "1000", "fields" to "nextPageToken,files($FIELDS)", "pageToken" to page).json()
            (o["files"] as? List<*>)?.mapNotNullTo(all) { item(it) }
            page = o["nextPageToken"] as? String
        } while (page != null)
        synchronized(lock) { items.clear(); all.associateByTo(items) { it.id } }
        changesFrom = from
        listedAt = System.currentTimeMillis()
    }

    /** Asks what's changed since last time. False if Drive no longer knows. */
    private fun update(): Boolean {
        val changed = LinkedHashMap<String, Item?>()
        var page = changesFrom!!
        while (true) {
            val answer = get("drive/v3/changes", "spaces" to HIDDEN, "pageSize" to "1000", "includeRemoved" to "true",
                "fields" to "nextPageToken,newStartPageToken,changes(fileId,removed,file($FIELDS))", "pageToken" to page, refusedIsFine = true)
            if (answer.status != 200) return false
            val o = answer.json()
            for (c in o["changes"] as? List<*> ?: emptyList<Any?>()) {
                val id = (c as? Map<*, *>)?.get("fileId") as? String ?: continue
                changed[id] = if (c["removed"] == true) null else item(c["file"], id)
            }
            val next = o["nextPageToken"] as? String
            page = next ?: o["newStartPageToken"] as? String ?: return false
            if (next == null) break
        }
        changesFrom = page
        synchronized(lock) { for ((id, i) in changed) if (i == null) items.remove(id) else items[id] = i }
        return true
    }

    // ---- Reading -------------------------------------------------------------------------------

    /** Downloads several files at once, so that reading them one at a time isn't slow. */
    override suspend fun expect(paths: Collection<String>) {
        ready.clear()
        val size = AtomicLong()
        together(paths, atOnce) { path ->
            val i = find(path) ?: return@together
            if (size.addAndGet(i.size) > READY_BYTES) return@together // Read on its own when it's needed.
            try { download(i)?.let { ready[path] = Kept(i, it) } } catch (e: IOException) { /* Reading it says so. */ }
        }
    }

    override fun read(path: String, max: Int): ByteArray? {
        val i = find(path)?.takeIf { it.size <= max } ?: return null
        // Every sync looks at each device's own two small files.
        val keep = path.endsWith("/key.json") || path.endsWith("/device.nsync")
        (if (keep) small[path] else ready.remove(path))?.data(i)?.let { return it }
        val data = download(i)?.takeIf { it.size <= max } ?: return null
        if (keep) small[path] = Kept(i, data)
        return data
    }

    private fun download(i: Item): ByteArray? = get("drive/v3/files/${i.id}", "alt" to "media", size = i.size).takeIf { it.status == 200 }?.body

    // ---- Writing -------------------------------------------------------------------------------

    override fun write(path: String, data: ByteArray) {
        val saved = find(path)?.let { upload(it.id, null, data) } ?: newId().let { id ->
            // Refused as a duplicate means an earlier try did work, and only its answer was lost.
            upload(id, path, data) ?: upload(id, null, data)
        } ?: throw IOException("Google Drive wouldn't take a file")
        val i = Item(saved.id, path, saved.size, saved.modified)
        synchronized(lock) { items[i.id] = i; show(i) }
    }

    /** Makes a file if it's given a path, otherwise replaces one. Null if it's already there, or isn't. */
    private fun upload(id: String, path: String?, data: ByteArray): Item? {
        val about = (if (path == null) "{}" else Json.write(linkedMapOf("id" to id, "name" to path, "mimeType" to "application/octet-stream", "parents" to listOf(HIDDEN)))).toRequestBody(JSON)
        val bytes = data.toRequestBody(BYTES)
        val method = if (path == null) "PATCH" else "POST"
        fun to(type: String) = "$API/upload/drive/v3/files${if (path == null) "/$id" else ""}".toHttpUrl().newBuilder().addQueryParameter("fields", FIELDS).addQueryParameter("uploadType", type).build()
        val answer = when {
            data.size > SMALL_UPLOAD -> {
                val start = send { Request.Builder().url(to("resumable")).method(method, about).header("X-Upload-Content-Length", data.size.toString()).build() }
                if (start.status != 200) start
                else (start.location ?: throw strange()).let { there -> send(data.size.toLong()) { Request.Builder().url(there).put(bytes).build() } }
            }
            path == null -> send(data.size.toLong()) { Request.Builder().url(to("media")).method(method, bytes).build() }
            else -> send(data.size.toLong()) { Request.Builder().url(to("multipart")).method(method, MultipartBody.Builder().setType(RELATED).addPart(about).addPart(bytes).build()).build() }
        }
        if (answer.status == 404 || answer.status == 409) return null
        return item(answer.json()) ?: throw strange()
    }

    private fun newId(): String = synchronized(newIds) {
        if (newIds.isEmpty()) (get("drive/v3/files/generateIds", "space" to HIDDEN, "count" to "100").json()["ids"] as? List<*>)?.filterIsInstanceTo(newIds, String::class.java)
        newIds.removeFirstOrNull() ?: throw strange()
    }

    override fun delete(path: String) {
        val gone = synchronized(lock) { items.values.filter { it.path == path || it.path.startsWith("$path/") } }
        for (i in gone) {
            send { Request.Builder().url("$API/drive/v3/files/${i.id}").delete().build() } // Not found is as good as deleted.
            synchronized(lock) {
                items.remove(i.id)
                val folder = i.path.substringBeforeLast('/', "")
                shown[folder]?.let { it.remove(i.path.substringAfterLast('/')); if (it.isEmpty()) shown.remove(folder) }
            }
        }
    }

    // ---- Talking to Google ---------------------------------------------------------------------

    /** The email address of the account, to show which one it is. */
    fun account(): String = (get("drive/v3/about", "fields" to "user(emailAddress)").json()["user"] as? Map<*, *>)?.get("emailAddress") as? String ?: throw strange()

    private class Answer(val status: Int, val body: ByteArray, val location: String?) {
        fun json(): Map<*, *> = (if (status == 200) parse(body) else null) ?: throw strange()
        val reason get() = ((((parse(body)?.get("error") as? Map<*, *>)?.get("errors") as? List<*>)?.firstOrNull()) as? Map<*, *>)?.get("reason") as? String
        private fun parse(b: ByteArray) = try { Json.parse(b.decodeToString()) as? Map<*, *> } catch (e: Json.Invalid) { null }
    }

    private fun get(path: String, vararg query: Pair<String, String?>, size: Long = 0, refusedIsFine: Boolean = false): Answer {
        val url = "$API/$path".toHttpUrl().newBuilder().apply { for ((k, v) in query) if (v != null) addQueryParameter(k, v) }.build()
        return send(size, refusedIsFine) { Request.Builder().url(url).build() }
    }

    /**
     * Sends a request, trying again where that could help. Comes back for success, "not found" and "already
     * there"; anything else throws. [size] is of what's sent or fetched, to know how long to wait.
     */
    private fun send(size: Long = 0, refusedIsFine: Boolean = false, make: () -> Request): Answer {
        var renew = false
        var wait = firstWait
        fun pause() { Thread.sleep(wait + Random.nextLong(wait + 1)); wait *= 2 }
        var attempt = 0
        while (true) {
            attempt++
            if (down) throw UnreachableException()
            val access = token(renew)
            val answer = try {
                val call = http.newCall(make().newBuilder().header("Authorization", "Bearer $access").build())
                call.timeout().timeout(30 + size / 30_000, TimeUnit.SECONDS)
                call.execute().use { Answer(it.code, it.body.bytes(), it.header("Location")) }
            } catch (e: IOException) {
                if (attempt >= 3) { down = true; throw UnreachableException(e) }
                pause(); continue
            }
            if (answer.status in 200..299 || answer.status == 404 || answer.status == 409) return answer
            val reason = answer.reason
            when {
                answer.status == 401 -> { if (renew) throw SyncStoppedException(SyncProblem.SignedOut); renew = true }
                reason == "storageQuotaExceeded" -> throw SyncStoppedException(SyncProblem.StorageFull)
                reason == "insufficientPermissions" -> throw SyncStoppedException(SyncProblem.SignedOut)
                answer.status == 429 || answer.status >= 500 || reason == "rateLimitExceeded" || reason == "userRateLimitExceeded" -> {
                    if (attempt >= 6) { down = true; throw UnreachableException() }
                    pause()
                }
                refusedIsFine -> return answer
                else -> throw IOException("Google Drive refused (${answer.status} $reason)")
            }
        }
    }

    private companion object {
        const val API = "https://www.googleapis.com"
        const val HIDDEN = "appDataFolder"
        const val FIELDS = "id,name,size,modifiedTime"
        const val SMALL_UPLOAD = 5 * 1024 * 1024
        const val READY_BYTES = 16 * 1024 * 1024
        val JSON = "application/json; charset=utf-8".toMediaType()
        val BYTES = "application/octet-stream".toMediaType()
        val RELATED = "multipart/related".toMediaType()
        fun strange() = IOException("Google Drive gave an answer Neatly doesn't understand")
    }
}
