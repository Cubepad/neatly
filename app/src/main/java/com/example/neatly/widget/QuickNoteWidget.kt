package com.example.neatly.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.example.neatly.MainActivity
import com.example.neatly.R
import com.example.neatly.data.SettingsStore

/**
 * Capture in one tap. A big "New note" button, plus a checklist, a voice note (starts listening
 * straight away) and a photo note (opens the camera) when there's room.
 */
class QuickNoteWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val settingsFlow = SettingsStore(context).settings
        provideContent {
            val settings by settingsFlow.collectAsState()
            NeatlyGlanceTheme(settings) { QuickBar(context) }
        }
    }
}

class QuickNoteWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = QuickNoteWidget()
}

private data class QuickAction(val icon: Int, val label: String, val action: Action)

@Composable
private fun QuickBar(context: Context) {
    val size = LocalSize.current
    val note = QuickAction(R.drawable.ic_widget_note, "New note", actionStartActivity(newNoteIntent(context, MainActivity.ACTION_NEW_NOTE)))
    val extras = listOf(
        QuickAction(R.drawable.ic_widget_checklist, "Checklist", actionStartActivity(newNoteIntent(context, MainActivity.ACTION_NEW_CHECKLIST, WidgetStart.ADD_ITEM))),
        QuickAction(R.drawable.ic_widget_mic, "Voice note", actionStartActivity(newNoteIntent(context, MainActivity.ACTION_NEW_NOTE, WidgetStart.DICTATE))),
        QuickAction(R.drawable.ic_widget_camera, "Photo note", actionStartActivity(newNoteIntent(context, MainActivity.ACTION_NEW_NOTE, WidgetStart.CAMERA))),
    )
    val tall = size.height >= 110.dp
    Box(
        GlanceModifier.fillMaxSize().cornerRadius(28.dp).background(GlanceTheme.colors.widgetBackground).padding(8.dp),
    ) {
        if (tall) {
            // Two rows: the main button across the top, the extras underneath.
            Column(GlanceModifier.fillMaxSize()) {
                MainButton(note, GlanceModifier.fillMaxWidth().defaultWeight())
                Spacer(GlanceModifier.height(8.dp))
                Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
                    extras.forEachIndexed { i, a ->
                        if (i > 0) Spacer(GlanceModifier.width(8.dp))
                        ExtraButton(a, GlanceModifier.defaultWeight().fillMaxHeight(), showLabel = size.width >= 260.dp)
                    }
                }
            }
        } else {
            // One row: the main button takes the most room; extras are round buttons beside it.
            val extraCount = when {
                size.width >= 300.dp -> 3
                size.width >= 230.dp -> 2
                size.width >= 170.dp -> 1
                else -> 0
            }
            Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                MainButton(note, GlanceModifier.defaultWeight().fillMaxHeight())
                extras.take(extraCount).forEach { a ->
                    Spacer(GlanceModifier.width(8.dp))
                    ExtraButton(a, GlanceModifier.size(width = 56.dp, height = 56.dp).fillMaxHeight(), showLabel = false)
                }
            }
        }
    }
}

@Composable
private fun MainButton(a: QuickAction, modifier: GlanceModifier) {
    Row(
        modifier.cornerRadius(22.dp).background(GlanceTheme.colors.primary).clickable(a.action).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(ImageProvider(R.drawable.ic_brand_mark), null, GlanceModifier.size(22.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimary))
        Spacer(GlanceModifier.width(10.dp))
        Text(a.label, style = TextStyle(color = GlanceTheme.colors.onPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold), maxLines = 1)
    }
}

@Composable
private fun ExtraButton(a: QuickAction, modifier: GlanceModifier, showLabel: Boolean) {
    Box(
        modifier.cornerRadius(22.dp).background(GlanceTheme.colors.secondaryContainer).clickable(a.action),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = GlanceModifier.padding(horizontal = 6.dp)) {
            Image(ImageProvider(a.icon), a.label, GlanceModifier.size(22.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.onSecondaryContainer))
            if (showLabel) {
                Spacer(GlanceModifier.width(6.dp))
                Text(a.label.substringBefore(' '), style = TextStyle(color = GlanceTheme.colors.onSecondaryContainer, fontSize = 13.sp, fontWeight = FontWeight.Medium), maxLines = 1)
            }
        }
    }
}
