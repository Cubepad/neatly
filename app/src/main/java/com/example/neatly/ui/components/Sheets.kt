package com.example.neatly.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Checkbox
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.neatly.data.Label
import com.example.neatly.ui.theme.LocalDarkTheme
import com.example.neatly.ui.theme.NoteColors

@Composable
fun ColorSwatches(selected: String?, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val haptics = rememberHaptics()
    val cookie = MaterialShapes.Cookie7Sided.toShape()
    val dark = LocalDarkTheme.current
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NoteColors.forEach { c ->
            val isSelected = c.key == selected
            val scale by animateFloatAsState(
                if (isSelected) 1.12f else 1f,
                spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                label = "swatch",
            )
            val fill = when {
                c.light == Color.Unspecified -> MaterialTheme.colorScheme.surfaceContainerHigh
                dark -> c.dark
                else -> c.light
            }
            val shape = if (isSelected) cookie else CircleShape
            Box(
                Modifier
                    .size(52.dp)
                    .graphicsLayer { scaleX = scale; scaleY = scale }
                    .clip(shape)
                    .background(fill)
                    .border(
                        if (isSelected) 2.5.dp else 1.dp,
                        if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        shape,
                    )
                    .clickable { haptics.tick(); onSelect(c.key) },
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) Icon(Icons.Rounded.Check, c.name, tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
fun ColorSheet(selected: String?, onSelect: (String) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(true)) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp).navigationBarsPadding()) {
            Text("Note colour", style = MaterialTheme.typography.titleLarge)
            Text(
                "Tint the card so you can spot it at a glance",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(20.dp))
            ColorSwatches(selected, onSelect)
        }
    }
}

/**
 * Pick labels for a note (or several notes). [state] returns true / false / null (mixed, when
 * several notes are selected and only some have the label).
 */
@Composable
fun LabelSheet(
    labels: List<Label>,
    state: (Long) -> Boolean?,
    onToggle: (Long) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val haptics = rememberHaptics()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(true)) {
        Column(Modifier.padding(horizontal = 24.dp).navigationBarsPadding()) {
            Text("Labels", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.size(12.dp))
            val trimmed = query.trim()
            val canCreate = trimmed.isNotEmpty() && labels.none { it.name.equals(trimmed, true) }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search or create a label") },
                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Label, null) },
                singleLine = true,
                shape = RoundedCornerShape(20.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    if (canCreate) { onCreate(trimmed); query = "" }
                }),
                modifier = Modifier.fillMaxWidth(),
            )
            if (canCreate) {
                TextButton(onClick = { haptics.confirm(); onCreate(trimmed); query = "" }) {
                    Icon(Icons.Rounded.Add, null)
                    Spacer(Modifier.size(8.dp))
                    Text("Create \"$trimmed\"")
                }
            }
            val shown = labels.filter { trimmed.isEmpty() || it.name.contains(trimmed, true) }
            if (labels.isEmpty() && !canCreate) {
                Text(
                    "No labels yet. Type a name above to make your first one.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            }
            LazyColumn(Modifier.heightIn(max = 380.dp).padding(bottom = 24.dp)) {
                items(shown, key = { it.id }) { label ->
                    val s = state(label.id)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { haptics.tick(); onToggle(label.id) }
                            .padding(vertical = 4.dp, horizontal = 4.dp)
                            .animateItem(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TriStateCheckbox(
                            state = when (s) { true -> androidx.compose.ui.state.ToggleableState.On; false -> androidx.compose.ui.state.ToggleableState.Off; null -> androidx.compose.ui.state.ToggleableState.Indeterminate },
                            onClick = { haptics.tick(); onToggle(label.id) },
                        )
                        Icon(label.vector, null, Modifier.padding(end = 12.dp).size(20.dp), tint = label.tint(MaterialTheme.colorScheme.onSurfaceVariant))
                        Text(
                            label.name,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                            color = if (s == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        )
                        if (s == null) Text("Some", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
