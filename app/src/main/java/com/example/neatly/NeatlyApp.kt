package com.example.neatly

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.automirrored.rounded.MenuOpen
import androidx.compose.material.icons.automirrored.rounded.StickyNote2
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.neatly.ui.components.tint
import com.example.neatly.ui.components.vector
import com.example.neatly.ui.NeatlyViewModel
import com.example.neatly.ui.Screen
import com.example.neatly.ui.Section
import com.example.neatly.ui.components.*
import com.example.neatly.ui.editor.EditorScreen
import com.example.neatly.ui.home.HomeScreen
import com.example.neatly.ui.labels.LabelsScreen
import com.example.neatly.ui.settings.SettingsScreen
import kotlinx.coroutines.launch

/**
 * Material 3 adaptive layout:
 *  - Compact (phones): modal drawer, one screen at a time.
 *  - Medium (small tablets, unfolded foldables, landscape phones): a navigation rail that can expand.
 *  - Expanded (tablets, desktop windows): an always-open sidebar.
 * Once there's room, notes use a list-detail layout: the list stays put and the open note sits beside it.
 */
enum class WidthClass { Compact, Medium, Expanded }

@Composable
fun NeatlyApp(vm: NeatlyViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val screen = vm.backStack.last()
    val saveable = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val haptics = rememberHaptics()
    val shownAt = remember { longArrayOf(0L) } // when the current message appeared

    LaunchedEffect(Unit) {
        vm.messages.collect { msg ->
            snackbar.currentSnackbarData?.dismiss()
            launch {
                val undoable = msg.undo != null || msg.onUndo != null
                shownAt[0] = System.currentTimeMillis()
                // Our own timer: Material's "short" can stretch to 10s+ when there's an action,
                // which leaves it covering the toolbar long after you've moved on.
                val hide = launch {
                    kotlinx.coroutines.delay(if (undoable) 4_000L else 2_500L)
                    snackbar.currentSnackbarData?.dismiss()
                }
                val result = snackbar.showSnackbar(
                    message = msg.text,
                    actionLabel = if (undoable) "Undo" else null,
                    duration = SnackbarDuration.Indefinite,
                )
                hide.cancel()
                if (result == SnackbarResult.ActionPerformed) {
                    haptics.confirm()
                    msg.onUndo?.invoke() ?: msg.undo?.let { vm.undo(it) }
                }
            }
        }
    }
    // Opening or leaving a screen (or a note beside the list) clears any message about the last one.
    // (Not a message that arrived together with the move, like "Moved to trash" when a note closes.)
    LaunchedEffect(screen) {
        if (System.currentTimeMillis() - shownAt[0] > 700) snackbar.currentSnackbarData?.dismiss()
    }

    // Biometric prompt requests from anywhere in the app.
    val activity = androidx.activity.compose.LocalActivity.current as? androidx.fragment.app.FragmentActivity
    LaunchedEffect(activity) {
        vm.authRequests.collect { then ->
            val a = activity ?: return@collect
            com.example.neatly.security.authenticateVault(
                a,
                onSuccess = { haptics.confirm(); then() },
                onError = { msg -> haptics.reject(); vm.post(msg) },
            )
        }
    }

    com.example.neatly.security.SecureWindow(settings.secureApp)

    val lockAnyway by vm.lockWarning.collectAsStateWithLifecycle()
    lockAnyway?.let { lock ->
        AlertDialog(
            onDismissRequest = { vm.lockWarning.value = null },
            icon = { Icon(Icons.Rounded.Lock, null) },
            title = { Text("Lock and stop syncing it?") },
            text = { Text("Locked notes stay on this device. It'll be removed from your other devices the next time they sync, and comes back there if you remove the lock.") },
            confirmButton = { TextButton(onClick = { vm.lockWarning.value = null; lock() }) { Text("Lock") } },
            dismissButton = { TextButton(onClick = { vm.lockWarning.value = null }) { Text("Cancel") } },
        )
    }

    val appLocked by vm.appLocked.collectAsStateWithLifecycle()
    if (appLocked && settings.appLock) {
        AppLockScreen(onUnlock = {
            val a = activity ?: return@AppLockScreen
            com.example.neatly.security.authenticateUser(
                a, "Unlock Neatly", "Use your fingerprint, face or screen lock",
                onSuccess = { haptics.confirm(); vm.appLocked.value = false },
                onError = { msg -> haptics.reject(); vm.post(msg) },
            )
        })
        return
    }

    CompositionLocalProvider(
        LocalHapticsEnabled provides settings.haptics,
        com.example.neatly.ui.components.LocalLinkPages provides if (settings.linkPreviews) vm.linkPages else null,
    ) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                // App-wide keyboard shortcuts. The open note handles its own (Ctrl+F finds in the note).
                .onPreviewKeyEvent { e ->
                    if (e.type != androidx.compose.ui.input.key.KeyEventType.KeyDown || !e.isCtrlPressed) return@onPreviewKeyEvent false
                    val inEditor = vm.backStack.last() is Screen.Editor
                    when (e.key) {
                        androidx.compose.ui.input.key.Key.N -> {
                            vm.goHome(); vm.newNote(checklist = if (e.isShiftPressed) true else null); true
                        }
                        androidx.compose.ui.input.key.Key.L -> { vm.goHome(); vm.newNote(checklist = true); true }
                        androidx.compose.ui.input.key.Key.F -> if (!inEditor) { vm.openSearch(); true } else false
                        androidx.compose.ui.input.key.Key.Comma -> { if (vm.backStack.last() != Screen.Settings) vm.navigate(Screen.Settings); true }
                        else -> false
                    }
                }
        ) {
            val widthClass = when {
                maxWidth < 600.dp -> WidthClass.Compact
                maxWidth < 1000.dp -> WidthClass.Medium
                else -> WidthClass.Expanded
            }
            val railState = rememberWideNavigationRailState(
                if (widthClass == WidthClass.Expanded) WideNavigationRailValue.Expanded else WideNavigationRailValue.Collapsed
            )
            LaunchedEffect(widthClass) {
                if (widthClass == WidthClass.Expanded) railState.expand() else railState.collapse()
            }
            val railExpanded = railState.targetValue == WideNavigationRailValue.Expanded

            val content: @Composable (Dp) -> Unit = { width ->
                AppContent(
                    vm = vm,
                    screen = screen,
                    width = width,
                    widthClass = widthClass,
                    saveable = saveable,
                    onOpenDrawer = {
                        if (widthClass == WidthClass.Compact) scope.launch { drawerState.open() }
                        else scope.launch { railState.toggle() }
                    },
                )
            }

            if (widthClass == WidthClass.Compact) {
                vm.twoPane = false
                ModalNavigationDrawer(
                    drawerState = drawerState,
                    gesturesEnabled = screen == Screen.Home,
                    drawerContent = {
                        ModalDrawerSheet(drawerShape = RoundedCornerShape(topEnd = 32.dp, bottomEnd = 32.dp)) {
                            NavContent(vm, screen, expanded = true, inDrawer = true) { action ->
                                scope.launch { drawerState.close() }
                                action()
                            }
                        }
                    },
                ) { CompositionLocalProvider(LocalPaneWidth provides maxWidth) { content(maxWidth) } }
            } else {
                Row(Modifier.fillMaxSize()) {
                    WideNavigationRail(
                        state = railState,
                        colors = WideNavigationRailDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        header = {
                            RailHeader(
                                expanded = railExpanded,
                                onToggle = { haptics.click(); scope.launch { railState.toggle() } },
                                onNewNote = { haptics.click(); vm.goHome(); vm.newNote() },
                            )
                        },
                    ) {
                        NavContent(vm, screen, expanded = railExpanded, inDrawer = false) { action -> action() }
                    }
                    BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                        CompositionLocalProvider(LocalPaneWidth provides maxWidth) { content(maxWidth) }
                    }
                }
            }

            SnackbarHost(
                snackbar,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(bottom = if (screen is Screen.Editor) 88.dp else 8.dp)
                    .widthIn(max = 560.dp),
            ) { data ->
                // Swipe it away sideways, or tap it, to get it out of the way.
                val dismissState = rememberSwipeToDismissBoxState()
                LaunchedEffect(dismissState.currentValue) {
                    if (dismissState.currentValue != SwipeToDismissBoxValue.Settled) data.dismiss()
                }
                SwipeToDismissBox(dismissState, backgroundContent = {}) {
                    Snackbar(
                        data,
                        shape = RoundedCornerShape(20.dp),
                        containerColor = MaterialTheme.colorScheme.inverseSurface,
                        actionColor = MaterialTheme.colorScheme.inversePrimary,
                        modifier = Modifier.clickable(interactionSource = null, indication = null) { data.dismiss() },
                    )
                }
            }
        }
    }
}

