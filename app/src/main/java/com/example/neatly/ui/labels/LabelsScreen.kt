package com.example.neatly.ui.labels

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.rounded.NewLabel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.*
import androidx.compose.foundation.clickable
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import com.example.neatly.ui.components.tint
import com.example.neatly.ui.components.vector
import com.example.neatly.ui.theme.LocalDarkTheme
import com.example.neatly.ui.theme.labelContainer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.neatly.data.Label
import com.example.neatly.ui.NeatlyViewModel
import com.example.neatly.ui.components.EmptyState
import com.example.neatly.ui.home.ConfirmDialog

@Composable
fun LabelsScreen(vm: NeatlyViewModel) {
    val labels by vm.labels.collectAsStateWithLifecycle()
    val counts by vm.counts.collectAsStateWithLifecycle()
    var newName by remember { mutableStateOf("") }
    var toDelete by remember { mutableStateOf<Label?>(null) }
    var dressing by rememberSaveable { mutableStateOf<Long?>(null) }
    val focusManager = LocalFocusManager.current
    val haptics = com.example.neatly.ui.components.rememberHaptics()

    Scaffold(
        topBar = {
            MediumFlexibleTopAppBar(
                windowInsets = com.example.neatly.ui.components.readableBarInsets(),
                title = { Text("Edit labels") },
                navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        val side = 16.dp + com.example.neatly.ui.components.readableInset()
        LazyColumn(
            contentPadding = PaddingValues(start = side, end = side, top = padding.calculateTopPadding(), bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxSize().imePadding(),
        ) {
            item {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = { Text("Create a new label") },
                    leadingIcon = { Icon(Icons.Rounded.NewLabel, null) },
                    trailingIcon = {
                        AnimatedVisibility(newName.isNotBlank()) {
                            IconButton(onClick = { haptics.confirm(); vm.saveLabel(Label(name = newName)); newName = "" }) {
                                Icon(Icons.Rounded.Check, "Create")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        if (newName.isNotBlank()) { haptics.confirm(); vm.saveLabel(Label(name = newName)) }
                        newName = ""
                        focusManager.clearFocus()
                    }),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                )
            }
            if (labels.isEmpty()) {
                item {
                    EmptyState(
                        Icons.AutoMirrored.Rounded.Label,
                        "No labels yet",
                        "Labels group related notes, like Work, Recipes or Ideas.",
                        polygon = MaterialShapes.Flower,
                    )
                }
            }
            items(labels, key = { it.id }) { label ->
                LabelRow(
                    label = label,
                    count = counts.byLabel[label.id] ?: 0,
                    onLook = { dressing = label.id },
                    onRename = { vm.saveLabel(label.copy(name = it)) },
                    onDelete = { toDelete = label },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }

    labels.firstOrNull { it.id == dressing }?.let { label ->
        com.example.neatly.ui.components.LabelLookSheet(label, onChange = { vm.saveLabel(it) }, onDismiss = { dressing = null })
    }

    toDelete?.let { label ->
        ConfirmDialog(
            title = "Delete \"${label.name}\"?",
            text = "The label will be removed from all notes. The notes themselves won't be deleted.",
            confirm = "Delete",
            onConfirm = { haptics.reject(); vm.deleteLabel(label); toDelete = null },
            onDismiss = { toDelete = null },
        )
    }
}

@Composable
private fun LabelRow(label: Label, count: Int, onLook: () -> Unit, onRename: (String) -> Unit, onDelete: () -> Unit, modifier: Modifier) {
    var text by remember(label.name) { mutableStateOf(label.name) }
    var focused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val haptics = com.example.neatly.ui.components.rememberHaptics()
    val ring by androidx.compose.animation.animateColorAsState(
        if (focused) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent, label = "ring",
    )
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = androidx.compose.foundation.BorderStroke(2.dp, ring),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            val shape = MaterialShapes.Cookie6Sided.toShape()
            Box(
                Modifier.size(44.dp).clip(shape)
                    .background(labelContainer(label.color, LocalDarkTheme.current) ?: MaterialTheme.colorScheme.secondaryContainer)
                    .clickable(onClickLabel = "Change colour and icon", role = Role.Button) { haptics.click(); onLook() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(label.vector, "Colour and icon", tint = label.tint(MaterialTheme.colorScheme.onSecondaryContainer))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.titleMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                    modifier = Modifier.fillMaxWidth().onFocusChanged {
                        if (focused && !it.isFocused && text.trim() != label.name) {
                            if (text.isBlank()) text = label.name else { haptics.confirm(); onRename(text) }
                        }
                        focused = it.isFocused
                    },
                )
                Text(
                    if (count == 1) "1 note" else "$count notes",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { haptics.click(); onDelete() }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Delete, "Delete label") }
        }
    }
}
