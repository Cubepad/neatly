package com.example.neatly.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.add
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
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

/** How long a card takes to open into a note, or a note to close into its card. */
const val MorphMillis = 420

/** Sets off quickly and settles gently. */
val MorphEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** How far into the morph it has travelled [share] of the way to the card. */
fun morphTimeAt(share: Float): Float {
    var (low, high) = 0f to 1f
    repeat(12) { val mid = (low + high) / 2; if (MorphEasing.transform(mid) < share) low = mid else high = mid }
    return high
}

/** Lets a screen's own predictive-back handler scrub the navigation transition. */
class NavBack(val seek: (Float) -> Unit, val cancel: () -> Unit)
val LocalNavBack = compositionLocalOf<NavBack?> { null }

/** True when a screen is shown inside the list-detail side pane. */
val LocalInPane = compositionLocalOf { false }

/** Follows a back gesture while the note is in the air, where ordinary offsets don't reach. */
@OptIn(ExperimentalSharedTransitionApi::class)
private class FollowingClip(private val shape: Shape, private val offset: () -> Offset) : SharedTransitionScope.OverlayClip {
    private val path = Path()
    override fun getClipPath(sharedContentState: SharedTransitionScope.SharedContentState, bounds: Rect, layoutDirection: LayoutDirection, density: Density): Path {
        path.reset()
        path.addOutline(shape.createOutline(bounds.size, layoutDirection, density))
        path.translate(bounds.topLeft + offset())
        return path
    }
}

/**
 * Shared container transform between a note card and the editor. [clip] keeps the element's
 * rounded corners while it flies between screens (by default it would be clipped square).
 * [follow] moves it a little with the finger.
 */
@Composable
fun Modifier.noteSharedBounds(
    noteId: Long,
    clip: Shape = RoundedCornerShape(28.dp),
    follow: (() -> Offset)? = null,
    onMatch: (Boolean) -> Unit = {},
): Modifier {
    val shared = LocalSharedScope.current ?: return this
    val nav = LocalNavScope.current ?: return this
    if (noteId == 0L || !LocalNoteMorph.current) return this
    val arriving = nav.transition.targetState == EnterExitState.Visible
    return with(shared) {
        val state = rememberSharedContentState("note-$noteId")
        SideEffect { onMatch(state.isMatchFound) }
        this@noteSharedBounds.sharedBounds(
            sharedContentState = state,
            animatedVisibilityScope = nav,
            boundsTransform = { _, _ -> tween(MorphMillis, easing = MorphEasing) },
            // The note is laid out once and scaled while it flies, instead of being re-measured (and its
            // text re-flowed) on every frame, which made it stutter. A card's background is always the
            // size of what's flying, so it covers the note right down to the bottom and never snaps to
            // its own height. What's written on it uses [scaledInFlight].
            resizeMode = if (follow != null) SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.FillWidth, Alignment.TopCenter)
            else SharedTransitionScope.ResizeMode.RemeasureToBounds,
            // What's arriving fades in over what's leaving, which stays solid underneath until it's
            // covered. If both faded, the list would show through in the middle.
            enter = fadeIn(if (follow != null) tween(100) else tween(120, delayMillis = 90)),
            exit = fadeOut(tween(70, delayMillis = if (follow != null) 210 else 110)),
            zIndexInOverlay = if (arriving) 1f else 0f,
            clipInOverlayDuringTransition = if (follow != null) FollowingClip(clip, follow) else OverlayClip(clip),
        ).then(if (follow != null) Modifier.graphicsLayer { follow().let { translationX = it.x; translationY = it.y } } else Modifier)
    }
}

/** For what's inside a card: laid out as it is at rest, and scaled to the card's width while that changes in the air. */
@Composable
fun Modifier.scaledInFlight(): Modifier {
    val rest = remember { arrayOfNulls<Constraints>(1) }
    return layout { measurable, constraints ->
        if (isLookingAhead) rest[0] = constraints
        val own = rest[0]?.takeIf { it.hasBoundedWidth && constraints.hasBoundedWidth } ?: constraints
        val placeable = measurable.measure(own)
        val scale = if (own.maxWidth > 0 && own.hasBoundedWidth) constraints.maxWidth.toFloat() / own.maxWidth else 1f
        layout(constraints.constrainWidth(placeable.width), constraints.constrainHeight(placeable.height)) {
            if (scale == 1f) placeable.place(0, 0)
            else placeable.placeWithLayer(0, 0) { transformOrigin = TransformOrigin(0f, 0f); scaleX = scale; scaleY = scale }
        }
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
