package com.example.neatly.sync

import com.example.neatly.data.SyncId
import java.io.IOException

/** When something changed, and on which device. The higher one wins. */
data class Stamp(val time: Long, val device: String) : Comparable<Stamp> {
    override fun compareTo(other: Stamp) = if (time != other.time) time.compareTo(other.time) else device.compareTo(other.device)
}

/** How much something includes: for each device, the time of its latest change in there. */
class Seen(from: Map<String, Long> = emptyMap()) {
    private val times = java.util.TreeMap(from)
    val devices: Set<String> get() = times.keys
    val entries: Set<Map.Entry<String, Long>> get() = times.entries
    val latest: Long? get() = times.values.maxOrNull()
    val isEmpty get() = times.isEmpty()

    fun covers(s: Stamp) = (times[s.device] ?: Long.MIN_VALUE) >= s.time
    fun within(o: Seen) = times.all { (d, t) -> o.covers(Stamp(t, d)) }
    fun add(s: Stamp) = apply { if (!covers(s)) times[s.device] = s.time }
    fun add(o: Seen) = apply { o.times.forEach { (d, t) -> add(Stamp(t, d)) } }
    fun copy() = Seen(times)
    override fun equals(other: Any?) = other is Seen && times == other.times
    override fun hashCode() = times.hashCode()
    override fun toString() = times.toString()
}

fun join(a: Seen, b: Seen) = a.copy().add(b)

/** One separately stamped value. Never change [value]; make a new part. */
data class Part(val stamp: Stamp, val value: Any?) {
    companion object {
        /** The newer of the two. Equal stamps should mean equal values; if not, every device must still pick the same. */
        fun newest(a: Part, b: Part): Part {
            val c = a.stamp.compareTo(b.stamp)
            return if (c > 0 || c == 0 && plain(a.value) >= plain(b.value)) a else b
        }

        /** A value as text, the same on Windows. Only for choosing between two, so nothing needs escaping. */
        private fun plain(v: Any?): String = when (v) {
            is Map<*, *> -> v.entries.sortedBy { it.key as String }.joinToString(",", "{", "}") { "${it.key}:${plain(it.value)}" }
            is List<*> -> v.joinToString(",", "[", "]", transform = ::plain)
            is Json.Number -> v.text
            else -> v.toString()
        }
    }
}

/** Parts by name, in order. */
class Parts(from: Map<String, Part> = emptyMap()) {
    private val parts = java.util.TreeMap(from)
    val names: Set<String> get() = parts.keys
    val entries: Set<Map.Entry<String, Part>> get() = parts.entries
    val all: Collection<Part> get() = parts.values
    val isEmpty get() = parts.isEmpty()
    operator fun get(name: String): Part? = parts[name]
    operator fun set(name: String, part: Part) { parts[name] = part }
    operator fun contains(name: String) = name in parts
    fun copy() = Parts(parts)
    fun text(name: String) = parts.getValue(name).value as String
    fun flag(name: String) = parts[name]?.value == true
    fun number(name: String) = parts[name]?.value as? Long
    @Suppress("UNCHECKED_CAST") fun map(name: String) = parts[name]?.value as? Map<String, Any?>
    override fun equals(other: Any?) = other is Parts && parts == other.parts
    override fun hashCode() = parts.hashCode()
}

fun join(a: Parts, b: Parts) = a.copy().also { all -> b.entries.forEach { (k, p) -> all[k] = all[k]?.let { Part.newest(it, p) } ?: p } }

