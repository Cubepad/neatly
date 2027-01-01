package com.example.neatly.sync

import com.example.neatly.data.SyncId

data class LocalItem(val id: String, val text: String, val checked: Boolean = false, val indent: Int = 0, val due: Long? = null)

/** A note as an app stores and shows it, without any of the bookkeeping sync needs. */
data class LocalNote(
    val title: String = "",
    val text: String = "",
    val isChecklist: Boolean = false,
    val items: List<LocalItem> = emptyList(),
    val color: String = "default",
    val pinned: Boolean = false,
    val pinOrder: Long = 0,
    val archived: Boolean = false,
    val trashed: Boolean = false,
    val trashedAt: Long? = null,
    val reminderAt: Long? = null,
    val repeat: String = "none",
    val showLinkPreviews: Boolean = true,
    /** The syncIds of its labels, leaving out any this device doesn't have. */
    val labels: List<String> = emptyList(),
    /** The names of its photos, in order. */
    val photos: List<String> = emptyList(),
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    /** When it last changed here in any way. */
    val changedAt: Long = 0,
) {
    /** Everything but [changedAt], which is bookkeeping, and a pin's place while it isn't pinned. */
    fun sameAs(o: LocalNote): Boolean = plain() == o.plain()
    private fun plain() = copy(changedAt = 0, pinOrder = if (pinned) pinOrder else 0, trashedAt = trashedAt.takeIf { trashed }, labels = labels.distinct().sorted())
}

/**
 * Finds what changed in a note since it was last in step with its [SyncDoc], and stamps only that.
 * So nothing else in the app has to keep track of changes.
 */
