package com.example.neatly.ui.search

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.neatly.ui.components.tint
import com.example.neatly.ui.components.vector
import com.example.neatly.data.NotesLayout
import com.example.neatly.ui.NeatlyViewModel
import com.example.neatly.ui.NoteType
import com.example.neatly.ui.SearchFilters
import com.example.neatly.ui.SearchScope
import com.example.neatly.ui.components.*
import com.example.neatly.ui.theme.LocalDarkTheme
import com.example.neatly.ui.theme.NoteColors
import kotlinx.coroutines.delay

/** Full-screen search, grown out of the home search bar. */
@Composable
fun SearchScreen(vm: NeatlyViewModel) {
    val query by vm.searchQuery.collectAsStateWithLifecycle()
    val filters by vm.searchFilters.collectAsStateWithLifecycle()
    val results by vm.searchResults.collectAsStateWithLifecycle()
    val recent by vm.recentSearches.collectAsStateWithLifecycle()
    val labels by vm.labels.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val labelMap = remember(labels) { labels.associateBy { it.id } }
    val haptics = rememberHaptics()
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    var showFilters by rememberSaveable { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        delay(280) // let the bar finish growing before the keyboard slides up
        runCatching { focus.requestFocus() }
    }

    val searching = query.isNotBlank() || filters.isActive

    Scaffold(containerColor = MaterialTheme.colorScheme.surface) { padding ->
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).imePadding()) {
            // ---- The search bar (shared with the home screen's pill) ----
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .fillMaxWidth()
                    .height(60.dp)
                    .sharedKeyBounds("search-bar", RoundedCornerShape(28.dp)),
            ) {
                Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { haptics.click(); vm.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text("Search notes, lists, labels", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = vm::setSearchQuery,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { vm.rememberSearch(); focusManager.clearFocus() }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                    }
                    AnimatedVisibility(query.isNotEmpty(), enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
                        IconButton(onClick = { haptics.click(); vm.setSearchQuery(""); focus.requestFocus() }) { Icon(Icons.Rounded.Backspace, "Clear") }
                    }
                    IconToggleButton(checked = showFilters, onCheckedChange = { haptics.toggle(it); showFilters = it }) {
                        BadgedBox(badge = { if (filters.isActive) Badge() }) { Icon(Icons.Rounded.Tune, "Filters") }
                    }
                }
            }

            // ---- Filters ----
            // On tablets the filters live in their own column beside the results.
            val wide = LocalPaneWidth.current >= 720.dp
            val resultsPane: @Composable (Modifier) -> Unit = { resultsModifier ->
                // ---- Results / suggestions ----
                AnimatedContent(
                    targetState = searching,
                    transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) },
                    label = "search-body",
                    modifier = resultsModifier,
                ) { active ->
                    if (!active) {
                        Suggestions(
                            recent = recent,
                            onPick = { haptics.click(); vm.setSearchQuery(it) },
                            onClear = { haptics.click(); vm.clearRecentSearches() },
                        )
                    } else if (results.isEmpty()) {
                        EmptyState(Icons.Rounded.SearchOff, "Nothing matches", "Try another word, or loosen the filters.", Modifier, MaterialShapes.Ghostish)
                    } else {
                        LazyVerticalStaggeredGrid(
                            columns = if (settings.layout == NotesLayout.Grid) StaggeredGridCells.Adaptive(160.dp) else StaggeredGridCells.Fixed(1),
                            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = padding.calculateBottomPadding() + 24.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalItemSpacing = 10.dp,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            item(span = StaggeredGridItemSpan.FullLine) {
                                Text(
                                    if (results.size == 1) "1 result" else "${results.size} results",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(start = 8.dp, top = 4.dp),
                                )
                            }
                            items(results, key = { it.id }) { note ->
                                NoteCard(
                                    note = note,
                                    labels = labelMap,
                                    query = query,
                                    selected = false,
                                    selectionMode = false,
                                    previewLines = 6,
                                    onClick = { haptics.click(); vm.rememberSearch(); vm.openNote(note.id) },
                                    onLongClick = {},
                                    onToggleItem = { id -> haptics.tick(); vm.toggleChecklistItem(note, id) },
                                    modifier = Modifier.animateItem(),
                                )
                            }
                        }
                    }
                }
            }
            if (wide) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    AnimatedVisibility(showFilters, enter = expandHorizontally() + fadeIn(), exit = shrinkHorizontally() + fadeOut()) {
                        CompositionLocalProvider(LocalWrapChips provides true) {
                            Column(Modifier.width(340.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(top = 4.dp)) {
                                Text("Filters", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 16.dp, bottom = 8.dp))
                                FilterPanel(filters, labels, onChange = { haptics.tick(); vm.setSearchFilters(it) })
                            }
                        }
                    }
                    resultsPane(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                AnimatedVisibility(showFilters, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    FilterPanel(filters, labels, onChange = { haptics.tick(); vm.setSearchFilters(it) })
                }
                resultsPane(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun FilterPanel(filters: SearchFilters, labels: List<com.example.neatly.data.Label>, onChange: (SearchFilters) -> Unit) {
    val dark = LocalDarkTheme.current
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ChipRow {
            SearchScope.entries.forEach { s ->
                Chip(filters.scope == s, s.label, when (s) {
                    SearchScope.Everywhere -> Icons.Rounded.TravelExplore
                    SearchScope.Archive -> Icons.Rounded.Inventory2
                    SearchScope.Trash -> Icons.Rounded.Delete
                }) { onChange(filters.copy(scope = s)) }
            }
        }
        ChipRow {
            NoteType.entries.forEach { t ->
                Chip(filters.type == t, t.label, when (t) {
                    NoteType.All -> Icons.Rounded.Apps
                    NoteType.Text -> Icons.Rounded.Notes
                    NoteType.Lists -> Icons.Rounded.Checklist
                    NoteType.Photos -> Icons.Rounded.Image
                }) { onChange(filters.copy(type = t)) }
            }
            Chip(filters.pinned, "Pinned", Icons.Rounded.PushPin) { onChange(filters.copy(pinned = !filters.pinned)) }
            Chip(filters.reminders, "Reminders", Icons.Rounded.Alarm) { onChange(filters.copy(reminders = !filters.reminders)) }
            Chip(filters.links, "Links", Icons.Rounded.Link) { onChange(filters.copy(links = !filters.links)) }
        }
        if (labels.isNotEmpty()) {
            ChipRow {
                labels.forEach { l ->
                    val on = l.id in filters.labels
                    Chip(on, l.name, l.vector, l.tint(LocalContentColor.current)) {
                        onChange(filters.copy(labels = if (on) filters.labels - l.id else filters.labels + l.id))
                    }
                }
            }
        }
        // Wraps onto several lines in the tablet filter column; one scrolling line on phones.
        FlowRow(
            (if (LocalWrapChips.current) Modifier.padding(horizontal = 16.dp) else Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp)),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Colour", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            NoteColors.forEach { c ->
                val on = c.key in filters.colors
                val fill = when {
                    c.light == Color.Unspecified -> MaterialTheme.colorScheme.surfaceContainerHigh
                    dark -> c.dark
                    else -> c.light
                }
                val size by animateDpAsState(if (on) 34.dp else 28.dp, spring(dampingRatio = 0.5f), label = "c")
                Box(
                    Modifier
                        .size(size)
                        .clip(CircleShape)
                        .background(fill)
                        .border(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                        .clickable { onChange(filters.copy(colors = if (on) filters.colors - c.key else filters.colors + c.key)) },
                    contentAlignment = Alignment.Center,
                ) {
                    if (on) Icon(Icons.Rounded.Check, c.name, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
            if (filters.isActive) {
                TextButton(onClick = { onChange(SearchFilters()) }) { Text("Reset filters") }
            }
        }
    }
}

private val LocalWrapChips = compositionLocalOf { false }

/** One scrolling row on phones; wrapping rows in the tablet filter column. */
@Composable
private fun ChipRow(content: @Composable RowScope.() -> Unit) {
    if (LocalWrapChips.current) {
        FlowRow(
            Modifier.padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = { content(this) },
        )
    } else {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
private fun Chip(selected: Boolean, label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color? = null, onClick: () -> Unit) {
    val corner by animateDpAsState(if (selected) 12.dp else 50.dp, spring(dampingRatio = 0.6f), label = "c")
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = { Icon(if (selected) Icons.Rounded.Check else icon, null, Modifier.size(FilterChipDefaults.IconSize), tint = tint ?: LocalContentColor.current) },
        shape = RoundedCornerShape(corner),
    )
}

@Composable
private fun Suggestions(recent: List<String>, onPick: (String) -> Unit, onClear: () -> Unit) {
    // Recent searches scroll; the empty state fits itself into whatever room the keyboard leaves.
    Column(Modifier.fillMaxSize().then(if (recent.isNotEmpty()) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (recent.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Recent", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onClear) { Text("Clear") }
            }
            recent.forEach { r ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onPick(r) }
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(16.dp))
                    Text(r, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Icon(Icons.Rounded.NorthWest, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
            }
        } else {
            EmptyState(
                Icons.Rounded.ManageSearch,
                "Find anything",
                "Search titles, text, checklist items and labels, or use the filters above to browse.",
                Modifier.weight(1f),
                MaterialShapes.Cookie9Sided,
            )
        }
    }
}
