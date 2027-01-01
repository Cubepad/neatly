package com.example.neatly.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import com.example.neatly.ui.NeatlyViewModel
import com.example.neatly.ui.components.rememberHaptics

private data class HelpTopic(
    val title: String,
    val summary: String,
    val icon: ImageVector,
    val shape: RoundedPolygon,
    val points: List<String>,
)

private val Topics = listOf(
    HelpTopic(
        "Getting started", "Notes, checklists and templates", Icons.Rounded.RocketLaunch, MaterialShapes.Cookie9Sided,
        listOf(
            "Tap the pencil button for a new note. Open it for more: checklist, photo, a template, or paste from your clipboard.",
            "Everything saves automatically as you type, so there's no save button. The cloud tick at the top shows it's saved.",
            "Leave a note empty and it disappears when you close it, so stray blank notes never pile up.",
            "Templates give you a head start: daily journal, meeting notes, shopping list, recipe, packing list and more.",
            "Save any note as your own template from its ⋮ menu. Yours appear first; hold one to delete it.",
        ),
    ),
    HelpTopic(
        "Gestures", "Swipe, hold and drag", Icons.Rounded.Swipe, MaterialShapes.Clover4Leaf,
        listOf(
            "Swipe a note card right to archive it and left to move it to the trash. You can change both in Settings › Gestures.",
            "Long-press a card to start selecting. Then tap more cards and use the floating toolbar to pin, colour, label, lock, duplicate, archive or delete them all at once.",
            "Select two or more notes and tap Merge to combine them into one. The originals go to the trash, and Undo brings them back.",
            "Pinned notes sit in a carousel at the top. Tap Reorder next to Pinned to put them in any order.",
            "Every delete and archive can be undone from the message that pops up at the bottom.",
            "On a tablet, the expand button at the top of a note opens it across the whole screen; the same button puts it back beside the list.",
            "Swipe back (or use the back gesture) to close a note: it shrinks back into its card as you swipe, and you can see where you're going before you let go. Change your mind and it springs back.",
        ),
    ),
    HelpTopic(
        "Formatting", "Bold, headings, lists and more", Icons.Rounded.TextFormat, MaterialShapes.Sunny,
        listOf(
            "Tap into a note and the toolbar switches to formatting: bold, italic, underline, strikethrough, highlight, headings, bullet and numbered lists, quotes and code.",
            "Select text first to format just that part, or tap a style and start typing.",
            "Lists keep going when you press enter; press enter on an empty item to finish the list.",
            "Notes are stored as Markdown, so they stay readable when you share or export them.",
            "Short notes can be shared as a picture: ⋮ › Share as image makes a tidy card you can post or send.",
            "Turn on Reading mode (the book icon) to read without accidentally editing; links become tappable.",
            "Find & replace (in the ⋮ menu) highlights every match in the note. Step through them with the arrows, or replace one or all at once.",
            "Link to another note by typing [[ and picking it from the suggestions (or tap the link button in the formatting bar). With the cursor on a link, tap Open to jump there. In Reading mode links are tappable.",
            "A note shows \"Linked from\" at the bottom when other notes link to it.",
            "Web addresses are spotted with or without https://, so \"example.com\" or \"www.site.org\" get a preview card and open with a tap in Reading mode."
        ),
    ),
    HelpTopic(
        "Checklists", "Tick things off", Icons.Rounded.Checklist, MaterialShapes.Pill,
        listOf(
            "Press enter to add the next item. Backspace on an empty item removes it, or swipe the item left.",
            "Hold the dotted handle and drag to reorder items.",
            "Swipe an item right to make it a sub-item of the one above (swipe again to undo it), or use the ••• button that appears while you edit an item. On a keyboard, Tab and Shift+Tab work too.",
            "Ticking an item ticks its sub-items too. Give any item a due date from its ••• menu: it turns red once it's overdue.",
            "Ticked items move into a collapsible Completed section. Finish a whole list for a small celebration.",
            "The ⋮ menu can untick everything, sort items A–Z or clear the ticked ones.",
            "Tap a checklist's card to open it and tick things off. To tick them from your home screen, add a Note widget.",
        ),
    ),
    HelpTopic(
        "Photos", "Add, view and arrange", Icons.Rounded.PhotoLibrary, MaterialShapes.Flower,
        listOf(
            "Add photos from the + button in a note: your gallery or the camera. You can also share photos into Neatly or drag them in from another app.",
            "Choose Sketch from the + button to draw with a finger or stylus: pick a colour and pen size, erase strokes, undo and redo. The drawing is added to the note as a photo.",
            "Tap a photo to view it full screen, then swipe between photos, pinch or double-tap to zoom, and drag down to close.",
            "Long-press a photo for options: make it the cover, move it, share or remove it, or Arrange photos to drag them into order.",
            "Photos are encrypted on your device, just like your notes.",
        ),
    ),
    HelpTopic(
        "Reminders", "Get nudged at the right time", Icons.Rounded.Alarm, MaterialShapes.Cookie4Sided,
        listOf(
            "Tap the bell in a note to set a reminder: quick picks like this evening or tomorrow morning, or any date and time.",
            "Or just type when, in plain words: \"tomorrow 6pm\", \"in 20 min\", \"fri 9am\", \"25 dec\", \"every monday 8am\". If your note already says a time (\"Call Sam tomorrow at 6\"), it's offered as a one-tap choice.",
            "Reminders can repeat every day, every weekday, every week or every month.",
            "From the notification you can snooze it for 10 minutes or an hour, or mark it done.",
            "Allow alarms when Neatly asks, so reminders arrive right on time.",
        ),
    ),
    HelpTopic(
        "Labels & search", "Find anything fast", Icons.Rounded.ManageSearch, MaterialShapes.Gem,
        listOf(
            "Labels group related notes. Add them from a note's toolbar, and browse them from the menu or the chips on the home screen.",
            "The search bar opens a full search where you can filter by type, labels, colour, pinned, reminders, links, and archive or trash.",
            "Your recent searches are kept so you can repeat them with one tap.",
        ),
    ),
    HelpTopic(
        "Locked notes", "A private space", Icons.Rounded.Lock, MaterialShapes.Cookie12Sided,
        listOf(
            "Lock a note from its ⋮ menu, or select several and tap the lock. Locked notes move to Locked in the menu.",
            "Opening Locked asks for your fingerprint, face or screen lock. Locked notes get a second layer of encryption whose key only unlocks after you confirm it's you.",
            "Locked notes lock again when you leave the app; you can choose how quickly in Settings.",
            "Screenshots are blocked while locked notes are on screen, and their reminders never show what they say.",
            "If you remove your phone's screen lock, Android deletes the key and locked notes can't be recovered.",
            "Locked notes never sync. If you lock a note that syncs, it's removed from your other devices and stays on this one.",
            "Want the whole app behind your fingerprint? Turn on App lock in Settings › Privacy & security.",
        ),
    ),
    HelpTopic(
        "Look & feel", "Themes, colours and text", Icons.Rounded.Palette, MaterialShapes.Puffy,
        listOf(
            "Pick a colour theme in Settings › Appearance, or create your own with the hue, vibrancy and accent sliders.",
            "Choose light, dark or automatic mode, and Pure black for OLED screens.",
            "Tint any note with a colour from the palette button, and set a default colour for new notes.",
            "Adjust the text size and how many lines each card shows.",
        ),
    ),
    HelpTopic(
        "Shortcuts", "Neatly from anywhere", Icons.Rounded.Bolt, MaterialShapes.Burst,
        listOf(
            "Long-press the Neatly icon for New note and New checklist shortcuts.",
            "Add the New note tile to Quick Settings to start a note without opening the app.",
            "Add any note to your home screen from its ⋮ menu.",
            "Show a note in your notifications (⋮ › Show in notifications) to keep a shopping list or reminder handy.",
            "Share text, links or photos from any app straight into a new note.",
            "Neatly has four home screen widgets. Note shows one note or checklist: tick items right on it, add an item, and optionally hide ticked ones. Notes shows your pinned or recent notes (tap the title to switch). Today lists reminders and checklist items due today, which you can tick off. Quick note starts a note, list, voice note or photo note in one tap.",
        ),
    ),
    HelpTopic(
        "Keyboard shortcuts", "For tablets and keyboards", Icons.Rounded.Keyboard, MaterialShapes.Square,
        listOf(
            "Ctrl+N starts a new note, Ctrl+Shift+N or Ctrl+L a new checklist.",
            "Ctrl+F searches all your notes, or finds text in the note that's open.",
            "In a note: Ctrl+B, Ctrl+I and Ctrl+U for bold, italic and underline; Ctrl+K links to another note.",
            "Ctrl+Z undoes and Ctrl+Shift+Z (or Ctrl+Y) redoes. Ctrl+P pins the note, and Ctrl+Enter or Ctrl+W closes it.",
            "Ctrl+, opens Settings. Tab and Shift+Tab indent checklist items.",
        ),
    ),
    HelpTopic(
        "History & backups", "Never lose a thought", Icons.Rounded.History, MaterialShapes.Arch,
        listOf(
            "Neatly keeps earlier versions of each note. Open ⋮ › Version history to look back and restore one.",
            "Undo and redo in a note work across your whole editing session.",
            "Settings › Your data can save your notes to a backup file and restore them, or export a single note as Markdown.",
            "Turn on Automatic backups to save a password-protected copy every day or week to a folder you choose. Neatly keeps the newest 7. Restoring one asks for its password, and notes you already have aren't added twice. If the backup has a newer edit of a note, the note is updated and its earlier text goes into Version history.",
            "Deleted notes stay in the trash for a while (you choose how long) before they're gone for good.",
        ),
    ),
    HelpTopic(
        "Sync", "The same notes on every device", Icons.Rounded.Sync, MaterialShapes.Cookie6Sided,
        listOf(
            "Settings › Sync keeps your notes, checklists, photos, labels and reminders the same on your phone, tablet and Windows PC.",
            "Sign in with a Google account and your notes sync through your own Google Drive, in a space only Neatly can open. Or choose a folder that an app such as Syncthing copies between your devices, with no account. Both are free.",
            "Everything is encrypted with your sync password before it leaves the device, so Google can't read it. Keep the password safe: it can't be recovered.",
            "Set up one device first. On the next one, sign in with the same account (or choose the same folder once its files have arrived) and type the same password.",
            "You can edit on several devices, even offline. Changes to different parts of a note or list are combined. If the same text was changed in two places, the newer one is shown and the other goes into Version history.",
            "Neatly syncs a few seconds after each change. When it's closed, Android lets it check about every 15 minutes.",
        ),
    ),
    HelpTopic(
        "Privacy", "What stays where", Icons.Rounded.Shield, MaterialShapes.Pentagon,
        listOf(
            "Everything is encrypted on this device with AES-256, using keys kept in the Android Keystore. It only leaves if you turn on sync, make a backup or share something.",
            "You don't need an account, and there's no tracking. Neatly only goes online to fetch link previews, which you can switch off, and to sync if you sign in with Google.",
            "Block screenshots for the whole app in Settings › Privacy & security.",
        ),
    ),
)

