package com.example.neatly.ui.editor

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.carousel.HorizontalMultiBrowseCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import coil3.compose.AsyncImage
import com.example.neatly.data.ChecklistItem
import com.example.neatly.data.groups
import com.example.neatly.ui.components.daysUntil
import com.example.neatly.ui.components.dueLabel
import com.example.neatly.ui.components.todayUtcMidnight
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.material.icons.automirrored.rounded.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.rounded.FormatIndentIncrease
import com.example.neatly.data.Fmt
import com.example.neatly.data.ImageStore
import com.example.neatly.data.Label
import com.example.neatly.data.Note
import com.example.neatly.data.ReminderRepeat
import com.example.neatly.data.RichText
import com.example.neatly.reminders.ReminderScheduler
import com.example.neatly.ui.NeatlyViewModel
import com.example.neatly.ui.Screen
import com.example.neatly.ui.components.*
import com.example.neatly.ui.home.ConfirmDialog
import com.example.neatly.ui.theme.BricolageTitle
import com.example.neatly.ui.theme.noteContainerColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.abs

/** How a back gesture turns into movement: eager at first, then it resists. Material's own curve. */
private val BackEasing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)

private enum class EditorSheet { Color, Labels, Reminder }
private enum class ToolbarMode { Main, Format }
private val ToolbarWidthMax = 248.dp

/** Width-aware sizes, so the editor still works in pop-up / split-screen / freeform windows. */
private val ToolbarWidth: androidx.compose.ui.unit.Dp
    @Composable get() {
        val w = LocalPaneWidth.current
        // Leave room for the FAB and the toolbar's own padding.
        return minOf(ToolbarWidthMax, (w - 132.dp).coerceAtLeast(144.dp))
    }

