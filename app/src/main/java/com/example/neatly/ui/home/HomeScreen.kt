package com.example.neatly.ui.home

import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.layout.layout
import androidx.compose.material.icons.automirrored.rounded.StickyNote2
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.carousel.HorizontalUncontainedCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.example.neatly.ui.components.tint
import com.example.neatly.ui.components.vector
import com.example.neatly.ui.theme.labelContainer
import com.example.neatly.ui.theme.LocalDarkTheme
import com.example.neatly.data.ImageStore
import com.example.neatly.data.Label
import com.example.neatly.data.Note
import com.example.neatly.data.groups
import com.example.neatly.ui.components.ChecklistLine
import com.example.neatly.data.NotesLayout
import com.example.neatly.data.RichText
import com.example.neatly.ui.Glance
import com.example.neatly.ui.HomeState
import com.example.neatly.ui.NeatlyViewModel
import com.example.neatly.ui.NoteType
import com.example.neatly.ui.Section
import com.example.neatly.ui.components.*
import com.example.neatly.ui.theme.noteContainerColor
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.material.icons.outlined.PushPin as OutlinedPushPin

@Composable
fun HomeScreen(vm: NeatlyViewModel, onOpenDrawer: () -> Unit, showMenuButton: Boolean = true, openNoteId: Long? = null) {
    val home by vm.home.collectAsStateWithLifecycle()
    val section by vm.section.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val type by vm.type.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val labels by vm.labels.collectAsStateWithLifecycle()
    val counts by vm.counts.collectAsStateWithLifecycle()
    val glance by vm.glance.collectAsStateWithLifecycle()
    val importing by vm.importing.collectAsStateWithLifecycle()
    // Tells Android when the notes are really on screen, so it can measure (and optimise) startup.
    androidx.activity.compose.ReportDrawnWhen { !home.loading }
    val labelMap = remember(labels) { labels.associateBy { it.id } }
    val haptics = rememberHaptics()
    val context = LocalContext.current

    val vaultOpen by vm.vaultUnlocked.collectAsStateWithLifecycle()
    val inVault = section == Section.Vault
    com.example.neatly.security.SecureWindow(inVault && vaultOpen)
    // Entering the vault asks for your fingerprint / screen lock straight away.
    LaunchedEffect(inVault) {
        if (inVault && !vaultOpen && com.example.neatly.security.Vault.availability(context) == androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS) {
            vm.requireVault()
        }
    }

    val selectionMode = selection.isNotEmpty()
    var fabExpanded by rememberSaveable { mutableStateOf(false) }
    var showColorSheet by remember { mutableStateOf(false) }
    var showLabelSheet by remember { mutableStateOf(false) }
    var showTemplates by remember { mutableStateOf(false) }
    var confirmDeleteForever by remember { mutableStateOf<List<Note>?>(null) }
    var confirmEmptyTrash by remember { mutableStateOf(false) }
    var reorderPinned by remember { mutableStateOf(false) }
    var dropHover by remember { mutableStateOf(false) }

    val gridState = rememberLazyStaggeredGridState()
    val scrollingUp = gridState.isScrollingUp()
    val scrolled by remember { derivedStateOf { gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 40 } }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(12)) { uris ->
        if (uris.isNotEmpty()) vm.newNoteWithImages(uris)
    }

    BackHandler(enabled = selectionMode) { vm.clearSelection() }
    BackHandler(enabled = fabExpanded) { fabExpanded = false }
    BackHandler(enabled = !selectionMode && !fabExpanded && (query.isNotEmpty() || type != NoteType.All || section != Section.Notes)) {
        when {
            query.isNotEmpty() -> vm.setQuery("")
            type != NoteType.All -> vm.setType(NoteType.All)
            else -> vm.selectSection(Section.Notes)
        }
    }

    // Jump to the top when switching sections, but not when coming back from a note.
    var firstSectionRun by remember { mutableStateOf(true) }
    LaunchedEffect(section) {
        if (firstSectionRun) firstSectionRun = false else gridState.scrollToItem(0)
    }

    val selectedNotes = remember(home, selection) { if (selection.isEmpty()) emptyList() else home.all.filter { it.id in selection } }
    val canCreate = section != Section.Archive && section != Section.Trash && !(inVault && !vaultOpen)

    Box(
        Modifier
            .fillMaxSize()
            .noteDropTarget(onHover = { dropHover = it }) { uris, text ->
                haptics.confirm()
                vm.newNoteWithImages(uris, text)
            }
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                AnimatedContent(
                    targetState = selectionMode,
                    transitionSpec = { (fadeIn(tween(220)) + slideInVertically { -it / 3 }) togetherWith fadeOut(tween(120)) },
                    label = "topbar",
                ) { selecting ->
                    if (selecting) {
                        SelectionTopBar(count = selection.size, onClose = vm::clearSelection, onSelectAll = vm::selectAll)
                    } else {
                        HomeTopBar(
                            query = query,
                            onQueryChange = vm::setQuery,
                            placeholder = when (section) {
                                Section.Trash -> "Search trash"
                                Section.Archive -> "Search archive"
                                Section.Reminders -> "Search reminders"
                                else -> "Search notes, lists, labels"
                            },
                            layout = settings.layout,
                            elevated = scrolled,
                            onMenu = onOpenDrawer,
                            onLayout = { l -> haptics.tick(); vm.updateSettings { it.copy(layout = l) } },
                            onSearch = { vm.openSearch() },
                            showMenu = showMenuButton,
                        )
                    }
                }
            },
        ) { padding ->
            val entrance = vm.entrance
            LazyVerticalStaggeredGrid(
                columns = if (settings.layout == NotesLayout.Grid) StaggeredGridCells.Adaptive(160.dp) else StaggeredGridCells.Fixed(1),
                state = gridState,
                contentPadding = PaddingValues(
                    start = 12.dp, end = 12.dp,
                    top = padding.calculateTopPadding() + 4.dp,
                    bottom = padding.calculateBottomPadding() + 120.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalItemSpacing = 10.dp,
                modifier = Modifier.fillMaxSize(),
            ) {
                val browsing = query.isBlank()

                if (section == Section.Notes && browsing) {
                    item(key = "hero", span = StaggeredGridItemSpan.FullLine) {
                        HeroHeader(settings.userName, counts.notes, glance, onReminders = { vm.selectSection(Section.Reminders) }, onLists = { vm.setType(NoteType.Lists) })
                    }
                } else if (browsing) {
                    item(key = "title-$section", span = StaggeredGridItemSpan.FullLine) {
                        SectionTitle(section, labelMap, home)
                    }
                }

                if (inVault) {
                    item(key = "vault-gate", span = StaggeredGridItemSpan.FullLine) {
                        VaultPanel(
                            unlocked = vaultOpen,
                            count = counts.locked,
                            onUnlock = { haptics.click(); vm.requireVault() },
                            onLock = { haptics.confirm(); vm.lockVault() },
                        )
                    }
                }

                if (section != Section.Trash && !(inVault && !vaultOpen)) {
                    item(key = "filters", span = StaggeredGridItemSpan.FullLine) {
                        FilterRow(
                            type = type,
                            onType = { haptics.tick(); vm.setType(it) },
                            labels = if (section == Section.Notes || section is Section.ByLabel) labels else emptyList(),
                            section = section,
                            onSection = { haptics.tick(); vm.selectSection(it) },
                        )
                    }
                }

                if (section == Section.Notes && browsing && type == NoteType.All && glance.upcoming.isNotEmpty()) {
                    item(key = "upcoming", span = StaggeredGridItemSpan.FullLine) {
                        ComingUp(glance.upcoming, onOpen = { haptics.click(); vm.openNote(it.id) })
                    }
                }

                val showCarousel = browsing && home.pinned.isNotEmpty() && !selectionMode
                if (showCarousel) {
                    item(key = "h-pinned", span = StaggeredGridItemSpan.FullLine) { GroupHeader(
                        "Pinned", home.pinned.size, Modifier.animateItem(),
                        action = if (home.pinned.size > 1) ({ haptics.click(); reorderPinned = true }) else null,
                        actionLabel = "Reorder",
                    ) }
                    item(key = "carousel", span = StaggeredGridItemSpan.FullLine) {
                        PinnedCarousel(home.pinned, onOpen = { haptics.click(); vm.openNote(it.id) }, onLongPress = { haptics.longPress(); vm.toggleSelect(it.id) })
                    }
                }

                if (section == Section.Trash && !home.isEmpty) {
                    item(key = "trash-banner", span = StaggeredGridItemSpan.FullLine) {
                        TrashBanner({ haptics.click(); confirmEmptyTrash = true }, Modifier.animateItem())
                    }
                }

                if (home.loading) {
                    item(key = "loading", span = StaggeredGridItemSpan.FullLine) {
                        // Notes normally arrive within a blink; only show a spinner if they really take a while.
                        var slow by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) { kotlinx.coroutines.delay(500); slow = true }
                        if (slow) Box(Modifier.fillMaxWidth().padding(64.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(64.dp)) }
                    }
                } else if (home.isEmpty && !(inVault && !vaultOpen)) {
                    item(key = "empty-$section-${query.isNotBlank()}-$type", span = StaggeredGridItemSpan.FullLine) {
                        SectionEmptyState(section, query, type, Modifier.animateItem())
                    }
                }

                fun notes(list: List<Note>) {
                    itemsIndexed(list, key = { _, n -> n.id }, contentType = { _, n -> if (n.isChecklist) "check" else "note" }) { index, note ->
                        SwipeableNote(
                            section = section,
                            pinned = note.isPinned,
                            // Archiving doesn't apply inside Locked, so that swipe is switched off there.
                            swipeRight = if (inVault && settings.swipeRight == com.example.neatly.data.SwipeAction.Archive) com.example.neatly.data.SwipeAction.None else settings.swipeRight,
                            swipeLeft = if (inVault && settings.swipeLeft == com.example.neatly.data.SwipeAction.Archive) com.example.neatly.data.SwipeAction.None else settings.swipeLeft,
                            enabled = !selectionMode && !note.isSealedShut,
                            onSwipe = { vm.onSwipe(note, it) },
                            modifier = Modifier
                                .animateItem(
                                    fadeInSpec = tween(250),
                                    placementSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
                                    fadeOutSpec = tween(150),
                                )
                                .enterAnimation(note.id, index, entrance),
                        ) {
                            NoteCard(
                                note = note,
                                labels = labelMap,
                                query = query,
                                selected = note.id in selection,
                                highlighted = note.id == openNoteId,
                                selectionMode = selectionMode,
                                previewLines = if (settings.layout == NotesLayout.List) (settings.showPreviewLines / 2).coerceAtLeast(2) else settings.showPreviewLines,
                                onClick = { if (selectionMode) { haptics.tick(); vm.toggleSelect(note.id) } else { haptics.click(); vm.openNote(note.id) } },
                                onLongClick = { haptics.longPress(); vm.toggleSelect(note.id) },
                            )
                        }
                    }
                }

                if (!showCarousel && home.pinned.isNotEmpty()) {
                    item(key = "h-pinned-grid", span = StaggeredGridItemSpan.FullLine) { GroupHeader("Pinned", home.pinned.size, Modifier.animateItem()) }
                    notes(home.pinned)
                }
                if (section == Section.Reminders) {
                    val now = System.currentTimeMillis()
                    val groups = home.others.groupBy {
                        val at = it.reminderAt ?: 0
                        when {
                            at < now -> "Overdue"
                            isSameDay(at, now) -> "Today"
                            isSameDay(at, now + 86_400_000L) -> "Tomorrow"
                            else -> "Later"
                        }
                    }
                    listOf("Overdue", "Today", "Tomorrow", "Later").forEach { g ->
                        groups[g]?.let { list ->
                            item(key = "h-$g", span = StaggeredGridItemSpan.FullLine) { GroupHeader(g, list.size, Modifier.animateItem()) }
                            notes(list)
                        }
                    }
                } else if (home.others.isNotEmpty()) {
                    if (home.pinned.isNotEmpty()) {
                        item(key = "h-others", span = StaggeredGridItemSpan.FullLine) {
                            GroupHeader(if (section == Section.Notes) "Everything else" else "Others", home.others.size, Modifier.animateItem())
                        }
                    }
                    notes(home.others)
                }
            }
        }

        AnimatedVisibility(fabExpanded, enter = fadeIn(), exit = fadeOut()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { fabExpanded = false }
            )
        }

        AnimatedVisibility(
            visible = canCreate && !selectionMode && (scrollingUp || fabExpanded),
            enter = scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy)) + fadeIn(),
            exit = scaleOut() + fadeOut(),
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(bottom = 8.dp),
        ) {
            val reminder = section == Section.Reminders
            FloatingActionButtonMenu(
                expanded = fabExpanded,
                button = {
                    ToggleFloatingActionButton(
                        checked = fabExpanded,
                        onCheckedChange = { haptics.toggle(it); fabExpanded = it },
                        modifier = Modifier.semantics {
                            traversalIndex = -1f
                            stateDescription = if (fabExpanded) "Expanded" else "Collapsed"
                            contentDescription = "New note menu"
                        },
                    ) {
                        val icon by remember(reminder) {
                            derivedStateOf { if (checkedProgress > 0.5f) Icons.Rounded.Close else if (reminder) Icons.Rounded.AddAlert else Icons.Rounded.Edit }
                        }
                        Icon(icon, null, with(ToggleFloatingActionButtonDefaults) { Modifier.animateIcon({ checkedProgress }) })
                    }
                },
                modifier = Modifier.semantics { isTraversalGroup = true },
            ) {
                FloatingActionButtonMenuItem(
                    onClick = {
                        haptics.click()
                        fabExpanded = false
                        val clip = context.getSystemService(ClipboardManager::class.java)
                            ?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                        val uri = clip?.uri
                        val text = clip?.coerceToText(context)?.toString()
                        when {
                            uri != null && context.contentResolver.getType(uri)?.startsWith("image/") == true -> vm.newNoteWithImages(listOf(uri))
                            !text.isNullOrBlank() -> vm.newNote(text = text)
                            else -> vm.post("Clipboard is empty")
                        }
                    },
                    text = { Text("Paste") },
                    icon = { Icon(Icons.Rounded.ContentPaste, null) },
                )
                FloatingActionButtonMenuItem(
                    onClick = { haptics.click(); fabExpanded = false; showTemplates = true },
                    text = { Text("From template") },
                    icon = { Icon(Icons.Rounded.AutoAwesomeMosaic, null) },
                )
                FloatingActionButtonMenuItem(
                    onClick = {
                        haptics.click()
                        fabExpanded = false
                        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    text = { Text("Photo") },
                    icon = { Icon(Icons.Rounded.AddPhotoAlternate, null) },
                )
                FloatingActionButtonMenuItem(
                    onClick = { haptics.click(); fabExpanded = false; vm.newNote(checklist = true, openReminder = reminder) },
                    text = { Text("Checklist") },
                    icon = { Icon(Icons.Rounded.Checklist, null) },
                )
                FloatingActionButtonMenuItem(
                    onClick = { haptics.click(); fabExpanded = false; vm.newNote(openReminder = reminder) },
                    text = { Text(if (reminder) "Reminder" else "Note") },
                    icon = { Icon(if (reminder) Icons.Rounded.AddAlert else Icons.Rounded.EditNote, null) },
                )
            }
        }

        AnimatedVisibility(
            visible = selectionMode,
            enter = slideInVertically(spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)) { it * 2 } + fadeIn(),
            exit = slideOutVertically { it * 2 } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = FloatingToolbarDefaults.ScreenOffset),
        ) {
            SelectionToolbar(
                section = section,
                selected = selectedNotes,
                onPin = { haptics.confirm(); vm.togglePin(selectedNotes) },
                onColor = { haptics.click(); showColorSheet = true },
                onLabel = { haptics.click(); showLabelSheet = true },
                onArchive = { haptics.confirm(); vm.archive(selectedNotes) },
                onUnarchive = { haptics.confirm(); vm.unarchive(selectedNotes) },
                onTrash = { haptics.confirm(); vm.trash(selectedNotes) },
                onRestore = { haptics.confirm(); vm.restore(selectedNotes) },
                onDeleteForever = { haptics.click(); confirmDeleteForever = selectedNotes },
                onDuplicate = { haptics.confirm(); vm.duplicate(selectedNotes) },
                onLock = { haptics.confirm(); vm.lockNotes(selectedNotes) },
                onUnlockNotes = { haptics.confirm(); vm.unlockNotes(selectedNotes) },
                onMerge = { haptics.confirm(); vm.merge(selectedNotes) },
            )
        }

        DropOverlay(dropHover, "Drop to make a note")

        AnimatedVisibility(importing, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut(), modifier = Modifier.align(Alignment.Center)) {
            ContainedLoadingIndicator(Modifier.size(72.dp))
        }
    }

    if (showTemplates) {
        val own by vm.userTemplates.collectAsStateWithLifecycle()
        TemplateSheet(
            onPick = { haptics.confirm(); showTemplates = false; vm.newFromTemplate(it) },
            onDismiss = { showTemplates = false },
            own = own.orEmpty(),
            onDeleteOwn = { haptics.longPress(); vm.deleteTemplate(it) },
        )
    }
    if (showColorSheet) {
        val current = selectedNotes.map { it.colorKey }.distinct().singleOrNull()
        ColorSheet(selected = current, onSelect = { vm.setColor(it, selectedNotes); showColorSheet = false }, onDismiss = { showColorSheet = false })
    }
    if (showLabelSheet) {
        val scope = rememberCoroutineScope()
        LabelSheet(
            labels = labels,
            state = { id ->
                val n = selectedNotes.count { id in it.labelIds }
                when (n) { 0 -> false; selectedNotes.size -> true; else -> null }
            },
            onToggle = vm::toggleLabelOnSelection,
            onCreate = { name -> scope.launch { vm.createLabel(name)?.let { vm.toggleLabelOnSelection(it) } } },
            onDismiss = { showLabelSheet = false; vm.clearSelection() },
        )
    }
    confirmDeleteForever?.let { targets ->
        ConfirmDialog(
            title = "Delete forever?",
            text = "${if (targets.size == 1) "This note" else "These ${targets.size} notes"} will be gone for good. This can't be undone.",
            confirm = "Delete",
            onConfirm = { haptics.reject(); vm.deleteForever(targets); confirmDeleteForever = null },
            onDismiss = { confirmDeleteForever = null },
        )
    }
    if (reorderPinned) {
        ReorderPinnedSheet(
            pinned = home.pinned,
            onDone = { vm.reorderPinned(it); reorderPinned = false },
            onDismiss = { reorderPinned = false },
        )
    }
    if (confirmEmptyTrash) {
        ConfirmDialog(
            title = "Empty trash?",
            text = if (counts.trash == 1) "The note in the trash will be permanently deleted." else "All ${counts.trash} notes in the trash will be permanently deleted.",
            confirm = "Empty trash",
            onConfirm = { haptics.reject(); vm.emptyTrash(); confirmEmptyTrash = false },
            onDismiss = { confirmEmptyTrash = false },
        )
    }
}

