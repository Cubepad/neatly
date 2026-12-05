package com.example.neatly.data

import android.content.Context
import com.example.neatly.security.Crypto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A note saved as a starting point for new ones. */
data class UserTemplate(val id: String, val name: String, val note: Note) {
    /** A fresh copy to start a new note from: new item ids, no reminder, not pinned. */
    fun build(): Note = note.copy(
        id = 0,
        items = note.items.map { it.copy(id = UUID.randomUUID().toString(), checked = false) },
        isPinned = false, isArchived = false, isTrashed = false, reminderAt = null, images = emptyList(),
        createdAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis(),
    )
}

/**
 * Your own templates ("Save as template" in a note's menu). Stored encrypted like everything else,
 * since a template can hold personal text.
 */
object UserTemplates {
    private const val PREFS = "neatly_templates"
    private const val KEY = "templates"
    private val AAD = "neatly-templates-v1".toByteArray()
    private const val MAX = 40

    private val _all = MutableStateFlow<List<UserTemplate>?>(null)
    val all: StateFlow<List<UserTemplate>?> = _all.asStateFlow()

    private val converters = Converters()

    fun load(context: Context) {
        if (_all.value != null) return
        _all.value = runCatching { read(context) }.getOrDefault(emptyList())
    }

    private fun read(context: Context): List<UserTemplate> {
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
        val json = String(Crypto.decrypt(Crypto.appKey(Crypto.FILE_ALIAS), Crypto.unb64(stored), AAD), Charsets.UTF_8)
        val arr = JSONArray(json)
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            UserTemplate(
                id = o.getString("id"),
                name = o.optString("name").take(80),
                note = Note(
                    title = o.optString("title").take(500),
                    content = o.optString("content").take(50_000),
                    isChecklist = o.optBoolean("isChecklist"),
                    items = converters.jsonToItems(o.optJSONArray("items")?.toString() ?: "[]").take(500),
                    colorKey = o.optString("color", NoteColorKeys.DEFAULT),
                    labelIds = converters.stringToIds(o.optString("labels")),
                ),
            )
        }
    }

    private fun write(context: Context, list: List<UserTemplate>) {
        val arr = JSONArray()
        list.forEach { t ->
            arr.put(
                JSONObject()
                    .put("id", t.id).put("name", t.name)
                    .put("title", t.note.title).put("content", t.note.content)
                    .put("isChecklist", t.note.isChecklist)
                    .put("items", JSONArray(converters.itemsToJson(t.note.items)))
                    .put("color", t.note.colorKey)
                    .put("labels", converters.idsToString(t.note.labelIds))
            )
        }
        val sealed = Crypto.encrypt(Crypto.appKey(Crypto.FILE_ALIAS), arr.toString().toByteArray(Charsets.UTF_8), AAD)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, Crypto.b64(sealed)).apply()
        _all.value = list
    }

    fun add(context: Context, name: String, note: Note): UserTemplate {
        load(context)
        val t = UserTemplate(UUID.randomUUID().toString(), name.trim().take(80).ifBlank { "My template" }, note.copy(id = 0, sealed = null, isLocked = false))
        write(context, (listOf(t) + _all.value.orEmpty()).take(MAX))
        return t
    }

    fun remove(context: Context, id: String) {
        load(context)
        write(context, _all.value.orEmpty().filterNot { it.id == id })
    }

    fun restore(context: Context, t: UserTemplate, index: Int) {
        val list = _all.value.orEmpty().toMutableList()
        list.add(index.coerceIn(0, list.size), t)
        write(context, list)
    }
}