@Composable
fun EditorScreen(app: NeatlyViewModel, screen: Screen.Editor) {
    val vm: EditorViewModel = viewModel(
        key = "editor-${screen.sessionKey}",
        factory = viewModelFactory {
            initializer {
                val cached = app.allNotes.value?.firstOrNull { it.id == screen.noteId && !it.isLocked }
                EditorViewModel(app.repository, screen.noteId, screen.initial, cached)
            }
        },
    )
    val note by vm.note.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    val saved by vm.saved.collectAsStateWithLifecycle()
    val canUndo by vm.canUndo.collectAsStateWithLifecycle()
    val canRedo by vm.canRedo.collectAsStateWithLifecycle()
    val labels by app.labels.collectAsStateWithLifecycle()
    val labelMap = remember(labels) { labels.associateBy { it.id } }
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val context = LocalContext.current

    val windowWidth = LocalPaneWidth.current.value.toInt()
    var sheet by remember { mutableStateOf(if (screen.openReminder) EditorSheet.Reminder else null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    var toolbarMode by remember { mutableStateOf(ToolbarMode.Main) }
    var viewerIndex by remember { mutableStateOf<Int?>(null) }
    var dropHover by remember { mutableStateOf(false) }
    var confetti by remember { mutableIntStateOf(0) }
    var finding by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var findIndex by remember { mutableIntStateOf(0) }
    var sketching by remember { mutableStateOf(false) }

    // The body's text + selection lives here so formatting buttons can act on the selection.
    var body by remember { mutableStateOf(TextFieldValue(note.content)) }
    val revision by vm.revision.collectAsStateWithLifecycle()
    LaunchedEffect(revision) {
        val text = vm.note.value.content
        if (body.text != text) {
            val end = text.length
            body = body.copy(text = text, selection = TextRange(body.selection.start.coerceAtMost(end), body.selection.end.coerceAtMost(end)))
        }
    }
    fun updateBody(v: TextFieldValue) {
        body = v
        if (v.text != note.content) vm.setContent(v.text)
    }
    // ---- Links between notes -------------------------------------------------------------------
    val allNotes = app.allNotes.collectAsStateWithLifecycle().value.orEmpty()
    val linkable = remember(allNotes, note.id) { allNotes.filter { !it.isTrashed && !it.isLocked && it.title.isNotBlank() && it.id != note.id } }
    val backlinks = remember(allNotes, note.title, note.id) {
        val t = note.title.trim()
        if (t.isEmpty() || note.isLocked) emptyList()
        else allNotes.filter { n ->
            n.id != note.id && !n.isTrashed && !n.isLocked &&
                (RichText.noteLinks(n.content).any { it.equals(t, true) } || n.items.any { i -> RichText.noteLinks(i.text).any { it.equals(t, true) } })
        }
    }
    fun openLink(title: String) {
        haptics.click()
        scope.launch { vm.flush(); app.openLinkedNote(title, note.id) }
    }
    val matches = remember(body.text, findQuery, finding) { if (finding) findMatches(body.text, findQuery) else emptyList() }
    val currentMatch = if (matches.isEmpty()) -1 else findIndex.mod(matches.size)
    fun replaceCurrent(with: String) {
        val r = matches.getOrNull(currentMatch) ?: return
        val t = body.text.replaceRange(r.first, r.last + 1, with)
        updateBody(TextFieldValue(t, TextRange(r.first + with.length)))
    }
    fun replaceAll(with: String) {
        if (matches.isEmpty()) return
        val sb = StringBuilder(body.text)
        matches.asReversed().forEach { r -> sb.replace(r.first, r.last + 1, with) }
        val n = matches.size
        updateBody(TextFieldValue(sb.toString(), TextRange(0)))
        app.post(if (n == 1) "Replaced 1 match" else "Replaced $n matches")
    }
    androidx.activity.compose.BackHandler(enabled = finding) { finding = false }

    // Celebrate finishing a checklist.
    val allDone = note.isChecklist && note.items.count { it.text.isNotBlank() } >= 2 && note.items.filter { it.text.isNotBlank() }.all { it.checked }
    var wasAllDone by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(allDone, loaded) {
        if (!loaded) return@LaunchedEffect
        if (wasAllDone == false && allDone) { confetti++; haptics.confirm() }
        wasAllDone = allDone
    }

    fun close(after: (Note?) -> Unit = {}) {
        if (closing) return
        closing = true
        scope.launch {
            val result = vm.close()
            app.back()
            after(result)
        }
    }

    val gone by vm.gone.collectAsStateWithLifecycle()
    LaunchedEffect(gone) {
        if (gone && !closing) { closing = true; app.back(); app.post("That note was deleted on another device") }
    }

    // ---- Launchers -------------------------------------------------------------------------
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(12)) { uris ->
        if (uris.isNotEmpty()) scope.launch { vm.addPhotos(context, uris.mapNotNull { ImageStore.import(context, it, vault = vm.note.value.isLocked) }) }
    }
    var pendingCamera by remember { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val name = pendingCamera
        pendingCamera = null
        if (name != null) scope.launch {
            if (ok && ImageStore.sealCameraCapture(context, name, vault = vm.note.value.isLocked)) vm.addPhotos(context, listOf(name))
            else ImageStore.file(context, name).delete()
        }
    }
    val dictation = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let {
                vm.appendText(it.replaceFirstChar { c -> c.uppercase() })
            }
        }
    }
    fun startDictation() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak your note")
        runCatching { dictation.launch(intent) }.onFailure { app.post("Voice typing isn't available on this device") }
    }

    // Opened from a widget with something to do straight away (once per opening).
    var startHandled by rememberSaveable(screen.sessionKey) { mutableStateOf(screen.start == null) }
    LaunchedEffect(loaded, screen.start) {
        if (!loaded || startHandled || note.isSealedShut) return@LaunchedEffect
        startHandled = true
        delay(450) // let the opening animation settle
        when (screen.start) {
            com.example.neatly.widget.WidgetStart.ADD_ITEM -> if (vm.note.value.isChecklist) vm.addItem(null)
            com.example.neatly.widget.WidgetStart.DICTATE -> startDictation()
            com.example.neatly.widget.WidgetStart.CAMERA -> {
                val (name, uri) = ImageStore.newCameraTarget(context)
                pendingCamera = name
                runCatching { camera.launch(uri) }.onFailure { app.post("No camera app found") }
            }
        }
    }

    // ---- Locked notes ---------------------------------------------------------------------
    val vaultOpen by app.vaultUnlocked.collectAsStateWithLifecycle()
    com.example.neatly.security.SecureWindow(note.isLocked)
    DisposableEffect(note.isLocked) {
        app.editingLocked.value = note.isLocked
        onDispose { app.editingLocked.value = false }
    }
    // If it was opened while locked (e.g. from a notification), reload once unlocked.
    LaunchedEffect(vaultOpen) { if (vaultOpen && note.isSealedShut) vm.reload() }

    // ---- Comfort ---------------------------------------------------------------------------------
    val keepOn = app.settings.collectAsStateWithLifecycle().value.keepScreenOn
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(keepOn) {
        view.keepScreenOn = keepOn
        onDispose { view.keepScreenOn = false }
    }
    var showInfo by remember { mutableStateOf(false) }
    var sharingImage by remember { mutableStateOf(false) }
    var savingTemplate by remember { mutableStateOf(false) }
    if (savingTemplate) {
        var name by remember { mutableStateOf(note.title.ifBlank { if (note.isChecklist) "My checklist" else "My template" }) }
        AlertDialog(
            onDismissRequest = { savingTemplate = false },
            icon = { Icon(Icons.Rounded.Bookmark, null) },
            title = { Text("Save as template") },
            text = {
                Column {
                    Text(
                        "Start new notes from this one later, from New › From template. Photos and reminders aren't included" +
                            if (note.isChecklist) ", and items start unticked." else ".",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(name, { name = it.take(80) }, label = { Text("Template name") }, singleLine = true, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(onClick = { savingTemplate = false; haptics.confirm(); app.saveAsTemplate(name, vm.note.value) }, enabled = name.isNotBlank()) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { savingTemplate = false }) { Text("Cancel") } },
        )
    }
    var showHistory by remember { mutableStateOf(false) }
    var reading by rememberSaveable { mutableStateOf(false) }
    var stickyTick by remember { mutableIntStateOf(0) }
    val isSticky = remember(note.id, stickyTick) { com.example.neatly.reminders.StickyNotes.isShown(context, note.id) }
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && com.example.neatly.reminders.StickyNotes.show(context, note)) { stickyTick++; app.post("Showing in your notifications") }
        else if (!granted) app.post("Allow notifications for Neatly to use this")
    }
    if (showHistory) HistorySheet(vm, onRestore = { v -> vm.restoreVersion(v); showHistory = false; app.post("Version restored · undo is at the top") }, onDismiss = { showHistory = false })
    val exportMd = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) scope.launch {
            val ok = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(note.toMarkdown().toByteArray()) }
                }
            }.isSuccess
            app.post(if (ok) "Exported as Markdown" else "Couldn't export the note")
        }
    }
    if (showInfo) NoteInfoSheet(note, onDismiss = { showInfo = false })
    if (sharingImage) ShareImageSheet(note, labelMap, onDismiss = { sharingImage = false })
    if (sketching) {
        SketchPad(
            onSave = { bitmap ->
                sketching = false
                scope.launch {
                    ImageStore.importBitmap(context, bitmap, vault = vm.note.value.isLocked)?.let { vm.addPhotos(context, listOf(it)); app.post("Sketch added") }
                        ?: app.post("Couldn't save the sketch")
                }
            },
            onDismiss = { sketching = false },
        )
    }

    // ---- Predictive back ---------------------------------------------------------------------
    var backProgress by remember { mutableFloatStateOf(0f) }
    // The note leans after the finger: [hold] is how far the gesture has got, [lean] which way.
    val hold = remember { Animatable(0f) }
    val density = LocalDensity.current
    var lean by remember { mutableStateOf(Offset.Zero) }
    var hasCard by remember { mutableStateOf(true) }
    val navBack = LocalNavBack.current
    val inPaneBack = LocalInPane.current
    if (inPaneBack) {
        LaunchedEffect(note.id) { if (note.id != 0L) app.paneNoteId = note.id }
        DisposableEffect(Unit) { onDispose { if (app.paneNoteId == note.id) app.paneNoteId = null } }
    }
    PredictiveBackHandler(enabled = !closing && sheet == null && viewerIndex == null && !finding && !sketching) { events ->
        // Full screen: the gesture scrubs the real close animation (the note shrinks into its card
        // and the list shows behind it). Beside the list there's nothing to reveal, so it just eases back.
        val scrub = if (inPaneBack) null else navBack
        var startY = Float.NaN
        try {
            events.collect { e ->
                if (scrub == null) { backProgress = e.progress; return@collect }
                if (startY.isNaN()) startY = e.touchY
                // Moves most at first and then resists. It only ever gets part of the way: letting go does the rest.
                val p = BackEasing.transform(e.progress.coerceIn(0f, 1f))
                lean = with(density) {
                    val side = if (e.swipeEdge == BackEventCompat.EDGE_RIGHT) -1 else 1
                    Offset(side * 12.dp.toPx(), ((e.touchY - startY) * 0.08f).coerceIn(-28.dp.toPx(), 28.dp.toPx()))
                }
                hold.snapTo(p)
                scrub.seek(morphTimeAt(p * 0.15f))
            }
            close()
            scope.launch { hold.animateTo(0f, tween(MorphMillis - 100, easing = MorphEasing)) }
        } catch (e: CancellationException) {
            backProgress = 0f
            scrub?.cancel?.invoke()
            scope.launch { hold.animateTo(0f, tween(220, easing = LinearOutSlowInEasing)) }
            throw e
        }
    }
    val container by animateColorAsState(noteContainerColor(note.colorKey), tween(400), label = "bg")
    // Rounded like a card while flying in/out, square once fully open.
    val nav = LocalNavScope.current
    val navCorner = nav?.transition?.animateDp(
        // Round off almost immediately, so a half-finished back swipe never shows square corners,
        // and stay round until the note nearly fills the screen.
        transitionSpec = { if (targetState == EnterExitState.Visible) tween(MorphMillis - 60, easing = FastOutLinearInEasing) else tween(90, easing = FastOutSlowInEasing) },
        label = "corner",
    ) { if (it == EnterExitState.Visible) 0.dp else 28.dp }
    // The radius is only ever read while drawing, so the (large) editor isn't recomposed on every
    // frame of the open / close animation.
    val radius = remember(navCorner) { { maxOf(navCorner?.value ?: 0.dp, (backProgress * 48).dp, (hold.value * 56).dp.coerceAtMost(28.dp)) } }
    // The bars belong to the open note, so they go before it becomes a card and come once it's open.
    val bars = nav?.transition?.animateFloat(
        transitionSpec = { if (targetState == EnterExitState.Visible) tween(160, delayMillis = 140) else tween(110, delayMillis = 20) },
        label = "bars",
    ) { if (it == EnterExitState.Visible) 1f else 0f }
    // As it closes, the text goes before the card's own appears, or you'd see both at once. A photo stays,
    // because the card has the same one.
    val writing = nav?.transition?.animateFloat(
        transitionSpec = { if (targetState == EnterExitState.PostExit) tween(75, delayMillis = 45) else snap() },
        label = "writing",
    ) { if (it == EnterExitState.PostExit && note.images.isEmpty()) 0f else 1f }
    val barsAlpha = Modifier.graphicsLayer { alpha = bars?.value ?: 1f }
    val flyingShape = remember(radius) { LiveRoundedShape(radius) }
    val inPane = LocalInPane.current

    // Keyboard shortcuts for tablets and Chromebooks with a keyboard.
    fun shortcut(e: androidx.compose.ui.input.key.KeyEvent): Boolean {
        if (e.type != KeyEventType.KeyDown || !e.isCtrlPressed || note.isSealedShut) return false
        val formatting = !note.isChecklist && !reading
        fun format(f: Fmt): Boolean {
            if (!formatting) return false
            haptics.tick(); updateBody(RichText.toggleInline(body, f)); return true
        }
        return when (e.key) {
            Key.B -> format(Fmt.Bold)
            Key.I -> format(Fmt.Italic)
            Key.U -> format(Fmt.Underline)
            Key.Z -> { if (e.isShiftPressed) vm.redo() else vm.undo(); true }
            Key.Y -> { vm.redo(); true }
            Key.F -> { if (!note.isChecklist) { reading = false; finding = true }; true }
            Key.K -> if (formatting) { updateBody(RichText.startLink(body)); true } else false
            Key.P -> { haptics.toggle(!note.isPinned); vm.togglePin(); true }
            Key.Enter, Key.W -> { close(); true }
            else -> false
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent(::shortcut)
            .graphicsLayer {
                // With no card to go back to, it just shrinks a little.
                val s = 1f - backProgress * 0.04f - (if (hasCard) 0f else hold.value * 0.06f)
                scaleX = s; scaleY = s
                translationX = backProgress * 24.dp.toPx()
                shape = RoundedCornerShape(radius())
                clip = true
            }
            .noteSharedBounds(note.id, flyingShape, follow = { lean * hold.value }, onMatch = { hasCard = it })
            // Also round the (scaled) content itself, so its top edge never shows square corners.
            .clip(flyingShape)
            .background(container)
            .noteDropTarget(onHover = { dropHover = it }) { uris, text ->
                haptics.confirm()
                scope.launch {
                    vm.addPhotos(context, uris.mapNotNull { ImageStore.import(context, it, vault = vm.note.value.isLocked) })
                    text?.let(vm::appendText)
                }
            }
    ) {
        // The cover photo goes right up behind the bar, which turns solid once you've scrolled past the photo.
        val scroll = rememberScrollState()
        val covered = loaded && note.images.isNotEmpty() && !note.isSealedShut
        var coverHeight by remember { mutableIntStateOf(0) }
        var barHeight by remember { mutableIntStateOf(0) }
        val overPhoto by remember(covered) { derivedStateOf { covered && !finding && scroll.value < coverHeight - barHeight } }
        val solid by animateFloatAsState(if (covered && !overPhoto) 1f else 0f, tween(180), label = "bar")
        val shade by animateFloatAsState(if (overPhoto) 1f else 0f, tween(180), label = "shade")
        val onPhoto = if (covered) Modifier.clip(RoundedCornerShape(50)).drawBehind { drawRect(container.copy(alpha = 0.92f * shade)) } else Modifier
        Scaffold(
            modifier = Modifier.graphicsLayer { alpha = writing?.value ?: 1f },
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
            topBar = {
                Column(
                    barsAlpha
                        .onSizeChanged { barHeight = it.height }
                        .drawBehind {
                            // So the time and battery can be read on any photo.
                            if (shade > 0f) drawRect(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(container.copy(alpha = 0.7f * shade), container.copy(alpha = 0f))))
                            if (solid > 0f) drawRect(container.copy(alpha = solid))
                        }
                ) {
                TopAppBar(
                    navigationIcon = {
                        FilledTonalIconButton(onClick = { haptics.click(); close() }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.padding(start = 4.dp)) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back")
                        }
                    },
                    title = { Box(if (covered) Modifier.padding(start = 8.dp).then(onPhoto).padding(end = 14.dp, top = 11.dp, bottom = 11.dp) else Modifier) { SaveIndicator(saved, showLabel = windowWidth >= 420) } },
                    actions = { Row(onPhoto, verticalAlignment = Alignment.CenterVertically) {
                        // Tablets: open the note across the whole screen, or put it back beside the list.
                        if (inPane || (app.twoPane && app.editorExpanded)) {
                            IconButton(onClick = { haptics.click(); app.editorExpanded = inPane }) {
                                Icon(
                                    if (inPane) Icons.Rounded.OpenInFull else Icons.Rounded.CloseFullscreen,
                                    if (inPane) "Open full screen" else "Show beside the list",
                                )
                            }
                        }
                        if (windowWidth >= 340) {
                            IconButton(onClick = { haptics.click(); vm.undo() }, enabled = canUndo) { Icon(Icons.AutoMirrored.Rounded.Undo, "Undo") }
                            IconButton(onClick = { haptics.click(); vm.redo() }, enabled = canRedo) { Icon(Icons.AutoMirrored.Rounded.Redo, "Redo") }
                        }
                        if (!note.isChecklist && windowWidth >= 380) {
                            IconToggleButton(checked = reading, onCheckedChange = { haptics.toggle(it); reading = it }) {
                                Icon(if (reading) Icons.Rounded.EditNote else Icons.Rounded.AutoStories, if (reading) "Back to editing" else "Reading mode")
                            }
                        }
                        IconToggleButton(checked = note.isPinned, onCheckedChange = { haptics.toggle(it); vm.togglePin() }) {
                            val rotation by animateFloatAsState(if (note.isPinned) 35f else 0f, spring(dampingRatio = 0.4f), label = "pin")
                            Icon(
                                if (note.isPinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                                if (note.isPinned) "Unpin" else "Pin",
                                modifier = Modifier.graphicsLayer { rotationZ = rotation },
                            )
                        }
                        IconButton(onClick = { haptics.click(); sheet = EditorSheet.Reminder }) {
                            Icon(if (note.reminderAt != null) Icons.Rounded.NotificationsActive else Icons.Rounded.AddAlert, "Reminder")
                        }
                        OverflowMenu(
                            note = note,
                            onShare = {
                                val uris = note.images.mapNotNull { runCatching { ImageStore.shareUri(context, it) }.getOrNull() }
                                val send = (if (uris.isEmpty()) Intent(Intent.ACTION_SEND).setType("text/plain") else ImageStore.shareIntent(uris))
                                    .putExtra(Intent.EXTRA_SUBJECT, note.title)
                                    .putExtra(Intent.EXTRA_TEXT, note.asPlainText())
                                context.startActivity(Intent.createChooser(send, "Share note"))
                            },
                            onCopy = {
                                val clip = ClipData.newPlainText(if (note.isLocked) "Note" else note.title, note.asPlainText())
                                // Keyboards & clipboard previews hide text marked sensitive.
                                if (note.isLocked) clip.description.extras = android.os.PersistableBundle().apply {
                                    putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                                }
                                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                            },
                            onToggleLock = {
                                if (note.isLocked) {
                                    // The menu is there even while the note is closed, so make sure it can be read.
                                    app.requireVault {
                                        scope.launch {
                                            app.post(if (vm.setLocked(context, false)) "Lock removed" else "Couldn't copy a photo, so the note is still locked")
                                        }
                                    }
                                } else {
                                    app.beforeLocking {
                                        scope.launch {
                                            app.post(if (vm.setLocked(context, true)) "Note locked. Find it under Locked." else "The note isn't locked, because a photo ${app.photoProblem()}")
                                        }
                                    }
                                }
                            },
                            onDuplicate = { close { n -> n?.let { app.duplicate(listOf(it)) } } },
                            onArchive = { close { n -> n?.let { if (it.isArchived) app.unarchive(listOf(it)) else app.archive(listOf(it)) } } },
                            onDelete = {
                                if (note.isTrashed) confirmDelete = true
                                else close { n -> n?.let { app.trash(listOf(it)) } }
                            },
                            onRestore = { close { n -> n?.let { app.restore(listOf(it)) } } },
                            onUncheckAll = vm::uncheckAll,
                            onClearChecked = vm::clearChecked,
                            onSortItems = vm::sortItems,
                            onHistory = { showHistory = true },
                            isSticky = isSticky,
                            onToggleSticky = {
                                scope.launch {
                                    if (isSticky) {
                                        com.example.neatly.reminders.StickyNotes.hide(context, note.id); stickyTick++
                                        app.post("Removed from notifications")
                                    } else {
                                        val saved = vm.flush() ?: return@launch app.post("Write something first")
                                        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                                        if (!granted) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        else if (com.example.neatly.reminders.StickyNotes.show(context, saved)) { stickyTick++; app.post("Showing in your notifications") }
                                    }
                                }
                            },
                            onInfo = { showInfo = true },
                            onFind = { reading = false; finding = true },
                            onShareImage = if (note.fitsInImage()) ({ sharingImage = true }) else null,
                            onSaveTemplate = if (!note.isLocked && !note.isBlank) ({ savingTemplate = true }) else null,
                            onUndo = if (windowWidth < 340 && canUndo) vm::undo else null,
                            onRedo = if (windowWidth < 340 && canRedo) vm::redo else null,
                            onExport = {
                                val base = note.title.ifBlank { "note" }.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().take(40).ifBlank { "note" }
                                exportMd.launch("$base.md")
                            },
                            onPinToHome = {
                                scope.launch {
                                    val n = vm.flush() ?: return@launch app.post("Write something first")
                                    val ok = androidx.core.content.pm.ShortcutManagerCompat.requestPinShortcut(
                                        context,
                                        androidx.core.content.pm.ShortcutInfoCompat.Builder(context, "note-${n.id}")
                                            .setShortLabel(n.title.ifBlank { if (n.isChecklist) "Checklist" else "Note" }.take(24))
                                            .setIcon(androidx.core.graphics.drawable.IconCompat.createWithResource(context, com.example.neatly.R.drawable.ic_shortcut_note))
                                            .setIntent(
                                                Intent(context, com.example.neatly.MainActivity::class.java)
                                                    .setAction(Intent.ACTION_VIEW)
                                                    .putExtra(com.example.neatly.MainActivity.EXTRA_OPEN_NOTE, n.id)
                                            )
                                            .build(),
                                        null,
                                    )
                                    if (!ok) app.post("Your launcher doesn't support pinned shortcuts")
                                }
                            },
                        )
                    } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                )
                AnimatedVisibility(finding && !note.isChecklist, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    FindBar(
                        query = findQuery,
                        onQuery = { findQuery = it; findIndex = 0 },
                        count = matches.size,
                        current = currentMatch,
                        onPrev = { findIndex-- },
                        onNext = { findIndex++ },
                        onReplace = ::replaceCurrent,
                        onReplaceAll = ::replaceAll,
                        onClose = { finding = false },
                    )
                }
                }
            },
        ) { padding ->
            if (!loaded) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
            } else if (note.isSealedShut) {
                Column(
                    Modifier.fillMaxSize().padding(padding).padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Rounded.Lock, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(16.dp))
                    Text("This note is locked", style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { haptics.click(); app.requireVault { vm.reload() } }, shapes = ButtonDefaults.shapes()) {
                        Icon(Icons.Rounded.Fingerprint, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Unlock")
                    }
                }
            } else {
                EditorBody(
                    note = note,
                    body = body,
                    onBody = { new ->
                        updateBody(RichText.continueList(body, new) ?: new)
                    },
                    onBodyFocus = { if (it && !note.isChecklist) toolbarMode = ToolbarMode.Format },
                    found = matches,
                    currentFound = currentMatch,
                    backlinks = backlinks,
                    onOpenLink = ::openLink,
                    onOpenNote = { id -> haptics.click(); scope.launch { vm.flush(); app.openNote(id) } },
                    labelMap = labelMap,
                    vm = vm,
                    autoFocus = screen.noteId == 0L && note.images.isEmpty(),
                    reading = reading && !note.isChecklist,
                    textScale = app.settings.collectAsStateWithLifecycle().value.textScale,
                    previewsEnabled = app.settings.collectAsStateWithLifecycle().value.linkPreviews,
                    onLabelsClick = { sheet = EditorSheet.Labels },
                    onReminderClick = { sheet = EditorSheet.Reminder },
                    onImageClick = { viewerIndex = it },
                    scroll = scroll,
                    barHeight = padding.calculateTopPadding(),
                    onCoverHeight = { coverHeight = it },
                    modifier = Modifier.padding(bottom = padding.calculateBottomPadding()),
                )
            }
        }

        // Floating toolbar: main actions, morphing into formatting controls while you write.
        val active = remember(body.text, body.selection) { RichText.activeAt(body.text, body.selection) }
        HorizontalFloatingToolbar(
            expanded = true,
            floatingActionButton = {
                FloatingToolbarDefaults.VibrantFloatingActionButton(onClick = { haptics.confirm(); close() }) {
                    Icon(Icons.Rounded.Check, "Done")
                }
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .then(barsAlpha)
                .navigationBarsPadding()
                .imePadding()
                .padding(bottom = FloatingToolbarDefaults.ScreenOffset),
        ) {
            // Both modes share one fixed width, so swapping them never shifts the layout: the
            // icons just slide and fade within the same pill.
            AnimatedContent(
                targetState = if (note.isChecklist) ToolbarMode.Main else toolbarMode,
                transitionSpec = {
                    val down = targetState == ToolbarMode.Main
                    (fadeIn(tween(220, 40)) + slideInVertically(spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium)) { if (down) -it else it }) togetherWith
                        (fadeOut(tween(120)) + slideOutVertically(tween(180)) { if (down) it else -it }) using SizeTransform(clip = true)
                },
                contentAlignment = Alignment.Center,
                modifier = Modifier.width(ToolbarWidth),
                label = "toolbar",
            ) { mode ->
                when (mode) {
                    ToolbarMode.Main -> Row(
                        Modifier.width(ToolbarWidth),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!note.isChecklist) {
                            ToolIcon(Icons.Rounded.TextFormat, "Formatting") { haptics.click(); toolbarMode = ToolbarMode.Format }
                        } else {
                            ToolIcon(Icons.Rounded.Mic, "Dictate an item") { haptics.click(); startDictation() }
                        }
                        ToolIcon(if (note.isChecklist) Icons.Rounded.Notes else Icons.Rounded.Checklist, if (note.isChecklist) "Convert to text" else "Convert to checklist") {
                            haptics.tick(); vm.toggleChecklistMode()
                        }
                        AddMenu(
                            onGallery = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                            onCamera = {
                                val (name, uri) = ImageStore.newCameraTarget(context)
                                pendingCamera = name
                                runCatching { camera.launch(uri) }.onFailure { app.post("No camera app found") }
                            },
                            onDictate = ::startDictation,
                            onSketch = { sketching = true },
                        )
                        ToolIcon(Icons.Rounded.Palette, "Colour") { haptics.click(); sheet = EditorSheet.Color }
                        ToolIcon(Icons.AutoMirrored.Rounded.Label, "Labels") { haptics.click(); sheet = EditorSheet.Labels }
                    }
                    ToolbarMode.Format -> Row(
                        Modifier.width(ToolbarWidth).horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ToolIcon(Icons.Rounded.Apps, "More tools") { haptics.click(); toolbarMode = ToolbarMode.Main }
                        fun inline(f: Fmt) { haptics.tick(); updateBody(RichText.toggleInline(body, f)) }
                        fun line(f: Fmt) { haptics.tick(); updateBody(RichText.toggleLine(body, f)) }
                        FormatToggle(Icons.Rounded.FormatBold, "Bold", Fmt.Bold in active) { inline(Fmt.Bold) }
                        FormatToggle(Icons.Rounded.FormatItalic, "Italic", Fmt.Italic in active) { inline(Fmt.Italic) }
                        FormatToggle(Icons.Rounded.FormatUnderlined, "Underline", Fmt.Underline in active) { inline(Fmt.Underline) }
                        FormatToggle(Icons.Rounded.StrikethroughS, "Strikethrough", Fmt.Strike in active) { inline(Fmt.Strike) }
                        FormatToggle(Icons.Rounded.BorderColor, "Highlight", Fmt.Highlight in active) { inline(Fmt.Highlight) }
                        FormatToggle(Icons.Rounded.Title, "Heading", Fmt.Heading in active) { line(Fmt.Heading) }
                        FormatToggle(Icons.Rounded.TextFields, "Subheading", Fmt.Subheading in active) { line(Fmt.Subheading) }
                        FormatToggle(Icons.AutoMirrored.Rounded.FormatListBulleted, "Bullet list", Fmt.Bullet in active) { line(Fmt.Bullet) }
                        FormatToggle(Icons.Rounded.FormatListNumbered, "Numbered list", Fmt.Numbered in active) { line(Fmt.Numbered) }
                        FormatToggle(Icons.Rounded.FormatQuote, "Quote", Fmt.Quote in active) { line(Fmt.Quote) }
                        FormatToggle(Icons.Rounded.Code, "Code", Fmt.Code in active) { inline(Fmt.Code) }
                        FormatToggle(Icons.Rounded.AddLink, "Link to a note", Fmt.NoteLink in active) { haptics.tick(); updateBody(RichText.startLink(body)) }
                    }
                }
            }
        }

        // Linking: suggestions while typing [[…, or a shortcut to the note the cursor is on.
        val linkQuery = if (!note.isChecklist && toolbarMode == ToolbarMode.Format && !reading) RichText.linkQueryAt(body) else null
        val linkUnder = if (!note.isChecklist && toolbarMode == ToolbarMode.Format && !reading && linkQuery == null) RichText.linkTitleAt(body) else null
        AnimatedVisibility(
            visible = linkQuery != null || linkUnder != null,
            enter = fadeIn() + slideInVertically { it / 3 } + scaleIn(initialScale = 0.96f),
            exit = fadeOut() + slideOutVertically { it / 3 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding()
                .padding(bottom = 96.dp, start = 16.dp, end = 16.dp)
                .widthIn(max = 480.dp),
        ) {
            LinkSuggestions(
                query = linkQuery?.second,
                under = linkUnder?.second,
                notes = linkable,
                onPick = { title -> haptics.tick(); updateBody(RichText.completeLink(body, title)) },
                onOpen = ::openLink,
            )
        }

        ConfettiBurst(confetti, Modifier.fillMaxSize())
        DropOverlay(dropHover, "Drop to add to this note")
    }

    when (sheet) {
        EditorSheet.Color -> ColorSheet(note.colorKey, { vm.setColor(it) }, { sheet = null })
        EditorSheet.Labels -> LabelSheet(
            labels = labels,
            state = { it in note.labelIds },
            onToggle = vm::toggleLabel,
            onCreate = { name -> scope.launch { app.createLabel(name)?.let { if (it !in note.labelIds) vm.toggleLabel(it) } } },
            onDismiss = { sheet = null },
        )
        EditorSheet.Reminder -> ReminderSheet(
            current = note.reminderAt,
            noteText = note.title + ". " + (if (note.isChecklist) note.items.firstOrNull { !it.checked }?.text.orEmpty() else note.content.take(400)),
            currentRepeat = note.repeat,
            canExact = app.repository.canScheduleExactReminders(),
            onSet = { at, repeat ->
                if (at != null) haptics.confirm() else haptics.toggle(false)
                vm.setReminder(at, repeat)
                sheet = null
                if (at != null) app.post("Reminder set for ${reminderLabel(at)}" + if (repeat != ReminderRepeat.None) " · ${repeat.label.lowercase()}" else "")
            },
            onDismiss = { sheet = null },
        )
        null -> Unit
    }

    viewerIndex?.let { start ->
        if (note.images.isEmpty()) viewerIndex = null else ImageViewer(
            images = note.images,
            start = start.coerceIn(0, note.images.lastIndex),
            onDismiss = { viewerIndex = null },
            onDelete = { name ->
                vm.removeImage(name)
                if (note.images.size <= 1) viewerIndex = null
                app.post("Photo removed · tap undo at the top to bring it back")
            },
            onMakeCover = { vm.makeCover(it) },
            onMove = { name, delta -> vm.moveImage(name, delta) },
        )
    }

    if (confirmDelete) {
        ConfirmDialog(
            title = "Delete forever?",
            text = "This note will be permanently deleted.",
            confirm = "Delete",
            onConfirm = { haptics.reject(); confirmDelete = false; close { n -> n?.let { app.deleteForever(listOf(it)) } } },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun ToolIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, shapes = IconButtonDefaults.shapes()) { Icon(icon, label) }
}

