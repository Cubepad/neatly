package com.example.neatly

import com.example.neatly.data.NaturalTime
import com.example.neatly.data.ReminderRepeat
import com.example.neatly.data.RichText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

class SmartTextTest {
    @Test fun linksWithAndWithoutScheme() {
        assertEquals(listOf("https://google.com"), RichText.links("look at google.com."))
        assertEquals(listOf("https://www.bbc.co.uk/news"), RichText.links("see www.bbc.co.uk/news, ok"))
        assertEquals(listOf("https://a.com/x?y=1"), RichText.links("https://a.com/x?y=1"))
        assertEquals(listOf("http://example.org"), RichText.links("(http://example.org)"))
        assertEquals(listOf("https://github.com/user/repo"), RichText.links("GitHub.com/user/repo")
            .map { it.lowercase() })
    }

    @Test fun notLinks() {
        assertEquals(emptyList<String>(), RichText.links("email me at sam@gmail.com"))
        assertEquals(emptyList<String>(), RichText.links("open notes.txt and v1.2 and e.g. this"))
        assertEquals(emptyList<String>(), RichText.links("end of sentence.Next one"))
    }

    // Friday 4 Dec 2026, 10:00
    private val now = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 4, 10, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

    private fun at(r: NaturalTime.Result?): String {
        assertNotNull(r)
        val c = Calendar.getInstance().apply { timeInMillis = r!!.at }
        return "%d/%d %02d:%02d".format(c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.MONTH) + 1, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
    }

    @Test fun naturalTimes() {
        assertEquals("5/12 17:00", at(NaturalTime.parse("tomorrow 5pm", now)))
        assertEquals("4/12 10:20", at(NaturalTime.parse("in 20 min", now)))
        assertEquals("4/12 12:00", at(NaturalTime.parse("in 2 hours", now)))
        assertEquals("4/12 20:00", at(NaturalTime.parse("tonight", now)))
        assertEquals("7/12 09:00", at(NaturalTime.parse("monday", now)))
        assertEquals("7/12 09:00", at(NaturalTime.parse("next week", now)))
        assertEquals("11/12 08:30", at(NaturalTime.parse("fri 8:30am", now)))
        assertEquals("4/12 17:00", at(NaturalTime.parse("at 5", now)))
        assertEquals("25/12 09:00", at(NaturalTime.parse("25 dec", now)))
        assertEquals("25/12 18:30", at(NaturalTime.parse("Dec 25th 6:30pm", now)))
        assertEquals("4/12 18:00", at(NaturalTime.parse("this evening", now)))
        assertEquals("5/12 09:00", at(NaturalTime.parse("9am", now)))
        assertEquals("4/12 14:00", at(NaturalTime.parse("14:00", now)))
        assertEquals("5/12 00:00", at(NaturalTime.parse("midnight", now)))
        val weekly = NaturalTime.parse("every monday 8am", now)
        assertEquals("7/12 08:00", at(weekly)); assertEquals(ReminderRepeat.Weekly, weekly!!.repeat)
        assertEquals(ReminderRepeat.Daily, NaturalTime.parse("every day at 7pm", now)!!.repeat)
    }

    @Test fun notTimes() {
        assertNull(NaturalTime.parse("", now))
        assertNull(NaturalTime.parse("hello there", now))
        assertNull(NaturalTime.parse("we sat down", now, strict = true))
        assertNull(NaturalTime.parse("today 8am", now)) // already past
        assertEquals("5/12 18:00", at(NaturalTime.parse("Call Sam tomorrow at 6", now, strict = true)))
    }

    @Test fun linesWithOnlyTheLinkAreLeftOffCards() {
        val url = "https://example.com/a"
        assertEquals("", RichText.withoutLink("  example.com/a \n", url).trim())
        assertEquals("Look:\nand $url too", RichText.withoutLink("Look:\n$url\nand $url too", url))
    }
}
