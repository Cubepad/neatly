package com.example.neatly.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.neatly.data.FolderSync
import com.example.neatly.data.GoogleDrive
import com.example.neatly.data.SyncPlace
import com.example.neatly.data.SyncState
import com.example.neatly.sync.OtherDevice
import com.example.neatly.sync.SyncKey
import com.example.neatly.sync.SyncProblem
import com.example.neatly.sync.SyncStoppedException
import com.example.neatly.ui.NeatlyViewModel
import com.example.neatly.ui.components.readableBarInsets
import com.example.neatly.ui.components.readableInset
import com.example.neatly.ui.components.relativeTime
import com.example.neatly.ui.components.rememberHaptics

/** What Settings says about sync in one line. */
fun SyncState.summary(): String = when {
    !on -> "Keep the same notes on your phone, tablet and PC"
    problem != null -> "Sync has stopped. Tap to fix it."
    running -> "Syncing…"
    offline -> "Can't reach Google Drive. Neatly will try again."
    failed -> "Couldn't sync. Neatly will try again."
    lastAt > 0 -> "Synced ${relativeTime(lastAt)}"
    else -> "On"
}

private fun words(e: Throwable) = when ((e as? SyncStoppedException)?.problem) {
    null -> e.message ?: "That didn't work"
    SyncProblem.SignedOut -> "Google needs you to sign in again"
    SyncProblem.StorageFull -> "Your Google storage is full"
    else -> "Sync has stopped"
}

private enum class Ask { Create, Join, Change, TwoKeys, TurnOff }

