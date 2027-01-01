package com.example.neatly.data

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.em

/** Formatting a note's text can carry. */
enum class Fmt(val marker: String) {
    Bold("**"), Italic("*"), Underline("__"), Strike("~~"), Highlight("=="), Code("`"),
    Heading("# "), Subheading("## "), Bullet("- "), Numbered("1. "), Quote("> "), Link(""),
    /** A link to another note: [[Its title]]. */
    NoteLink(""),
}

data class RichColors(
    val marker: Color,
    val highlight: Color,
    val quote: Color,
    val code: Color,
    val link: Color,
)

/**
 * Neatly stores rich text as lightweight markdown so it stays readable when shared or exported.
 * The editor renders it live (markers dimmed, offsets untouched) and previews hide the markers.
 */
object RichText {
    private data class Span(val start: Int, val end: Int, val fmt: Fmt)

    private class Parsed(
        val spans: List<Span>,
        /** Marker characters: dimmed in the editor, removed in previews. */
        val hidden: List<IntRange>,
        /** Single-character swaps, e.g. "-" → "•" for bullets. */
        val swaps: Map<Int, Char>,
        /** Hidden line prefixes ("# "); the cursor should land after these, not before. */
        val prefixes: List<IntRange>,
    )

    private val inline = listOf(
        // Spaces are allowed inside the markers, so typing "hello " inside bold doesn't suddenly
        // reveal the asterisks the moment you press space.
        Fmt.Bold to Regex("""\*\*([^\n]+?)\*\*"""),
        Fmt.Underline to Regex("""__([^\n]+?)__"""),
        Fmt.Strike to Regex("""~~([^\n]+?)~~"""),
        Fmt.Highlight to Regex("""==([^\n]+?)=="""),
        // Single asterisks also work mid-word ("word*italic*"); the opening one must touch text so
        // sums like "2 * 3 * 4" stay as they are.
        Fmt.Italic to Regex("""(?<!\*)\*(?![*\s])([^\n]+?)(?<!\*)\*(?!\*)"""),
        Fmt.Code to Regex("""`([^`\n]+)`"""),
    )
    /**
     * Web links, with or without "https://": "https://a.com/x", "www.site.org", "example.com/page",
     * "bbc.co.uk". Bare domains need a known ending so "file.txt" or "v1.2" aren't links, and
     * nothing right after an @ (that's an email address).
     */
    private val link = Regex(
        """(?:https?://[^\s)<>\]]+|(?<![@\w.\-/])(?:www\.)?(?:[a-z0-9](?:[a-z0-9\-]{0,61}[a-z0-9])?\.)+""" +
            """(?:com|org|net|edu|gov|io|dev|app|co|ai|me|info|biz|xyz|uk|us|ca|au|nz|ie|de|fr|es|it|nl|be|ch|at|se|no|dk|fi|pl|pt|jp|kr|cn|in|br|mx|eu|tv|fm|gg|ly|so|sh|to|page|site|blog|news|shop|store|tech|online|cloud|design|wiki|link|live|art|studio)""" +
            """(?![a-z0-9\-@])(?::\d{2,5})?(?:/[^\s)<>\]]*)?)""",
        RegexOption.IGNORE_CASE,
    )
    private val noteLink = Regex("""\[\[([^\[\]\n]{1,200})\]\]""")
    private val numbered = Regex("""^(\d{1,3})\. """)