@Composable
private fun FormatToggle(icon: ImageVector, label: String, checked: Boolean, onClick: () -> Unit) {
    IconToggleButton(
        checked = checked,
        onCheckedChange = { onClick() },
        shapes = IconButtonDefaults.toggleableShapes(),
        colors = IconButtonDefaults.iconToggleButtonColors(
            checkedContainerColor = MaterialTheme.colorScheme.primary,
            checkedContentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    ) { Icon(icon, label) }
}

@Composable
private fun AddMenu(onGallery: () -> Unit, onCamera: () -> Unit, onDictate: () -> Unit, onSketch: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        ToolIcon(Icons.Rounded.AddCircleOutline, "Add") { open = true }
        DropdownMenu(open, { open = false }, shape = RoundedCornerShape(20.dp)) {
            DropdownMenuItem(text = { Text("Photos") }, leadingIcon = { Icon(Icons.Rounded.PhotoLibrary, null) }, onClick = { open = false; onGallery() })
            DropdownMenuItem(text = { Text("Take a photo") }, leadingIcon = { Icon(Icons.Rounded.PhotoCamera, null) }, onClick = { open = false; onCamera() })
            DropdownMenuItem(text = { Text("Sketch") }, leadingIcon = { Icon(Icons.Rounded.Draw, null) }, onClick = { open = false; onSketch() })
            DropdownMenuItem(text = { Text("Dictate") }, leadingIcon = { Icon(Icons.Rounded.Mic, null) }, onClick = { open = false; onDictate() })
        }
    }
}