object LocalChanges {
    private const val GAP = 1L shl 20
    private val photoName = Regex("((sk|cam)-)?[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

    /** Photo names become file names, so nothing else may get through. */
    fun isPhotoName(name: String) = photoName.matches(name)

    private fun photosIn(doc: SyncDoc) = doc.parts.names.filter { it.startsWith("photos/") && doc.parts.number(it) != null && isPhotoName(it.substringAfter('/')) }
        .sortedWith(compareBy({ doc.parts.number(it) }, { it })).map { it.substringAfter('/') }

    /** How the note looks to the app. */
    fun view(doc: SyncDoc, hasLabel: (String) -> Boolean): LocalNote {
        val c = doc.content!!
        val pin = doc.parts.map("pinned")!!
        val reminder = doc.parts.map("reminder")!!
        return LocalNote(
            title = c.title, text = c.text, isChecklist = c.isChecklist,
            // Another device may have changed the list while this became text. Its items stay in the doc, out of sight.
            items = if (!c.isChecklist) emptyList() else c.items.map { i ->
                c.allItems.getValue(i).let { LocalItem(i, it.text("text"), it.flag("checked"), if (it.number("indent")!! > 0) 1 else 0, it.number("due")) }
            },
            color = doc.parts.text("color"), pinned = pin["pinned"] as Boolean, pinOrder = pin["pinOrder"] as Long, archived = doc.parts.flag("archived"),
            trashed = doc.inTrash, trashedAt = if (doc.inTrash) doc.parts.map("trash")!!["at"] as Long else null,
            reminderAt = reminder["at"] as Long?, repeat = reminder["repeat"] as String,
            showLinkPreviews = "showLinkPreviews" !in doc.parts || doc.parts.flag("showLinkPreviews"),
            labels = doc.parts.names.filter { it.startsWith("labels/") && doc.parts.flag(it) }.map { it.substringAfter('/') }.filter(hasLabel),
            photos = photosIn(doc), createdAt = doc.createdAt ?: 0, updatedAt = doc.updatedAt, changedAt = doc.everything().latest ?: 0,
        )
    }

    /** Half of an emoji can't be written as UTF-8. */
    private fun clean(s: String): String {
        if (s.none { it.isSurrogate() }) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i++]
            if (c.isHighSurrogate() && i < s.length && s[i].isLowSurrogate()) out.append(c).append(s[i++])
            else out.append(if (c.isSurrogate()) '\uFFFD' else c)
        }
        return out.toString()
    }

    /**
     * The doc brought up to date with the note, or the same object if nothing changed. Pass null for a
     * note that has never synced. A note that was deleted and put back is stamped all over again.
     * [knowsLabel] says whether a label has ever reached this device, even if it's been deleted.
     */
    fun absorb(was: SyncDoc?, id: String, n: LocalNote, me: String, knowsLabel: (String) -> Boolean): SyncDoc {
        val fresh = was == null || was.gone
        val doc = was ?: SyncDoc(id, SyncDoc.NOTE)
        val stamp = Stamp(doc.nextTime(n.changedAt), me)
        val parts = doc.parts.copy()
        val c = doc.content?.copy() ?: Content()
        var changed = fresh
        fun Parts.put(name: String, value: Any?, force: Boolean = false) {
            if (!force && !fresh && name in this && this[name]!!.value == value) return
            this[name] = Part(stamp, value)
            changed = true
        }
        // Keeps any fields inside the value that this version doesn't know.
        fun Parts.with(name: String, vararg values: Pair<String, Any?>) = LinkedHashMap(map(name).orEmpty()).apply { putAll(values) }

        val known = if (fresh) doc.everything() else null
        val shown = if (fresh) emptyList() else c.items
        val stillText = !fresh && !n.isChecklist && !c.isChecklist
        c.parts.put("title", clean(n.title))
        c.parts.put("body", c.parts.with("body", "isChecklist" to n.isChecklist, "text" to clean(n.text)))

        // Items need ids of their own, which a hand-made backup may not have given them.
        val used = HashSet<String>()
        val items = (if (n.isChecklist) n.items else emptyList()).map { if (used.add(it.id) && it.id.isNotEmpty() && clean(it.id) == it.id) it else it.copy(id = SyncId.new()) }
        val ids = items.mapTo(HashSet()) { it.id }
        val wasShown = shown.toHashSet()
        val places = places(items.map { it.id to if (it.id in wasShown) c.allItems.getValue(it.id).number("pos") else null })
        for (i in items) {
            val x = c.allItems.getOrPut(i.id) { Parts() }
            val before = x.copy()
            x.put("text", clean(i.text)); x.put("checked", i.checked); x.put("due", i.due); x.put("pos", places.getValue(i.id))
            if (x.number("indent")?.let { (if (it > 0) 1 else 0) != i.indent } ?: true) x.put("indent", i.indent.toLong())
            // It came back: count its text as new too, or a tick would hide it again.
            if (i.id in c.removed && (!c.shows(i.id) || x != before)) x.put("text", clean(i.text), force = true)
        }
        val removed = if (stillText) emptyList() else (if (fresh) c.allItems.keys.toList() else shown).filter { it !in ids }
        if (removed.isNotEmpty()) changed = true
        if (changed) {
            known?.let(c.seen::add)
            c.seen.add(stamp)
        }
        removed.forEach { c.removed[it] = c.seen.copy() }

        parts.put("color", clean(n.color))
        parts.put("archived", n.archived)
        parts.put("locked", false)
        parts.put("showLinkPreviews", n.showLinkPreviews)
        val pin = parts.map("pinned")
        if (pin == null || n.pinned || pin["pinned"] == true) parts.put("pinned", parts.with("pinned", "pinned" to n.pinned, "pinOrder" to n.pinOrder))
        else parts.put("pinned", pin)
        parts.put("reminder", parts.with("reminder", "at" to n.reminderAt, "repeat" to clean(n.repeat)))
        n.labels.forEach { parts.put("labels/$it", true) }
        for (l in parts.names.filter { it.startsWith("labels/") }) {
            val label = l.substringAfter('/')
            // A label that hasn't arrived here isn't one that was taken off.
            if (label !in n.labels && (fresh || parts.flag(l) && knowsLabel(label))) parts.put(l, false)
        }
        val had = photosIn(doc)
        val photos = n.photos.filter(::isPhotoName).distinct()
        places(photos.map { it to if (it in had) parts.number("photos/$it") else null }).forEach { (name, pos) -> parts.put("photos/$name", pos) }
        (had - photos.toSet()).forEach { parts.put("photos/$it", null) }
        val trashedAt = n.trashedAt ?: n.updatedAt
        val inTrash = parts.map("trash")?.let { c.seen.within(SyncDoc.readSeen(it["seen"])) } ?: false
        if (n.trashed != inTrash || n.trashed && parts.map("trash")!!["at"] != trashedAt || "trash" !in parts || fresh)
            parts.put("trash", if (n.trashed) linkedMapOf("at" to trashedAt, "seen" to SyncDoc.writeSeen(c.seen)) else null)
        if (fresh) parts.names.toList().forEach { parts.put(it, parts[it]!!.value, force = true) }

        if (!changed) return was!!
        return doc.with(parts = parts, content = c, createdAt = doc.createdAt ?: n.createdAt, updatedAt = maxOf(doc.updatedAt, n.updatedAt))
    }

    /** The same for a label. */
    fun absorbLabel(was: SyncDoc?, label: StoredLabel, me: String): SyncDoc {
        // A colour or icon never chosen here isn't a change: another device may have chosen one.
        val now = listOf("name" to clean(label.name), "color" to label.color?.let(::clean), "icon" to label.icon?.let(::clean)).filter { it.second != null }
        val changed = now.filter { (k, v) -> was?.parts?.get(k)?.value != v }
        if (was != null && !was.gone && changed.isEmpty()) return was
        val doc = was ?: SyncDoc(label.syncId, SyncDoc.LABEL)
        val stamp = Stamp(doc.nextTime(label.changedAt), me)
        val parts = doc.parts.copy()
        if (was != null && was.gone) parts.names.toList().forEach { parts[it] = parts[it]!!.copy(stamp = stamp) }
        for ((k, v) in changed) parts[k] = Part(stamp, v)
        return doc.with(parts = parts, createdAt = doc.createdAt ?: label.createdAt)
    }

    /** The doc once its note or label has been deleted for good here. */
    fun delete(was: SyncDoc?, id: String, kind: String, at: Long, me: String): SyncDoc = when {
        was == null -> SyncDoc(id, kind, deleted = Seen(mapOf(me to at)), deletedAt = at)
        was.gone -> was
        else -> was.with(deleted = was.everything(), deletedAt = maxOf(at, was.deletedAt ?: 0))
    }

    /**
     * A place for every item, moving as few as possible: the longest run already in order keeps its
     * places, and the rest go between. Only if there's no room does everything get a new place.
     */
    internal fun places(items: List<Pair<String, Long?>>): Map<String, Long> {
        // Longest increasing run by (pos, id).
        val tails = ArrayList<Int>()
        val before = IntArray(items.size)
        val order = compareBy<Pair<String, Long?>>({ it.second }, { it.first })
        for (i in items.indices) {
            if (items[i].second == null) continue
            var lo = 0
            var hi = tails.size
            while (lo < hi) { val mid = (lo + hi) / 2; if (order.compare(items[tails[mid]], items[i]) < 0) lo = mid + 1 else hi = mid }
            before[i] = if (lo > 0) tails[lo - 1] else -1
            if (lo == tails.size) tails += i else tails[lo] = i
        }
        val kept = HashSet<Int>()
        var k = tails.lastOrNull() ?: -1
        while (k >= 0) { kept += k; k = before[k] }

        val places = LinkedHashMap<String, Long>()
        var i = 0
        while (i < items.size) {
            if (i in kept) { places[items[i].first] = items[i].second!!; i++; continue }
            var end = i
            while (end < items.size && end !in kept) end++
            val count = (end - i).toLong()
            val low = if (i > 0) places.getValue(items[i - 1].first) else null
            val high = if (end < items.size) items[end].second else null
            val step = if (low != null && high != null) (high - low) / (count + 1) else GAP
            if (step < 1) return items.withIndex().associate { (n, x) -> x.first to (n + 1) * GAP }
            val from = low ?: ((high ?: (GAP * (count + 1))) - step * (count + 1))
            for (n in 1..count) places[items[i++].first] = from + step * n
        }
        return places
    }
}