    private fun parse(text: String): Parsed {
        val spans = mutableListOf<Span>()
        val hidden = mutableListOf<IntRange>()
        val swaps = mutableMapOf<Int, Char>()
        val prefixes = mutableListOf<IntRange>()

        // Line-level formats
        var lineStart = 0
        for (line in text.split('\n')) {
            val end = lineStart + line.length
            when {
                line.startsWith("## ") -> {
                    spans += Span(lineStart, end, Fmt.Subheading); hidden += lineStart until lineStart + 3
                    prefixes += lineStart until lineStart + 3
                }
                line.startsWith("# ") -> {
                    spans += Span(lineStart, end, Fmt.Heading); hidden += lineStart until lineStart + 2
                    prefixes += lineStart until lineStart + 2
                }
                line.startsWith("- ") || line.startsWith("* ") -> {
                    spans += Span(lineStart, lineStart + 1, Fmt.Bullet); swaps[lineStart] = '•'
                }
                line.startsWith("> ") -> {
                    spans += Span(lineStart, end, Fmt.Quote); swaps[lineStart] = '▍'
                }
                else -> numbered.find(line)?.let { m ->
                    spans += Span(lineStart, lineStart + m.value.length - 1, Fmt.Numbered)
                }
            }
            lineStart = end + 1
        }

        // Inline formats
        // Italic is matched with bold markers blanked out, so bold inside italic ("*a **b***")
        // and bold italic ("***both***") work instead of leaving stray asterisks.
        var masked: String? = null
        for ((fmt, regex) in inline) {
            val boldMarkers = mutableListOf<IntRange>()
            regex.findAll(if (fmt == Fmt.Italic) masked ?: text else text).forEach { m ->
                val inner = m.groups[1]!!.range
                val markerLen = inner.first - m.range.first
                spans += Span(inner.first, inner.last + 1, fmt)
                val open = m.range.first until inner.first
                val close = (inner.last + 1)..(inner.last + markerLen).coerceAtMost(m.range.last)
                hidden += open
                hidden += close
                if (fmt == Fmt.Bold) { boldMarkers += open; boldMarkers += close }
            }
            if (fmt == Fmt.Bold) {
                val chars = text.toCharArray()
                boldMarkers.forEach { r -> for (i in r) if (i in chars.indices) chars[i] = '\u0000' }
                masked = String(chars)
            }
        }
        linkSpans(text).forEach { (r, _) -> spans += Span(r.first, r.last + 1, Fmt.Link) }
        noteLink.findAll(text).forEach { m ->
            val inner = m.groups[1]!!.range
            spans += Span(inner.first, inner.last + 1, Fmt.NoteLink)
            hidden += m.range.first until inner.first
            hidden += (inner.last + 1)..m.range.last
        }
        return Parsed(spans, hidden, swaps, prefixes)
    }

    private fun style(fmt: Fmt, c: RichColors, headingFont: FontFamily?): SpanStyle = when (fmt) {
        Fmt.Bold -> SpanStyle(fontWeight = FontWeight.Bold)
        Fmt.Italic -> SpanStyle(fontStyle = FontStyle.Italic)
        Fmt.Underline -> SpanStyle(textDecoration = TextDecoration.Underline)
        Fmt.Strike -> SpanStyle(textDecoration = TextDecoration.LineThrough)
        Fmt.Highlight -> SpanStyle(background = c.highlight)
        Fmt.Code -> SpanStyle(fontFamily = FontFamily.Monospace, background = c.code, fontSize = 0.92.em)
        Fmt.Heading -> SpanStyle(fontSize = 1.45.em, fontWeight = FontWeight.Bold, fontFamily = headingFont)
        Fmt.Subheading -> SpanStyle(fontSize = 1.2.em, fontWeight = FontWeight.Bold, fontFamily = headingFont)
        Fmt.Bullet, Fmt.Numbered -> SpanStyle(color = c.link, fontWeight = FontWeight.Bold)
        Fmt.Quote -> SpanStyle(color = c.quote, fontStyle = FontStyle.Italic)
        Fmt.Link -> SpanStyle(color = c.link, textDecoration = TextDecoration.Underline)
        Fmt.NoteLink -> SpanStyle(color = c.link, fontWeight = FontWeight.SemiBold, background = c.link.copy(alpha = 0.12f))
    }