@Composable
private fun SaveIndicator(saved: Boolean, showLabel: Boolean = true) {
    AnimatedContent(
        saved,
        transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(200)) },
        modifier = Modifier.padding(start = 14.dp),
        label = "saved",
    ) { s ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (s) Icons.Rounded.CloudDone else Icons.Rounded.Sync, null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.size(18.dp),
            )
            // In narrow windows only the icon shows (the label would wrap letter by letter).
            if (showLabel) {
                Spacer(Modifier.width(6.dp))
                Text(
                    if (s) "Saved" else "Saving…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun EditorBody(
    note: Note,
    body: TextFieldValue,
    onBody: (TextFieldValue) -> Unit,
    onBodyFocus: (Boolean) -> Unit,
    labelMap: Map<Long, Label>,
    vm: EditorViewModel,
    autoFocus: Boolean,
    onLabelsClick: () -> Unit,
    onReminderClick: () -> Unit,
    onImageClick: (Int) -> Unit,
    scroll: androidx.compose.foundation.ScrollState,
    barHeight: androidx.compose.ui.unit.Dp,
    onCoverHeight: (Int) -> Unit,
    modifier: Modifier,
    reading: Boolean = false,
    textScale: Float = 1f,
    previewsEnabled: Boolean = true,
    found: List<IntRange> = emptyList(),
    currentFound: Int = -1,
    backlinks: List<Note> = emptyList(),
    onOpenLink: (String) -> Unit = {},
    onOpenNote: (Long) -> Unit = {},
) {
    // Without a photo, the text starts under the bar and never goes behind it.
    val top by animateDpAsState(if (note.images.isEmpty()) barHeight else 0.dp, label = "top")
    val bodyStyle = MaterialTheme.typography.bodyLarge.let { it.copy(fontSize = it.fontSize * textScale, lineHeight = it.lineHeight * textScale) }
    val bodyFocus = remember { FocusRequester() }
    val onSurface = MaterialTheme.colorScheme.onSurface
    val hint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    val rich = richColors()
    val pending = RichText.emptyPairAt(body)
    val foundColor = MaterialTheme.colorScheme.tertiaryContainer
    val currentColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f)
    val transformation = remember(rich, pending, found, currentFound) {
        RichText.transformation(rich, BricolageTitle, pending, found, currentFound, foundColor, currentColor)
    }
    // Find in note: scroll the selected match into view.
    var fieldLayout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    var fieldTop by remember { mutableFloatStateOf(0f) }
    var contentCoords by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
    val viewport = with(androidx.compose.ui.platform.LocalDensity.current) { (160.dp + if (note.images.isEmpty()) 0.dp else barHeight).toPx() }
    LaunchedEffect(currentFound, found) {
        val r = found.getOrNull(currentFound) ?: return@LaunchedEffect
        val layout = fieldLayout ?: return@LaunchedEffect
        val t = transformation.filter(androidx.compose.ui.text.AnnotatedString(body.text)).offsetMapping.originalToTransformed(r.first)
        val box = layout.getBoundingBox(t.coerceIn(0, (layout.layoutInput.text.length - 1).coerceAtLeast(0)))
        scroll.animateScrollTo((fieldTop + box.top - viewport).toInt().coerceAtLeast(0))
    }

    LaunchedEffect(Unit) {
        if (autoFocus && !note.isChecklist) {
            delay(350) // let the open animation settle first
            runCatching { bodyFocus.requestFocus() }
        }
    }

    Column(Modifier.fillMaxSize().then(modifier).padding(top = top).verticalScroll(scroll).onGloballyPositioned { contentCoords = it }.padding(bottom = 140.dp).imePadding()) {
        AnimatedVisibility(note.images.isNotEmpty(), Modifier.onSizeChanged { onCoverHeight(it.height) }, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            val context = LocalContext.current
            var arranging by remember { mutableStateOf(false) }
            PhotoCover(note.images, barHeight) { action, i ->
                val name = note.images.getOrNull(i) ?: return@PhotoCover
                when (action) {
                    PhotoAction.View -> onImageClick(i)
                    PhotoAction.Cover -> vm.makeCover(name)
                    PhotoAction.Earlier -> vm.moveImage(i, i - 1)
                    PhotoAction.Later -> vm.moveImage(i, i + 1)
                    PhotoAction.Share -> sharePhoto(context, name)
                    PhotoAction.Arrange -> arranging = true
                    PhotoAction.Remove -> vm.removeImage(name)
                }
            }
            if (arranging && note.images.isNotEmpty()) {
                ArrangePhotosSheet(
                    images = note.images,
                    onMove = vm::moveImage,
                    onRemove = vm::removeImage,
                    onDismiss = { arranging = false },
                )
            }
        }

        val screenW = LocalPaneWidth.current
        val sidePad = if (screenW > 808.dp) (screenW - 760.dp) / 2 else if (screenW < 360.dp) 16.dp else 24.dp
        Column(Modifier.padding(start = sidePad, end = sidePad, top = if (note.images.isEmpty()) 0.dp else 12.dp)) {
            if (reading) {
                if (note.title.isNotBlank()) Text(note.title, style = MaterialTheme.typography.headlineLarge.copy(color = onSurface), modifier = Modifier.padding(top = 8.dp))
            } else PlaceholderField(
                value = note.title,
                onValueChange = vm::setTitle,
                placeholder = "Title",
                style = MaterialTheme.typography.headlineLarge.copy(color = onSurface),
                hintColor = hint,
                imeAction = ImeAction.Next,
                onImeAction = { if (!note.isChecklist) bodyFocus.requestFocus() else vm.addItem(null) },
                modifier = Modifier.padding(top = 8.dp),
            )

            val noteLabels = note.labelIds.mapNotNull { labelMap[it] }
            AnimatedVisibility(noteLabels.isNotEmpty() || note.reminderAt != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 12.dp),
                ) {
                    note.reminderAt?.let { at ->
                        val overdue = at < System.currentTimeMillis()
                        MetaChip(
                            text = reminderLabel(at) + if (note.repeat != ReminderRepeat.None) " · ${note.repeat.label.lowercase()}" else "",
                            icon = { Icon(if (note.repeat != ReminderRepeat.None) Icons.Rounded.Repeat else Icons.Rounded.Alarm, null, Modifier.size(14.dp)) },
                            container = if (overdue) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer,
                            content = if (overdue) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                            onClick = onReminderClick,
                        )
                    }
                    noteLabels.forEach { label ->
                        com.example.neatly.ui.components.LabelChip(label, onClick = onLabelsClick)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            AnimatedContent(
                note.isChecklist,
                transitionSpec = {
                    (fadeIn(tween(250, 90)) + scaleIn(initialScale = 0.96f, animationSpec = tween(250, 90))) togetherWith fadeOut(tween(90))
                },
                label = "body",
            ) { checklist ->
                if (checklist) {
                    Checklist(note.items, vm)
                } else if (reading) {
                    val rendered = remember(note.content, rich) {
                        val base = RichText.render(note.content, rich, BricolageTitle)
                        androidx.compose.ui.text.buildAnnotatedString {
                            append(base)
                            RichText.linkSpans(base.text).forEach { (r, url) ->
                                addLink(androidx.compose.ui.text.LinkAnnotation.Url(url), r.first, r.last + 1)
                            }
                            base.getStringAnnotations(RichText.NOTE_LINK, 0, base.length).forEach { a ->
                                addLink(androidx.compose.ui.text.LinkAnnotation.Clickable(a.item) { onOpenLink(a.item) }, a.start, a.end)
                            }
                        }
                    }
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(
                            rendered,
                            style = bodyStyle.copy(color = onSurface),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp),
                        )
                    }
                } else {
                    BasicTextField(
                        value = body,
                        onValueChange = onBody,
                        textStyle = bodyStyle.copy(color = onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        visualTransformation = transformation,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 240.dp)
                            .focusRequester(bodyFocus)
                            .onFocusChanged { onBodyFocus(it.isFocused) }
                            .onGloballyPositioned { c -> contentCoords?.let { root -> if (root.isAttached && c.isAttached) fieldTop = root.localPositionOf(c, androidx.compose.ui.geometry.Offset.Zero).y } },
                        onTextLayout = { fieldLayout = it },
                        decorationBox = { inner ->
                            Box {
                                if (body.text.isEmpty()) {
                                    Text("Start writing…", style = bodyStyle.copy(color = hint))
                                }
                                inner()
                            }
                        },
                    )
                }
            }

            if (!note.isChecklist) {
                SmartExtras(
                    note = note,
                    repository = vm.repository,
                    previewsEnabled = previewsEnabled && !note.isLocked,
                    onShowPreviews = vm::setShowLinkPreviews,
                )
            }

            AnimatedVisibility(backlinks.isNotEmpty(), enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Backlinks(backlinks, onOpenNote, Modifier.padding(top = 20.dp))
            }

            Spacer(Modifier.height(24.dp))
            val words = if (note.isChecklist) note.wordCount else RichText.strip(note.title + " " + note.content).split(Regex("\\s+")).count { it.isNotBlank() }
            Text(
                "Edited ${relativeTime(note.updatedAt)} · $words ${if (words == 1) "word" else "words"}" +
                    // Reading time only once it's more than a quick glance.
                    if (words >= 150) " · ${(words + 110) / 220} min read" else "",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
    }
}

@Composable
private fun PlaceholderField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    style: TextStyle,
    hintColor: Color,
    modifier: Modifier = Modifier,
    imeAction: ImeAction = ImeAction.Default,
    onImeAction: () -> Unit = {},
) {
    BasicTextField(
        value = value,
        onValueChange = { onValueChange(it.replace("\n", "")) },
        textStyle = style,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = imeAction),
        keyboardActions = KeyboardActions(onNext = { onImeAction() }),
        modifier = modifier.fillMaxWidth(),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Text(placeholder, style = style.copy(color = hintColor))
                inner()
            }
        },
    )
}

