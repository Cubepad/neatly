package com.example.neatly

import com.example.neatly.sync.Json
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.io.IOException
import java.time.Instant
import java.util.TreeMap

/** Enough of Google Drive to sync through, for any number of devices on one account. It can be made to misbehave. Windows' tests have the same one. */
internal class FakeDrive {
    class Item(val name: String, val data: ByteArray, val modified: Long)

    val files = TreeMap<String, Item>()
    private val changes = ArrayList<String>() // Ids, in order.
    private val uploads = ArrayList<Pair<String, String>>()
    private var clock = Instant.parse("2027-01-01T00:00:00Z").toEpochMilli()
    private var ids = 0

    /** Every request, as "GET /path". */
    val requests = ArrayList<String>()
    /** An answer to give instead of the real one. */
    @Volatile var instead: (Request) -> Pair<Int, String>? = { null }
    /** Called after a request has worked. True loses the answer. */
    @Volatile var lose: (Request) -> Boolean = { false }
    @Volatile var offline = false
    @Volatile var access = "access-1"
    var pageSize = 1000

    val http: OkHttpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val r = chain.request()
        if (offline) throw IOException("offline")
        synchronized(this) { requests += r.method + " " + r.url.encodedPath }
        val (status, body, location) = instead(r)?.let { Triple(it.first, refusal(it.second), null) } ?: synchronized(this) { answer(r) }
        if (lose(r)) throw IOException("lost")
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(status).message("-").body(body.toResponseBody()).apply { if (location != null) header("Location", location) }.build()
    }).build()

    private fun refusal(reason: String) = Json.write(mapOf("error" to mapOf("errors" to listOf(mapOf("reason" to reason))))).toByteArray()
    fun put(name: String, data: ByteArray) = "id${++ids}".also { save(it, name, data) }
    private fun save(id: String, name: String, data: ByteArray) { clock += 7; files[id] = Item(name, data, clock); changes += id }

    private fun show(id: String, i: Item) = mapOf("id" to id, "name" to i.name, "size" to i.data.size.toString(), "modifiedTime" to Instant.ofEpochMilli(i.modified).toString())
    private fun ok(o: Any?) = Triple(200, Json.write(o).toByteArray(), null as String?)
    private fun no(status: Int, reason: String) = Triple(status, refusal(reason), null as String?)

    private fun answer(r: Request): Triple<Int, ByteArray, String?> {
        val path = r.url.encodedPath
        val q = r.url.queryParameterNames.associateWith { r.url.queryParameter(it)!! }
        val body = Buffer().also { r.body?.writeTo(it) }.readByteArray()
        if (r.header("Authorization") != "Bearer $access") return no(401, "authError")
        if (path.startsWith("/session/")) { val (id, name) = uploads[path.substringAfterLast('/').toInt()]; save(id, name, body); return ok(show(id, files.getValue(id))) }
        val skip = q["pageToken"]?.toInt() ?: 0
        fun hidden(key: String = "spaces") = check(q[key] == "appDataFolder") { "Asked for the whole Drive: ${r.url}" }
        fun session(id: String, name: String): Triple<Int, ByteArray, String?> { uploads += id to name; return Triple(200, ByteArray(0), "https://upload.test/session/${uploads.size - 1}") }
        val id = path.substringAfterLast('/')
        return when {
            path == "/drive/v3/about" -> ok(mapOf("user" to mapOf("emailAddress" to "sam@example.com")))
            path == "/drive/v3/changes/startPageToken" -> ok(mapOf("startPageToken" to changes.size.toString()))
            path == "/drive/v3/files/generateIds" -> { hidden("space"); ok(mapOf("ids" to List(100) { "id${++ids}" })) }
            path == "/drive/v3/files" -> {
                hidden()
                val some = files.entries.drop(skip).take(pageSize).map { show(it.key, it.value) }
                ok(mapOf("files" to some) + if (skip + pageSize < files.size) mapOf("nextPageToken" to "${skip + pageSize}") else emptyMap())
            }
            path == "/drive/v3/changes" -> {
                hidden()
                val some = changes.drop(skip).take(pageSize)
                val end = skip + some.size
                ok(mapOf("changes" to some.map { i -> files[i]?.let { mapOf("fileId" to i, "removed" to false, "file" to show(i, it)) } ?: mapOf("fileId" to i, "removed" to true) }, (if (end < changes.size) "nextPageToken" else "newStartPageToken") to "$end"))
            }
            r.method == "GET" -> files[id]?.let { Triple(200, it.data, null) } ?: no(404, "notFound")
            r.method == "DELETE" -> if (files.remove(id) == null) no(404, "notFound") else { changes += id; Triple(204, ByteArray(0), null) }
            r.method == "PATCH" -> {
                val was = files[id]
                if (was == null) no(404, "notFound") else if (q["uploadType"] == "resumable") session(id, was.name)
                else if (body.size > 5 * 1024 * 1024) no(413, "uploadTooLarge") else { save(id, was.name, body); ok(show(id, files.getValue(id))) }
            }
            else -> {
                val (about, data) = if (q["uploadType"] == "multipart") parts(r, body) else listOf(body, ByteArray(0))
                val o = Json.parse(about.decodeToString()) as Map<*, *>
                val new = o["id"] as String
                val name = o["name"] as String
                check(o["parents"] == listOf("appDataFolder")) { "Not in the hidden folder" }
                if (new in files) no(409, "fileIdInUse") else if (q["uploadType"] == "resumable") session(new, name)
                else if (data.size > 5 * 1024 * 1024) no(413, "uploadTooLarge") else { save(new, name, data); ok(show(new, files.getValue(new))) }
            }
        }
    }

    private fun parts(r: Request, body: ByteArray): List<ByteArray> {
        val type = r.body!!.contentType()!!
        check(type.type == "multipart" && type.subtype == "related")
        val text = body.toString(Charsets.ISO_8859_1)
        return text.split("--" + type.parameter("boundary")).drop(1).take(2).map { it.substringAfter("\r\n\r\n").removeSuffix("\r\n").toByteArray(Charsets.ISO_8859_1) }
    }
}
