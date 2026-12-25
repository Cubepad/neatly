package com.example.neatly.data

import androidx.compose.runtime.Immutable
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

@Immutable
data class ChecklistItem(
    val id: String = UUID.randomUUID().toString(),
    val text: String = "",
    val checked: Boolean = false,
    /** 0 = a normal item, 1 = a sub-item of the item above it. */
    val indent: Int = 0,
    /** Optional due date: midnight UTC of the chosen day (as the date picker gives it). */
    val due: Long? = null,
)

/** A top-level item plus the sub-items under it. */
data class ChecklistGroup(val root: ChecklistItem, val children: List<ChecklistItem>) {
    val all get() = listOf(root) + children
}

/** Ticks / unticks an item. Ticking a parent ticks its sub-items too; unticking leaves them. */
fun List<ChecklistItem>.toggled(id: String): List<ChecklistItem> {
    val target = firstOrNull { it.id == id } ?: return this
    val nowChecked = !target.checked
    val children = if (nowChecked) groups().firstOrNull { it.root.id == id }?.children?.map { it.id }?.toSet().orEmpty() else emptySet()
    return map {
        when {
            it.id == id -> it.copy(checked = nowChecked)
            it.id in children -> it.copy(checked = true)
            else -> it
        }
    }
}

/** Splits items into groups. A sub-item at the very top has no parent, so it acts as one. */
fun List<ChecklistItem>.groups(): List<ChecklistGroup> {
    val out = mutableListOf<ChecklistGroup>()
    var root: ChecklistItem? = null
    val kids = mutableListOf<ChecklistItem>()
    for (item in this) {
        if (item.indent == 0 || root == null) {
            root?.let { out += ChecklistGroup(it, kids.toList()) }
            root = item; kids.clear()
        } else kids += item
    }
    root?.let { out += ChecklistGroup(it, kids.toList()) }
    return out
}

@Immutable
@Entity(tableName = "notes", indices = [Index("syncId", unique = true)])
data class Note(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String = "",
    val content: String = "",
    val isChecklist: Boolean = false,
    val items: List<ChecklistItem> = emptyList(),
    val colorKey: String = NoteColorKeys.DEFAULT,
    val labelIds: List<Long> = emptyList(),
    val isPinned: Boolean = false,
    val isArchived: Boolean = false,
    val isTrashed: Boolean = false,
    val trashedAt: Long? = null,
    val reminderAt: Long? = null,
    @ColumnInfo(defaultValue = "none") val reminderRepeat: String = ReminderRepeat.None.key,
    /** File names of attached images, stored in the app's private images folder. */
    @ColumnInfo(defaultValue = "") val images: List<String> = emptyList(),
    /** Lets you hide link preview cards in a particular note. */
    @ColumnInfo(defaultValue = "1") val showLinkPreviews: Boolean = true,
    /** Locked notes live in the biometric vault. */
    @ColumnInfo(defaultValue = "0") val isLocked: Boolean = false,
    /** For locked notes: the encrypted title/content/items. Null while the note is open in memory. */
    val sealed: String? = null,
    /** Position among pinned notes: higher comes first. Set when pinning or reordering. */
    @ColumnInfo(defaultValue = "0") val pinOrder: Long = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /** The same on every device (see [SyncId]). Set by the dao; empty until the note is saved. */
    @ColumnInfo(defaultValue = "") val syncId: String = "",
    /** Last change of any kind. Set by the dao. */
    @ColumnInfo(defaultValue = "0") val changedAt: Long = 0,
) {
    val isBlank: Boolean
        get() = sealed == null && title.isBlank() && content.isBlank() && items.none { it.text.isNotBlank() } && images.isEmpty()

    /** A locked note whose contents couldn't be decrypted (vault is locked). */
    val isSealedShut: Boolean get() = isLocked && sealed != null

    val repeat: ReminderRepeat get() = ReminderRepeat.from(reminderRepeat)

    /** Plain text representation, used for sharing, copying and search. */
    fun asPlainText(): String = buildString {
        if (title.isNotBlank()) appendLine(title.trim())
        if (isChecklist) {
            if (title.isNotBlank()) appendLine()
            items.filter { it.text.isNotBlank() }.forEach {
                appendLine("    ".repeat(it.indent) + (if (it.checked) "☑ " else "☐ ") + it.text)
            }
        } else if (content.isNotBlank()) {
            if (title.isNotBlank()) appendLine()
            append(RichText.strip(content.trim()))
        }
    }.trim()

    val wordCount: Int
        get() {
            val text = if (isChecklist) items.joinToString(" ") { it.text } else content
            return (title + " " + text).split(Regex("\\s+")).count { it.isNotBlank() }
        }
}