// ---- Top bar ----------------------------------------------------------------------------------

@Composable
private fun HomeTopBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    layout: NotesLayout,
    elevated: Boolean,
    onMenu: () -> Unit,
    onLayout: (NotesLayout) -> Unit,
    onSearch: () -> Unit = {},
    showMenu: Boolean = true,
) {
    val bg by animateColorAsState(if (elevated) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surface, label = "bar")
    Row(
        Modifier.fillMaxWidth().background(bg).statusBarsPadding().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val haptics = rememberHaptics()
        if (showMenu) {
            FilledTonalIconButton(onClick = { haptics.click(); onMenu() }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Menu, "Open menu") }
            Spacer(Modifier.width(8.dp))
        }
        SearchLauncher(placeholder, onSearch, Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        FilledTonalIconButton(
            onClick = { onLayout(if (layout == NotesLayout.Grid) NotesLayout.List else NotesLayout.Grid) },
            shapes = IconButtonDefaults.shapes(),
        ) {
            AnimatedContent(
                layout,
                transitionSpec = { (scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy)) + fadeIn()) togetherWith (scaleOut() + fadeOut()) },
                label = "layout",
            ) { l ->
                Icon(
                    if (l == NotesLayout.Grid) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                    contentDescription = if (l == NotesLayout.Grid) "Switch to list" else "Switch to grid",
                )
            }
        }
    }
}

