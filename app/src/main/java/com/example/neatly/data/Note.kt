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

/**
 * Adds an item after another, or after the last unfinished one. After a sub-item it's one too, and so it is after an
 * item that has some: as a normal item, it would take them over.
 */
fun List<ChecklistItem>.adding(item: ChecklistItem, afterId: String? = null): List<ChecklistItem> {
    val after = afterId ?: groups().lastOrNull { !it.root.checked }?.all?.last()?.id
    val at = indexOfFirst { it.id == after } + 1
    if (at == 0) return this + item
    val indent = if (afterId == null) 0 else maxOf(this[at - 1].indent, getOrNull(at)?.indent ?: 0)
    return take(at) + item.copy(indent = indent) + drop(at)
}

/** Takes items out. Sub-items left without their parent become normal items, rather than joining the one above. */
fun List<ChecklistItem>.without(gone: (ChecklistItem) -> Boolean): List<ChecklistItem> = groups().flatMap { g ->
    if (gone(g.root)) g.children.filterNot(gone).map { it.copy(indent = 0) } else g.all.filterNot(gone)
}

/**
 * Moves an unfinished item past the one shown next to it: up if [down] is false. An item with
 * sub-items takes them along and passes whole groups. Finished groups are shown further down, so
 * they're passed over and stay where they are. Unchanged if it can't go that way.
 */
fun List<ChecklistItem>.moved(id: String, down: Boolean): List<ChecklistItem> {
    val open = groups().filterNot { it.root.checked }
    val at = open.indexOfFirst { it.root.id == id }
    if (at >= 0) {
        val next = open.getOrNull(if (down) at + 1 else at - 1) ?: return this
        val block = open[at].all.toMutableList().also { it[0] = it[0].copy(indent = 0) }
        val ids = block.map { it.id }.toSet()
        val rest = filterNot { it.id in ids }.map { if (it.id == next.root.id) it.copy(indent = 0) else it }
        val to = if (down) rest.indexOfFirst { it.id == next.all.last().id } + 1 else rest.indexOfFirst { it.id == next.root.id }
        return rest.take(to) + block + rest.drop(to)
    }
    val shown = open.flatMap { it.all }
    val from = shown.indexOfFirst { it.id == id }
    // Nothing can be a sub-item above the first item.
    val before = (if (from < 0) null else shown.getOrNull(if (down) from + 1 else from - 2)) ?: return this
    val rest = filterNot { it.id == id }
    val to = rest.indexOfFirst { it.id == before.id } + 1
    return rest.take(to) + shown[from] + rest.drop(to)
}

private val DueInText = Regex("""\s*\(due (\d{4}-\d{2}-\d{2})\)$""")
private val MarkInText = Regex("""^(?:[-*•]\s+)?(?:(☑|\[[xX]])|(☐|\[ ]))\s*|^[-*•]\s+""")

/** The list as a note's text. Ticks, due dates and sub-items are written out, so [itemsFromText] can bring them back. */
fun List<ChecklistItem>.asText(): String {
    val written = filter { it.text.isNotBlank() }
    val ticks = written.any { it.checked }
    return written.joinToString("\n") { i ->
        val due = i.due?.let { " (due ${java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneOffset.UTC).toLocalDate()})" }.orEmpty()
        "    ".repeat(i.indent) + (if (!ticks) "" else if (i.checked) "☑ " else "☐ ") + i.text + due
    }
}

/** A note as a list: its text without the marks for bold, headings and so on, which items don't have. */
fun itemsFromNote(content: String): List<ChecklistItem> = itemsFromText(RichText.strip(content).replace(Regex("(?m)^▍ "), ""))

/** Plain text as a list, one item per line. */
fun itemsFromText(text: String): List<ChecklistItem> {
    val items = mutableListOf<ChecklistItem>()
    for (line in text.lines()) {
        val inner = line.trim()
        val mark = MarkInText.find(inner)
        val rest = inner.drop(mark?.value?.length ?: 0)
        val due = DueInText.find(rest)
        val day = due?.let { runCatching { java.time.LocalDate.parse(it.groupValues[1]) }.getOrNull() }
        val words = if (day == null) rest else rest.take(due.range.first)
        if (words.isBlank()) continue
        items += ChecklistItem(
            text = words.trim(),
            checked = mark?.groupValues?.get(1)?.isNotEmpty() == true,
            indent = if (items.isNotEmpty() && (line.startsWith("  ") || line.startsWith("\t"))) 1 else 0,
            due = day?.atStartOfDay(java.time.ZoneOffset.UTC)?.toInstant()?.toEpochMilli(),
        )
    }
    return items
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
    /** One of the note colours. Null until one is chosen, which isn't the same as choosing none: see spec/sync.md. */
    val color: String? = null,
    /** One of [LabelIcons]. Null until one is chosen. */
    val icon: String? = null,
)

/** The icons a label can have. The same on Windows; each app draws its own. One it doesn't know looks like the first. */
object LabelIcons {
    const val DEFAULT = "label"
    val all = listOf(
        DEFAULT, "star", "heart", "flag", "home", "work", "school", "book",
        "idea", "person", "people", "money", "shopping", "food", "coffee", "travel",
        "car", "calendar", "fitness", "health", "music", "film", "camera", "game",
        "code", "tools", "nature", "pet", "globe", "key",
    )
}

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
