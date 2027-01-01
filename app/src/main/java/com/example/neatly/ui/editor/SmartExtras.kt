package com.example.neatly.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.example.neatly.data.LinkPreview
import com.example.neatly.data.Note
import com.example.neatly.data.NotesRepository
import com.example.neatly.data.RichText
import com.example.neatly.data.hostOf
import com.example.neatly.ui.components.rememberHaptics
import kotlinx.coroutines.delay

/**
 * Rich extras under a text note: link preview cards for any web links, plus one-tap actions
 * for email addresses and phone numbers found in the text.
 */
@Composable
fun SmartExtras(
    note: Note,
    repository: NotesRepository,
    previewsEnabled: Boolean,
    onShowPreviews: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val urls = remember(note.content) { RichText.links(note.content).take(6) }
    val emails = remember(note.content) { RichText.emails(note.content) }
    val phones = remember(note.content) { RichText.phones(note.content) }
    val showCards = previewsEnabled && note.showLinkPreviews && urls.isNotEmpty()

    // Wait until typing settles so half-typed links aren't fetched.
    if (showCards) {
        LaunchedEffect(urls) {
            delay(1200)
            urls.forEach { runCatching { repository.ensureLinkPreview(it) } }
        }
    }
    val previews by remember(urls) { repository.linkPreviews(urls) }.collectAsState(emptyList())

    Column(Modifier.fillMaxWidth().padding(top = 16.dp).animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))) {
        if (emails.isNotEmpty() || phones.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                emails.forEach { e ->
                    AssistChip(
                        onClick = { haptics.click(); runCatching { context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$e"))) } },
                        label = { Text(e, maxLines = 1) },
                        leadingIcon = { Icon(Icons.Rounded.Mail, null, Modifier.size(AssistChipDefaults.IconSize)) },
                        shape = RoundedCornerShape(50),
                    )
                }
                phones.forEach { p ->
                    AssistChip(
                        onClick = { haptics.click(); runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + p.filter { it.isDigit() || it == '+' }))) } },
                        label = { Text(p, maxLines = 1) },
                        leadingIcon = { Icon(Icons.Rounded.Call, null, Modifier.size(AssistChipDefaults.IconSize)) },
                        shape = RoundedCornerShape(50),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        if (urls.isNotEmpty() && previewsEnabled) {
            AnimatedVisibility(showCards, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (urls.size == 1) "Link" else "${urls.size} links",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { haptics.toggle(false); onShowPreviews(false) }) { Text("Hide previews") }
                    }
                    urls.forEach { url ->
                        key(url) { LinkCard(url, previews.firstOrNull { it.url == url }, onHide = { onShowPreviews(false) }) }
                    }
                }
            }
            if (!note.showLinkPreviews) {
                TextButton(onClick = { haptics.toggle(true); onShowPreviews(true) }) {
                    Icon(Icons.Rounded.Link, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (urls.size == 1) "Show link preview" else "Show ${urls.size} link previews")
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LinkCard(url: String, preview: LinkPreview?, onHide: () -> Unit) {
    val context = LocalContext.current
    val haptics = rememberHaptics()
    var menu by remember { mutableStateOf(false) }
    val tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(tint)
                .combinedClickable(
                    onClick = { haptics.click(); runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
                    onLongClick = { haptics.longPress(); menu = true },
                )
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val image = preview?.imageUrl
            Box(
                Modifier.size(64.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                var missing by remember(image) { mutableStateOf(false) }
                if (image != null && !missing) {
                    AsyncImage(image, null, contentScale = ContentScale.Crop, onError = { missing = true }, modifier = Modifier.fillMaxSize())
                } else {
                    Text(
                        hostOf(url).firstOrNull()?.uppercase() ?: "?",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Public, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        preview?.siteName ?: hostOf(url),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                when {
                    preview == null -> {
                        Spacer(Modifier.height(6.dp))
                        // Skeleton while the page loads.
                        Box(Modifier.fillMaxWidth(0.8f).height(10.dp).clip(RoundedCornerShape(50)).background(tint))
                        Spacer(Modifier.height(6.dp))
                        Box(Modifier.fillMaxWidth(0.5f).height(8.dp).clip(RoundedCornerShape(50)).background(tint))
                    }
                    else -> {
                        Text(
                            preview.title ?: url.substringAfter("://"),
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        preview.description?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Icon(Icons.Rounded.OpenInNew, "Open link", Modifier.padding(start = 8.dp).size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(20.dp)) {
            DropdownMenuItem(text = { Text("Open") }, leadingIcon = { Icon(Icons.Rounded.OpenInNew, null) }, onClick = {
                menu = false; runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            })
            DropdownMenuItem(text = { Text("Copy link") }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) }, onClick = {
                menu = false; haptics.confirm()
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Link", url))
            })
            DropdownMenuItem(text = { Text("Share link") }, leadingIcon = { Icon(Icons.Rounded.Share, null) }, onClick = {
                menu = false
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), "Share link"))
            })
            DropdownMenuItem(text = { Text("Hide previews in this note") }, leadingIcon = { Icon(Icons.Rounded.VisibilityOff, null) }, onClick = {
                menu = false; haptics.toggle(false); onHide()
            })
        }
    }
}