@Composable
private fun SearchLauncher(placeholder: String, onClick: () -> Unit, modifier: Modifier) {
    val haptics = rememberHaptics()
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = modifier
            .height(52.dp)
            .sharedKeyBounds("search-bar", RoundedCornerShape(28.dp))
            .clip(RoundedCornerShape(28.dp))
            .clickable { haptics.click(); onClick() },
    ) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---- Hero -------------------------------------------------------------------------------------

@Composable
private fun HeroHeader(name: String, total: Int, glance: Glance, onReminders: () -> Unit, onLists: () -> Unit) {
    val date = remember { SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date()) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
        Text(date.uppercase(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 8.dp))
        Spacer(Modifier.height(2.dp))
        Text(
            greeting() + if (name.isNotBlank()) ",\n${name.trim()}" else "",
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Spacer(Modifier.height(16.dp))

        val totalTasks = glance.openTasks + glance.doneTasks
        val next = glance.nextReminder
        val tiles = listOf(
            GlanceData(
                value = "$total", label = if (total == 1) "Note" else "Notes",
                sub = if (glance.viewedToday > 0) "${glance.viewedToday} viewed today" else "None viewed yet today",
                icon = Icons.AutoMirrored.Rounded.StickyNote2, shape = MaterialShapes.Cookie9Sided,
                badge = MaterialTheme.colorScheme.primaryContainer, onBadge = MaterialTheme.colorScheme.onPrimaryContainer,
                onClick = null,
            ),
            GlanceData(
                value = "${glance.openTasks}", label = if (glance.openTasks == 1) "Task left" else "Tasks left",
                sub = if (totalTasks == 0) "No lists yet" else "${glance.doneTasks} of $totalTasks done",
                icon = Icons.Rounded.Checklist, shape = MaterialShapes.Clover4Leaf,
                badge = MaterialTheme.colorScheme.secondaryContainer, onBadge = MaterialTheme.colorScheme.onSecondaryContainer,
                onClick = onLists,
            ),
            GlanceData(
                value = next?.reminderAt?.let { timeFormat(it) } ?: "None",
                label = next?.reminderAt?.let { reminderLabel(it).substringBefore(',') } ?: "Reminders",
                sub = next?.title?.ifBlank { "Untitled" } ?: "Tap to plan one",
                icon = Icons.Rounded.Alarm, shape = MaterialShapes.Sunny,
                badge = MaterialTheme.colorScheme.tertiaryContainer, onBadge = MaterialTheme.colorScheme.onTertiaryContainer,
                onClick = onReminders,
            ),
        )
        // One connected group, like the rest of the app's grouped surfaces. Narrow windows stack it.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth < 360.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    tiles.forEachIndexed { i, t -> GlanceTile(t, i, tiles.size, vertical = true, Modifier.fillMaxWidth()) }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    tiles.forEachIndexed { i, t -> GlanceTile(t, i, tiles.size, vertical = false, Modifier.weight(1f).fillMaxHeight()) }
                }
            }
        }
    }
}