/** Screens that read best at a comfortable width instead of stretching edge to edge. */
private fun Screen.maxWidth(): Dp? = null // Screens inset their own content (see readableInset).

@Composable
private fun AppContent(
    vm: NeatlyViewModel,
    screen: Screen,
    width: Dp,
    widthClass: WidthClass,
    saveable: androidx.compose.runtime.saveable.SaveableStateHolder,
    onOpenDrawer: () -> Unit,
) {
    // List-detail: with enough room, an open note shows next to the list instead of replacing it.
    val twoPane = widthClass != WidthClass.Compact && width >= 720.dp
    vm.twoPane = twoPane
    fun shown(stack: List<Screen>): Screen {
        val top = stack.last()
        val base = stack.lastOrNull { it !is Screen.Editor } ?: Screen.Home
        return if (twoPane && top is Screen.Editor && base == Screen.Home && !vm.editorExpanded) Screen.Home else top
    }
    val displayed = shown(vm.backStack)
    // Where a back gesture would take you, so it can be previewed while the finger is down.
    val backTarget = if (vm.backStack.size >= 2) shown(vm.backStack.subList(0, vm.backStack.size - 1)).takeIf { it != displayed } else null

    // Predictive back: the gesture scrubs through the real screen transition (shared elements and all),
    // then either finishes it or springs back.
    val seek = remember { SeekableTransitionState(displayed) }
    val navScope = rememberCoroutineScope()
    var seeking by remember { mutableStateOf(false) }
    LaunchedEffect(displayed) {
        seeking = false
        if (seek.currentState != displayed || seek.targetState != displayed) seek.animateTo(displayed)
    }
    val navBack = remember(backTarget, displayed) {
        val target = backTarget
        if (target == null) null else NavBack(
            seek = { p ->
                seeking = true
                navScope.launch { runCatching { seek.seekTo(p.coerceIn(0f, 0.999f), target) } }
            },
            cancel = {
                // Ease the scrubbed transition back to where it started, then settle there.
                navScope.launch {
                    val from = seek.fraction
                    runCatching {
                        animate(from, 0f, animationSpec = tween(220, easing = LinearOutSlowInEasing)) { v, _ ->
                            if (v > 0f) navScope.launch { runCatching { seek.seekTo(v, target) } }
                        }
                        seek.snapTo(displayed)
                    }
                    seeking = false
                }
            },
        )
    }
    // Screens without their own back behaviour (settings, labels, search…) use this one;
    // the editor drives [navBack] itself because it has to save first.
    PredictiveBackHandler(enabled = navBack != null && screen !is Screen.Editor) { events ->
        try {
            events.collect { navBack?.seek?.invoke(it.progress) }
            vm.back()
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            navBack?.cancel?.invoke()
            throw e
        }
    }
    val transition = rememberTransition(seek, label = "nav")

    SharedTransitionLayout {
        transition.AnimatedContent(
            contentKey = { s -> if (s is Screen.Editor) "editor-${s.sessionKey}" else s.toString() },
            transitionSpec = {
                val opening = targetState !is Screen.Home
                val spatial = spring<IntOffset>(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)
                if (targetState is Screen.Search || initialState is Screen.Search) {
                    fadeIn(tween(220, delayMillis = 60)) togetherWith fadeOut(tween(160))
                } else if (targetState is Screen.Editor || initialState is Screen.Editor) {
                    // The list waits behind, dimmed. It keeps still, so a note lands on something that isn't moving.
                    // A note whose card isn't on screen shrinks away instead.
                    if (opening) (fadeIn(tween(200)) + scaleIn(tween(MorphMillis, easing = MorphEasing), initialScale = 0.9f)) togetherWith
                        fadeOut(tween(MorphMillis, easing = LinearEasing), targetAlpha = 0.3f)
                    else (fadeIn(tween(MorphMillis / 2, easing = LinearEasing), initialAlpha = 0.45f) togetherWith
                        (fadeOut(tween(160, delayMillis = 60)) + scaleOut(tween(MorphMillis, easing = MorphEasing), targetScale = 0.8f))).apply { targetContentZIndex = -1f }
                } else if (opening) {
                    (slideInHorizontally(spatial) { it / 3 } + fadeIn()) togetherWith (slideOutHorizontally(spatial) { -it / 6 } + fadeOut())
                } else {
                    (slideInHorizontally(spatial) { -it / 6 } + fadeIn()) togetherWith (slideOutHorizontally(spatial) { it / 3 } + fadeOut())
                }
            },
        ) { target ->
            val key = if (target is Screen.Editor) "editor-${target.sessionKey}" else target.toString()
            CompositionLocalProvider(
                LocalSharedScope provides this@SharedTransitionLayout,
                LocalNavScope provides this@AnimatedContent,
                LocalNavBack provides navBack,
            ) {
                val showMenu = widthClass != WidthClass.Expanded
                if (target == Screen.Home && twoPane) {
                    ListDetail(vm, width, saveable, showMenu, onOpenDrawer)
                } else saveable.SaveableStateProvider(key) {
                    val max = target.maxWidth()
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        Box(if (max != null) Modifier.widthIn(max = max).fillMaxHeight() else Modifier.fillMaxSize()) {
                            when (target) {
                                Screen.Home -> HomeScreen(vm, onOpenDrawer = onOpenDrawer, showMenuButton = showMenu)
                                is Screen.Editor -> EditorScreen(vm, target)
                                Screen.Settings -> SettingsScreen(vm)
                                Screen.Sync -> com.example.neatly.ui.settings.SyncScreen(vm)
                                Screen.Labels -> LabelsScreen(vm)
                                Screen.About -> com.example.neatly.ui.settings.AboutScreen(vm)
                                Screen.Search -> com.example.neatly.ui.search.SearchScreen(vm)
                                Screen.Help -> com.example.neatly.ui.settings.HelpScreen(vm)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Notes list on one side, the open note (or a friendly placeholder) on the other. */
@Composable
private fun ListDetail(
    vm: NeatlyViewModel,
    width: Dp,
    saveable: androidx.compose.runtime.saveable.SaveableStateHolder,
    showMenu: Boolean,
    onOpenDrawer: () -> Unit,
) {
    val listWidth = (width * 0.42f).coerceIn(360.dp, 520.dp)
    val open = vm.backStack.last() as? Screen.Editor
    // The list stays on screen here, so notes open with a pane transition rather than a card morph.
    Row(Modifier.fillMaxSize()) {
        Box(Modifier.width(listWidth).fillMaxHeight()) {
            CompositionLocalProvider(LocalPaneWidth provides listWidth, LocalNoteMorph provides false) {
                saveable.SaveableStateProvider(Screen.Home.toString()) {
                    HomeScreen(vm, onOpenDrawer = onOpenDrawer, showMenuButton = showMenu, openNoteId = open?.let { e -> e.noteId.takeIf { it != 0L } ?: vm.paneNoteId })
                }
            }
        }
        // The detail pane is its own rounded surface, per Material's pane guidance.
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(top = 8.dp, end = 12.dp, bottom = 12.dp),
        ) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val paneWidth = maxWidth
                AnimatedContent(
                    targetState = open,
                    contentKey = { it?.sessionKey },
                    transitionSpec = {
                        // Material "fade through": the old note fades away, then the new one settles in.
                        val emphasized = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
                        (fadeIn(tween(240, delayMillis = 90, easing = LinearOutSlowInEasing)) +
                            scaleIn(tween(320, delayMillis = 90, easing = emphasized), initialScale = 0.94f) +
                            slideInVertically(tween(320, delayMillis = 90, easing = emphasized)) { it / 24 }) togetherWith
                            fadeOut(tween(90, easing = FastOutLinearInEasing))
                    },
                    label = "detail",
                ) { editor ->
                    CompositionLocalProvider(LocalPaneWidth provides paneWidth, LocalNavScope provides this, LocalInPane provides true, LocalNoteMorph provides false) {
                        if (editor == null) {
                            DetailPlaceholder(
                                onNote = { vm.newNote(checklist = false) },
                                onList = { vm.newNote(checklist = true) },
                            )
                        } else saveable.SaveableStateProvider("pane-editor-${editor.sessionKey}") {
                            EditorScreen(vm, editor)
                        }
                    }
                }
            }
        }
    }
}

/** Shown instead of everything else while App lock is waiting. Asks straight away, once. */
@Composable
private fun AppLockScreen(onUnlock: () -> Unit) {
    val spin = rememberInfiniteTransition(label = "lock")
    val rot by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(24_000, easing = LinearEasing)), label = "r")
    LaunchedEffect(Unit) { onUnlock() }
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).systemBarsPadding().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(contentAlignment = Alignment.Center) {
            val shape = MaterialShapes.Cookie12Sided.toShape()
            Box(Modifier.size(132.dp).graphicsLayerRotate(rot).clip(shape).background(MaterialTheme.colorScheme.primaryContainer))
            Icon(Icons.Rounded.Lock, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(48.dp))
        }
        Spacer(Modifier.height(28.dp))
        Text("Neatly is locked", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(6.dp))
        Text(
            "Confirm it's you to see your notes.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onUnlock, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 52.dp)) {
            Icon(Icons.Rounded.Fingerprint, null); Spacer(Modifier.width(8.dp)); Text("Unlock")
        }
    }
}