/** A note's title, text and checklist. */
class Content(
    val parts: Parts = Parts(),
    /** Every item, including removed ones, which stay hidden until every device has the removal. */
    val allItems: java.util.TreeMap<String, Parts> = java.util.TreeMap(),
    val removed: java.util.TreeMap<String, Seen> = java.util.TreeMap(),
    val seen: Seen = Seen(),
) {
    val title get() = parts.text("title")
    val isChecklist get() = parts.map("body")!!["isChecklist"] as Boolean
    val text get() = parts.map("body")!!["text"] as String

    fun copy() = Content(
        parts.copy(), allItems.mapValuesTo(java.util.TreeMap()) { it.value.copy() },
        removed.mapValuesTo(java.util.TreeMap()) { it.value.copy() }, seen.copy(),
    )

    /** Whether an item shows. New text, or an untick, that the removal didn't know about brings it back. */
    fun shows(id: String): Boolean {
        val x = allItems[id] ?: return false
        val gone = removed[id] ?: return true
        return !gone.covers(x["text"]!!.stamp) || (!x.flag("checked") && !gone.covers(x["checked"]!!.stamp))
    }

    /** The items that show, in order. */
    val items: List<String> get() = allItems.keys.filter(::shows).sortedWith(compareBy({ allItems.getValue(it).number("pos") }, { it }))

    /** The text on screen, with the newest stamp of each. */
    fun shown(): Map<String, Stamp> {
        val all = HashMap<String, Stamp>()
        fun add(text: String, s: Stamp) { if (text.isNotBlank() && all[text].let { it == null || s > it }) all[text] = s }
        add(title, parts["title"]!!.stamp)
        if (isChecklist) items.forEach { i -> allItems.getValue(i).let { add(it.text("text"), it["text"]!!.stamp) } }
        else add(text, parts["body"]!!.stamp)
        return all
    }

    companion object {
        fun join(a: Content, b: Content): Content {
            val all = Content(join(a.parts, b.parts), seen = join(a.seen, b.seen))
            for (id in a.allItems.keys + b.allItems.keys) {
                val x = a.allItems[id]
                val y = b.allItems[id]
                val one = x ?: y!!
                if (x != null && y != null) all.allItems[id] = join(x, y)
                // Otherwise it was removed there and cleared.
                else if (!one.all.all { (if (x != null) b else a).seen.covers(it.stamp) }) all.allItems[id] = one
                else continue
                val gone = join(a.removed[id] ?: Seen(), b.removed[id] ?: Seen())
                if (!gone.isEmpty) all.removed[id] = gone
            }
            return all
        }
    }
}

/** Not a file Neatly wrote, or not all of it. */
class BadFileException(what: String, cause: Throwable? = null) : IOException(what, cause)

/** The file was written by a newer version of Neatly, or uses something this version can't sync yet. */
class NewerFormatException : Exception("Update Neatly to sync this note")

/**
 * One note or label as it is in the sync folder, with everything needed to merge it. See spec/sync.md;
 * Windows has the same in SyncDoc.cs, and fixtures/sync-merges.json checks that both do the same.
 */