    /**
     * For the editor: formatting markers are hidden entirely, so you see styled text rather than
     * asterisks. [pending] is an empty marker pair just inserted by a toolbar button (e.g. "****"),
     * hidden too so nothing odd flashes up before you start typing.
     */
    fun transformation(
        c: RichColors,
        headingFont: FontFamily?,
        pending: List<IntRange> = emptyList(),
        /** Find-in-note matches (original offsets) and the one that's selected. */
        found: List<IntRange> = emptyList(),
        current: Int = -1,
        foundColor: Color = c.highlight,
        currentColor: Color = c.link.copy(alpha = 0.35f),
    ): VisualTransformation =
        VisualTransformation { input ->
            val text = input.text
            val p = parse(text)
            val hidden = BooleanArray(text.length)
            p.hidden.forEach { r -> for (i in r) if (i in text.indices) hidden[i] = true }
            pending.forEach { r -> for (i in r) if (i in text.indices) hidden[i] = true }

            val o2t = IntArray(text.length + 1)
            val sb = StringBuilder(text.length)
            for (i in text.indices) {
                o2t[i] = sb.length
                if (!hidden[i]) sb.append(p.swaps[i] ?: text[i])
            }
            o2t[text.length] = sb.length
            // Map each visible position back to the earliest matching original position, so typing
            // at the end of a bold word keeps it bold, and typing before one stays plain…
            val t2o = IntArray(sb.length + 1)
            for (o in text.length downTo 0) t2o[o2t[o]] = o
            // …except at the start of a heading, where text belongs after the hidden "# ".
            p.prefixes.forEach { r -> t2o[o2t[r.first]] = (r.last + 1).coerceAtMost(text.length) }

            val out = buildAnnotatedString {
                append(sb.toString())
                p.spans.forEach { s ->
                    val a = o2t[s.start]; val b = o2t[s.end.coerceAtMost(text.length)]
                    if (b > a) addStyle(style(s.fmt, c, headingFont), a, b)
                }
                p.swaps.keys.forEach { i ->
                    if (!hidden[i]) { val t = o2t[i]; addStyle(SpanStyle(color = c.link, fontWeight = FontWeight.Black), t, t + 1) }
                }
                found.forEachIndexed { i, r ->
                    if (r.last < text.length) {
                        val a = o2t[r.first]; val b = o2t[r.last + 1]
                        if (b > a) addStyle(SpanStyle(background = if (i == current) currentColor else foundColor), a, b)
                    }
                }
            }
            TransformedText(out, object : OffsetMapping {
                override fun originalToTransformed(offset: Int) = o2t[offset.coerceIn(0, text.length)]
                override fun transformedToOriginal(offset: Int) = t2o[offset.coerceIn(0, sb.length)]
            })
        }

    /**
     * [render] for a card that shows at most [lines] lines: only the part that can be seen is
     * parsed, so a very long note costs no more than a short one.
     */
    fun preview(text: String, lines: Int, c: RichColors, headingFont: FontFamily?): AnnotatedString =
        // Empty lines would only waste the little room there is, or leave an ellipsis on a line of its own.
        render(previewSource(text, lines * 2).replace(emptyLines, "\n"), c, headingFont, smallHeadings = true)

    private val emptyLines = Regex("\\n(?:[ \\t]*\\n)+")

    /** Slightly more text than fits in [lines] lines, so the card still ends with an ellipsis. */
    internal fun previewSource(text: String, lines: Int): String {
        val start = text.indexOfFirst { !it.isWhitespace() }
        if (start < 0) return ""
        val limit = minOf(text.length, start + (lines + 1) * 200)
        var end = start
        var seen = 0
        while (end < limit) {
            if (text[end] == '\n' && ++seen > lines) break
            end++
        }
        return text.substring(start, end).trimEnd()
    }

    /** For cards and anywhere read-only: markers removed, styles applied. On a card, headings in the text mustn't outshine the note's title. */
    fun render(text: String, c: RichColors, headingFont: FontFamily?, smallHeadings: Boolean = false): AnnotatedString {
        val p = parse(text)
        val hidden = BooleanArray(text.length)
        p.hidden.forEach { r -> for (i in r) if (i in text.indices) hidden[i] = true }
        val map = IntArray(text.length + 1)
        val sb = StringBuilder()
        for (i in text.indices) {
            map[i] = sb.length
            if (!hidden[i]) sb.append(p.swaps[i] ?: text[i])
        }
        map[text.length] = sb.length
        return buildAnnotatedString {
            append(sb.toString())
            p.spans.forEach { s ->
                val a = map[s.start]; val b = map[s.end.coerceAtMost(text.length)]
                if (b > a) {
                    addStyle(if (smallHeadings && (s.fmt == Fmt.Heading || s.fmt == Fmt.Subheading)) SpanStyle(fontWeight = FontWeight.Bold) else style(s.fmt, c, headingFont), a, b)
                    // Reading mode turns these into tappable links to the other note.
                    if (s.fmt == Fmt.NoteLink) addStringAnnotation(NOTE_LINK, text.substring(s.start, s.end), a, b)
                }
            }
        }
    }