@Composable
private fun DetailPlaceholder(onNote: () -> Unit, onList: () -> Unit) {
    val haptics = rememberHaptics()
    val rot = rememberSettlingRotation()
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(contentAlignment = Alignment.Center) {
            val shape = MaterialShapes.Cookie9Sided.toShape()
            Box(Modifier.size(140.dp).graphicsLayer { rotationZ = rot() }.clip(shape).background(MaterialTheme.colorScheme.primaryContainer))
            Icon(Icons.AutoMirrored.Rounded.StickyNote2, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(52.dp))
        }
        Spacer(Modifier.height(24.dp))
        Text("Pick a note", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(6.dp))
        Text(
            "Choose a note from the list to read and edit it here, or start something new.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.widthIn(max = 360.dp),
        )
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { haptics.click(); onNote() }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.EditNote, null); Spacer(Modifier.width(8.dp)); Text("New note")
            }
            FilledTonalButton(onClick = { haptics.click(); onList() }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.Checklist, null); Spacer(Modifier.width(8.dp)); Text("Checklist")
            }
        }
    }
}

private fun Modifier.graphicsLayerRotate(deg: Float) = this.then(Modifier.graphicsLayer { rotationZ = deg })

@Composable
private fun RailHeader(expanded: Boolean, onToggle: () -> Unit, onNewNote: () -> Unit) {
    Column(Modifier.padding(horizontal = 20.dp), horizontalAlignment = Alignment.Start) {
        IconButton(onClick = onToggle, modifier = Modifier.padding(bottom = 8.dp)) {
            Icon(if (expanded) Icons.AutoMirrored.Rounded.MenuOpen else Icons.Rounded.Menu, if (expanded) "Collapse sidebar" else "Expand sidebar")
        }
        ExtendedFloatingActionButton(
            onClick = onNewNote,
            expanded = expanded,
            icon = { Icon(Icons.Rounded.Edit, null) },
            text = { Text("New note") },
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        )
    }
}

