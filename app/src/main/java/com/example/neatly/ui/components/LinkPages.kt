package com.example.neatly.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.example.neatly.data.LinkPreview
import com.example.neatly.data.Note
import com.example.neatly.data.NotesRepository
import com.example.neatly.data.RichText
import com.example.neatly.data.hostOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** The pages notes link to, for their cards. All that's known is read once, so cards are the right height straight away. */
class LinkPages(private val repository: NotesRepository, scope: CoroutineScope) {
    private val known = mutableStateMapOf<String, LinkPreview>()
    private val unfit = mutableStateMapOf<String, Boolean>()
    private val turns = Semaphore(4)

    init {
        scope.launch { repository.allLinkPreviews.collect { all -> all.forEach { if (known[it.url] != it) known[it.url] = it } } }
    }

    fun get(url: String): LinkPreview? = known[url]

    /** Reads a page if that hasn't been done lately. A new address may still be being typed, so it waits a little first. */
    suspend fun want(url: String) {
        if (known[url] == null) delay(1200)
        turns.withPermit { runCatching { repository.ensureLinkPreview(url) } }
    }

    /** Whether a picture can be shown large. Small ones are often only the site's logo. */
    fun isLarge(picture: String) = picture !in unfit
    fun picture(picture: String, width: Float) { if (width < 300f) unfit[picture] = true }
}

/** Null while link previews are off in Settings. */
val LocalLinkPages = compositionLocalOf<LinkPages?> { null }

/** What a card shows of the first page its note links to. */
class CardPage(
    val url: String,
    val page: LinkPreview?,
    /** The note's text, without lines that only have the address. */
    val rest: String,
    /** The note is only a link. */
    val bare: Boolean,
    /** For a note that's only a link, the page's picture to show large. */
    val picture: String?,
) {
    val host get() = hostOf(url)
    val site get() = page?.siteName ?: host
    val title get() = page?.title ?: url.substringAfter("://").trimEnd('/')
}

/** Null if the note links to nothing, or its previews aren't shown. Locked notes' links are never looked up. */
@Composable
fun rememberPage(note: Note): CardPage? {
    val pages = LocalLinkPages.current ?: return null
    val url = remember(note.content, note.isChecklist, note.isTrashed, note.isLocked, note.showLinkPreviews) {
        if (note.isChecklist || note.isTrashed || note.isLocked || !note.showLinkPreviews) null else RichText.firstLink(note.content)
    } ?: return null
    LaunchedEffect(url) { pages.want(url) }
    val rest = remember(note.content, url) { RichText.withoutLink(note.content, url) }
    val page = pages.get(url)
    val bare = rest.isBlank() && note.images.isEmpty()
    return CardPage(url, page, rest, bare, page?.imageUrl?.takeIf { bare && pages.isLarge(it) })
}

/** The page's picture. If it turns out to be small or missing, the card goes back to showing a row. */
@Composable
fun PagePicture(url: String, modifier: Modifier) {
    val pages = LocalLinkPages.current
    AsyncImage(
        url, null, contentScale = ContentScale.Crop, modifier = modifier,
        onSuccess = { pages?.picture(url, it.painter.intrinsicSize.width) },
        onError = { pages?.picture(url, 0f) },
    )
}

/** The page under a note's text. It's as tall before the page has been read as after. */
@Composable
fun PageRow(page: CardPage) {
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)).padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
            val picture = page.page?.imageUrl
            var missing by remember(picture) { mutableStateOf(false) }
            if (picture != null && !missing) AsyncImage(picture, null, contentScale = ContentScale.Crop, onError = { missing = true }, modifier = Modifier.fillMaxSize())
            else Text(page.host.take(1).uppercase(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Column(Modifier.weight(1f)) {
            Text(page.title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (page.site == page.title) "Web page" else page.site, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
