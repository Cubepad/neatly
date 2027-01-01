package com.example.neatly.data

import androidx.compose.runtime.Immutable
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.Charset

/** Cached title / description / image for a link found in a note. */
@Immutable
@Entity(tableName = "link_previews")
data class LinkPreview(
    @PrimaryKey val url: String,
    val title: String? = null,
    val description: String? = null,
    val imageUrl: String? = null,
    val siteName: String? = null,
    val fetchedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "0") val failed: Boolean = false,
) {
    val host: String get() = hostOf(url)
}

fun hostOf(url: String): String =
    runCatching { URI(url).host?.removePrefix("www.") }.getOrNull() ?: url.substringAfter("://").substringBefore('/')

@Dao
interface LinkPreviewDao {
    @Query("SELECT * FROM link_previews WHERE url IN (:urls)")
    fun observe(urls: List<String>): Flow<List<LinkPreview>>

    @Query("SELECT * FROM link_previews")
    fun observeAll(): Flow<List<LinkPreview>>

    @Query("SELECT * FROM link_previews WHERE url = :url")
    suspend fun get(url: String): LinkPreview?

    @Upsert
    suspend fun upsert(preview: LinkPreview)
}

/**
 * Fetches a page's Open Graph metadata. Only the start of the page is read, nothing is
 * executed, and no cookies or personal details are sent.
 */
object LinkFetcher {
    private const val MAX_BYTES = 400_000

    /** Says nothing about you or your phone. Some sites refuse anything that doesn't say what it is. */
    const val USER_AGENT = "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 (KHTML, like Gecko) Mobile LinkPreview"

    suspend fun fetch(url: String): LinkPreview = withContext(Dispatchers.IO) {
        runCatching { fetchInternal(url) }.getOrElse { LinkPreview(url, failed = true) }
    }

    /**
     * Only plain web links to public hosts. A note (or a page's redirect) can't point us at
     * file://, content://, localhost or devices on your home network.
     */
    private fun checkSafe(url: URL) {
        require(url.protocol == "https" || url.protocol == "http") { "Unsupported scheme" }
        val host = url.host ?: error("No host")
        require(host.isNotBlank() && !host.equals("localhost", ignoreCase = true)) { "Local host" }
        java.net.InetAddress.getAllByName(host).forEach { addr ->
            require(
                !addr.isLoopbackAddress && !addr.isSiteLocalAddress && !addr.isLinkLocalAddress &&
                    !addr.isAnyLocalAddress && !addr.isMulticastAddress &&
                    !(addr is java.net.Inet6Address && (addr.address[0].toInt() and 0xfe) == 0xfc)
            ) { "Private address" }
        }
    }

    private fun fetchInternal(original: String): LinkPreview {
        var current = original
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            val target = URL(current)
            checkSafe(target)
            conn = (target.openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 6_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "text/html,application/xhtml+xml;q=0.9,image/*;q=0.8")
            }
            val code = conn.responseCode
            if (code in 300..399 && redirects < 5) {
                val location = conn.getHeaderField("Location") ?: break
                current = URL(URL(current), location).toString()
                conn.disconnect()
                redirects++
            } else break
        }
        if (conn.responseCode !in 200..299) return LinkPreview(original, failed = true)

        val type = conn.contentType.orEmpty()
        if (type.startsWith("image/")) {
            conn.disconnect()
            return LinkPreview(
                original,
                title = current.substringAfterLast('/').substringBefore('?').take(120),
                imageUrl = current.takeIf { it.startsWith("https://") },
                siteName = hostOf(current),
            )
        }
        val charset = Regex("charset=([\\w-]+)", RegexOption.IGNORE_CASE).find(type)?.groupValues?.get(1)
            ?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
        val html = conn.inputStream.use { input ->
            val buf = ByteArray(MAX_BYTES)
            var total = 0
            while (total < MAX_BYTES) {
                val n = input.read(buf, total, MAX_BYTES - total)
                if (n < 0) break
                total += n
                // Metadata lives in <head>; stop once we've passed it.
                if (total > 4096 && String(buf, 0, total, charset).contains("</head>", ignoreCase = true)) break
            }
            String(buf, 0, total, charset)
        }
        conn.disconnect()

        val meta = mutableMapOf<String, String>()
        Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(html).forEach { m ->
            val tag = m.value
            val key = attr(tag, "property") ?: attr(tag, "name") ?: return@forEach
            val content = attr(tag, "content") ?: return@forEach
            meta.putIfAbsent(key.lowercase(), content)
        }
        val title = meta["og:title"] ?: meta["twitter:title"]
            ?: Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html)?.groupValues?.get(1)
        val description = meta["og:description"] ?: meta["twitter:description"] ?: meta["description"]
        val image = (meta["og:image"] ?: meta["og:image:url"] ?: meta["twitter:image"])
            ?.let { runCatching { URL(URL(current), unescape(it)) }.getOrNull() }
            // Preview images must be HTTPS web images, never local files or other schemes.
            ?.takeIf { it.protocol == "https" }
            ?.toString()
        return LinkPreview(
            url = original,
            title = title?.let(::clean),
            description = description?.let(::clean),
            imageUrl = image,
            siteName = meta["og:site_name"]?.let(::clean) ?: hostOf(current),
            failed = title == null && description == null && image == null,
        )
    }

    private fun attr(tag: String, name: String): String? =
        Regex("\\b$name\\s*=\\s*(\"([^\"]*)\"|'([^']*)')", RegexOption.IGNORE_CASE).find(tag)
            ?.let { it.groupValues[2].ifEmpty { it.groupValues[3] } }

    private fun clean(s: String) = unescape(s).replace(Regex("\\s+"), " ").trim().take(300)

    private fun unescape(s: String): String = s
        .replace(Regex("&#x([0-9a-fA-F]+);")) { runCatching { String(Character.toChars(it.groupValues[1].toInt(16))) }.getOrDefault("") }
        .replace(Regex("&#(\\d+);")) { runCatching { String(Character.toChars(it.groupValues[1].toInt())) }.getOrDefault("") }
        .replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&nbsp;", " ").replace("&amp;", "&")
}