// ---- Checklist ------------------------------------------------------------------------------

@Composable
private fun Checklist(items: List<ChecklistItem>, vm: EditorViewModel) {
    val focusItem by vm.focusItem.collectAsStateWithLifecycle()
    // Sub-items stay with their parent: a group moves to Completed when its parent is ticked.
    val groups = items.groups()
    val open = groups.filterNot { it.root.checked }.flatMap { it.all }
    val done = groups.filter { it.root.checked }.flatMap { it.all }
    val written = items.filter { it.text.isNotBlank() }
    val doneCount = written.count { it.checked }
    var showDone by rememberSaveable { mutableStateOf(true) }
    val haptics = rememberHaptics()

    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val heights = remember { mutableMapOf<String, Int>() }
    val gap = with(LocalDensity.current) { 4.dp.roundToPx() }
    // Solid, or the row's own shadow would show through it.
    val lifted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f).compositeOver(noteContainerColor(vm.note.collectAsStateWithLifecycle().value.colorKey))
    // Picking up an item picks up its sub-items too.
    val dragged = draggingId?.let { id -> groups.firstOrNull { it.root.id == id }?.all?.map { it.id }?.toSet() ?: setOf(id) }.orEmpty()

    /** Moves what's being dragged past the next item (or group) once it's halfway over it. */
    fun settleDrag(id: String) {
        while (true) {
            val down = dragOffset > 0
            val now = vm.note.value.items.groups().filterNot { it.root.checked }
            val at = now.indexOfFirst { it.root.id == id }
            val next = if (at >= 0) now.getOrNull(if (down) at + 1 else at - 1)?.all else {
                val shown = now.flatMap { it.all }
                shown.getOrNull(shown.indexOfFirst { it.id == id } + if (down) 1 else -1)?.let(::listOf)
            }
            val height = next?.sumOf { (heights[it.id] ?: 0) + gap } ?: return
            if (height <= gap || abs(dragOffset) < height * 0.55f || !vm.moveItem(id, down)) return
            haptics.tick()
            dragOffset -= if (down) height else -height
        }
    }

    Column {
        if (written.isNotEmpty()) {
            val progress by animateFloatAsState(
                doneCount.toFloat() / written.size,
                spring(dampingRatio = Spring.DampingRatioLowBouncy),
                label = "p",
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
                LinearWavyProgressIndicator(progress = { progress }, modifier = Modifier.weight(1f))
                Text(
                    "$doneCount of ${written.size}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
        }

        open.forEachIndexed { index, item ->
            if (index > 0) Spacer(Modifier.height(4.dp))
            key(item.id) {
                val isDragging = item.id in dragged
                val elevation by animateDpAsState(if (isDragging) 8.dp else 0.dp, label = "e")
                ChecklistRow(
                    item = item,
                    requestFocus = focusItem == item.id,
                    onFocusConsumed = vm::focusConsumed,
                    onText = { vm.setItemText(item.id, it) },
                    onToggle = { haptics.toggle(!item.checked); vm.toggleItem(item.id) },
                    onNext = { haptics.key(); vm.addItem(item.id) },
                    onRemove = { haptics.frequentTick(); vm.removeItem(item.id) },
                    onIndent = if (index > 0 || item.indent > 0) ({ haptics.tick(); vm.setIndent(item.id, if (item.indent == 0) 1 else 0) }) else null,
                    onDue = { vm.setDue(item.id, it) },
                    dragHandle = Modifier.pointerInput(item.id) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { haptics.longPress(); draggingId = item.id; dragOffset = 0f },
                            onDragEnd = { draggingId = null; dragOffset = 0f },
                            onDragCancel = { draggingId = null; dragOffset = 0f },
                            onDrag = { change, amount ->
                                change.consume()
                                dragOffset += amount.y
                                settleDrag(item.id)
                            },
                        )
                    },
                    modifier = Modifier
                        .onSizeChanged { heights[item.id] = it.height }
                        .zIndex(if (isDragging) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (isDragging) dragOffset else 0f
                            shadowElevation = elevation.toPx()
                            shape = RoundedCornerShape(16.dp)
                            clip = isDragging
                            val s = if (isDragging) 1.03f else 1f
                            scaleX = s; scaleY = s
                        }
                        .background(if (isDragging) lifted else Color.Transparent, RoundedCornerShape(16.dp)),
                )
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp).clip(RoundedCornerShape(16.dp)).clickable { haptics.click(); vm.addItem(null) }.padding(vertical = 10.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(28.dp))
            Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Text("Add item", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyLarge)
        }

        if (done.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { haptics.toggle(!showDone); showDone = !showDone }
                    .padding(vertical = 8.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val rot by animateFloatAsState(if (showDone) 0f else -90f, label = "chev")
                Icon(Icons.Rounded.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.graphicsLayer { rotationZ = rot })
                Spacer(Modifier.width(8.dp))
                Text("${done.size} completed", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AnimatedVisibility(showDone, enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(), exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut()) {
                Column {
                    done.forEachIndexed { index, item ->
                        if (index > 0) Spacer(Modifier.height(4.dp))
                        key(item.id) {
                            ChecklistRow(
                                item = item,
                                requestFocus = false,
                                onFocusConsumed = {},
                                onText = { vm.setItemText(item.id, it) },
                                onToggle = { haptics.toggle(!item.checked); vm.toggleItem(item.id) },
                                onNext = {},
                                onRemove = { vm.removeItem(item.id) },
                                onIndent = null,
                                onDue = { vm.setDue(item.id, it) },
                                dragHandle = null,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChecklistRow(
    item: ChecklistItem,
    requestFocus: Boolean,
    onFocusConsumed: () -> Unit,
    onText: (String) -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onRemove: () -> Unit,
    /** Indent / outdent; null where it isn't possible (the first item, completed items). */
    onIndent: (() -> Unit)?,
    onDue: (Long?) -> Unit,
    dragHandle: Modifier?,
    modifier: Modifier = Modifier,
) {
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    LaunchedEffect(requestFocus) {
        if (requestFocus) {
            delay(50)
            runCatching { focus.requestFocus() }
            onFocusConsumed()
        }
    }
    var focused by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val swipe = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled) { it * 0.45f } }
    // One stable handler: SwipeToDismissBox re-runs its callback whenever the lambda changes, so a
    // fresh lambda on every recomposition would indent over and over while the row is swiped.
    val latestIndent by rememberUpdatedState(onIndent)
    val latestRemove by rememberUpdatedState(onRemove)
    val dismissHandler: (SwipeToDismissBoxValue) -> Unit = remember(swipe) {
        { value ->
            if (value == SwipeToDismissBoxValue.StartToEnd) {
                // Swipe right: indent / outdent, then spring back into place.
                latestIndent?.invoke()
                scope.launch { swipe.reset() }
            } else latestRemove()
        }
    }
    val textAlpha by animateFloatAsState(if (item.checked) 0.5f else 1f, label = "alpha")
    val checkScale by animateFloatAsState(if (item.checked) 1f else 0.9f, spring(dampingRatio = Spring.DampingRatioHighBouncy), label = "cs")
    // The spring overshoots, so this dips below zero on the way back. Padding mustn't.
    val indentPad by animateDpAsState(if (item.indent > 0) 30.dp else 0.dp, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow), label = "indent")

    if (picking) {
        val state = rememberDatePickerState(initialSelectedDateMillis = item.due ?: todayUtcMidnight())
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = { picking = false; haptics.confirm(); onDue(state.selectedDateMillis) }) { Text("Set") }
            },
            dismissButton = {
                Row {
                    if (item.due != null) TextButton(onClick = { picking = false; onDue(null) }) { Text("Remove") }
                    TextButton(onClick = { picking = false }) { Text("Cancel") }
                }
            },
        ) { DatePicker(state, title = { Text("Due date", Modifier.padding(start = 24.dp, top = 16.dp)) }) }
    }

    SwipeToDismissBox(
        state = swipe,
        enableDismissFromStartToEnd = onIndent != null,
        onDismiss = dismissHandler,
        modifier = modifier,
        backgroundContent = {
            // Only visible while actually swiping, so rows blend into the note's own colour.
            val dir = swipe.dismissDirection
            val swiping = dir != SwipeToDismissBoxValue.Settled
            val armed = swipe.targetValue != SwipeToDismissBoxValue.Settled
            val indenting = dir == SwipeToDismissBoxValue.StartToEnd
            val bg by animateColorAsState(
                when {
                    !swiping -> Color.Transparent
                    armed && indenting -> MaterialTheme.colorScheme.secondaryContainer
                    armed -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                },
                label = "rowBg",
            )
            Box(
                Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(bg).padding(horizontal = 16.dp),
                contentAlignment = if (indenting) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                if (swiping && indenting) {
                    Icon(
                        if (item.indent > 0) Icons.AutoMirrored.Rounded.FormatIndentDecrease else Icons.AutoMirrored.Rounded.FormatIndentIncrease,
                        if (item.indent > 0) "Make a normal item" else "Make a sub-item",
                        tint = if (armed) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (swiping) {
                    Icon(Icons.Rounded.Delete, "Delete", tint = if (armed) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
    ) {
        Row(Modifier.fillMaxWidth().padding(start = indentPad.coerceAtLeast(0.dp), top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(28.dp).height(48.dp).then(dragHandle ?: Modifier), contentAlignment = Alignment.Center) {
                if (dragHandle != null) {
                    Icon(
                        Icons.Rounded.DragIndicator, "Hold to reorder",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Checkbox(
                checked = item.checked,
                onCheckedChange = { onToggle() },
                colors = CheckboxDefaults.colors(
                    checkedColor = MaterialTheme.colorScheme.primary,
                    uncheckedColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                    checkmarkColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.graphicsLayer {
                    val s = checkScale * (if (item.indent > 0) 0.88f else 1f)
                    scaleX = s; scaleY = s
                },
            )
            Column(Modifier.weight(1f).padding(end = 4.dp)) {
                BasicTextField(
                    value = item.text,
                    onValueChange = onText,
                    textStyle = (if (item.indent > 0) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge).copy(
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = textAlpha),
                        textDecoration = if (item.checked) TextDecoration.LineThrough else null,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { onNext() }),
                    singleLine = false,
                    maxLines = 6,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = if (item.due != null) 10.dp else 0.dp)
                        .focusRequester(focus)
                        .onFocusChanged { focused = it.isFocused }
                        .onPreviewKeyEvent { e ->
                            when {
                                e.type == KeyEventType.KeyDown && e.key == Key.Backspace && item.text.isEmpty() -> {
                                    // Backspace on an empty sub-item outdents it first, like most editors.
                                    if (item.indent > 0 && onIndent != null) onIndent() else onRemove(); true
                                }
                                e.type == KeyEventType.KeyDown && e.key == Key.Enter -> { onNext(); true }
                                e.type == KeyEventType.KeyDown && e.key == Key.Tab && onIndent != null &&
                                    ((item.indent == 0 && !e.isShiftPressed) || (item.indent > 0 && e.isShiftPressed)) -> { onIndent(); true }
                                else -> false
                            }
                        },
                    decorationBox = { inner ->
                        Box {
                            if (item.text.isEmpty()) {
                                Text(
                                    if (item.indent > 0) "Sub-item" else "List item",
                                    style = if (item.indent > 0) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                )
                            }
                            inner()
                        }
                    },
                )
                item.due?.let { due ->
                    DueChip(due, done = item.checked, onClick = { haptics.click(); picking = true }, modifier = Modifier.padding(top = 4.dp, bottom = 6.dp))
                }
            }
            // Item options appear while you're editing the item (or if it already has a date).
            AnimatedVisibility(focused || menu, enter = fadeIn() + scaleIn(initialScale = 0.6f), exit = fadeOut() + scaleOut(targetScale = 0.6f)) {
                Box {
                    IconButton(onClick = { haptics.click(); menu = true }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Rounded.MoreHoriz, "Item options", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(20.dp)) {
                        if (onIndent != null) DropdownMenuItem(
                            text = { Text(if (item.indent > 0) "Make a normal item" else "Make a sub-item") },
                            leadingIcon = { Icon(if (item.indent > 0) Icons.AutoMirrored.Rounded.FormatIndentDecrease else Icons.AutoMirrored.Rounded.FormatIndentIncrease, null) },
                            onClick = { menu = false; onIndent() },
                        )
                        DropdownMenuItem(
                            text = { Text(if (item.due != null) "Change due date" else "Add due date") },
                            leadingIcon = { Icon(Icons.Rounded.Event, null) },
                            onClick = { menu = false; picking = true },
                        )
                        if (item.due != null) DropdownMenuItem(
                            text = { Text("Remove due date") },
                            leadingIcon = { Icon(Icons.Rounded.EventBusy, null) },
                            onClick = { menu = false; onDue(null) },
                        )
                        DropdownMenuItem(
                            text = { Text("Delete item") },
                            leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                            onClick = { menu = false; onRemove() },
                        )
                    }
                }
            }
        }
    }
}

/** "Due tomorrow", red once it's overdue. */
@Composable
fun DueChip(due: Long, done: Boolean, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    val days = daysUntil(due)
    val overdue = !done && days < 0
    val soon = !done && days in 0..1
    val bg = when {
        overdue -> MaterialTheme.colorScheme.errorContainer
        soon -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f)
    }
    val fg = when {
        overdue -> MaterialTheme.colorScheme.onErrorContainer
        soon -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = bg,
        contentColor = fg,
        modifier = modifier.then(if (onClick != null) Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick) else Modifier),
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (overdue) Icons.Rounded.EventBusy else Icons.Rounded.Event, null, Modifier.size(13.dp))
            Spacer(Modifier.width(4.dp))
            Text(
                if (overdue) "Overdue · ${dueLabel(due)}" else "Due ${dueLabel(due).let { if (days in -1..1) it.lowercase() else it }}",
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

// ---- Overflow menu --------------------------------------------------------------------------

@Composable
private fun OverflowMenu(
    note: Note,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    onDuplicate: () -> Unit,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
    onRestore: () -> Unit,
    onUncheckAll: () -> Unit,
    onClearChecked: () -> Unit,
    onPinToHome: () -> Unit,
    onToggleLock: () -> Unit,
    onSortItems: () -> Unit,
    onHistory: () -> Unit,
    isSticky: Boolean,
    onToggleSticky: () -> Unit,
    onInfo: () -> Unit,
    onFind: () -> Unit,
    onShareImage: (() -> Unit)?,
    onSaveTemplate: (() -> Unit)?,
    onExport: () -> Unit,
    onUndo: (() -> Unit)? = null,
    onRedo: (() -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    val haptics = rememberHaptics()
    Box {
        IconButton(onClick = { haptics.click(); open = true }) { Icon(Icons.Rounded.MoreVert, "More options") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = RoundedCornerShape(20.dp)) {
            @Composable
            fun item(text: String, icon: ImageVector, action: () -> Unit) =
                DropdownMenuItem(text = { Text(text) }, leadingIcon = { Icon(icon, null) }, onClick = { haptics.tick(); open = false; action() })

            if (note.isTrashed) {
                item("Restore", Icons.Rounded.RestoreFromTrash, onRestore)
                item("Delete forever", Icons.Rounded.DeleteForever, onDelete)
                return@DropdownMenu
            }
            onUndo?.let { item("Undo", Icons.AutoMirrored.Rounded.Undo, it) }
            onRedo?.let { item("Redo", Icons.AutoMirrored.Rounded.Redo, it) }
            item("Share", Icons.Rounded.Share, onShare)
            onShareImage?.let { item("Share as image", Icons.Rounded.Image, it) }
            if (!note.isChecklist) item("Find & replace", Icons.Rounded.FindReplace, onFind)
            item("Copy text", Icons.Rounded.ContentCopy, onCopy)
            item("Duplicate", Icons.Rounded.FileCopy, onDuplicate)
            onSaveTemplate?.let { item("Save as template", Icons.Rounded.BookmarkAdd, it) }
            item("Version history", Icons.Rounded.History, onHistory)
            if (!note.isLocked) item(if (isSticky) "Remove from notifications" else "Show in notifications", if (isSticky) Icons.Rounded.NotificationsOff else Icons.Rounded.PushPin, onToggleSticky)
            item("Export as Markdown", Icons.Rounded.Description, onExport)
            item("Note info", Icons.Rounded.Info, onInfo)
            if (!note.isLocked) item("Add to home screen", Icons.Rounded.AddToHomeScreen, onPinToHome)
            item(if (note.isLocked) "Remove lock" else "Lock note", if (note.isLocked) Icons.Rounded.LockOpen else Icons.Rounded.Lock, onToggleLock)
            if (note.isChecklist && note.items.any { it.checked }) {
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                item("Uncheck all", Icons.Rounded.RemoveDone, onUncheckAll)
                item("Sort A–Z", Icons.Rounded.SortByAlpha, onSortItems)
                item("Delete checked items", Icons.Rounded.DeleteSweep, onClearChecked)
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            item(if (note.isArchived) "Unarchive" else "Archive", if (note.isArchived) Icons.Rounded.Unarchive else Icons.Rounded.Archive, onArchive)
            item("Move to trash", Icons.Rounded.Delete, onDelete)
        }
    }
}

// ---- Reminder sheet -------------------------------------------------------------------------

@Composable
private fun ReminderSheet(
    current: Long?,
    noteText: String,
    currentRepeat: ReminderRepeat,
    canExact: Boolean,
    onSet: (Long?, ReminderRepeat) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var pickDate by remember { mutableStateOf(false) }
    var pickedDate by remember { mutableStateOf<Long?>(null) }
    var pending by remember { mutableStateOf<Long?>(null) }
    var repeat by remember { mutableStateOf(currentRepeat) }
    var exactOk by remember { mutableStateOf(canExact) }
    var typed by rememberSaveable { mutableStateOf("") }
    val parsed = remember(typed) { com.example.neatly.data.NaturalTime.parse(typed) }
    // A time written in the note itself ("Call Sam tomorrow at 6"), offered as a one-tap choice.
    val fromNote = remember(noteText) { com.example.neatly.data.NaturalTime.parse(noteText, strict = true) }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pending?.let { onSet(it, repeat) }
        if (!granted) {
            android.widget.Toast.makeText(context, "Notifications are off, so the reminder can't ping you", android.widget.Toast.LENGTH_LONG).show()
        }
    }
    val exactSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        exactOk = ReminderScheduler(context).canScheduleExact()
    }

    fun choose(at: Long) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (granted) onSet(at, repeat) else { pending = at; permission.launch(Manifest.permission.POST_NOTIFICATIONS) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(true)) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp).navigationBarsPadding().verticalScroll(rememberScrollState())) {
            Text("Remind me", style = MaterialTheme.typography.headlineSmall)
            current?.let {
                Text(
                    "Currently ${reminderLabel(it)}" + if (currentRepeat != ReminderRepeat.None) ", ${currentRepeat.label.lowercase()}" else "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AnimatedVisibility(!exactOk) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.padding(top = 12.dp).fillMaxWidth(),
                ) {
                    Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.AlarmOn, null)
                        Text(
                            "Allow alarms so reminders arrive right on time, not a few minutes late.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                        )
                        TextButton(onClick = {
                            runCatching { exactSettings.launch(ReminderScheduler.exactAlarmSettingsIntent(context)) }
                        }) { Text("Allow") }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            // ---- Type it in plain words ----
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it.take(80) },
                placeholder = { Text("e.g. tomorrow 6pm, in 20 min", maxLines = 1) },
                leadingIcon = { Icon(Icons.Rounded.Schedule, null) },
                trailingIcon = {
                    AnimatedVisibility(parsed != null, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
                        FilledIconButton(onClick = { parsed?.let { p -> p.repeat?.let { repeat = it }; choose(p.at) } }) {
                            Icon(Icons.Rounded.Check, "Set reminder")
                        }
                    }
                },
                supportingText = {
                    Text(
                        when {
                            typed.isBlank() -> "Type when, in your own words"
                            parsed == null -> "Not sure when that is. Try \"tomorrow 9am\""
                            else -> reminderLabel(parsed.at) + (parsed.repeat?.takeIf { it != ReminderRepeat.None }?.let { ", " + it.label.lowercase() } ?: "")
                        },
                        color = if (parsed != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                singleLine = true,
                shape = RoundedCornerShape(20.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { parsed?.let { p -> p.repeat?.let { repeat = it }; choose(p.at) } }),
                modifier = Modifier.fillMaxWidth(),
            )
            if (fromNote != null && typed.isBlank()) {
                val phrase = noteText.substring(fromNote.range.first, (fromNote.range.last + 1).coerceAtMost(noteText.length)).trim()
                Spacer(Modifier.height(8.dp))
                Surface(
                    onClick = { fromNote.repeat?.let { repeat = it }; choose(fromNote.at) },
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.AutoAwesome, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(reminderLabel(fromNote.at), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            Text("From \"$phrase\" in your note", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Text("Repeat", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ReminderRepeat.entries.forEach { r ->
                    val sel = repeat == r
                    val corner by animateDpAsState(if (sel) 12.dp else 50.dp, spring(dampingRatio = 0.6f), label = "c")
                    FilterChip(
                        selected = sel,
                        onClick = { repeat = r },
                        label = { Text(if (r == ReminderRepeat.None) "Once" else r.label) },
                        leadingIcon = if (sel) { { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) } } else null,
                        shape = RoundedCornerShape(corner),
                    )
                }
            }
            if (current != null && repeat != currentRepeat) {
                TextButton(onClick = { onSet(current, repeat) }) { Text("Keep the same time, change repeat") }
            }

            Spacer(Modifier.height(16.dp))
            val presets = buildList {
                add(Triple("In an hour", Icons.Rounded.HourglassTop, ReminderPresets.inOneHour()))
                ReminderPresets.laterToday()?.let { add(Triple("This evening", Icons.Rounded.WbTwilight, it)) }
                add(Triple("Tomorrow morning", Icons.Rounded.WbSunny, ReminderPresets.tomorrowMorning()))
                add(Triple("Next week", Icons.Rounded.DateRange, ReminderPresets.nextMonday()))
            }
            presets.forEachIndexed { i, (label, icon, at) ->
                val shape = if (i == 0) RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 6.dp, bottomEnd = 6.dp) else RoundedCornerShape(6.dp)
                ListItem(
                    headlineContent = { Text(label) },
                    supportingContent = { Text(reminderLabel(at)) },
                    leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    modifier = Modifier.padding(vertical = 1.dp).clip(shape).clickable { choose(at) },
                )
            }
            ListItem(
                headlineContent = { Text("Pick a date & time") },
                leadingContent = { Icon(Icons.Rounded.EditCalendar, null, tint = MaterialTheme.colorScheme.primary) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                modifier = Modifier
                    .padding(vertical = 1.dp)
                    .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 24.dp, bottomEnd = 24.dp))
                    .clickable { pickDate = true },
            )
            if (current != null) {
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { onSet(null, ReminderRepeat.None) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.AlarmOff, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Remove reminder")
                }
            }
        }
    }

    if (pickDate) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = current ?: System.currentTimeMillis(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= System.currentTimeMillis() - 86_400_000L
            },
        )
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = { TextButton(onClick = { pickedDate = state.selectedDateMillis; pickDate = false }) { Text("Next") } },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }

    pickedDate?.let { utcDay ->
        val initial = Calendar.getInstance().apply { timeInMillis = current ?: ReminderPresets.inOneHour() }
        val time = rememberTimePickerState(initial.get(Calendar.HOUR_OF_DAY), initial.get(Calendar.MINUTE))
        AlertDialog(
            onDismissRequest = { pickedDate = null },
            title = { Text("Pick a time") },
            text = { TimePicker(time) },
            confirmButton = {
                TextButton(onClick = {
                    // The date picker returns midnight UTC; rebuild it in local time.
                    val utc = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { timeInMillis = utcDay }
                    val at = Calendar.getInstance().apply {
                        set(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH), time.hour, time.minute, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
                    pickedDate = null
                    if (at <= System.currentTimeMillis()) {
                        android.widget.Toast.makeText(context, "That time has already passed", android.widget.Toast.LENGTH_SHORT).show()
                    } else choose(at)
                }) { Text("Set reminder") }
            },
            dismissButton = { TextButton(onClick = { pickedDate = null }) { Text("Cancel") } },
        )
    }
}

/** A rounded shape whose radius is read at draw time, so animating it doesn't recompose anything. */
private class LiveRoundedShape(private val radius: () -> androidx.compose.ui.unit.Dp) : androidx.compose.ui.graphics.Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density,
    ) = RoundedCornerShape(radius()).createOutline(size, layoutDirection, density)
}

// ---- Links between notes ------------------------------------------------------------------

@Composable
private fun LinkSuggestions(
    query: String?,
    under: String?,
    notes: List<Note>,
    onPick: (String) -> Unit,
    onOpen: (String) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
        tonalElevation = 2.dp,
    ) {
        Column(Modifier.padding(vertical = 6.dp)) {
            if (under != null) {
                val exists = notes.any { it.title.trim().equals(under, true) }
                SuggestionRow(
                    icon = if (exists) Icons.AutoMirrored.Rounded.OpenInNew else Icons.Rounded.NoteAdd,
                    text = if (exists) "Open \u201c$under\u201d" else "Create note \u201c$under\u201d",
                    onClick = { onOpen(under) },
                )
            } else if (query != null) {
                val q = query.trim()
                val found = notes
                    .filter { q.isEmpty() || it.title.contains(q, ignoreCase = true) }
                    .sortedWith(compareByDescending<Note> { it.title.startsWith(q, true) }.thenByDescending { it.updatedAt })
                    .take(5)
                Text(
                    if (q.isEmpty()) "Link to a note" else "Notes matching \u201c$q\u201d",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 4.dp),
                )
                found.forEach { n ->
                    SuggestionRow(if (n.isChecklist) Icons.Rounded.Checklist else Icons.Rounded.Description, n.title.trim(), onClick = { onPick(n.title.trim()) })
                }
                if (q.isNotEmpty() && found.none { it.title.trim().equals(q, true) }) {
                    SuggestionRow(Icons.Rounded.NoteAdd, "Link to a new note \u201c$q\u201d", onClick = { onPick(q) })
                }
                if (found.isEmpty() && q.isEmpty()) {
                    Text(
                        "Give your notes titles to link to them.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SuggestionRow(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

/** "Linked from": notes that link to this one with [[its title]]. */
@Composable
private fun Backlinks(notes: List<Note>, onOpen: (Long) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Link, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Linked from", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            notes.forEach { n ->
                Surface(
                    onClick = { onOpen(n.id) },
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (n.isChecklist) Icons.Rounded.Checklist else Icons.Rounded.Description, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        val label = n.title.trim().ifBlank {
                            (if (n.isChecklist) n.items.firstOrNull { it.text.isNotBlank() }?.text else RichText.strip(n.content).lineSequence().firstOrNull { it.isNotBlank() })
                                ?.trim()?.take(40) ?: "Untitled note"
                        }
                        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp))
                    }
                }
            }
        }
    }
}