enum class ReminderRepeat(val key: String, val label: String) {
    None("none", "Doesn't repeat"),
    Daily("daily", "Every day"),
    Weekdays("weekdays", "Every weekday"),
    Weekly("weekly", "Every week"),
    Monthly("monthly", "Every month"),
    ;

    /** The next time after [from] (and after now) this reminder should fire, or null. */
    fun next(from: Long, now: Long = System.currentTimeMillis()): Long? {
        if (this == None) return null
        val c = java.util.Calendar.getInstance().apply { timeInMillis = from }
        do {
            when (this) {
                Daily -> c.add(java.util.Calendar.DAY_OF_YEAR, 1)
                Weekdays -> do { c.add(java.util.Calendar.DAY_OF_YEAR, 1) } while (
                    c.get(java.util.Calendar.DAY_OF_WEEK) == java.util.Calendar.SATURDAY ||
                        c.get(java.util.Calendar.DAY_OF_WEEK) == java.util.Calendar.SUNDAY
                )
                Weekly -> c.add(java.util.Calendar.WEEK_OF_YEAR, 1)
                Monthly -> c.add(java.util.Calendar.MONTH, 1)
                None -> Unit
            }
        } while (c.timeInMillis <= now)
        return c.timeInMillis
    }

    companion object {
        fun from(key: String) = entries.firstOrNull { it.key == key } ?: None
    }
}

object NoteColorKeys {
    const val DEFAULT = "default"
}

@Immutable
@Entity(tableName = "labels", indices = [Index("syncId", unique = true)])
data class Label(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long = System.currentTimeMillis(),
    /** The same on every device (see [SyncId]). Set by the dao; empty until the label is saved. */
    @ColumnInfo(defaultValue = "") val syncId: String = "",
    /** Last change of any kind. Set by the dao. */
    @ColumnInfo(defaultValue = "0") val changedAt: Long = 0,
)

class Converters {
    @TypeConverter
    fun itemsToJson(items: List<ChecklistItem>): String = JSONArray().apply {
        items.forEach {
            put(JSONObject().put("id", it.id).put("text", it.text).put("checked", it.checked).apply {
                if (it.indent > 0) put("indent", it.indent)
                it.due?.let { d -> put("due", d) }
            })
        }
    }.toString()

    @TypeConverter
    fun jsonToItems(json: String): List<ChecklistItem> = runCatching {
        val array = JSONArray(json)
        List(array.length()) { i ->
            val o = array.getJSONObject(i)
            ChecklistItem(
                o.optString("id"), o.optString("text"), o.optBoolean("checked"),
                indent = o.optInt("indent", 0).coerceIn(0, 1),
                due = if (o.has("due") && !o.isNull("due")) o.optLong("due") else null,
            )
        }
    }.getOrDefault(emptyList())

    @TypeConverter
    fun imagesToString(images: List<String>): String = images.joinToString("|")

    @TypeConverter
    fun stringToImages(value: String): List<String> = value.split("|").filter { it.isNotBlank() }

    @TypeConverter
    fun idsToString(ids: List<Long>): String = ids.joinToString(",")

    @TypeConverter
    fun stringToIds(value: String): List<Long> =
        value.split(",").mapNotNull { it.trim().toLongOrNull() }
}
