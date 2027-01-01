package com.example.neatly

import com.example.neatly.data.NaturalTime
import com.example.neatly.data.ReminderRepeat
import com.example.neatly.sync.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

/**
 * Both apps must understand typed times, and repeat reminders, in the same way. fixtures/reminders.json
 * records what this app does. Update it like the others, described in SharedFixturesTest.
 */
class RemindersTest {
    private val usual = TimeZone.getDefault()
    private val zone = "America/New_York"
    @After fun putBack() = TimeZone.setDefault(usual)

    private fun at(s: String) = LocalDateTime.parse(s).atZone(ZoneId.of(zone)).toInstant().toEpochMilli()

    @Test fun remindersWorkTheSameInBothApps() {
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        // A Friday evening, the last morning of a year, just before the clocks go forward, and a leap day.
        val nows = listOf("2026-12-04T16:20", "2026-12-31T08:05:30", "2027-03-13T23:10", "2028-02-29T12:00").map(::at)
        val texts = listOf("tomorrow 5pm", "in 20 min", "in an hour", "in half an hour", "in 1.5 hours", "in 3 days", "in 2 weeks", "in 999 weeks", "in 0 min", "tonight", "tonight at 9", "this evening", "monday", "next monday", "fri at 9",
            "friday", "fri 8:30am", "next week", "next month", "weekend", "this weekend 10am", "day after tomorrow", "day  after tomorrow at 7", "at 5", "at 11", "at 12", "@ 7:15", "9am", "9 a.m.", "12am", "12pm", "13pm", "14:00", "7:45", "07:45", "25:00", "at 24", "5:75", "at 5:75 this morning",
            "noon", "midnight", "tomorrow midnight", "tomorrow noon", "25 dec", "Dec 25th 6:30pm", "1st of january", "29 feb", "31 apr", "0 may", "40 june", "may 5", "3 mar 10:30", "every day", "everyday at 6", "daily", "every day at 7pm", "every weekday 8am", "weekdays", "every week", "weekly on tuesday at 3", "every monday 8am",
            "every   friday", "monthly", "every month on 5 jan", "every sat", "today", "today 8am", "today at 11pm", "tmrw", "tmr 6", "tomorrow morning", "tomorrow night", "afternoon", "night", "", "   ", "hello there", "we sat down", "sun cream", "Call Sam tomorrow at 6", "Call Sam tomorrow at 6, then Ann on Friday",
            "Buy 3 apples", "the 9:30 train", "Meet at 10 on 14 march", "march 14th at 10", "version 2.5 in 3 d", "pay rent every month", "see you at 8 tonight", "Dentist wednesday 2:15 pm bring card", "mon", "thurs 4pm", "sept 9", "9 september", "in 15m", "in 2h", "in 1 wk", "TOMORROW 5PM")
        val typed = nows.flatMapIndexed { i, now ->
            texts.flatMap { t -> listOf(false, true).filter { i == 0 || !it }.map { strict ->
                val found = NaturalTime.parse(t, now, strict)?.let { listOf(it.at, it.repeat?.key, it.range.first.toLong(), it.range.last + 1L - it.range.first) }
                mapOf("text" to t, "now" to now, "strict" to strict, "found" to found)
            } }
        }
        val froms = listOf("2026-12-04T16:20", "2026-12-31T09:00", "2027-03-12T02:30", "2027-03-13T09:00", "2027-10-31T01:30", "2027-11-05T09:00", "2028-02-29T07:00", "2026-01-31T23:59").map(::at)
        val repeats = ReminderRepeat.entries.filter { it != ReminderRepeat.None }.flatMap { r -> froms.flatMap { from ->
            listOf(0L, 3L, 100L).map { days -> (from + days * 86_400_000L).let { now -> mapOf("repeat" to r.key, "from" to from, "now" to now, "next" to r.next(from, now)) } }
        } }
        fun lines(all: List<Any?>) = all.joinToString(",\n") { "    " + Json.write(it) }
        val now = "{\n  \"zone\": \"$zone\",\n  \"typed\": [\n${lines(typed)}\n  ],\n  \"repeats\": [\n${lines(repeats)}\n  ]\n}\n"
        val file = File("../fixtures/reminders.json")
        if (System.getenv("NEATLY_UPDATE_FIXTURES") == "1") file.writeText(now)
        assertEquals(file.readText().replace("\r\n", "\n"), now)
    }
}