/**
 * Navigation shared by the phone drawer, the tablet rail and the expanded sidebar.
 * [expanded] = show labels next to icons (drawer & sidebar) rather than a slim icon rail.
 */
@Composable
private fun NavContent(vm: NeatlyViewModel, screen: Screen, expanded: Boolean, inDrawer: Boolean, onAction: (() -> Unit) -> Unit) {
    val section by vm.section.collectAsStateWithLifecycle()
    val labels by vm.labels.collectAsStateWithLifecycle()
    val counts by vm.counts.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val onHome = screen == Screen.Home || screen is Screen.Editor || screen == Screen.Search
    val inSettings = screen == Screen.Settings || screen == Screen.About || screen == Screen.Help

    @Composable
    fun entry(label: String, icon: ImageVector, selected: Boolean, badge: Int?, onClick: () -> Unit, tint: androidx.compose.ui.graphics.Color? = null) {
        if (inDrawer) {
            NavigationDrawerItem(
                label = { Text(label, style = MaterialTheme.typography.labelLarge) },
                icon = { Icon(icon, null, tint = tint ?: LocalContentColor.current) },
                selected = selected,
                badge = badge?.takeIf { it > 0 }?.let { { Text(it.toString()) } },
                onClick = { haptics.tick(); onAction(onClick) },
                modifier = Modifier.padding(vertical = 1.dp),
            )
        } else {
            WideNavigationRailItem(
                selected = selected,
                onClick = { haptics.tick(); onAction(onClick) },
                icon = {
                    BadgedBox(badge = { if (!expanded && (badge ?: 0) > 0 && selected.not()) Badge() }) { Icon(icon, null, tint = tint ?: LocalContentColor.current) }
                },
                label = { Text(if (expanded && (badge ?: 0) > 0) "$label  ·  $badge" else label, maxLines = 1) },
                railExpanded = expanded,
            )
        }
    }

    fun go(section: Section) = { vm.goHome(); vm.selectSection(section) }

    Column(
        Modifier
            .then(if (inDrawer) Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp) else Modifier.verticalScroll(rememberScrollState())),
        verticalArrangement = if (inDrawer) Arrangement.Top else Arrangement.spacedBy(4.dp),
    ) {
        if (inDrawer) {
            Row(Modifier.padding(start = 16.dp, top = 24.dp, bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                val shape = MaterialShapes.Cookie6Sided.toShape()
                Box(Modifier.size(44.dp).clip(shape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
                    Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_brand_mark), null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text("Neatly", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
                    Text("Your thoughts, tidied", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        entry("Notes", Icons.Rounded.Lightbulb, onHome && section == Section.Notes, counts.notes, go(Section.Notes))
        entry("Reminders", Icons.Rounded.Notifications, onHome && section == Section.Reminders, counts.reminders, go(Section.Reminders))
        entry("Locked", Icons.Rounded.Lock, onHome && section == Section.Vault, counts.locked, go(Section.Vault))

        if (expanded) {
            if (inDrawer) HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) else Spacer(Modifier.height(8.dp))
            // In the drawer this row fills the sheet; in the sidebar it only takes the width it needs,
            // so the sidebar sizes to its items instead of stretching to its maximum width.
            Row(
                (if (inDrawer) Modifier.fillMaxWidth() else Modifier.width(212.dp)).padding(start = if (inDrawer) 16.dp else 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Labels", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                TextButton(onClick = { onAction { vm.navigate(Screen.Labels) } }) { Text("Edit") }
            }
            labels.forEach { label ->
                entry(label.name, label.vector, onHome && (section as? Section.ByLabel)?.labelId == label.id, counts.byLabel[label.id], go(Section.ByLabel(label.id)), label.tint(LocalContentColor.current))
            }
            if (labels.isEmpty()) entry("Create a label", Icons.Rounded.Add, false, null, { vm.navigate(Screen.Labels) })
            if (inDrawer) HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) else Spacer(Modifier.height(8.dp))
        } else {
            entry("Labels", Icons.AutoMirrored.Rounded.Label, screen == Screen.Labels || (onHome && section is Section.ByLabel), null, { vm.navigate(Screen.Labels) })
        }

        entry("Archive", Icons.Rounded.Archive, onHome && section == Section.Archive, counts.archive, go(Section.Archive))
        entry("Trash", Icons.Rounded.Delete, onHome && section == Section.Trash, counts.trash, go(Section.Trash))
        entry("Settings", Icons.Rounded.Settings, inSettings, null, { if (!inSettings) vm.navigate(Screen.Settings) })
        Spacer(Modifier.height(24.dp))
    }
}
