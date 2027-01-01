package com.example.neatly

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.example.neatly.data.ChecklistItem
import com.example.neatly.data.LabelIcons
import com.example.neatly.data.Note
import com.example.neatly.data.RichText
import com.example.neatly.sync.Json
import com.example.neatly.ui.NoteType
import com.example.neatly.ui.SearchFilters
import com.example.neatly.ui.SearchScope
import com.example.neatly.ui.editor.findMatches
import com.example.neatly.ui.findNotes
import com.example.neatly.ui.home.Templates
import com.example.neatly.ui.mergeNotes
import com.example.neatly.ui.theme.NoteColors
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records how this app finds, links, merges and starts notes in fixtures/finding.json, which the Windows
 * tests must match. Run with NEATLY_UPDATE_FIXTURES=1 after changing any of it on purpose.
 */
class FindingTest {
    private fun v(v: TextFieldValue) = listOf(v.text, v.selection.start.toLong(), v.selection.end.toLong())

    private fun links() = listOf(
        "", "plain", "[[", "[[Sho", "see [[Shopping list]] now", "[[a]] [[b", "[[a\nb", "[[]]", "[[x]", "[[a [b", "\n[[q", "[[ Spaces ]] and [[Spaces]]",
        "[[" + "long ".repeat(13), "[[one]] [[two]]", "a [[b [[c]]", "[[日本", "[[**bold**]]", "[[a]]]",
    ).map { t ->
        mapOf(
            "text" to t, "links" to RichText.noteLinks(t),
            "at" to (0..t.length).map { p ->
                val value = TextFieldValue(t, TextRange(p))
                listOf(
                    RichText.linkQueryAt(value)?.let { listOf(it.first.toLong(), it.second) },
                    RichText.linkTitleAt(value)?.let { listOf(it.first.first.toLong(), it.first.last + 1L, it.second) },
                    v(RichText.completeLink(value, "Done")),
                )
            },
            "start" to listOf(0 to 0, 0 to t.length, t.length / 3 to 2 * t.length / 3).distinct().map { (a, b) -> listOf(a.toLong(), b.toLong(), v(RichText.startLink(TextFieldValue(t, TextRange(a, b))))) },
        )
    }

    private fun matches() = listOf("aaaa" to "aa", "Oat OAT oat" to "oat", "x" to "", "" to "x", "a.b*c" to ".b*", "é É" to "é", "one\ntwo" to "e\nt", "a".repeat(2000) to "a")
        .map { (t, q) -> listOf(t, q, findMatches(t, q).map { it.first.toLong() }) }

    private val home = 1L; private val work = 2L
    private fun list(vararg t: String) = t.mapIndexed { i, s -> ChecklistItem(id = "$i", text = s, checked = i % 2 == 1, indent = if (i == 2) 1 else 0) }
    private val notes = listOf(
        Note(id = 1, title = "Shopping", isChecklist = true, items = list("Milk", "Oat milk", "", "Bread"), colorKey = "mint", labelIds = listOf(home), isPinned = true, pinOrder = 5, createdAt = 1, updatedAt = 10),
        Note(id = 2, title = "Trip", content = "  Pack **milk**\nhttps://example.com  ", colorKey = "sky", labelIds = listOf(home, work), createdAt = 2, updatedAt = 30, images = listOf("p")),
        Note(id = 3, title = " ", content = "No title, no oats", createdAt = 3, updatedAt = 20, reminderAt = 99),
        Note(id = 4, title = "Old milk", content = "x", isArchived = true, labelIds = listOf(work), createdAt = 4, updatedAt = 5),
        Note(id = 5, title = "Thrown away", content = "milk", isTrashed = true, trashedAt = 7, createdAt = 5, updatedAt = 50),
        Note(id = 6, title = "Chores", isChecklist = true, items = list("Sweep", "Bin"), colorKey = "mint", createdAt = 6, updatedAt = 40),
        Note(id = 7, title = "", content = "", createdAt = 7, updatedAt = 60, images = listOf("q")),
        Note(id = 8, title = "Secret milk", content = "x", isLocked = true, createdAt = 8, updatedAt = 70),
    )
    private fun write(n: Note) = mapOf(
        "title" to n.title, "content" to n.content, "isChecklist" to n.isChecklist, "items" to n.items.map { listOf(it.text, it.checked, it.indent.toLong()) },
        "color" to n.colorKey, "labels" to n.labelIds, "pinned" to n.isPinned, "pinOrder" to n.pinOrder,
    )

    private fun merges() = listOf(listOf(1L, 2, 3), listOf(1L, 6), listOf(1L, 1), listOf(3L, 7), listOf(2L, 3, 4, 6), listOf(7L, 2)).map { ids ->
        val merged = mergeNotes(ids.map { id -> notes.first { it.id == id } })
        assertEquals(merged.items.size, merged.items.map { it.id }.toSet().size)
        listOf(ids, write(merged))
    }

    private fun searches(): List<Any?> {
        val filters = listOf(
            SearchFilters(), SearchFilters(SearchScope.Archive), SearchFilters(SearchScope.Trash), SearchFilters(type = NoteType.Text), SearchFilters(type = NoteType.Lists),
            SearchFilters(type = NoteType.Photos), SearchFilters(labels = setOf(home)), SearchFilters(labels = setOf(home, work)), SearchFilters(colors = setOf("mint", "sky")), SearchFilters(colors = setOf("default")),
            SearchFilters(pinned = true), SearchFilters(reminders = true), SearchFilters(links = true), SearchFilters(type = NoteType.Lists, colors = setOf("mint"), pinned = true),
        )
        return filters.flatMap { f -> listOf("", " MILK ", "work", "zzz").map { q ->
            mapOf(
                "query" to q, "scope" to f.scope.name, "type" to f.type.label, "labels" to f.labels.toList(), "colors" to f.colors.toList(),
                "pinned" to f.pinned, "reminders" to f.reminders, "links" to f.links, "found" to findNotes(notes, q, f, mapOf(home to "Home", work to "Work")).map { it.id },
            )
        } }
    }

    private fun templates() = Templates.map { t ->
        val n = t.build()
        val dates = listOf("EEEE, d MMMM", "MMM d").associateBy { SimpleDateFormat(it, Locale.getDefault()).format(Date()) }
        listOf(t.name, t.blurb, write(n.copy(title = dates.entries.fold(n.title) { s, (now, pattern) -> s.replace(now, "{$pattern}") })))
    }

    @Test fun matchesFixtures() {
        val now = mapOf(
            "links" to links(), "matches" to matches(), "merges" to merges(), "searches" to searches(), "templates" to templates(),
            "notes" to notes.filterNot { it.isLocked }.map { n -> write(n) + mapOf("id" to n.id, "archived" to n.isArchived, "trashed" to n.isTrashed, "reminder" to (n.reminderAt != null), "photos" to n.images.size.toLong(), "createdAt" to n.createdAt, "updatedAt" to n.updatedAt) },
            "labelIcons" to LabelIcons.all, "colors" to NoteColors.map { listOf(it.key, it.name) },
        )
        val text = now.entries.joinToString(",\n", "{\n", "\n}\n") { (k, x) -> "${Json.write(k)}: " + if (x is List<*>) x.joinToString(",\n  ", "[\n  ", "]") { Json.write(it) } else Json.write(x) }
        val file = File("../fixtures/finding.json")
        if (System.getenv("NEATLY_UPDATE_FIXTURES") == "1") file.writeText(text)
        assertEquals(file.readText().replace("\r\n", "\n"), text)
    }
}