    const val NOTE_LINK = "noteLink"

    /** Titles of the notes this text links to. */
    fun noteLinks(text: String): List<String> = noteLink.findAll(text).map { it.groupValues[1].trim() }.distinct().toList()

    /**
     * While typing a link: the position of "[[" and what's been typed after it, if the cursor is
     * inside an unfinished link on the current line.
     */
    fun linkQueryAt(v: TextFieldValue): Pair<Int, String>? {
        if (!v.selection.collapsed) return null
        val t = v.text; val pos = v.selection.start
        val lineStart = t.lastIndexOf('\n', (pos - 1).coerceAtLeast(0)).let { if (pos == 0) 0 else it + 1 }
        val open = t.lastIndexOf("[[", pos - 2)
        if (open < lineStart || open + 2 > pos) return null
        val typed = t.substring(open + 2, pos)
        if ("]]" in typed || "[" in typed || typed.length > 60) return null
        // Already a finished link whose title the cursor sits in: that's linkTitleAt's job.
        val after = t.substring(pos).substringBefore('\n')
        val close = after.indexOf("]]")
        if (close > 0 && "[[" !in after.substring(0, close)) return null
        return open to typed
    }

    /** The title of the finished [[link]] the cursor is in, with its full range. */
    fun linkTitleAt(v: TextFieldValue): Pair<IntRange, String>? {
        if (!v.selection.collapsed) return null
        val pos = v.selection.start
        return noteLink.findAll(v.text).firstOrNull { pos in (it.range.first + 1)..it.range.last }
            ?.let { it.range to it.groupValues[1].trim() }
    }

    /** Replaces the half-typed link at the cursor with a finished one. */
    fun completeLink(v: TextFieldValue, title: String): TextFieldValue {
        val (open, _) = linkQueryAt(v) ?: return v
        val pos = v.selection.start
        val end = if (v.text.startsWith("]]", pos)) pos + 2 else pos
        val link = "[[" + title + "]]"
        val nt = v.text.substring(0, open) + link + v.text.substring(end)
        return TextFieldValue(nt, TextRange(open + link.length))
    }

    /** Starts a link at the cursor: "[[|]]". */
    fun startLink(v: TextFieldValue): TextFieldValue {
        val s = v.selection.min; val e = v.selection.max
        val selected = v.text.substring(s, e)
        // With text selected, link to a note with that title straight away.
        if (selected.isNotBlank() && '\n' !in selected) {
            val link = "[[" + selected.trim() + "]]"
            return TextFieldValue(v.text.substring(0, s) + link + v.text.substring(e), TextRange(s + link.length))
        }
        return TextFieldValue(v.text.substring(0, s) + "[[]]" + v.text.substring(e), TextRange(s + 2))
    }

    /** Web links in the text as openable addresses ("https://" added when missing), in order, without duplicates. */
    fun links(text: String): List<String> = linkSpans(text).map { it.second }.distinct()

    /** The first link, without searching the rest of the note. */
    fun firstLink(text: String): String? = linkSequence(text).firstOrNull()?.second

    /** [text] without the lines that only have [url] on them: next to its preview, those say nothing. */
    fun withoutLink(text: String, url: String): String =
        text.lineSequence().filterNot { val line = it.trim(); line == url || "https://$line" == url }.joinToString("\n")

    /** Each link's place in [text] and the address it opens. */
    fun linkSpans(text: String): List<Pair<IntRange, String>> = linkSequence(text).toList()

