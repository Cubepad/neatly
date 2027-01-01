package com.example.neatly.data

import java.util.Calendar
import java.util.Locale

/**
 * Turns everyday phrases into a reminder time: "tomorrow 5pm", "in 20 min", "fri at 9",
 * "next week", "tonight", "25 dec 10:30", "every monday 8am". Works offline, English only.
 */
object NaturalTime {
    data class Result(val at: Long, val repeat: ReminderRepeat?, val range: IntRange)

    private val weekdays = listOf(
        listOf("sunday", "sun") to Calendar.SUNDAY,
        listOf("monday", "mon") to Calendar.MONDAY,
        listOf("tuesday", "tues", "tue") to Calendar.TUESDAY,
        listOf("wednesday", "wed") to Calendar.WEDNESDAY,
        listOf("thursday", "thurs", "thur", "thu") to Calendar.THURSDAY,
        listOf("friday", "fri") to Calendar.FRIDAY,
        listOf("saturday", "sat") to Calendar.SATURDAY,
    )
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private const val DAY = """(sunday|monday|tuesday|wednesday|thursday|friday|saturday|sun|mon|tues|tue|wed|thurs|thur|thu|fri|sat)"""
    private const val MONTH = """(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"""

    private val relative = Regex("""\bin\s+(an?|half\s+an|\d{1,3}(?:\.\d)?)\s*(minutes?|mins?|m|hours?|hrs?|h|days?|d|weeks?|wks?|w)\b""")
    private val time = Regex("""\b(?:at\s+|@\s*)?(\d{1,2})(?::(\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)(?![a-z])|\b(?:at\s+|@\s*)(\d{1,2})(?::(\d{2}))?(?![\d:])|\b(\d{1,2}):(\d{2})(?![\d:])|\b(noon|midday|midnight)\b""")
    private val partOfDay = Regex("""\b(this\s+)?(morning|afternoon|evening|tonight|night)\b""")
    private val dayWord = Regex("""\b(day\s+after\s+tomorrow|today|tomorrow|tmrw|tmr|tonight|next\s+week|next\s+month|(?:this\s+)?weekend)\b""")
    private val weekday = Regex("""\b(?:(next|this|on)\s+)?$DAY\b""")
    private val dayMonth = Regex("""\b(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+)?$MONTH\b|\b$MONTH\s+(\d{1,2})(?:st|nd|rd|th)?\b""")
    private val repeatWords = Regex("""\b(every\s*day|daily|every\s+weekday|weekdays|every\s+week|weekly|every\s+month|monthly|every\s+$DAY)\b""")

    /**
     * [strict] is for spotting times inside a note's own text: short day names ("sat", "sun") are
     * ignored, and something time-like must be there, so ordinary sentences don't trigger it.
     */
    fun parse(input: String, now: Long = System.currentTimeMillis(), strict: Boolean = false): Result? {
        val text = input.lowercase(Locale.ROOT)
        if (text.isBlank()) return null
        var first = Int.MAX_VALUE; var last = -1
        fun mark(r: IntRange) { first = minOf(first, r.first); last = maxOf(last, r.last) }

        // "in 20 minutes" stands on its own.
        relative.find(text)?.let { m ->
            val n = when (val q = m.groupValues[1].replace(Regex("""\s+"""), " ")) {
                "a", "an" -> 1.0
                "half an" -> 0.5
                else -> q.toDoubleOrNull() ?: return null
            }
            val unit = m.groupValues[2]
            val minutes = when {
                unit.startsWith("m") -> n
                unit.startsWith("h") -> n * 60
                unit.startsWith("d") -> n * 60 * 24
                else -> n * 60 * 24 * 7
            }
            if (minutes <= 0 || minutes > 60 * 24 * 366) return null
            return Result(now + (minutes * 60_000).toLong(), null, m.range)
        }

        val cal = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        var dayChosen = false
        var defaultHour = 9
        var repeat: ReminderRepeat? = null

        repeatWords.find(text)?.let { m ->
            mark(m.range)
            val w = m.value
            repeat = when {
                "weekday" in w -> ReminderRepeat.Weekdays
                "day" in w && Regex(DAY).find(w.removePrefix("every").trim()) == null -> ReminderRepeat.Daily
                "daily" in w -> ReminderRepeat.Daily
                "month" in w -> ReminderRepeat.Monthly
                else -> ReminderRepeat.Weekly
            }
        }

        dayWord.find(text)?.let { m ->
            mark(m.range); dayChosen = true
            val w = m.value.replace(Regex("""\s+"""), " ")
            when {
                w.startsWith("day after") -> cal.add(Calendar.DAY_OF_YEAR, 2)
                w == "today" -> {}
                w == "tonight" -> defaultHour = 20
                w.startsWith("tom") || w == "tmrw" || w == "tmr" -> cal.add(Calendar.DAY_OF_YEAR, 1)
                w == "next week" -> { moveToWeekday(cal, Calendar.MONDAY, forceNext = true) }
                w == "next month" -> { cal.add(Calendar.MONTH, 1); cal.set(Calendar.DAY_OF_MONTH, 1) }
                w.endsWith("weekend") -> moveToWeekday(cal, Calendar.SATURDAY, forceNext = false)
            }
        }
        if (!dayChosen) weekday.find(text)?.let { m ->
            // "sat" etc. only count as a day when they're a whole word, which the regex ensures.
            val name = m.groupValues[2]
            if (strict && name.length < 6) return@let
            val dow = weekdays.first { name in it.first }.second
            mark(m.range); dayChosen = true
            moveToWeekday(cal, dow, forceNext = true)
            if (repeat == null && text.substring(maxOf(0, m.range.first - 6), m.range.first).contains("every")) repeat = ReminderRepeat.Weekly
        }
        if (!dayChosen) dayMonth.find(text)?.let { m ->
            val dayNum = (m.groupValues[1].ifEmpty { m.groupValues[4] }).toIntOrNull() ?: return@let
            val monthName = m.groupValues[2].ifEmpty { m.groupValues[3] }
            val month = months.indexOf(monthName.take(3))
            if (month < 0 || dayNum !in 1..31) return@let
            mark(m.range); dayChosen = true
            val target = (cal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1); set(Calendar.MONTH, month); set(Calendar.DAY_OF_MONTH, dayNum.coerceAtMost(getActualMaximum(Calendar.DAY_OF_MONTH))) }
            if (target.get(Calendar.DAY_OF_YEAR) < cal.get(Calendar.DAY_OF_YEAR) && target.get(Calendar.YEAR) == cal.get(Calendar.YEAR)) target.add(Calendar.YEAR, 1)
            cal.timeInMillis = target.timeInMillis
        }

