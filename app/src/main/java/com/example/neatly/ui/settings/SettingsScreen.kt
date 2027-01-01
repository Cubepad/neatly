package com.example.neatly.ui.settings

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.neatly.data.NotesLayout
import com.example.neatly.data.SortOrder
import com.example.neatly.data.SwipeAction
import com.example.neatly.data.ThemeMode
import com.example.neatly.ui.NeatlyViewModel
import com.example.neatly.ui.components.rememberHaptics
import com.example.neatly.ui.theme.LocalDarkTheme
import com.example.neatly.ui.theme.ThemePalette
import com.example.neatly.ui.theme.CustomTheme
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.combinedClickable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(vm: NeatlyViewModel) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val counts by vm.counts.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var creatorOpen by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<CustomTheme?>(null) }

    if (creatorOpen) {
        ThemeCreatorSheet(
            initial = editing,
            onSave = { t ->
                vm.updateSettings { st ->
                    val list = if (st.customThemes.any { it.id == t.id }) st.customThemes.map { if (it.id == t.id) t else it } else st.customThemes + t
                    st.copy(customThemes = list, customThemeId = t.id)
                }
                creatorOpen = false
                vm.post("\"${t.name}\" theme applied")
            },
            onDelete = { t ->
                vm.updateSettings { st ->
                    st.copy(customThemes = st.customThemes.filterNot { it.id == t.id }, customThemeId = if (st.customThemeId == t.id) null else st.customThemeId)
                }
                creatorOpen = false
            },
            onDismiss = { creatorOpen = false },
        )
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(vm::export)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.import(it) }
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val auto by com.example.neatly.data.AutoBackup.state.collectAsStateWithLifecycle()
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let {
            runCatching { com.example.neatly.data.AutoBackup.setFolder(context, it) }
                .onSuccess { vm.post("Backups will be saved there") }
                .onFailure { vm.post("Neatly can't use that folder") }
        }
    }
    var settingPassword by remember { mutableStateOf(false) }
    if (settingPassword) {
        BackupPasswordDialog(
            changing = auto.hasPassword,
            onSave = { pw ->
                runCatching { com.example.neatly.data.AutoBackup.setPassword(context, pw) }
                    .onSuccess { settingPassword = false; haptics.confirm(); vm.post("Backup password saved") }
                    .onFailure { vm.post(it.message ?: "Couldn't save the password") }
            },
            onDismiss = { settingPassword = false },
        )
    }
    val restoreNeedsPassword by vm.backupNeedingPassword.collectAsStateWithLifecycle()
    restoreNeedsPassword?.let { uri ->
        RestorePasswordDialog(
            onRestore = { pw -> vm.import(uri, pw) },
            onDismiss = { vm.backupNeedingPassword.value = null },
        )
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("Settings") },
                subtitle = { Text("Make Neatly yours") },
                navigationIcon = {
                    IconButton(onClick = { haptics.click(); vm.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        val list: @Composable (String?, Modifier) -> Unit = { cat, listModifier ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = listModifier,
        ) {
            if (cat == null || cat == "Appearance") {
            item { GroupTitle("Appearance") }
            item {
                Group(position = 0, count = 5) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Contrast, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(16.dp))
                            Text("Theme", style = MaterialTheme.typography.titleMedium)
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                            val options = listOf(
                                Triple(ThemeMode.System, "Auto", Icons.Rounded.BrightnessAuto),
                                Triple(ThemeMode.Light, "Light", Icons.Rounded.LightMode),
                                Triple(ThemeMode.Dark, "Dark", Icons.Rounded.DarkMode),
                            )
                            options.forEachIndexed { i, (mode, label, icon) ->
                                ToggleButton(
                                    checked = s.themeMode == mode,
                                    onCheckedChange = { haptics.tick(); vm.updateSettings { it.copy(themeMode = mode) } },
                                    shapes = when (i) {
                                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                        options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                    },
                                    modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
                                ) {
                                    Icon(icon, null, Modifier.size(ToggleButtonDefaults.IconSize))
                                    Spacer(Modifier.width(ToggleButtonDefaults.IconSpacing))
                                    Text(label)
                                }
                            }
                        }
                    }
                }
            }
            item {
                Group(1, 5) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Palette, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(16.dp))
                            Column {
                                Text("Colour theme", style = MaterialTheme.typography.titleMedium)
                                Text(s.activeCustomTheme?.name ?: s.palette.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        ThemePicker(
                            selected = s.palette,
                            custom = s.customThemes,
                            selectedCustom = s.customThemeId,
                            onSelect = { p -> haptics.tick(); vm.updateSettings { it.copy(palette = p, customThemeId = null) } },
                            onSelectCustom = { c -> haptics.tick(); vm.updateSettings { it.copy(customThemeId = c.id) } },
                            onEditCustom = { c -> haptics.longPress(); editing = c; creatorOpen = true },
                            onCreate = { haptics.click(); editing = null; creatorOpen = true },
                        )
                        if (s.customThemes.isNotEmpty()) {
                            Text(
                                "Long-press one of your themes to edit it",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 10.dp),
                            )
                        }
                    }
                }
            }
            item {
                Group(2, 5) {
                    SwitchRow(
                        Icons.Rounded.Brightness2, "Pure black",
                        "Use true black in dark theme, easy on OLED screens",
                        s.amoledDark,
                    ) { v -> haptics.toggle(v); vm.updateSettings { it.copy(amoledDark = v) } }
                }
            }
            item {
                Group(3, 5) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Notes, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Preview length", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Show up to ${s.showPreviewLines} lines on each card",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Slider(
                            value = s.showPreviewLines.toFloat(),
                            onValueChange = { v ->
                                val lines = v.toInt()
                                if (lines != s.showPreviewLines) haptics.tick()
                                vm.updateSettings { it.copy(showPreviewLines = lines) }
                            },
                            valueRange = 2f..14f,
                            steps = 11,
                        )
                    }
                }
            }

            item {
                Group(4, 5) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.FormatSize, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Text size", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "The quick brown fox jumps over the lazy dog",
                                    style = MaterialTheme.typography.bodyLarge.let { it.copy(fontSize = it.fontSize * s.textScale, lineHeight = it.lineHeight * s.textScale) },
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Slider(
                            value = s.textScale,
                            onValueChange = { v ->
                                val snapped = (Math.round(v * 20f) / 20f)
                                if (snapped != s.textScale) haptics.tick()
                                vm.updateSettings { it.copy(textScale = snapped) }
                            },
                            valueRange = 0.85f..1.35f,
                            steps = 9,
                        )
                    }
                }
            }

            }
            if (cat == null || cat == "New notes") {
            item { GroupTitle("New notes") }
            item {
                Group(0, 3) {
                    ChoiceRow(
                        icon = Icons.Rounded.NoteAdd,
                        title = "Start new notes as",
                        value = if (s.defaultChecklist) "Checklist" else "Text note",
                        options = listOf("Text note", "Checklist"),
                        onSelect = { i -> vm.updateSettings { it.copy(defaultChecklist = i == 1) } },
                    )
                }
            }
            item {
                Group(1, 3) {
                    val colors = com.example.neatly.ui.theme.NoteColors
                    ChoiceRow(
                        icon = Icons.Rounded.FormatColorFill,
                        title = "Default colour",
                        value = com.example.neatly.ui.theme.noteColorFor(s.defaultColor).name,
                        options = colors.map { it.name },
                        onSelect = { i -> vm.updateSettings { it.copy(defaultColor = colors[i].key) } },
                    )
                }
            }
            item {
                Group(2, 3) {
                    SwitchRow(Icons.Rounded.LightMode, "Keep screen on", "Stop the screen dimming while you're writing", s.keepScreenOn) { v ->
                        haptics.toggle(v); vm.updateSettings { it.copy(keepScreenOn = v) }
                    }
                }
            }

            }
            if (cat == null || cat == "Notes") {
            item { GroupTitle("Notes") }
            item {
                Group(0, 3) {
                    ChoiceRow(
                        icon = if (s.layout == NotesLayout.Grid) Icons.Rounded.GridView else Icons.AutoMirrored.Rounded.ViewList,
                        title = "Layout",
                        value = s.layout.name,
                        options = NotesLayout.entries.map { it.name },
                        onSelect = { i -> vm.updateSettings { it.copy(layout = NotesLayout.entries[i]) } },
                    )
                }
            }
            item {
                Group(1, 3) {
                    ChoiceRow(
                        icon = Icons.AutoMirrored.Rounded.Sort,
                        title = "Sort by",
                        value = s.sortOrder.label,
                        options = SortOrder.entries.map { it.label },
                        onSelect = { i -> vm.updateSettings { it.copy(sortOrder = SortOrder.entries[i]) } },
                    )
                }
            }
            item {
                Group(2, 3) {
                    var name by remember { mutableStateOf(s.userName) }
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.WavingHand, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(16.dp))
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it; vm.updateSettings { st -> st.copy(userName = it) } },
                            label = { Text("Your name") },
                            placeholder = { Text("For the greeting on your notes") },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            }
            if (cat == null || cat == "Gestures") {
            item { GroupTitle("Gestures") }
            item {
                Group(0, 3) {
                    ChoiceRow(
                        icon = Icons.Rounded.SwipeRight,
                        title = "Swipe right",
                        value = s.swipeRight.label,
                        options = SwipeAction.entries.map { it.label },
                        onSelect = { i -> vm.updateSettings { it.copy(swipeRight = SwipeAction.entries[i]) } },
                    )
                }
            }
            item {
                Group(1, 3) {
                    ChoiceRow(
                        icon = Icons.Rounded.SwipeLeft,
                        title = "Swipe left",
                        value = s.swipeLeft.label,
                        options = SwipeAction.entries.map { it.label },
                        onSelect = { i -> vm.updateSettings { it.copy(swipeLeft = SwipeAction.entries[i]) } },
                    )
                }
            }
            item {
                Group(2, 3) {
                    SwitchRow(Icons.Rounded.Vibration, "Haptic feedback", "Little taps when you swipe, select and check things off", s.haptics) { v ->
                        haptics.toggle(v)
                        vm.updateSettings { it.copy(haptics = v) }
                    }
                }
            }

            }
            if (cat == null || cat == "Privacy & security") {
            item { GroupTitle("Privacy & security") }
            item {
                Text(
                    "Your notes, labels and photos are encrypted on this device (AES-256, with keys held in the Android Keystore). Locked notes add a second layer that only opens with your fingerprint, face or screen lock.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                )
            }
            item {
                Group(0, 4) {
                    SwitchRow(
                        Icons.Rounded.Link, "Link previews",
                        "Show a title and picture for links in your notes. This contacts the linked website.",
                        s.linkPreviews,
                    ) { v -> haptics.toggle(v); vm.updateSettings { it.copy(linkPreviews = v) } }
                }
            }
            item {
                Group(1, 4) {
                    val activity = androidx.activity.compose.LocalActivity.current as? androidx.fragment.app.FragmentActivity
                    SwitchRow(
                        Icons.Rounded.Fingerprint, "App lock",
                        "Ask for your fingerprint, face or screen lock when you open Neatly",
                        s.appLock,
                    ) { v ->
                        haptics.toggle(v)
                        val a = activity ?: return@SwitchRow
                        // Confirm first, so you can't lock yourself out with a prompt that doesn't work.
                        com.example.neatly.security.authenticateUser(
                            a, if (v) "Turn on App lock" else "Turn off App lock", "Confirm it's you",
                            onSuccess = { vm.updateSettings { it.copy(appLock = v) }; vm.post(if (v) "App lock is on" else "App lock is off") },
                            onError = { msg -> vm.post(msg) },
                        )
                    }
                }
            }
            item {
                Group(2, 4) {
                    SwitchRow(
                        Icons.Rounded.Screenshot, "Block screenshots",
                        "Hide all of Neatly from screenshots, screen recordings and the Recents preview",
                        s.secureApp,
                    ) { v -> haptics.toggle(v); vm.updateSettings { it.copy(secureApp = v) } }
                }
            }
            item {
                Group(3, 4) {
                    val options = listOf(0 to "Immediately", 30 to "After 30 seconds", 60 to "After 1 minute", 300 to "After 5 minutes")
                    ChoiceRow(
                        icon = Icons.Rounded.LockClock,
                        title = if (s.appLock) "Re-lock Neatly & Locked notes" else "Re-lock Locked notes",
                        value = options.firstOrNull { it.first == s.vaultLockSeconds }?.second ?: "After 30 seconds",
                        options = options.map { it.second },
                        onSelect = { i -> vm.updateSettings { it.copy(vaultLockSeconds = options[i].first) } },
                    )
                }
            }

            }
            if (cat == null || cat == "Your data") {
            item { GroupTitle("Sync") }
            item {
                val sync by com.example.neatly.data.FolderSync.state.collectAsStateWithLifecycle()
                Group(0, 1) {
                    ActionRow(if (sync.problem != null) Icons.Rounded.SyncProblem else Icons.Rounded.Sync, "Sync with your other devices", sync.summary()) {
                        haptics.click(); vm.navigate(com.example.neatly.ui.Screen.Sync)
                    }
                }
            }
            item { GroupTitle("Your data") }
            item {
                Group(0, 3) {
                    ActionRow(Icons.Rounded.Upload, "Back up notes", "Save notes and labels to a readable file. Locked notes and photos stay on this device.") {
                        haptics.click()
                        val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                        exportLauncher.launch("neatly-backup-$stamp.json")
                    }
                }
            }
            item {
                Group(1, 3) {
                    ActionRow(Icons.Rounded.Download, "Restore from backup", "Import notes from a Neatly backup file") {
                        haptics.click()
                        importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    }
                }
            }
            item {
                Group(2, 3) {
                    val options = listOf(7, 14, 30, 60)
                    ChoiceRow(
                        icon = Icons.Rounded.AutoDelete,
                        title = "Empty trash after",
                        value = "${s.trashDays} days",
                        options = options.map { "$it days" },
                        onSelect = { i -> vm.updateSettings { it.copy(trashDays = options[i]) } },
                    )
                }
            }
            item { GroupTitle("Automatic backups") }
            item {
                Text(
                    "Neatly can save a password-protected copy of your notes to a folder you pick, such as Downloads, an SD card or a cloud drive folder. It keeps the newest ${com.example.neatly.data.AutoBackup.KEEP}. Locked notes and photos aren't included.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                )
            }
            item {
                Group(0, 4) {
                    val freqs = com.example.neatly.data.BackupFrequency.entries
                    ChoiceRow(
                        icon = Icons.Rounded.Schedule,
                        title = "Back up automatically",
                        value = auto.frequency.label,
                        options = freqs.map { it.label },
                        onSelect = { i ->
                            com.example.neatly.data.AutoBackup.setFrequency(context, freqs[i])
                            if (freqs[i] != com.example.neatly.data.BackupFrequency.Off && !auto.ready) {
                                vm.post(if (auto.folder == null) "Now choose a folder for your backups" else "Now set a backup password")
                            }
                        },
                    )
                }
            }
            item {
                Group(1, 4) {
                    ActionRow(Icons.Rounded.FolderOpen, "Backup folder", auto.folderName ?: "Choose where backups are saved") {
                        haptics.click(); folderPicker.launch(null)
                    }
                }
            }
            item {
                Group(2, 4) {
                    ActionRow(
                        Icons.Rounded.Password,
                        if (auto.hasPassword) "Change backup password" else "Set a backup password",
                        "Needed to restore a backup. If you forget it, those backups can't be opened.",
                    ) { haptics.click(); settingPassword = true }
                }
            }
            item {
                Group(3, 4) {
                    val status = when {
                        auto.running -> "Backing up…"
                        auto.lastError != null -> "Last try failed: ${auto.lastError}"
                        auto.lastAt > 0 -> "Last backup ${com.example.neatly.ui.components.relativeTime(auto.lastAt)}"
                        !auto.ready -> "Choose a folder and set a password first"
                        else -> "No backups yet"
                    }
                    ActionRow(Icons.Rounded.CloudUpload, "Back up now", status) {
                        haptics.click()
                        if (!auto.ready) vm.post("Choose a folder and set a password first") else if (!auto.running) vm.backupNow()
                    }
                }
            }
            item {
                Text(
                    (if (com.example.neatly.data.FolderSync.isOn) "" else "Everything stays on this device. ") + "${counts.notes} ${if (counts.notes == 1) "note" else "notes"}, ${counts.archive} archived, ${counts.trash} in trash.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
            }
            if (cat == null || cat == "About") {
            item { GroupTitle("About") }
            item {
                Group(0, 2) {
                    ActionRow(Icons.Rounded.MenuBook, "Help & guide", "How everything in Neatly works, with tips") {
                        haptics.click(); vm.navigate(com.example.neatly.ui.Screen.Help)
                    }
                }
            }
            item {
                Group(1, 2) {
                    ActionRow(Icons.Rounded.Info, "About Neatly", "Version 1.0 · stats, credits and privacy") {
                        haptics.click(); vm.navigate(com.example.neatly.ui.Screen.About)
                    }
                }
            }
            }
        }
        }

        // Tablets get Settings as two panes: categories on the left, the chosen one on the right.
        BoxWithConstraints(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            if (maxWidth >= 720.dp) {
                var selected by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("Appearance") }
                Row(Modifier.fillMaxSize()) {
                    SettingsCategories(
                        categories = SettingsCategoryList,
                        selected = selected,
                        onSelect = { haptics.tick(); selected = it },
                        modifier = Modifier.width(300.dp).fillMaxHeight(),
                    )
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                        androidx.compose.animation.AnimatedContent(
                            selected,
                            transitionSpec = {
                                (androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220, 60)) +
                                    androidx.compose.animation.slideInVertically { it / 12 }) togetherWith
                                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120))
                            },
                            label = "settings-pane",
                        ) { cat -> list(cat, Modifier.widthIn(max = 720.dp).fillMaxSize()) }
                    }
                }
            } else {
                list(null, Modifier.fillMaxSize())
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ThemePicker(
    selected: ThemePalette,
    custom: List<CustomTheme>,
    selectedCustom: String?,
    onSelect: (ThemePalette) -> Unit,
    onSelectCustom: (CustomTheme) -> Unit,
    onEditCustom: (CustomTheme) -> Unit,
    onCreate: () -> Unit,
) {
    val dark = LocalDarkTheme.current
    val cookie = MaterialShapes.Cookie9Sided.toShape()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        custom.forEach { c ->
            val isSel = c.id == selectedCustom
            val scale by animateFloatAsState(if (isSel) 1.08f else 1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy), label = "s")
            val rot by animateFloatAsState(if (isSel) 45f else 0f, spring(dampingRatio = 0.5f), label = "r")
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(72.dp)) {
                val shape = if (isSel) cookie else RoundedCornerShape(18.dp)
                val scheme = remember(c, dark) { c.scheme(dark) }
                Box(
                    Modifier
                        .size(58.dp)
                        .graphicsLayer { scaleX = scale; scaleY = scale; rotationZ = rot }
                        .clip(shape)
                        .border(if (isSel) 3.dp else 1.dp, if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape)
                        .combinedClickable(onClick = { onSelectCustom(c) }, onLongClick = { onEditCustom(c) }),
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxWidth().weight(1f).background(scheme.primary))
                        Row(Modifier.fillMaxWidth().weight(1f)) {
                            Box(Modifier.fillMaxHeight().weight(1f).background(scheme.tertiaryContainer))
                            Box(Modifier.fillMaxHeight().weight(1f).background(scheme.secondaryContainer))
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(c.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    color = if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        ThemePalette.entries.forEach { p ->
            val isSel = p == selected && selectedCustom == null
            val scale by animateFloatAsState(if (isSel) 1.08f else 1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy), label = "s")
            val rot by animateFloatAsState(if (isSel) 45f else 0f, spring(dampingRatio = 0.5f), label = "r")
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(72.dp)) {
                val shape = if (isSel) cookie else CircleShape
                Box(
                    Modifier
                        .size(58.dp)
                        .graphicsLayer { scaleX = scale; scaleY = scale; rotationZ = rot }
                        .clip(shape)
                        .border(if (isSel) 3.dp else 1.dp, if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape)
                        .clickable { onSelect(p) },
                ) {
                    if (p == ThemePalette.Wallpaper) {
                        Box(
                            Modifier.fillMaxSize().background(
                                Brush.sweepGradient(listOf(Color(0xFFEF9A9A), Color(0xFFFFE082), Color(0xFFA5D6A7), Color(0xFF90CAF9), Color(0xFFCE93D8), Color(0xFFEF9A9A)))
                            ),
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Rounded.Wallpaper, null, tint = Color.Black.copy(alpha = 0.6f), modifier = Modifier.graphicsLayer { rotationZ = -rot }) }
                    } else {
                        val scheme = remember(p, dark) { p.scheme(dark) }
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.fillMaxWidth().weight(1f).background(scheme.primary))
                            Row(Modifier.fillMaxWidth().weight(1f)) {
                                Box(Modifier.fillMaxHeight().weight(1f).background(scheme.tertiaryContainer))
                                Box(Modifier.fillMaxHeight().weight(1f).background(scheme.secondaryContainer))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    p.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    // With large text a single word gets a little smaller instead of splitting in two.
                    maxLines = if (' ' in p.label) 2 else 1,
                    autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = MaterialTheme.typography.labelSmall.fontSize, stepSize = 0.5.sp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    lineHeight = MaterialTheme.typography.labelSmall.fontSize * 1.15f,
                )
            }
        }
        // "Create" tile
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(72.dp)) {
            val spin = rememberInfiniteTransition(label = "create")
            val r by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(12_000, easing = LinearEasing)), label = "r")
            val shape = MaterialShapes.Sunny.toShape()
            Box(
                Modifier
                    .size(58.dp)
                    .graphicsLayer { rotationZ = r }
                    .clip(shape)
                    .background(Brush.sweepGradient((0..6).map { com.example.neatly.ui.theme.toneColor(it * 60f, 0.14f, if (dark) 45f else 75f) }))
                    .clickable(onClick = onCreate),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Add, "Create a theme", tint = Color.White, modifier = Modifier.graphicsLayer { rotationZ = -r })
            }
            Spacer(Modifier.height(6.dp))
            Text("Create", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

private val SettingsCategoryList = listOf(
    "Appearance" to Icons.Rounded.Palette,
    "New notes" to Icons.Rounded.NoteAdd,
    "Notes" to Icons.Rounded.Notes,
    "Gestures" to Icons.Rounded.Swipe,
    "Privacy & security" to Icons.Rounded.Shield,
    "Your data" to Icons.Rounded.Storage,
    "About" to Icons.Rounded.Info,
)

@Composable
private fun SettingsCategories(
    categories: List<Pair<String, ImageVector>>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier,
) {
    Column(modifier.padding(start = 16.dp, end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        categories.forEach { (name, icon) ->
            NavigationDrawerItem(
                label = { Text(name, style = MaterialTheme.typography.labelLarge) },
                icon = { Icon(icon, null) },
                selected = name == selected,
                onClick = { onSelect(name) },
            )
        }
    }
}

@Composable
internal fun GroupTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp),
    )
}