@Composable
fun HelpScreen(vm: NeatlyViewModel) {
    val haptics = rememberHaptics()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var expanded by rememberSaveable { mutableStateOf(setOf("Getting started")) }
    var query by rememberSaveable { mutableStateOf("") }

    val shown = Topics.filter { t ->
        query.isBlank() || t.title.contains(query, true) || t.summary.contains(query, true) || t.points.any { it.contains(query, true) }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                windowInsets = com.example.neatly.ui.components.readableBarInsets(),
                title = { Text("Help & guide") },
                subtitle = { Text("How everything in Neatly works") },
                navigationIcon = { IconButton(onClick = { haptics.click(); vm.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        // Two fixed columns on wide screens (cards never jump between columns as they open),
        // one on phones.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = if (maxWidth >= 720.dp) 2 else 1
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(androidx.compose.foundation.rememberScrollState())
                    .padding(top = padding.calculateTopPadding(), bottom = 48.dp)
                    .padding(horizontal = 16.dp + com.example.neatly.ui.components.readableInset()),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search help") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (col in 0 until columns) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            shown.filterIndexed { i, _ -> i % columns == col }.forEach { topic ->
                                key(topic.title) {
                                    val open = topic.title in expanded || query.isNotBlank()
                                    TopicCard(topic, open, Modifier) {
                                        haptics.toggle(!open)
                                        expanded = if (topic.title in expanded) expanded - topic.title else expanded + topic.title
                                    }
                                }
                            }
                        }
                    }
                }
                if (shown.isEmpty()) {
                    Text(
                        "No help topics mention \"$query\".",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TopicCard(topic: HelpTopic, open: Boolean, modifier: Modifier, onToggle: () -> Unit) {
    val rotation by animateFloatAsState(if (open) 180f else 0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy), label = "chev")
    val spin by animateFloatAsState(if (open) 90f else 0f, spring(dampingRatio = 0.5f), label = "spin")
    val shape = topic.shape.toShape()
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = modifier.fillMaxWidth()) {
        // The card grows as it opens, so the ripple is sized to keep covering all of it (a normal
        // ripple is sized at the moment you touch and would show up as a circle).
        Column(
            Modifier
                .clickable(interactionSource = null, indication = androidx.compose.material3.ripple(radius = 1200.dp), onClick = onToggle)
                .padding(18.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(contentAlignment = Alignment.Center) {
                    Box(Modifier.size(46.dp).graphicsLayer { rotationZ = spin }.clip(shape).background(MaterialTheme.colorScheme.primaryContainer))
                    Icon(topic.icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(topic.title, style = MaterialTheme.typography.titleMedium)
                    Text(topic.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Rounded.ExpandMore, if (open) "Collapse" else "Expand", Modifier.graphicsLayer { rotationZ = rotation })
            }
            AnimatedVisibility(open, enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(), exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut()) {
                Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    topic.points.forEach { p ->
                        Row {
                            Box(
                                Modifier.padding(top = 8.dp).size(6.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary)
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(p, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