        // Time of day.
        var hour: Int? = null; var minute = 0; var ambiguous = false
        time.find(text)?.let { m ->
            val g = m.groupValues
            when {
                g[1].isNotEmpty() -> {
                    val h = g[1].toInt(); if (h !in 1..12) return@let
                    val pm = g[3].startsWith("p")
                    hour = (h % 12) + if (pm) 12 else 0; minute = g[2].toIntOrNull() ?: 0
                }
                g[4].isNotEmpty() -> {
                    val h = g[4].toInt(); if (h > 23) return@let
                    hour = h; minute = g[5].toIntOrNull() ?: 0; ambiguous = h in 1..12
                }
                g[6].isNotEmpty() -> {
                    val h = g[6].toInt(); if (h > 23) return@let
                    hour = h; minute = g[7].toInt(); ambiguous = h in 1..12 && g[6].length == 1
                }
                g[8] == "midnight" -> { hour = 0; if (!dayChosen) { cal.add(Calendar.DAY_OF_YEAR, 1); dayChosen = true } }
                else -> hour = 12
            }
            if (minute !in 0..59) { hour = null; return@let }
            if (hour != null) mark(m.range)
        }
        if (hour == null) partOfDay.find(text)?.let { m ->
            mark(m.range); minute = 0
            hour = when (m.groupValues[2]) { "morning" -> 9; "afternoon" -> 14; "evening" -> 18; else -> 20 }
        }

        if (last < 0) return null
        if (strict && hour == null && !dayChosen) return null
        if (repeat != null && !dayChosen && hour == null) hour = 9

        val h = hour ?: defaultHour
        cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, if (hour == null) 0 else minute)
        if (ambiguous && h in 1..11) {
            // "at 5": the next 5 o'clock that makes sense. Small numbers on a later day mean afternoon.
            val pmIsLikely = h <= 7
            if (dayChosen) { if (pmIsLikely) cal.add(Calendar.HOUR_OF_DAY, 12) }
            else if (cal.timeInMillis <= now) cal.add(Calendar.HOUR_OF_DAY, 12)
        }
        if (cal.timeInMillis <= now) {
            if (dayChosen) return null // "today 8am" when it's already past
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return Result(cal.timeInMillis, repeat, first..last)
    }

    /** Moves to the coming [dow] (a week ahead if it's today and [forceNext]). */
    private fun moveToWeekday(cal: Calendar, dow: Int, forceNext: Boolean) {
        var days = (dow - cal.get(Calendar.DAY_OF_WEEK) + 7) % 7
        if (days == 0 && forceNext) days = 7
        cal.add(Calendar.DAY_OF_YEAR, days)
    }
}
