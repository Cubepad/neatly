package com.example.neatly.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.add
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.graphics.Color
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

val LocalSharedScope = compositionLocalOf<SharedTransitionScope?> { null }
val LocalNavScope = compositionLocalOf<AnimatedVisibilityScope?> { null }
val LocalHapticsEnabled = compositionLocalOf { true }

/** Width of the pane a screen is drawn in (the whole window on phones, one pane on tablets). */
val LocalPaneWidth = compositionLocalOf { 400.dp }

/**
 * False where cards and the editor shouldn't morph into each other, e.g. the tablet list-detail
 * layout, where the list stays on screen and the note opens beside it.
 */
val LocalNoteMorph = compositionLocalOf { true }

/** Lets a screen's own predictive-back handler scrub the navigation transition. */
class NavBack(val seek: (Float) -> Unit, val cancel: () -> Unit)
val LocalNavBack = compositionLocalOf<NavBack?> { null }

/** True when a screen is shown inside the list-detail side pane. */
val LocalInPane = compositionLocalOf { false }

/**
 * Shared container transform between a note card and the editor. [clip] keeps the element's
 * rounded corners while it flies between screens (by default it would be clipped square).
 */
@Composable
fun Modifier.noteSharedBounds(noteId: Long, clip: Shape = RoundedCornerShape(28.dp), scaleContent: Boolean = false): Modifier {
    val shared = LocalSharedScope.current ?: return this
    val nav = LocalNavScope.current ?: return this
    if (noteId == 0L || !LocalNoteMorph.current) return this
    return with(shared) {
        this@noteSharedBounds.sharedBounds(
            sharedContentState = rememberSharedContentState("note-$noteId"),
            animatedVisibilityScope = nav,
            // The editor is laid out once at full size and scaled while it flies, instead of being
            // re-measured (and its text re-flowed) on every frame — that's what made it stutter.
            resizeMode = if (scaleContent) SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.FillWidth, Alignment.TopCenter)
            else SharedTransitionScope.ResizeMode.RemeasureToBounds,
            // Staggered cross-fade: the editor stays solid until late in the close (and appears early
            // when opening), while the card's own content only fades in near the end. The midpoint
            // shows one clear picture instead of two half-faded ones on top of each other.
            enter = if (scaleContent) fadeIn(tween(160, delayMillis = 30)) else fadeIn(tween(140, delayMillis = 200)),
            exit = if (scaleContent) fadeOut(tween(140, delayMillis = 190)) else fadeOut(tween(90)),
            clipInOverlayDuringTransition = OverlayClip(clip),
        )
    }
}

/** Shared bounds for any element keyed by a string, e.g. the search bar. */
@Composable
fun Modifier.sharedKeyBounds(key: String, clip: Shape = RoundedCornerShape(28.dp)): Modifier {
    val shared = LocalSharedScope.current ?: return this
    val nav = LocalNavScope.current ?: return this
    return with(shared) {
        this@sharedKeyBounds.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = nav,
            resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
            clipInOverlayDuringTransition = OverlayClip(clip),
        )
    }
}

class Haptics(private val enabled: Boolean, private val perform: (HapticFeedbackType) -> Unit) {
    fun tick() { if (enabled) perform(HapticFeedbackType.SegmentTick) }
    fun confirm() { if (enabled) perform(HapticFeedbackType.Confirm) }
    fun longPress() { if (enabled) perform(HapticFeedbackType.LongPress) }
    fun toggle(on: Boolean) {
        if (enabled) perform(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
    }
    fun threshold() { if (enabled) perform(HapticFeedbackType.GestureThresholdActivate) }
    fun gestureEnd() { if (enabled) perform(HapticFeedbackType.GestureEnd) }
    fun reject() { if (enabled) perform(HapticFeedbackType.Reject) }
    fun click() { if (enabled) perform(HapticFeedbackType.ContextClick) }
    fun key() { if (enabled) perform(HapticFeedbackType.KeyboardTap) }
    fun frequentTick() { if (enabled) perform(HapticFeedbackType.SegmentFrequentTick) }
}

@Composable
fun rememberHaptics(): Haptics {
    val h = LocalHapticFeedback.current
    val enabled = LocalHapticsEnabled.current
    return remember(h, enabled) { Haptics(enabled) { h.performHapticFeedback(it) } }
}

/** Highlights every occurrence of [query] in [text]. */
fun highlight(text: String, query: String, color: Color): AnnotatedString {
    if (query.isBlank()) return AnnotatedString(text)
    val q = query.trim()
    return buildAnnotatedString {
        var start = 0
        while (true) {
            val i = text.indexOf(q, start, ignoreCase = true)
            if (i < 0) { append(text.substring(start)); break }
            append(text.substring(start, i))
            pushStyle(SpanStyle(background = color, fontWeight = FontWeight.Bold))
            append(text.substring(i, i + q.length))
            pop()
            start = i + q.length
        }
    }
}

/**
 * One slow turn that settles, for the decorative badges. They used to spin forever, which kept the
 * screen redrawing (and the battery draining) even when nothing was happening.
 */
@Composable
fun rememberSettlingRotation(): () -> Float {
    val angle = remember { androidx.compose.animation.core.Animatable(-90f) }
    androidx.compose.runtime.LaunchedEffect(Unit) { angle.animateTo(0f, tween(1_400, easing = androidx.compose.animation.core.FastOutSlowInEasing)) }
    return { angle.value }
}

val StrikeThrough = SpanStyle(textDecoration = TextDecoration.LineThrough)

fun relativeTime(time: Long, now: Long = System.currentTimeMillis()): String {
    val diff = now - time
    return when {
        diff < TimeUnit.MINUTES.toMillis(1) -> "just now"
        diff < TimeUnit.HOURS.toMillis(1) -> "${diff / 60_000} min ago"
        isSameDay(time, now) -> "today at " + timeFormat(time)
        isSameDay(time, now - TimeUnit.DAYS.toMillis(1)) -> "yesterday at " + timeFormat(time)
        diff < TimeUnit.DAYS.toMillis(6) -> SimpleDateFormat("EEEE", Locale.getDefault()).format(Date(time))
        isSameYear(time, now) -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(time))
        else -> SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(time))
    }
}

