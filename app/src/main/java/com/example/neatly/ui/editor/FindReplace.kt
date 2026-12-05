package com.example.neatly.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.neatly.ui.components.rememberHaptics

/** Every case-insensitive occurrence of [query] in [text]. */
fun findMatches(text: String, query: String): List<IntRange> {
    if (query.isEmpty()) return emptyList()
    val out = ArrayList<IntRange>()
    var i = text.indexOf(query, ignoreCase = true)
    while (i >= 0 && out.size < 999) {
        out += i until i + query.length
        i = text.indexOf(query, i + query.length, ignoreCase = true)
    }
    return out
}

/** Find (and optionally replace) inside the open note. Matches are highlighted in the text. */
@Composable
fun FindBar(
    query: String,
    onQuery: (String) -> Unit,
    count: Int,
    current: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onReplace: (String) -> Unit,
    onReplaceAll: (String) -> Unit,
    onClose: () -> Unit,
) {
    val haptics = rememberHaptics()
    var replacing by remember { mutableStateOf(false) }
    var replacement by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                PlainField(
                    value = query, onValue = onQuery, hint = "Find in note",
                    modifier = Modifier.weight(1f).focusRequester(focus),
                    onDone = onNext,
                )
                Text(
                    when {
                        query.isEmpty() -> ""
                        count == 0 -> "No matches"
                        else -> "${current + 1} of $count"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (query.isNotEmpty() && count == 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconButton(onClick = { haptics.tick(); onPrev() }, enabled = count > 0) { Icon(Icons.Rounded.KeyboardArrowUp, "Previous match") }
                IconButton(onClick = { haptics.tick(); onNext() }, enabled = count > 0) { Icon(Icons.Rounded.KeyboardArrowDown, "Next match") }
                IconToggleButton(checked = replacing, onCheckedChange = { haptics.toggle(it); replacing = it }) {
                    Icon(Icons.Rounded.FindReplace, if (replacing) "Hide replace" else "Replace")
                }
                IconButton(onClick = { haptics.click(); onClose() }) { Icon(Icons.Rounded.Close, "Close find") }
            }
            AnimatedVisibility(replacing, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 4.dp)) {
                    Icon(Icons.Rounded.SubdirectoryArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    PlainField(value = replacement, onValue = { replacement = it }, hint = "Replace with", modifier = Modifier.weight(1f), onDone = { onReplace(replacement) })
                    TextButton(onClick = { haptics.tick(); onReplace(replacement) }, enabled = count > 0) { Text("Replace") }
                    TextButton(onClick = { haptics.confirm(); onReplaceAll(replacement) }, enabled = count > 0) { Text("All") }
                }
            }
        }
    }
}

@Composable
private fun PlainField(value: String, onValue: (String) -> Unit, hint: String, modifier: Modifier, onDone: () -> Unit) {
    val style = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
    BasicTextField(
        value = value,
        onValueChange = onValue,
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onDone() }),
        modifier = modifier.padding(vertical = 12.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Text(hint, style = style.copy(color = MaterialTheme.colorScheme.onSurfaceVariant))
                inner()
            }
        },
    )
}