/** Expressive grouped list: big outer corners, tight inner corners. */
@Composable
internal fun Group(position: Int, count: Int, content: @Composable () -> Unit) {
    val big = 28.dp
    val small = 6.dp
    val shape = RoundedCornerShape(
        topStart = if (position == 0) big else small,
        topEnd = if (position == 0) big else small,
        bottomStart = if (position == count - 1) big else small,
        bottomEnd = if (position == count - 1) big else small,
    )
    Surface(shape = shape, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        content()
    }
}

@Composable
private fun SwitchRow(icon: ImageVector, title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            thumbContent = {
                if (checked) Icon(Icons.Rounded.Check, null, Modifier.size(SwitchDefaults.IconSize))
            },
        )
    }
}

@Composable
internal fun ActionRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ChoiceRow(icon: ImageVector, title: String, value: String, options: List<String>, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val haptics = rememberHaptics()
    Box {
        Row(
            Modifier.fillMaxWidth().clickable { haptics.click(); open = true }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Rounded.UnfoldMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(open, { open = false }, shape = RoundedCornerShape(20.dp), modifier = Modifier.clip(RoundedCornerShape(20.dp))) {
            options.forEachIndexed { i, o ->
                DropdownMenuItem(
                    text = { Text(o) },
                    trailingIcon = if (o == value) { { Icon(Icons.Rounded.Check, null) } } else null,
                    onClick = { haptics.tick(); open = false; onSelect(i) },
                )
            }
        }
    }
}

@Composable
private fun BackupPasswordDialog(changing: Boolean, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var pw by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    val tooShort = pw.isNotEmpty() && pw.length < 8
    val mismatch = again.isNotEmpty() && again != pw
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Password, null) },
        title = { Text(if (changing) "New backup password" else "Backup password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Your backups are encrypted with this. Neatly can't recover it, so keep it somewhere safe." +
                        if (changing) " Backups you already made keep their old password." else "",
                    style = MaterialTheme.typography.bodyMedium,
                )
                PasswordField(pw, { pw = it }, "Password", show, { show = !show }, isError = tooShort, supporting = if (tooShort) "At least 8 characters" else null)
                PasswordField(again, { again = it }, "Type it again", show, { show = !show }, isError = mismatch, supporting = if (mismatch) "Doesn't match" else null)
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(pw) }, enabled = pw.length >= 8 && pw == again) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun RestorePasswordDialog(onRestore: (String) -> Unit, onDismiss: () -> Unit) {
    var pw by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Lock, null) },
        title = { Text("Password-protected backup") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Enter the password this backup was made with.", style = MaterialTheme.typography.bodyMedium)
                PasswordField(pw, { pw = it }, "Backup password", show, { show = !show })
            }
        },
        confirmButton = { TextButton(onClick = { onRestore(pw) }, enabled = pw.isNotEmpty()) { Text("Restore") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun PasswordField(
    value: String,
    onValue: (String) -> Unit,
    label: String,
    visible: Boolean,
    onToggleVisible: () -> Unit,
    isError: Boolean = false,
    supporting: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        label = { Text(label) },
        singleLine = true,
        isError = isError,
        supportingText = supporting?.let { { Text(it) } },
        visualTransformation = if (visible) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
            autoCorrectEnabled = false,
        ),
        trailingIcon = {
            IconButton(onClick = onToggleVisible) {
                Icon(if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (visible) "Hide password" else "Show password")
            }
        },
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    )
}
