package com.example.neatly.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ImageNotSupported
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.example.neatly.data.FolderSync
import com.example.neatly.data.ImageStore

/** A note's photo, or what to say while it isn't here: sync can bring a note before its photos. */
@Composable
fun NotePhoto(name: String, description: String?, contentScale: ContentScale, modifier: Modifier, textColor: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val model = ImageStore.model(name)
    var missing by remember(model) { mutableStateOf(false) }
    Box(modifier, contentAlignment = Alignment.Center) {
        AsyncImage(
            model = model,
            contentDescription = if (missing) null else description,
            contentScale = contentScale,
            onError = { missing = true },
            onSuccess = { s ->
                val size = s.painter.intrinsicSize
                if (size.width > 0f && size.height > 0f && size.width.isFinite() && size.height.isFinite()) ImageRatios.put(name, size.width / size.height)
            },
            modifier = Modifier.fillMaxSize(),
        )
        if (missing) Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.ImageNotSupported, null, Modifier.size(28.dp), tint = textColor)
            Text(if (FolderSync.isOn) "This photo hasn't arrived yet" else "This photo is missing", style = MaterialTheme.typography.bodyMedium, color = textColor, textAlign = TextAlign.Center)
        }
    }
}