private data class GlanceData(
    val value: String,
    val label: String,
    val sub: String,
    val icon: ImageVector,
    val shape: RoundedPolygon,
    val badge: Color,
    val onBadge: Color,
    val onClick: (() -> Unit)?,
)

@Composable
private fun GlanceTile(t: GlanceData, index: Int, count: Int, vertical: Boolean, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptics = rememberHaptics()
    val big = 28.dp
    val small = 8.dp
    fun corner(outer: Boolean) = if (pressed) big else if (outer) big else small
    // Outer corners of the group are round, inner ones tight; pressing morphs a tile fully round.
    val first = index == 0
    val last = index == count - 1
    val ts by animateDpAsState(corner(first), spring(dampingRatio = 0.6f), label = "ts")
    val te by animateDpAsState(corner(if (vertical) first else last), spring(dampingRatio = 0.6f), label = "te")
    val bs by animateDpAsState(corner(if (vertical) last else first), spring(dampingRatio = 0.6f), label = "bs")
    val be by animateDpAsState(corner(last), spring(dampingRatio = 0.6f), label = "be")
    val shape = RoundedCornerShape(topStart = ts, topEnd = te, bottomStart = bs, bottomEnd = be)
    val rotation = rememberSettlingRotation()
    val badgeShape = t.shape.toShape()

    val value: @Composable () -> Unit = {
        AnimatedContent(
            t.value,
            transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut()) },
            label = "value",
        ) { v ->
            // "6:30 PM" → a big "6:30" with a smaller "PM" so it lines up with the other numbers.
            val styled = androidx.compose.ui.text.buildAnnotatedString {
                val space = v.indexOf(' ')
                if (space < 0 || v.none { it.isDigit() }) append(v) else {
                    append(v.substring(0, space))
                    pushStyle(androidx.compose.ui.text.SpanStyle(fontSize = MaterialTheme.typography.labelLarge.fontSize))
                    append(" " + v.substring(space + 1))
                    pop()
                }
            }
            Text(styled, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
        }
    }
    val badge: @Composable () -> Unit = {
        Box(contentAlignment = Alignment.Center) {
            Box(Modifier.size(38.dp).graphicsLayer { rotationZ = rotation() }.clip(badgeShape).background(t.badge))
            Icon(t.icon, null, tint = t.onBadge, modifier = Modifier.size(18.dp))
        }
    }

    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
            .clip(shape)
            .then(
                if (t.onClick != null) Modifier.clickable(interactionSource = interaction, indication = LocalIndication.current) {
                    haptics.click(); t.onClick.invoke()
                } else Modifier
            ),
    ) {
        if (vertical) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                badge()
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(t.sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                value()
            }
        } else {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 14.dp)) {
                badge()
                Spacer(Modifier.height(10.dp))
                value()
                Text(t.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(t.sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SectionTitle(section: Section, labels: Map<Long, Label>, home: HomeState) {
    val n = home.pinned.size + home.others.size
    val (title, icon) = when (section) {
        Section.Notes -> "Notes" to Icons.Rounded.Lightbulb
        Section.Reminders -> "Reminders" to Icons.Rounded.Notifications
        Section.Archive -> "Archive" to Icons.Rounded.Inventory2
        Section.Trash -> "Trash" to Icons.Rounded.Delete
        Section.Vault -> "Locked" to Icons.Rounded.Lock
        is Section.ByLabel -> (labels[section.labelId]?.name ?: "Label") to labels[section.labelId].vector
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val shape = MaterialShapes.Cookie6Sided.toShape()
        val label = (section as? Section.ByLabel)?.let { labels[it.labelId] }
        val behind = labelContainer(label?.color, LocalDarkTheme.current) ?: MaterialTheme.colorScheme.primaryContainer
        Box(Modifier.size(52.dp).clip(shape).background(behind), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = label.tint(MaterialTheme.colorScheme.onPrimaryContainer))
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.headlineLarge)
            Text(if (n == 1) "1 note" else "$n notes", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---- Filters ----------------------------------------------------------------------------------

@Composable
private fun FilterRow(type: NoteType, onType: (NoteType) -> Unit, labels: List<Label>, section: Section, onSection: (Section) -> Unit) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        items(NoteType.entries, key = { "t-${it.name}" }) { t ->
            val selected = type == t
            val icon = when (t) {
                NoteType.All -> Icons.Rounded.Apps
                NoteType.Text -> Icons.Rounded.Notes
                NoteType.Lists -> Icons.Rounded.Checklist
                NoteType.Photos -> Icons.Rounded.Image
            }
            val corner by animateDpAsState(if (selected) 12.dp else 50.dp, spring(dampingRatio = 0.6f), label = "c")
            FilterChip(
                selected = selected,
                onClick = { onType(t) },
                label = { Text(t.label) },
                leadingIcon = { Icon(icon, null, Modifier.size(FilterChipDefaults.IconSize)) },
                shape = RoundedCornerShape(corner),
            )
        }
        if (labels.isNotEmpty()) {
            item(key = "divider") {
                Box(Modifier.padding(horizontal = 4.dp).height(32.dp).width(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
            }
            items(labels, key = { "l-${it.id}" }) { label ->
                val selected = (section as? Section.ByLabel)?.labelId == label.id
                val corner by animateDpAsState(if (selected) 12.dp else 50.dp, spring(dampingRatio = 0.6f), label = "c")
                FilterChip(
                    selected = selected,
                    onClick = { onSection(if (selected) Section.Notes else Section.ByLabel(label.id)) },
                    label = { Text(label.name) },
                    leadingIcon = { Icon(label.vector, null, Modifier.size(FilterChipDefaults.IconSize), tint = label.tint(LocalContentColor.current)) },
                    shape = RoundedCornerShape(corner),
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
}

// ---- Coming up --------------------------------------------------------------------------------

@Composable
private fun ComingUp(notes: List<Note>, onOpen: (Note) -> Unit) {
    Column {
        GroupHeader("Coming up", notes.size)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(notes, key = { it.id }) { n ->
                val at = n.reminderAt ?: return@items
                val overdue = at < System.currentTimeMillis()
                Surface(
                    onClick = { onOpen(n) },
                    shape = RoundedCornerShape(24.dp),
                    color = if (overdue) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.width(200.dp).animateItem(),
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        val c = if (overdue) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onTertiary
                        Column(
                            Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(timeFormat(at).substringBefore(' '), style = MaterialTheme.typography.titleMedium, color = c)
                            Text(timeFormat(at).substringAfter(' '), style = MaterialTheme.typography.labelSmall, color = c)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                n.title.ifBlank { RichText.strip(n.content).lineSequence().firstOrNull().orEmpty().ifBlank { "Untitled" } },
                                style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                if (overdue) "Overdue" else reminderLabel(at).substringBefore(','),
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---- Pinned carousel ---------------------------------------------------------------------------

@Composable
private fun PinnedCarousel(notes: List<Note>, onOpen: (Note) -> Unit, onLongPress: (Note) -> Unit) {
    val context = LocalContext.current
    val state = rememberCarouselState { notes.size }
    val rich = richColors()
    // Uncontained carousel: every card keeps its size (nothing gets squashed), so a note always
    // flies back to exactly where it came from.
    HorizontalUncontainedCarousel(
        state = state,
        itemWidth = 220.dp,
        itemSpacing = 10.dp,
        modifier = Modifier.fillMaxWidth().height(210.dp),
    ) { i ->
        val note = notes[i]
        val page = rememberPage(note)
        val image = note.images.firstOrNull()
        val pictured = image != null
        val pagePicture = if (pictured) null else page?.picture
        val info = carouselItemDrawInfo
        val cardShape = RoundedCornerShape(28.dp)
        // The carousel squeezes items by masking them. This inner box is laid out exactly over the
        // visible (masked) part, so the open/close animation starts from what you actually see,
        // with its rounded corners, and the text sits at the visible card's left edge.
        Box(
            Modifier
                .fillMaxSize()
                .layout { measurable, constraints ->
                    val r = info.maskRect
                    val w = r.width.toInt().coerceIn(1, constraints.maxWidth)
                    val placeable = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(w, constraints.maxHeight))
                    layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(r.left.toInt(), 0) }
                }
                .noteSharedBounds(note.id, cardShape)
                .clip(cardShape)
                .background(noteContainerColor(note.colorKey))
                .combinedClickable(onClick = { onOpen(note) }, onLongClick = { onLongPress(note) })
        ) {
            if (pictured) {
                AsyncImage(ImageStore.model(image), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f))))
            }
            // The carousel squeezes items by masking them; keep the text glued to the visible
            // part's left edge (so narrow items show the start of the note, not the end) and
            // fade the details away as an item gets small.
            // A page's picture often has words in it, so the title goes under it instead of over it.
            if (pagePicture != null && page != null) Column(Modifier.fillMaxSize().scaledInFlight()) {
                PagePicture(
                    pagePicture,
                    Modifier.fillMaxWidth().padding(6.dp).weight(1f)
                        .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 10.dp, bottomEnd = 10.dp))
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
                )
                Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 16.dp)) {
                    Text(note.title.ifBlank { page.title }, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.PushPin, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp).graphicsLayer { rotationZ = 35f })
                        Text(page.site, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            } else Column(
                Modifier
                    .align(if (pictured) Alignment.BottomStart else Alignment.TopStart)
                    .scaledInFlight()
                    .graphicsLayer {
                        val range = (info.maxSize - info.minSize).coerceAtLeast(1f)
                        alpha = (0.35f + 0.65f * ((info.size - info.minSize) / range)).coerceIn(0f, 1f)
                    }
                    .padding(18.dp),
            ) {
                Icon(
                    Icons.Rounded.PushPin, null,
                    tint = if (pictured) Color.White else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = 35f },
                )
                Spacer(Modifier.height(8.dp))
                var titleLines by remember { mutableIntStateOf(1) }
                Text(
                    note.title.ifBlank { if (note.isChecklist) "Checklist" else if (page?.bare == true) page.host else "Untitled" },
                    style = MaterialTheme.typography.headlineSmall,
                    color = if (pictured) Color.White else MaterialTheme.colorScheme.onSurface,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    onTextLayout = { titleLines = it.lineCount },
                )
                if (!pictured) {
                    Spacer(Modifier.height(6.dp))
                    val open = remember(note) { note.items.groups().filterNot { it.root.checked }.flatMap { it.all }.filter { !it.checked && it.text.isNotBlank() } }
                    // As many as there's room for under the title.
                    if (note.isChecklist && open.isNotEmpty()) Column { open.take(if (titleLines > 1) 3 else 4).forEach { ChecklistLine(it) } }
                    else Text(
                        remember(note, rich, page?.title) { if (note.isChecklist) AnnotatedString("All done ✓") else RichText.preview(if (page?.bare == true) page.title else page?.rest ?: note.content, 5, rich, null) },
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 5, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// ---- Selection ---------------------------------------------------------------------------------

@Composable
private fun SelectionTopBar(count: Int, onClose: () -> Unit, onSelectAll: () -> Unit) {
    TopAppBar(
        navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Clear selection") } },
        title = {
            AnimatedContent(
                count,
                transitionSpec = {
                    if (targetState > initialState) slideInVertically { it } + fadeIn() togetherWith slideOutVertically { -it } + fadeOut()
                    else slideInVertically { -it } + fadeIn() togetherWith slideOutVertically { it } + fadeOut()
                },
                label = "count",
            ) { Text("$it selected", style = MaterialTheme.typography.titleLarge) }
        },
        actions = { TextButton(onClick = onSelectAll) { Text("Select all") } },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    )
}

@Composable
private fun SelectionToolbar(
    section: Section,
    selected: List<Note>,
    onPin: () -> Unit,
    onColor: () -> Unit,
    onLabel: () -> Unit,
    onArchive: () -> Unit,
    onUnarchive: () -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit,
    onDuplicate: () -> Unit,
    onLock: () -> Unit,
    onUnlockNotes: () -> Unit,
    onMerge: () -> Unit,
) {
    val maxW = LocalPaneWidth.current - 48.dp
    HorizontalFloatingToolbar(expanded = true, colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors()) {
        // Scrolls in narrow windows instead of overflowing off-screen.
        Row(Modifier.widthIn(max = maxW).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        when (section) {
            Section.Trash -> {
                ToolbarAction(Icons.Rounded.RestoreFromTrash, "Restore", onRestore)
                ToolbarAction(Icons.Rounded.DeleteForever, "Delete forever", onDeleteForever)
            }
            Section.Vault -> {
                ToolbarAction(Icons.Rounded.LockOpen, "Remove lock", onUnlockNotes)
                ToolbarAction(Icons.Rounded.Palette, "Colour", onColor)
                ToolbarAction(Icons.AutoMirrored.Rounded.Label, "Labels", onLabel)
                ToolbarAction(Icons.Rounded.Delete, "Move to trash", onTrash)
            }
            Section.Archive -> {
                ToolbarAction(Icons.Rounded.Unarchive, "Unarchive", onUnarchive)
                ToolbarAction(Icons.Rounded.Palette, "Colour", onColor)
                ToolbarAction(Icons.AutoMirrored.Rounded.Label, "Labels", onLabel)
                ToolbarAction(Icons.Rounded.Delete, "Move to trash", onTrash)
            }
            else -> {
                val allPinned = selected.isNotEmpty() && selected.all { it.isPinned }
                ToolbarAction(if (allPinned) Icons.Rounded.PushPin else Icons.Outlined.OutlinedPushPin, if (allPinned) "Unpin" else "Pin", onPin)
                ToolbarAction(Icons.Rounded.Palette, "Colour", onColor)
                ToolbarAction(Icons.AutoMirrored.Rounded.Label, "Labels", onLabel)
                ToolbarAction(Icons.Rounded.Lock, "Lock", onLock)
                ToolbarAction(Icons.Rounded.ContentCopy, "Duplicate", onDuplicate)
                if (selected.size >= 2) ToolbarAction(Icons.Rounded.CallMerge, "Merge into one note", onMerge)
                ToolbarAction(Icons.Rounded.Archive, "Archive", onArchive)
                ToolbarAction(Icons.Rounded.Delete, "Move to trash", onTrash)
            }
        }
        }
    }
}

@Composable
private fun ToolbarAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = onClick, shapes = IconButtonDefaults.shapes()) { Icon(icon, label) }
    }
}

// ---- Misc --------------------------------------------------------------------------------------

@Composable
private fun GroupHeader(text: String, count: Int, modifier: Modifier = Modifier, action: (() -> Unit)? = null, actionLabel: String = "") {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 8.dp, end = 0.dp, top = if (action != null) 6.dp else 14.dp, bottom = if (action != null) 0.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(8.dp))
        Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.secondaryContainer) {
            Text("$count", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
        }
        if (action != null) {
            Spacer(Modifier.weight(1f))
            TextButton(onClick = action, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.SwapVert, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(actionLabel)
            }
        }
    }
}

@Composable
private fun TrashBanner(onEmptyTrash: () -> Unit, modifier: Modifier) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.AutoDelete, null)
            Text(
                "Notes in the trash are deleted after ${com.example.neatly.data.NotesRepository.trashDays} days. Swipe to restore.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(horizontal = 14.dp),
            )
            TextButton(onClick = onEmptyTrash) { Text("Empty") }
        }
    }
}

@Composable
private fun SectionEmptyState(section: Section, query: String, type: NoteType, modifier: Modifier) {
    if (query.isNotBlank()) {
        EmptyState(Icons.Rounded.SearchOff, "Nothing matches", "No notes contain \"${query.trim()}\". Try a different word.", modifier, MaterialShapes.Ghostish)
        return
    }
    if (type != NoteType.All) {
        val (icon, msg) = when (type) {
            NoteType.Photos -> Icons.Rounded.Image to "Add a photo to a note, or drag one in from another app."
            NoteType.Lists -> Icons.Rounded.Checklist to "Start a checklist from the pencil button."
            else -> Icons.Rounded.Notes to "Nothing here yet."
        }
        EmptyState(icon, "No ${type.label.lowercase()} yet", msg, modifier, MaterialShapes.Pentagon)
        return
    }
    when (section) {
        Section.Notes -> EmptyState(Icons.Rounded.AutoAwesome, "A clean slate", "Tap the pencil to jot something down, start from a template, or drop in a photo.", modifier, MaterialShapes.Cookie9Sided)
        Section.Reminders -> EmptyState(Icons.Rounded.NotificationsNone, "No reminders", "Tap the bell button to make a note that nudges you later.", modifier, MaterialShapes.Sunny)
        Section.Archive -> EmptyState(Icons.Rounded.Inventory2, "Archive is empty", "Swipe a note to archive it. It stays searchable, just out of the way.", modifier, MaterialShapes.Clover4Leaf)
        Section.Trash -> EmptyState(Icons.Rounded.DeleteSweep, "Trash is empty", "Deleted notes wait here for ${com.example.neatly.data.NotesRepository.trashDays} days before they're gone.", modifier, MaterialShapes.Puffy)
        Section.Vault -> EmptyState(Icons.Rounded.EnhancedEncryption, "Nothing locked yet", "Tap the pencil to write a private note, or select notes and tap the lock.", modifier, MaterialShapes.Cookie12Sided)
        is Section.ByLabel -> EmptyState(Icons.AutoMirrored.Rounded.Label, "No notes here yet", "New notes you make here get this label automatically.", modifier, MaterialShapes.Flower)
    }
}

@Composable
private fun VaultPanel(unlocked: Boolean, count: Int, onUnlock: () -> Unit, onLock: () -> Unit) {
    val context = LocalContext.current
    val available = remember { com.example.neatly.security.Vault.availability(context) == androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS }
    if (unlocked) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.LockOpen, null)
                Text(
                    "Unlocked. Notes here are encrypted and lock again when you leave.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f).padding(horizontal = 14.dp),
                )
                FilledTonalButton(onClick = onLock) { Text("Lock") }
            }
        }
        return
    }
    val rot = rememberSettlingRotation()
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(contentAlignment = Alignment.Center) {
            val shape = MaterialShapes.Cookie12Sided.toShape()
            Box(Modifier.size(150.dp).graphicsLayer { rotationZ = rot() }.clip(shape).background(MaterialTheme.colorScheme.primaryContainer))
            Icon(Icons.Rounded.Lock, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(56.dp))
        }
        Spacer(Modifier.height(24.dp))
        Text(if (count == 0) "Your private space" else "$count locked ${if (count == 1) "note" else "notes"}", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(
            if (available) "Locked notes are encrypted with a key that only opens with your fingerprint, face or screen lock."
            else "Set up a screen lock (PIN, pattern, password or biometrics) on this phone to use Locked notes.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        if (available) {
            Button(onClick = onUnlock, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.MediumContentPadding,
                modifier = Modifier.heightIn(min = ButtonDefaults.MediumContainerHeight)) {
                Icon(Icons.Rounded.Fingerprint, null)
                Spacer(Modifier.width(8.dp))
                Text("Unlock")
            }
        } else {
            Button(onClick = {
                runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)) }
            }, shapes = ButtonDefaults.shapes()) { Text("Open security settings") }
        }
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.DeleteForever, null) },
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
            ) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** True while the user is scrolling towards the top (or hasn't scrolled). */
@Composable
private fun LazyStaggeredGridState.isScrollingUp(): Boolean {
    var previousIndex by remember(this) { mutableIntStateOf(firstVisibleItemIndex) }
    var previousOffset by remember(this) { mutableIntStateOf(firstVisibleItemScrollOffset) }
    return remember(this) {
        derivedStateOf {
            if (previousIndex != firstVisibleItemIndex) {
                previousIndex > firstVisibleItemIndex
            } else {
                previousOffset >= firstVisibleItemScrollOffset
            }.also {
                previousIndex = firstVisibleItemIndex
                previousOffset = firstVisibleItemScrollOffset
            }
        }
    }.value
}
