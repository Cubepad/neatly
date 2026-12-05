package com.example.neatly.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.glance.GlanceTheme
import androidx.glance.material3.ColorProviders
import com.example.neatly.MainActivity
import com.example.neatly.data.Settings
import com.example.neatly.ui.theme.ThemePalette

/** What a new note from a widget should do as soon as it opens. */
object WidgetStart {
    const val ADD_ITEM = "add_item"
    const val DICTATE = "dictate"
    const val CAMERA = "camera"
}

fun openNoteIntent(context: Context, noteId: Long, start: String? = null): Intent =
    Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_VIEW)
        // Unique per note (and action) so each widget row opens its own note.
        .setData(Uri.parse("neatly://note/$noteId" + (start?.let { "?start=$it" } ?: "")))
        .putExtra(MainActivity.EXTRA_OPEN_NOTE, noteId)
        .apply { start?.let { putExtra(MainActivity.EXTRA_START, it) } }
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

fun newNoteIntent(context: Context, action: String, start: String? = null): Intent =
    Intent(context, MainActivity::class.java)
        .setAction(action)
        .setData(Uri.parse("neatly://new/$action" + (start?.let { "?start=$it" } ?: "")))
        .apply { start?.let { putExtra(MainActivity.EXTRA_START, it) } }
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

/** Widgets use the colour theme chosen in Neatly (wallpaper colours when that's picked). */
@Composable
fun NeatlyGlanceTheme(settings: Settings, content: @Composable () -> Unit) {
    val custom = settings.activeCustomTheme
    if (custom == null && settings.palette == ThemePalette.Wallpaper) {
        GlanceTheme(content = content)
    } else {
        val colors = if (custom != null) ColorProviders(light = custom.scheme(false), dark = custom.scheme(true))
        else ColorProviders(light = settings.palette.scheme(false), dark = settings.palette.scheme(true))
        GlanceTheme(colors = colors, content = content)
    }
}