fun reminderLabel(time: Long, now: Long = System.currentTimeMillis()): String {
    val t = timeFormat(time)
    return when {
        isSameDay(time, now) -> "Today, $t"
        isSameDay(time, now + TimeUnit.DAYS.toMillis(1)) -> "Tomorrow, $t"
        isSameDay(time, now - TimeUnit.DAYS.toMillis(1)) -> "Yesterday, $t"
        time > now && time - now < TimeUnit.DAYS.toMillis(6) ->
            SimpleDateFormat("EEE", Locale.getDefault()).format(Date(time)) + ", $t"
        isSameYear(time, now) -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(time)) + ", $t"
        else -> SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(time)) + ", $t"
    }
}

fun timeFormat(time: Long): String =
    SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(time))

private fun cal(t: Long) = Calendar.getInstance().apply { timeInMillis = t }

fun isSameDay(a: Long, b: Long): Boolean {
    val x = cal(a); val y = cal(b)
    return x.get(Calendar.YEAR) == y.get(Calendar.YEAR) && x.get(Calendar.DAY_OF_YEAR) == y.get(Calendar.DAY_OF_YEAR)
}

private fun isSameYear(a: Long, b: Long) = cal(a).get(Calendar.YEAR) == cal(b).get(Calendar.YEAR)

fun greeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
    in 5..11 -> "Good morning"
    in 12..16 -> "Good afternoon"
    in 17..21 -> "Good evening"
    else -> "Late night thoughts"
}

/** Quick reminder presets shown in the reminder sheet. */
object ReminderPresets {
    private fun at(daysFromNow: Int, hour: Int): Long = Calendar.getInstance().apply {
        add(Calendar.DAY_OF_YEAR, daysFromNow)
        set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun inOneHour(): Long = (System.currentTimeMillis() + TimeUnit.HOURS.toMillis(1)).let {
        // Round to the next 5 minutes so the time reads nicely.
        val five = TimeUnit.MINUTES.toMillis(5)
        ((it + five - 1) / five) * five
    }

    fun laterToday(): Long? = at(0, 18).takeIf { it > System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(30) }
    fun tomorrowMorning(): Long = at(1, 9)

    fun nextMonday(): Long {
        val c = Calendar.getInstance()
        val daysUntil = ((Calendar.MONDAY - c.get(Calendar.DAY_OF_WEEK) + 7) % 7).let { if (it == 0) 7 else it }
        return at(daysUntil, 9)
    }
}


// ---- Due dates (checklist items) ---------------------------------------------------------------

/** Today at midnight UTC, the format the date picker uses for a day. */
fun todayUtcMidnight(): Long {
    val local = Calendar.getInstance()
    return Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
        clear(); set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH))
    }.timeInMillis
}

/** Whole days from today to a due date (negative = overdue). */
fun daysUntil(dueUtc: Long): Int = Math.round((dueUtc - todayUtcMidnight()) / 86_400_000.0).toInt()

/** "Today", "Tomorrow", "Fri" or "3 Dec" for a due date. */
fun dueLabel(dueUtc: Long): String {
    val d = daysUntil(dueUtc)
    return when {
        d == 0 -> "Today"
        d == 1 -> "Tomorrow"
        d == -1 -> "Yesterday"
        d in 2..6 -> SimpleDateFormat("EEEE", Locale.getDefault()).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(Date(dueUtc))
        else -> SimpleDateFormat("d MMM", Locale.getDefault()).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(Date(dueUtc))
    }
}

/**
 * On wide screens, how far to inset content so it stays at a comfortable reading width.
 * Used as padding (not a width limit) so app bars and scrolling still span the whole pane.
 */
@Composable
fun readableInset(max: androidx.compose.ui.unit.Dp = 840.dp): androidx.compose.ui.unit.Dp =
    ((LocalPaneWidth.current - max) / 2).coerceAtLeast(0.dp)

/** Top app bar insets that line the title up with [readableInset] content. */
@Composable
fun readableBarInsets(max: androidx.compose.ui.unit.Dp = 840.dp): androidx.compose.foundation.layout.WindowInsets {
    val extra = readableInset(max)
    return androidx.compose.material3.TopAppBarDefaults.windowInsets
        .add(androidx.compose.foundation.layout.WindowInsets(left = extra, right = extra))
}
