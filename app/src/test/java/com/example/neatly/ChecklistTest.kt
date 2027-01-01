package com.example.neatly

import com.example.neatly.data.ChecklistItem
import com.example.neatly.data.adding
import com.example.neatly.data.asText
import com.example.neatly.data.groups
import com.example.neatly.data.itemsFromNote
import com.example.neatly.data.itemsFromText
import com.example.neatly.data.moved
import com.example.neatly.data.without
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ChecklistTest {
    /** "A a b- C" is A with the sub-items a and b (b ticked), then C. */
    private fun list(s: String) = s.split(" ").map {
        val name = it.removeSuffix("-")
        ChecklistItem(id = name, text = name, checked = it.endsWith("-"), indent = if (name[0].isLowerCase()) 1 else 0)
    }

    private fun List<ChecklistItem>.show() = joinToString(" ") { (if (it.indent > 0) it.text.lowercase() else it.text.uppercase()) + if (it.checked) "-" else "" }

    @Test fun anItemTakesItsSubItemsAlong() {
        assertEquals("C A a b D", list("A a b C D").moved("A", down = true).show())
        assertEquals("C c A a b", list("A a b C c").moved("C", down = false).show())
        assertEquals("A a C c B", list("A a B C c").moved("C", down = false).show())
    }

    @Test fun addingAnItem() {
        fun add(s: String, after: String?) = list(s).adding(ChecklistItem(id = "n", text = "n"), after).show()
        assertEquals("A b- N C-", add("A b- C-", null)) // Not between an item and its sub-item, or among the finished ones.
        assertEquals("A- B- N", add("A- B-", null))
        assertEquals("A n b C", add("A b C", "A")) // A normal item here would take over the sub-items.
        assertEquals("A b n C", add("A b C", "b"))
        assertEquals("A b C N", add("A b C", "C"))
    }

    @Test fun movingPastFinishedItems() {
        assertEquals("D- d- B A", list("A D- d- B").moved("A", down = true).show())
        assertEquals("B A D-", list("A D- B").moved("B", down = false).show())
    }

    @Test fun subItemsMoveBetweenParents() {
        assertEquals("A b a C", list("A a b C").moved("a", down = true).show())
        assertEquals("A C b D", list("A b C D").moved("b", down = true).show())
        assertEquals("A b D- C", list("A D- C b").moved("b", down = false).show())
    }

    @Test fun theEndsStopThere() {
        val l = list("A a C")
        assertSame(l, l.moved("A", down = false))
        assertSame(l, l.moved("C", down = true))
        assertSame(l, l.moved("a", down = false)) // It would have no parent.
        assertSame(l, l.moved("x", down = true))
    }

    @Test fun nothingIsLostHoweverFarItsDragged() {
        val l = list("A a b- C D- d E e")
        for (id in listOf("A", "a", "b", "C", "E", "e")) for (down in listOf(true, false)) {
            var now = l
            repeat(10) { now = now.moved(id, down) }
            assertEquals(l.map { it.id }.sorted(), now.map { it.id }.sorted())
            assertEquals(0, now.first().indent)
            assertEquals(listOf("d"), now.groups().first { it.root.id == "D" }.children.map { it.id })
        }
    }

    @Test fun removingAnItemKeepsItsSubItems() {
        assertEquals("A C D", list("A B c d").without { it.id == "B" }.show())
        assertEquals("A a C", list("A a b- B- C").without { it.checked }.show())
        assertEquals("A C", list("A B- C").without { it.checked }.show())
    }

    @Test fun turningAListIntoTextAndBackLosesNothing() {
        val due = 1_798_675_200_000L // 31 Dec 2026
        val l = listOf(
            ChecklistItem(text = "Paint", checked = true), ChecklistItem(text = "Buy primer", checked = true, indent = 1, due = due),
            ChecklistItem(text = "Tidy - and sweep", due = due), ChecklistItem(text = ""),
        )
        assertEquals("☑ Paint\n    ☑ Buy primer (due 2026-12-31)\n☐ Tidy - and sweep (due 2026-12-31)", l.asText())
        fun List<ChecklistItem>.plain() = map { it.copy(id = "") }
        assertEquals(l.dropLast(1).plain(), itemsFromText(l.asText()).plain())
    }

    @Test fun aListWithNothingTickedIsPlainLines() {
        assertEquals("Milk\n    Oat", listOf(ChecklistItem(text = "Milk"), ChecklistItem(text = "Oat", indent = 1)).asText())
    }

    @Test fun aListHasNoneOfTheTextsFormatting() {
        val l = itemsFromNote("# Trip\n- **Pastéis** in ==Belém==\n> Pack light!\n* [ ] `code`\n[[Lisbon]]")
        assertEquals(listOf("Trip", "Pastéis in Belém", "Pack light!", "code", "Lisbon"), l.map { it.text })
    }

    @Test fun textFromElsewhereBecomesAList() {
        val l = itemsFromText("- [x] Done\n- [ ] Not\n* Star\n\n  • Under\n-5 degrees\nCall (due soon)")
        assertEquals(listOf("Done", "Not", "Star", "Under", "-5 degrees", "Call (due soon)"), l.map { it.text })
        assertEquals(listOf(true, false, false, false, false, false), l.map { it.checked })
        assertEquals(listOf(0, 0, 0, 1, 0, 0), l.map { it.indent })
    }
}
