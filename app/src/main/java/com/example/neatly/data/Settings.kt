package com.example.neatly.data

import android.content.Context
import androidx.compose.runtime.Immutable
import com.example.neatly.ui.theme.CustomTheme
import com.example.neatly.ui.theme.ThemePalette
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode { System, Light, Dark }
enum class NotesLayout { Grid, List }
enum class SortOrder(val label: String) {
    Edited("Last edited"),
    Created("Date created"),
    Title("Title A–Z"),
}

enum class SwipeAction(val label: String) {
    Archive("Archive"),
    Trash("Move to trash"),
    Pin("Pin / unpin"),
    None("Do nothing"),
}

@Immutable
data class Settings(
    val themeMode: ThemeMode = ThemeMode.System,
    val palette: ThemePalette = ThemePalette.Neatly,
    val amoledDark: Boolean = false,
    val layout: NotesLayout = NotesLayout.Grid,
    val sortOrder: SortOrder = SortOrder.Edited,
    val swipeRight: SwipeAction = SwipeAction.Archive,
    val swipeLeft: SwipeAction = SwipeAction.Trash,
    val showPreviewLines: Int = 8,
    val haptics: Boolean = true,
    val userName: String = "",
    /** Scales note text in the editor, for comfortable reading. */
    val textScale: Float = 1f,
    /** Themes made with the theme creator, and which one (if any) is active. */
    val customThemes: List<CustomTheme> = emptyList(),
    val customThemeId: String? = null,
    /** Fetch titles & images for links in notes. */
    val linkPreviews: Boolean = true,
    /** Days a note stays in the trash before it's deleted for good. */
    val trashDays: Int = 30,
    /** How long Neatly can be in the background before Locked notes lock again (0 = straight away). */
    val vaultLockSeconds: Int = 30,
    /** Block screenshots and hide the app's preview in Recents, everywhere. */
    val secureApp: Boolean = false,
    /** Ask for fingerprint / face / screen lock whenever Neatly is opened. */
    val appLock: Boolean = false,
    val keepScreenOn: Boolean = false,
    val defaultChecklist: Boolean = false,
    val defaultColor: String = "default",
) {
    val activeCustomTheme: CustomTheme? get() = customThemes.firstOrNull { it.id == customThemeId }
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("neatly_settings", Context.MODE_PRIVATE)
    // One shared copy for the whole process, so widgets see changes (theme, App lock) right away.
    private val _settings = shared ?: synchronized(SettingsStore::class) { shared ?: MutableStateFlow(read()).also { shared = it } }
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    companion object {
        @Volatile private var shared: MutableStateFlow<Settings>? = null
    }

    private inline fun <reified T : Enum<T>> enumPref(key: String, default: T): T =
        prefs.getString(key, null)?.let { name -> enumValues<T>().firstOrNull { it.name == name } }
            ?: default

    private fun read() = Settings(
        themeMode = enumPref("theme", ThemeMode.System),
        // Older installs stored a "use wallpaper colours" switch.
        palette = if (prefs.getBoolean("dynamic", false)) ThemePalette.Wallpaper else enumPref("palette", ThemePalette.Neatly),
        amoledDark = prefs.getBoolean("amoled", false),
        layout = enumPref("layout", NotesLayout.Grid),
        sortOrder = enumPref("sort", SortOrder.Edited),
        swipeRight = enumPref("swipe_right", SwipeAction.Archive),
        swipeLeft = enumPref("swipe_left", SwipeAction.Trash),
        showPreviewLines = prefs.getInt("preview_lines", 8),
        haptics = prefs.getBoolean("haptics", true),
        userName = prefs.getString("user_name", "") ?: "",
        textScale = prefs.getFloat("text_scale", 1f),
        customThemes = runCatching {
            val arr = JSONArray(prefs.getString("custom_themes", "[]"))
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                CustomTheme(o.getString("id"), o.getString("name"), o.getDouble("hue").toFloat(), o.getDouble("chroma").toFloat(), o.getDouble("accent").toFloat())
            }
        }.getOrDefault(emptyList()),
        customThemeId = prefs.getString("custom_theme_id", null),
        linkPreviews = prefs.getBoolean("link_previews", true),
        trashDays = prefs.getInt("trash_days", 30),
        vaultLockSeconds = prefs.getInt("vault_lock_seconds", 30),
        secureApp = prefs.getBoolean("secure_app", false),
        appLock = prefs.getBoolean("app_lock", false),
        keepScreenOn = prefs.getBoolean("keep_screen_on", false),
        defaultChecklist = prefs.getBoolean("default_checklist", false),
        defaultColor = prefs.getString("default_color", "default") ?: "default",
    )

    fun update(transform: (Settings) -> Settings) {
        val s = transform(_settings.value)
        prefs.edit()
            .putString("theme", s.themeMode.name)
            .putBoolean("dynamic", false)
            .putString("palette", s.palette.name)
            .putBoolean("amoled", s.amoledDark)
            .putString("layout", s.layout.name)
            .putString("sort", s.sortOrder.name)
            .putString("swipe_right", s.swipeRight.name)
            .putString("swipe_left", s.swipeLeft.name)
            .putInt("preview_lines", s.showPreviewLines)
            .putBoolean("haptics", s.haptics)
            .putString("user_name", s.userName)
            .putFloat("text_scale", s.textScale)
            .putString("custom_themes", JSONArray().apply {
                s.customThemes.forEach {
                    put(JSONObject().put("id", it.id).put("name", it.name).put("hue", it.hue.toDouble())
                        .put("chroma", it.chroma.toDouble()).put("accent", it.accentShift.toDouble()))
                }
            }.toString())
            .putString("custom_theme_id", s.customThemeId)
            .putBoolean("link_previews", s.linkPreviews)
            .putInt("trash_days", s.trashDays)
            .putInt("vault_lock_seconds", s.vaultLockSeconds)
            .putBoolean("secure_app", s.secureApp)
            .putBoolean("app_lock", s.appLock)
            .putBoolean("keep_screen_on", s.keepScreenOn)
            .putBoolean("default_checklist", s.defaultChecklist)
            .putString("default_color", s.defaultColor)
            .apply()
        _settings.value = s
    }
}