class SyncDoc(
    val id: String,
    val kind: String,
    /** Everything outside the contents: colour, pin, labels ("labels/<id>"), a label's name, and fields this version doesn't know. */
    val parts: Parts = Parts(),
    val deleted: Seen = Seen(),
    val createdAt: Long? = null,
    val deletedAt: Long? = null,
    val updatedAt: Long = 0,
    /** Null for labels, and for a deleted note once it's cleared. */
    val content: Content? = null,
) {
    /** Only a record that this was deleted, with nothing left of it. */
    val isRecord get() = parts.isEmpty && content == null

    /** Deleted for good, with nothing here that the deletion didn't know about. */
    val gone get() = changes().within(deleted)

    fun with(
        parts: Parts = this.parts, deleted: Seen = this.deleted, createdAt: Long? = this.createdAt, deletedAt: Long? = this.deletedAt,
        updatedAt: Long = this.updatedAt, content: Content? = this.content,
    ) = SyncDoc(id, kind, parts, deleted, createdAt, deletedAt, updatedAt, content)

    fun changes(): Seen {
        val all = Seen()
        parts.all.forEach { all.add(it.stamp) }
        content?.let { c ->
            all.add(c.seen)
            c.parts.all.forEach { all.add(it.stamp) }
            c.allItems.values.forEach { i -> i.all.forEach { all.add(it.stamp) } }
        }
        return all
    }

    fun everything() = changes().add(deleted)

    /** The time for a change made here at [at]. It's always later than what it was based on, even if a clock is wrong. */
    fun nextTime(at: Long) = maxOf(at, (everything().latest ?: -1) + 1)

    /** In the trash, unless someone edited the note without knowing it was. */
    val inTrash: Boolean get() = parts.map("trash")?.let { t -> content != null && content.seen.within(readSeen(t["seen"])) } ?: false

    /**
     * Lets go of what's been removed, once every other device's file includes the removal and everything
     * it removes. Pass null for a device whose file is missing or can't be read: then nothing is cleared.
     */
    fun clear(others: List<SyncDoc?>): SyncDoc {
        if (isRecord || others.any { it == null }) return this
        if (gone) {
            val changes = changes()
            if (!others.all { it!!.gone && changes.within(it.deleted) }) return this
            return SyncDoc(id, kind, deleted = deleted, deletedAt = deletedAt ?: deleted.latest ?: 0)
        }
        if (content == null || others.any { it!!.content == null }) return this
        val done = content.removed.filter { (id, gone) ->
            !content.shows(id) && others.all { o -> gone.within(o!!.content!!.seen) && content.allItems.getValue(id).all.all { o.content.seen.covers(it.stamp) } }
        }.keys.toList()
        if (done.isEmpty()) return this
        return with(content = content.copy().apply { done.forEach { removed.remove(it); allItems.remove(it) } })
    }

    /** Whether [clear] might have something to do. */
    val hasLeftovers get() = !isRecord && (gone || content != null && content.removed.keys.any { !content.shows(it) })

    // ---- Writing -----------------------------------------------------------------------------

    /** The same doc always gives the same JSON, on both apps, so it can be compared. */
    fun toJson(): Map<String, Any?> {
        val trash = parts.map("trash")?.let { readSeen(it["seen"]) }
        val named = everything()
        trash?.let(named::add)
        content?.removed?.values?.forEach(named::add)
        val devices = named.devices.toList()
        val index = devices.withIndex().associate { it.value to it.index.toLong() }
        fun seenOut(s: Seen) = s.entries.associate { (d, t) -> index.getValue(d).toString() to t }
        fun stampOut(s: Stamp) = listOf(s.time, index.getValue(s.device))
        fun stampsOut(p: Parts): Map<String, Any?> {
            // The commonest stamp goes in once, under "".
            val usual = p.all.groupingBy { it.stamp }.eachCount().entries.maxWith(compareBy({ it.value }, { it.key })).key
            return linkedMapOf<String, Any?>("" to stampOut(usual)).apply { p.entries.forEach { (k, x) -> if (x.stamp != usual) put(k, stampOut(x.stamp)) } }
        }

        val json = linkedMapOf<String, Any?>("format" to 1L, "syncId" to id, "devices" to devices)
        if (isRecord) return json.apply { put("kind", kind); put("deletedAt", deletedAt ?: 0L); put("deleted", seenOut(deleted)) }
        json["createdAt"] = createdAt ?: 0L
        deletedAt?.let { json["deletedAt"] = it }
        parts.entries.forEach { (k, p) -> if (k != "pinned" && k != "trash" && '/' !in k) json[k] = p.value }
        if (kind == NOTE) {
            json["updatedAt"] = updatedAt
            json.putAll(parts.map("pinned")!!)
            json["trash"] = trash?.let { linkedMapOf("at" to parts.map("trash")!!["at"], "seen" to seenOut(it)) }
            for (map in listOf("labels", "photos")) json[map] = parts.entries.filter { it.key.startsWith("$map/") }.associate { it.key.substringAfter('/') to it.value.value }
        }
        json["stamps"] = stampsOut(parts)
        json["deleted"] = seenOut(deleted)
        if (content == null) return json
        val c = linkedMapOf<String, Any?>("seen" to seenOut(content.seen))
        content.parts.entries.forEach { (k, p) -> c[k] = p.value }
        c["items"] = content.allItems.entries.sortedWith(compareBy({ it.value.number("pos") }, { it.key })).map { (id, x) ->
            linkedMapOf<String, Any?>("id" to id).apply { x.entries.forEach { (k, p) -> put(k, p.value) }; put("stamps", stampsOut(x)) }
        }
        c["removed"] = content.removed.entries.associate { it.key to seenOut(it.value) }
        c["stamps"] = stampsOut(content.parts)
        json["contents"] = listOf(c)
        return json
    }

    companion object {
        const val NOTE = "note"
        const val LABEL = "label"
        private const val MAX_TIME = 1L shl 53
        private val notParts = setOf("format", "syncId", "devices", "createdAt", "updatedAt", "deletedAt", "kind", "labels", "photos", "pinOrder", "stamps", "deleted", "contents")

        /**
         * Both versions as one. The order doesn't matter. [lost] gets any version with text that the result
         * doesn't show and the other side never saw, to keep in Version history.
         */
        fun merge(a: SyncDoc, b: SyncDoc, lost: MutableList<Content>? = null): SyncDoc {
            require(a.id == b.id && a.kind == b.kind) { "Not the same note" }
            fun <T : Any> either(x: T?, y: T?, both: (T, T) -> T) = if (x != null && y != null) both(x, y) else x ?: y
            val all = SyncDoc(
                a.id, a.kind, join(a.parts, b.parts), join(a.deleted, b.deleted), either(a.createdAt, b.createdAt, ::minOf), either(a.deletedAt, b.deletedAt, ::maxOf),
                maxOf(a.updatedAt, b.updatedAt), either(a.content, b.content, Content::join),
            )
            if (lost != null && a.content != null && b.content != null) {
                val shown = all.content!!.shown()
                for ((side, other) in listOf(a.content to b.content, b.content to a.content))
                    if (side.shown().any { (t, s) -> t !in shown && !other.seen.covers(s) }) lost += side
            }
            return all
        }

        // ---- Reading -------------------------------------------------------------------------

        private fun bad(what: String): Nothing = throw BadFileException("Not a valid sync file: $what")
        private inline fun <reified T> Any?.need(what: String): T = this as? T ?: bad(what)
        @Suppress("UNCHECKED_CAST") private fun Any?.obj(what: String) = this as? Map<String, Any?> ?: bad(what)
        private fun Any?.time() = need<Long>("time").also { if (it !in 0..MAX_TIME) bad("time") }

        /** A "seen" that names devices in full, as [SyncDoc] keeps them. */
        internal fun readSeen(v: Any?) = Seen(v.obj("seen").mapValues { it.value.time() })
        internal fun writeSeen(s: Seen): Map<String, Any?> = s.entries.associate { it.key to it.value }

        /** Reads a file's JSON. Files are untrusted even once they open, so everything is checked. */
        fun parse(json: Any?, kind: String, id: String, record: Boolean): SyncDoc {
            val o = json.obj("file")
            if (o["format"].need<Long>("format") > 1) throw NewerFormatException()
            if (o["syncId"].need<String>("syncId") != id) bad("syncId")
            val devices = o["devices"].need<List<*>>("devices").map { SyncId.clean(it.need<String>("device")).ifEmpty { bad("device") } }
            fun device(n: Long) = devices.getOrNull(n.coerceIn(-1, Int.MAX_VALUE.toLong()).toInt()) ?: bad("device")
            fun seenIn(v: Any?) = Seen(v.obj("seen").entries.associate { (n, t) -> device(n.toLongOrNull() ?: -1) to t.time() })
            fun stampIn(v: Any?): Stamp = (v as? List<*>)?.takeIf { it.size == 2 }?.let { Stamp(it[0].time(), device(it[1].need("device"))) } ?: bad("stamp")
            fun partsIn(values: Map<String, Any?>, stamps: Any?): Parts {
                val s = stamps.obj("stamps")
                return Parts(values.mapValues { (k, v) -> Part(stampIn(s[k] ?: s[""]), v) })
            }

            val deleted = seenIn(o["deleted"])
            if (record) {
                if (o["kind"].need<String>("kind") != kind) bad("kind")
                return SyncDoc(id, kind, deleted = deleted, deletedAt = o["deletedAt"].time())
            }
            val createdAt = o["createdAt"].time()
            val deletedAt = o["deletedAt"]?.time()
            val parts = LinkedHashMap(o.filterKeys { it !in notParts })
            parts.keys.firstOrNull { '/' in it }?.let(::bad)
            if (kind == LABEL) {
                if (o["name"].need<String>("name").isBlank()) bad("name")
                return SyncDoc(id, kind, partsIn(parts, o["stamps"]), deleted, createdAt, deletedAt)
            }

            for ((l, v) in o["labels"].obj("labels")) parts["labels/${SyncId.clean(l).ifEmpty { bad("label") }}"] = v.need<Boolean>("label")
            for ((p, v) in o["photos"].obj("photos")) parts["photos/$p"] = v?.need<Long>("photo")
            parts["pinned"] = linkedMapOf("pinned" to o["pinned"].need<Boolean>("pinned"), "pinOrder" to o["pinOrder"].need<Long>("pinOrder"))
            o["color"].need<String>("color"); o["archived"].need<Boolean>("archived")
            o["reminder"].obj("reminder").let { it["repeat"].need<String>("repeat"); it["at"]?.time() }
            if ("trash" !in o) bad("trash")
            o["trash"]?.let { t -> parts["trash"] = linkedMapOf("at" to t.obj("trash")["at"].time(), "seen" to writeSeen(seenIn(t.obj("trash")["seen"]))) }
            val stamped = partsIn(parts, o["stamps"])

            // Locked notes come in part 4. Until then, leave them alone.
            val entry = (o["contents"] as? List<*>)?.singleOrNull()
            if (o["locked"].need("locked") || entry == null || entry.obj("contents")["sealed"] != null) throw NewerFormatException()
            val c = entry.obj("contents")
            c["title"].need<String>("title")
            c["body"].obj("body").let { it["isChecklist"].need<Boolean>("isChecklist"); it["text"].need<String>("text") }
            val content = Content(partsIn(c - setOf("seen", "items", "removed", "stamps"), c["stamps"]), seen = seenIn(c["seen"]))
            for (n in c["items"].need<List<*>>("items")) {
                val i = n.obj("item")
                i["text"].need<String>("text"); i["checked"].need<Boolean>("checked"); i["indent"].need<Long>("indent"); i["due"]?.need<Long>("due")
                if (i["pos"].need<Long>("pos") / 2 !in -MAX_TIME..MAX_TIME) bad("pos")
                if (content.allItems.put(i["id"].need("id"), partsIn(i - setOf("id", "stamps"), i["stamps"])) != null) bad("item id")
            }
            for ((i, s) in c["removed"].obj("removed")) seenIn(s).let { if (i in content.allItems) content.removed[i] = it }
            return SyncDoc(id, kind, stamped, deleted, createdAt, deletedAt, o["updatedAt"].time(), content)
        }
    }
}