@Composable
fun SyncScreen(vm: NeatlyViewModel) {
    val sync by FolderSync.state.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var ask by remember { mutableStateOf<Ask?>(null) }
    var picked by remember { mutableStateOf<SyncPlace?>(null) }
    var removing by remember { mutableStateOf<OtherDevice?>(null) }
    var busy by remember { mutableStateOf(false) }
    var wrongPassword by remember { mutableStateOf(false) }

    /** Does something that can take a while. Says so if it goes wrong. */
    fun run(done: String?, work: suspend () -> Unit) {
        busy = true; wrongPassword = false
        vm.runSync(work) { error ->
            busy = false
            when (error) {
                null -> { haptics.confirm(); ask = null; removing = null; picked = null; if (done != null) vm.post(done) }
                is SyncKey.WrongPassword -> { haptics.reject(); wrongPassword = true }
                else -> { haptics.reject(); vm.post(words(error)) }
            }
        }
    }

    fun look(place: SyncPlace) {
        busy = true
        vm.runSync({
            when (FolderSync.look(context, place)) {
                FolderSync.Found.Nothing -> { picked = place; ask = Ask.Create }
                FolderSync.Found.Notes -> { picked = place; ask = Ask.Join }
                FolderSync.Found.StillCopying -> { FolderSync.letGo(context, place); vm.post("Your other device's files are still arriving. Try again in a minute.") }
            }
        }) { error -> busy = false; if (error != null) vm.post(if (place is SyncPlace.Folder) "Neatly can't use that folder" else words(error)) }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) look(SyncPlace.Folder(uri)) }
    val newPlace = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) run(null) { FolderSync.changeFolder(context, SyncPlace.Folder(uri)) }
    }

    /** Signing in is for turning sync on, or for carrying on with it after Google signed this device out. */
    fun signingIn(step: suspend () -> String?) {
        var email: String? = null
        busy = true
        vm.runSync({ email = step() }) { error ->
            busy = false
            val place = email?.let(SyncPlace::Google)
            if (error != null) { haptics.reject(); vm.post(words(error)) }
            else if (place != null) { if (FolderSync.isOn) run(null) { FolderSync.changeFolder(context, place) } else look(place) }
        }
    }
    val accounts = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result -> signingIn { GoogleDrive.finish(context, result.data) } }
    fun signIn() = signingIn {
        val next = GoogleDrive.start(context, again = if (sync.on) sync.place else null)
        val show = next.pendingIntent
        if (next.hasResolution() && show != null) { accounts.launch(IntentSenderRequest.Builder(show.intentSender).build()); null } else GoogleDrive.email(next)
    }
    val google = remember { GoogleDrive.isAvailable(context) }
    var folderToo by rememberSaveable { mutableStateOf(!google) }
    val account = (picked as? SyncPlace.Google)?.email
    fun cancel() { if (!busy) { picked?.let { FolderSync.letGo(context, it) }; picked = null; ask = null; wrongPassword = false } }

    when (ask) {
        Ask.Create -> PasswordDialog(
            "Make a sync password", (if (account != null) "You're signed in as $account. Everything Neatly keeps there" else "Everything in the folder") +
                " is encrypted with this password. You'll type the same one on your other devices. Neatly can't recover it, so keep it somewhere safe." +
                if (account != null) "" else "\n\nIf Neatly already syncs on another device, cancel and wait for its files to appear in this folder first.",
            "Turn on", isNew = true, busy = busy, onCancel = ::cancel,
        ) { pw -> val place = picked ?: return@PasswordDialog; run("Sync is on") { FolderSync.turnOn(context, place, pw, join = false) } }
        Ask.Join -> PasswordDialog(
            "Enter your sync password", (if (account != null) "$account already has notes from another device." else "This folder has notes from another device.") + " Type the sync password you made there. Notes from both devices are kept.",
            "Join", isNew = false, busy = busy, wrong = wrongPassword, onCancel = ::cancel,
        ) { pw -> val place = picked ?: return@PasswordDialog; run("Sync is on") { FolderSync.turnOn(context, place, pw, join = true) } }
        Ask.Change -> PasswordDialog(
            "New sync password", "Devices that already sync carry on as they are. You'll need the new password to add another one, and the old one works until every device has synced again.",
            "Change", isNew = true, busy = busy, onCancel = ::cancel,
        ) { pw -> run("Sync password changed") { FolderSync.changePassword(context, pw) } }
        Ask.TwoKeys -> PasswordDialog(
            "Join your other devices", "Type the sync password of the devices you want to join. No notes are lost.",
            "Join", isNew = false, busy = busy, wrong = wrongPassword, onCancel = ::cancel,
        ) { pw -> run(null) { FolderSync.joinOthers(context, pw) } }
        Ask.TurnOff -> AlertDialog(
            onDismissRequest = ::cancel,
            icon = { Icon(Icons.Rounded.SyncDisabled, null) },
            title = { Text("Turn off sync here?") },
            text = { Text("Your notes stay on this device and on the others. Changes you make after this won't reach each other.") },
            confirmButton = { TextButton(onClick = { run("Sync is off") { FolderSync.turnOff(context) } }, enabled = !busy) { Text("Turn off") } },
            dismissButton = { TextButton(onClick = ::cancel, enabled = !busy) { Text("Cancel") } },
        )
        null -> Unit
    }
    removing?.let { device ->
        AlertDialog(
            onDismissRequest = { if (!busy) removing = null },
            icon = { Icon(Icons.Rounded.Devices, null) },
            title = { Text("Remove ${device.name ?: "this device"}?") },
            text = { Text("Do this for a device you don't use any more. Its notes are kept here. If you still use it, turn off sync on that device instead.") },
            confirmButton = { TextButton(onClick = { run("Device removed") { FolderSync.removeDevice(context, device.id) } }, enabled = !busy) { Text(if (busy) "Removing…" else "Remove") } },
            dismissButton = { TextButton(onClick = { removing = null }, enabled = !busy) { Text("Cancel") } },
        )
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                windowInsets = readableBarInsets(),
                title = { Text("Sync") },
                subtitle = { Text("The same notes on every device") },
                navigationIcon = { IconButton(onClick = { haptics.click(); vm.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        val inset = 16.dp + readableInset()
        LazyColumn(
            contentPadding = PaddingValues(start = inset, end = inset, top = padding.calculateTopPadding(), bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (!sync.on) {
                if (google) {
                    item { GoogleCard(busy) { haptics.click(); signIn() } }
                    item { Spacer(Modifier.height(14.dp)) }
                    item { Group(0, 1) { ActionRow(Icons.Rounded.FolderOpen, "Use a folder instead", "For Syncthing and other apps that copy a folder between devices") { haptics.click(); folderToo = !folderToo } } }
                }
                if (folderToo) {
                item { GroupTitle("How to set it up") }
                item { Group(0, 3) { Step(1, "Share a folder between your devices", "Install a file syncing app such as Syncthing on each device. Make a new, empty folder and share it between them. It's free, and your notes only travel between your own devices.") } }
                item { Group(1, 3) { Step(2, "Choose that folder in Neatly", "Android asks for permission to use it. Neatly only puts its own encrypted files there.") } }
                item { Group(2, 3) { Step(3, "Make a sync password", "Then do the same on your other devices, once this one's files have arrived there. Use the same folder and password.") } }
                item {
                    Button(
                        onClick = { haptics.click(); picker.launch(null) }, enabled = !busy,
                        contentPadding = ButtonDefaults.contentPaddingFor(ButtonDefaults.MediumContainerHeight),
                        modifier = Modifier.fillMaxWidth().padding(top = 20.dp).heightIn(min = ButtonDefaults.MediumContainerHeight),
                    ) {
                        Icon(Icons.Rounded.FolderOpen, null, Modifier.size(ButtonDefaults.iconSizeFor(ButtonDefaults.MediumContainerHeight)))
                        Spacer(Modifier.width(ButtonDefaults.iconSpacingFor(ButtonDefaults.MediumContainerHeight)))
                        Text(if (busy) "Just a moment…" else "Choose folder", style = ButtonDefaults.textStyleFor(ButtonDefaults.MediumContainerHeight))
                    }
                }
                }
                item { Text("Use the same way of syncing on all of your devices.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp)) }
            } else {
                item {
                    Status(sync, busy) {
                        haptics.click()
                        when (sync.problem) {
                            SyncProblem.FolderMissing -> newPlace.launch(null)
                            SyncProblem.OwnFilesMissing -> run(null) { FolderSync.writeAgain(context) }
                            SyncProblem.TwoKeys -> ask = Ask.TwoKeys
                            SyncProblem.SignedOut -> signIn()
                            SyncProblem.StorageFull, null -> vm.runSync({ if (FolderSync.run(context) && FolderSync.state.value.problem == null) vm.post("Everything here is up to date") }) {}
                        }
                    }
                }
                val notices = listOfNotNull(
                    if (sync.photosWaiting > 0) Icons.Rounded.PhotoLibrary to (if (sync.photosWaiting == 1) "1 photo hasn't arrived yet." else "${sync.photosWaiting} photos haven't arrived yet.") else null,
                    if (sync.needsUpdate) Icons.Rounded.SystemUpdate to "Another device has a newer Neatly. Update this one to get all of its changes." else null,
                    if (sync.tooBig > 0) Icons.Rounded.Warning to (if (sync.tooBig == 1) "1 note is too long to sync." else "${sync.tooBig} notes are too long to sync.") else null,
                    if (sync.unreadable > 0) Icons.Rounded.Warning to "Some of the synced files can't be opened. The device that wrote them can replace them if you make a small change to those notes there." else null,
                )
                if (notices.isNotEmpty()) item { Spacer(Modifier.height(10.dp)) }
                notices.forEachIndexed { i, (icon, text) ->
                    item { Group(i, notices.size) { Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) { Icon(icon, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(16.dp)); Text(text, style = MaterialTheme.typography.bodyMedium) } } }
                }

                item { GroupTitle("Other devices") }
                if (sync.devices.isEmpty()) item {
                    Group(0, 1) { ActionlessRow(Icons.Rounded.Devices, "None yet", if (sync.google) "On your other device, sign in with the same Google account, then type the same sync password." else "On your other device, choose the same folder once this one's files have arrived there.") }
                }
                sync.devices.forEachIndexed { i, d ->
                    item(d.id) {
                        Group(i, sync.devices.size) {
                            val old = d.lastWrote != null && d.lastWrote < System.currentTimeMillis() - 60 * 86_400_000L
                            val seen = d.lastWrote?.let { "Last seen ${relativeTime(it)}" } ?: "Its files are still arriving"
                            ActionRow(Icons.Rounded.Devices, d.name ?: "Another device", if (old) "$seen. Tap to remove it if you don't use it any more." else seen) { haptics.click(); removing = d }
                        }
                    }
                }

                item { GroupTitle("This device") }
                item {
                    Group(0, 3) {
                        if (sync.google) ActionlessRow(Icons.Rounded.AccountCircle, "Google account", sync.place ?: "")
                        else ActionRow(Icons.Rounded.FolderOpen, "Sync folder", sync.place ?: "") { haptics.click(); newPlace.launch(null) }
                    }
                }
                item { Group(1, 3) { ActionRow(Icons.Rounded.Password, "Change sync password", "If you've forgotten it, you can make a new one here") { haptics.click(); ask = Ask.Change } } }
                item { Group(2, 3) { ActionRow(Icons.Rounded.SyncDisabled, "Turn off sync", "Notes stay on every device") { haptics.click(); ask = Ask.TurnOff } } }
            }
            item {
                Text(
                    "Notes, checklists, photos, labels and reminders sync. Locked notes don't: they stay on the device where you locked them.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                )
            }
        }
    }
}

/** The simplest way to sync, so it comes first. */
@Composable
private fun GoogleCard(busy: Boolean, onSignIn: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(28.dp), color = colors.primaryContainer, contentColor = colors.onPrimaryContainer, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(20.dp)) {
            Text("Sync with your Google account", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text("Neatly encrypts your notes with a password you choose, then keeps them in its own hidden part of your Google Drive. Google can't read them, and Neatly can't see your other files.", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onSignIn, enabled = !busy, contentPadding = ButtonDefaults.contentPaddingFor(ButtonDefaults.MediumContainerHeight),
                modifier = Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
            ) { Text(if (busy) "Just a moment…" else "Sign in with Google", style = ButtonDefaults.textStyleFor(ButtonDefaults.MediumContainerHeight)) }
        }
    }
}

@Composable
private fun Step(number: Int, title: String, text: String) {
    Row(Modifier.padding(16.dp)) {
        Box(Modifier.size(36.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
            Text("$number", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ActionlessRow(icon: ImageVector, title: String, text: String) {
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** How sync is going, and the one thing to do about it. */
@Composable
private fun Status(sync: SyncState, busy: Boolean, onAction: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val (title, text, action) = when (sync.problem) {
        SyncProblem.FolderMissing -> Triple("The sync folder can't be opened", "It may have been moved or deleted. Your notes are safe on this device.", "Choose folder")
        SyncProblem.SignedOut -> Triple("Google needs you to sign in again", "Use the same account, ${sync.place}. Your notes are safe on this device, and changes sync once you're signed in.", "Sign in")
        SyncProblem.StorageFull -> Triple("Your Google storage is full", "Free up some space in Google Drive, Gmail or Google Photos. Your notes are safe on this device.", "Try again")
        SyncProblem.OwnFilesMissing -> Triple(if (sync.google) "This device's files have gone from Google Drive" else "This device's files have gone from the folder", (if (sync.google) "Neatly's hidden data may have been deleted" else "The folder may have been emptied") + ", or this device removed from sync. Nothing here was deleted.", "Put them back")
        SyncProblem.TwoKeys -> Triple("Sync was set up twice", "Another device started its own sync here instead of joining. Fix it on just one of them. No notes are lost.", "Join the other device")
        null -> when {
            sync.running -> Triple("Syncing…", "You can keep using Neatly.", "Sync now")
            sync.failed -> Triple(if (sync.offline) "Can't reach Google Drive" else "Couldn't finish syncing", (if (sync.offline) "Check your internet connection. " else "") + "Neatly will try again by itself." + if (sync.lastAt > 0) " It last worked ${relativeTime(sync.lastAt)}." else "", "Try now")
            sync.lastAt > 0 -> Triple("Up to date", "Synced ${relativeTime(sync.lastAt)}. Neatly syncs a few seconds after each change, and every so often when it's closed.", "Sync now")
            else -> Triple("Sync is on", "The first sync is about to start.", "Sync now")
        }
    }
    val stopped = sync.problem != null
    Surface(
        shape = RoundedCornerShape(28.dp), color = if (stopped) colors.errorContainer else colors.primaryContainer,
        contentColor = if (stopped) colors.onErrorContainer else colors.onPrimaryContainer, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                    if (sync.running || busy) LoadingIndicator(color = LocalContentColor.current)
                    else Icon(if (stopped) Icons.Rounded.SyncProblem else if (sync.failed) Icons.Rounded.CloudOff else Icons.Rounded.CheckCircle, null)
                }
                Spacer(Modifier.width(12.dp))
                Text(title, style = MaterialTheme.typography.titleLarge)
            }
            Spacer(Modifier.height(8.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onAction, enabled = !sync.running && !busy,
                colors = if (stopped) ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError) else ButtonDefaults.buttonColors(),
            ) { Text(action) }
        }
    }
}

@Composable
private fun PasswordDialog(title: String, text: String, action: String, isNew: Boolean, busy: Boolean, wrong: Boolean = false, onCancel: () -> Unit, onDone: (String) -> Unit) {
    var pw by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    val short = isNew && pw.isNotEmpty() && pw.length < SyncKey.MIN_PASSWORD
    val mismatch = isNew && again.isNotEmpty() && again != pw
    AlertDialog(
        onDismissRequest = onCancel,
        icon = { Icon(Icons.Rounded.Key, null) },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                PasswordField(
                    pw, { pw = it }, "Sync password", show, { show = !show }, isError = short || wrong,
                    supporting = if (short) "At least ${SyncKey.MIN_PASSWORD} characters" else if (wrong) "That isn't the sync password" else null,
                )
                if (isNew) PasswordField(again, { again = it }, "Type it again", show, { show = !show }, isError = mismatch, supporting = if (mismatch) "Doesn't match" else null)
            }
        },
        confirmButton = {
            TextButton(onClick = { onDone(pw) }, enabled = !busy && if (isNew) pw.length >= SyncKey.MIN_PASSWORD && pw == again else pw.isNotEmpty()) { Text(if (busy) "Just a moment…" else action) }
        },
        dismissButton = { TextButton(onClick = onCancel, enabled = !busy) { Text("Cancel") } },
    )
}