    private fun linkSequence(text: String): Sequence<Pair<IntRange, String>> =
        link.findAll(text).mapNotNull { m ->
            val raw = m.value.trimEnd('.', ',', '!', '?', ';', ':', '\'', '"')
            if (raw.isEmpty()) return@mapNotNull null
            val url = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) raw else "https://$raw"
            (m.range.first until m.range.first + raw.length) to url
        }

    private val email = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val phone = Regex("""(?<![\w/])\+?\d[\d\s().-]{7,}\d(?![\w/])""")

    fun emails(text: String): List<String> = email.findAll(text).map { it.value }.distinct().take(3).toList()
    fun phones(text: String): List<String> =
        phone.findAll(text).map { it.value.trim() }.filter { p -> p.count { it.isDigit() } in 7..15 }.distinct().take(3).toList()

    /** Plain text with all markers removed, for notifications, sharing and word counts. */
    fun strip(text: String): String {
        val p = parse(text)
        val hidden = BooleanArray(text.length)
        p.hidden.forEach { r -> for (i in r) if (i in text.indices) hidden[i] = true }
        return buildString { text.forEachIndexed { i, ch -> if (!hidden[i]) append(p.swaps[i] ?: ch) } }
    }

    /** Which formats are active at the cursor, so the toolbar can light up. */
    fun activeAt(text: String, selection: TextRange): Set<Fmt> {
        val p = parse(text)
        val pos = selection.min
        val result = p.spans.filter { s ->
            if (selection.collapsed) pos in s.start..s.end else selection.min >= s.start && selection.max <= s.end
        }.map { it.fmt }.toMutableSet()
        val lineStart = text.lastIndexOf('\n', (pos - 1).coerceAtLeast(0)).let { if (pos == 0) 0 else it + 1 }
        val line = text.substring(lineStart).substringBefore('\n')
        if (line.startsWith("- ") || line.startsWith("* ")) result += Fmt.Bullet
        if (numbered.containsMatchIn(line)) result += Fmt.Numbered
        if (line.startsWith("> ")) result += Fmt.Quote
        if (line.startsWith("# ")) result += Fmt.Heading
        if (line.startsWith("## ")) result += Fmt.Subheading
        return result
    }

    // ---- Editing helpers ---------------------------------------------------------------------

    /**
     * The marker pair the cursor is typing inside, e.g. "**|**" right after pressing Bold, or
     * "* |*" after typing a space first. Their markers are hidden even before they form valid
     * formatting, so no stray symbols flash up while you type.
     */
    fun emptyPairAt(v: TextFieldValue): List<IntRange> {
        if (!v.selection.collapsed) return emptyList()
        val t = v.text
        val pos = v.selection.start
        val lineStart = t.lastIndexOf('\n', (pos - 1).coerceAtLeast(0)).let { if (pos == 0) 0 else it + 1 }
        for (f in listOf(Fmt.Bold, Fmt.Underline, Fmt.Strike, Fmt.Highlight, Fmt.Code, Fmt.Italic)) {
            val m = f.marker
            if (!t.startsWith(m, pos)) continue
            if (f == Fmt.Italic && t.getOrNull(pos + 1) == '*') continue
            var idx = t.lastIndexOf(m, pos - m.length)
            if (f == Fmt.Italic) {
                // Skip asterisks that belong to bold markers.
                while (idx >= lineStart && ((idx > 0 && t[idx - 1] == '*') || (idx + 1 < pos && t[idx + 1] == '*'))) idx = t.lastIndexOf('*', idx - 1)
            }
            if (idx < lineStart || idx + m.length > pos) continue
            return listOf(idx until idx + m.length, pos until pos + m.length)
        }
        return emptyList()
    }

    /** Wraps / unwraps the selection with an inline marker. */
    fun toggleInline(v: TextFieldValue, fmt: Fmt): TextFieldValue {
        val m = fmt.marker
        val t = v.text
        val s = v.selection.min; val e = v.selection.max
        val before = t.substring(0, s); val after = t.substring(e)
        // Already wrapped right outside the selection → unwrap.
        if (before.endsWith(m) && after.startsWith(m)) {
            val nt = before.dropLast(m.length) + t.substring(s, e) + after.drop(m.length)
            return TextFieldValue(nt, TextRange(s - m.length, e - m.length))
        }
        // Selection includes the markers → unwrap.
        val sel = t.substring(s, e)
        if (sel.length >= m.length * 2 && sel.startsWith(m) && sel.endsWith(m)) {
            val inner = sel.substring(m.length, sel.length - m.length)
            return TextFieldValue(before + inner + after, TextRange(s, s + inner.length))
        }
        return if (s == e) {
            TextFieldValue(before + m + m + after, TextRange(s + m.length))
        } else {
            // Don't wrap trailing spaces (a common double-tap selection artefact).
            val trimmed = sel.trimEnd()
            val trail = sel.substring(trimmed.length)
            TextFieldValue(before + m + trimmed + m + trail + after, TextRange(s + m.length, s + m.length + trimmed.length))
        }
    }

    /** Toggles a line prefix (heading, bullet, quote…) on every line touched by the selection. */
    fun toggleLine(v: TextFieldValue, fmt: Fmt): TextFieldValue {
        val t = v.text
        val start = t.lastIndexOf('\n', (v.selection.min - 1).coerceAtLeast(0)).let { if (v.selection.min == 0) 0 else it + 1 }
        val endIdx = t.indexOf('\n', v.selection.max).let { if (it < 0) t.length else it }
        val lines = t.substring(start, endIdx).split('\n')
        val prefixes = listOf("## ", "# ", "- ", "* ", "> ")
        fun strip(l: String): String {
            prefixes.firstOrNull { l.startsWith(it) }?.let { return l.removePrefix(it) }
            numbered.find(l)?.let { return l.substring(it.value.length) }
            return l
        }
        fun has(l: String) = when (fmt) {
            Fmt.Heading -> l.startsWith("# ")
            Fmt.Subheading -> l.startsWith("## ")
            Fmt.Bullet -> l.startsWith("- ") || l.startsWith("* ")
            Fmt.Numbered -> numbered.containsMatchIn(l)
            else -> l.startsWith(fmt.marker)
        }
        val remove = lines.all(::has)
        val newLines = lines.mapIndexed { i, l ->
            val bare = strip(l)
            when {
                remove -> bare
                fmt == Fmt.Numbered -> "${i + 1}. $bare"
                else -> fmt.marker + bare
            }
        }
        val replaced = newLines.joinToString("\n")
        val nt = t.substring(0, start) + replaced + t.substring(endIdx)
        val delta = replaced.length - (endIdx - start)
        val cursor = if (v.selection.collapsed) (v.selection.start + delta).coerceIn(start, start + replaced.length)
        else start + replaced.length
        return TextFieldValue(nt, if (v.selection.collapsed) TextRange(cursor) else TextRange(start, cursor))
    }

    /**
     * Keeps lists going when you press enter, and ends them when you press enter on an empty
     * item. Returns null when nothing special should happen.
     */
    fun continueList(old: TextFieldValue, new: TextFieldValue): TextFieldValue? {
        if (new.text.length != old.text.length + 1 || !new.selection.collapsed) return null
        val pos = new.selection.start
        if (pos == 0 || new.text[pos - 1] != '\n') return null
        val prevStart = new.text.lastIndexOf('\n', pos - 2).let { it + 1 }
        val prevLine = new.text.substring(prevStart, pos - 1)
        val prefix = when {
            prevLine.startsWith("- ") -> "- "
            prevLine.startsWith("* ") -> "* "
            prevLine.startsWith("> ") -> "> "
            else -> numbered.find(prevLine)?.let { "${it.groupValues[1].toInt() + 1}. " }
        } ?: return null
        val prevPrefixLen = if (numbered.containsMatchIn(prevLine) && !prevLine.startsWith("- ")) numbered.find(prevLine)!!.value.length else prefix.length
        return if (prevLine.length <= prevPrefixLen) {
            // Empty list item: end the list.
            val nt = new.text.substring(0, prevStart) + new.text.substring(pos)
            TextFieldValue(nt, TextRange(prevStart))
        } else {
            val nt = new.text.substring(0, pos) + prefix + new.text.substring(pos)
            TextFieldValue(nt, TextRange(pos + prefix.length))
        }
    }
}
