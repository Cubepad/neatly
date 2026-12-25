package com.example.neatly

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import com.example.neatly.data.Fmt
import com.example.neatly.data.RichColors
import com.example.neatly.data.RichText
import com.example.neatly.security.BackupCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Keeps the Android and Windows apps in step. fixtures/richtext.json records what this app does
 * with a set of tricky notes, and the Windows tests must get the same answers.
 *
 * If you change the format on purpose, run this with NEATLY_UPDATE_FIXTURES=1 to record the new
 * behaviour, then update the Windows app until its tests pass.
 */
class SharedFixturesTest {
    private val dir = File("../fixtures")
    private val update = System.getenv("NEATLY_UPDATE_FIXTURES") == "1"

    // Leave out non-Latin digits and unusual spaces: phones (ICU) and the .NET app treat them as digits
    // and spaces, but the desktop Java running this test doesn't, so it would record the wrong answer.
    private val texts = listOf(
        "", "plain", "**bold**", "*italic*", "***both***", "*a **b***", "**a *b* c**",
        "__under__ ~~strike~~ ==high== `code`", "word*mid*word", "2 * 3 * 4", "**open", "****", "* *", "__**nested ~~deep~~**__",
        "# Heading", "## Sub **bold**\nbody", "#no space", "- one\n- two\n- ", "* star\n* list", "> quote\n> more",
        "1. first\n2. second\n3. ", "99. x", "999. y", "1000. z",
        "\n", "\n\n- a\n\n", "trailing  ", "**bold **after", "**a\nb**",
        "see google.com, www.bbc.co.uk/news. (https://a.com/x?y=1) sam@gmail.com file.txt",
        "[[Shopping list]] and [[a]b]] [[]]", "[[**x**]] https://a.com/__b__",
        "emoji 😀 **😀 bold** é e\u0301 日本語 *斜体*", "tab\there", "win\r\nlines\r\n- item",
        "`**not bold**`", "==a== ==b==", "a_b__c__d", "- **bold** item\n- [[Link]]\n1. num",
    )

    private val colors = RichColors(Color(1, 0, 0), Color(2, 0, 0), Color(3, 0, 0), Color(4, 0, 0), Color(5, 0, 0))

    private fun name(s: SpanStyle): Fmt = when {
        s.fontFamily == FontFamily.Monospace -> Fmt.Code
        s.fontWeight == FontWeight.SemiBold -> Fmt.NoteLink
        s.background == colors.highlight -> Fmt.Highlight
        s.color == colors.quote -> Fmt.Quote
        s.color == colors.link && s.textDecoration != null -> Fmt.Link
        s.color == colors.link -> Fmt.Bullet // or Numbered: they look the same
        s.fontSize.isEm && s.fontSize.value > 1.4f -> Fmt.Heading
        s.fontSize.isEm -> Fmt.Subheading
        s.fontWeight == FontWeight.Bold -> Fmt.Bold
        s.fontStyle == FontStyle.Italic -> Fmt.Italic
        s.textDecoration == TextDecoration.Underline -> Fmt.Underline
        else -> Fmt.Strike
    }

    private fun q(s: String) = buildString {
        append('"')
        s.forEach { if (it in ' '..'~' && it != '"' && it != '\\') append(it) else append("\\u%04x".format(it.code)) }
        append('"')
    }
    private fun v(v: TextFieldValue?) = if (v == null) "null" else "[${q(v.text)},${v.selection.start},${v.selection.end}]"
    private fun <T> list(items: Iterable<T>, f: (T) -> String) = items.joinToString(",", "[", "]", transform = f)

    private fun case(t: String): String {
        val r = RichText.render(t, colors, null)
        val n = t.length
        val selections = listOf(0 to 0, n / 2 to n / 2, n to n, 0 to n, n / 3 to 2 * n / 3).distinct()
        val toggles = selections.flatMap { (a, b) -> Fmt.entries.filter { it.marker.isNotEmpty() }.map { Triple(a, b, it) } }
        return buildString {
            append("{\"text\":${q(t)},\n \"shown\":${q(r.text)},\"strip\":${q(RichText.strip(t))},\"links\":${list(RichText.links(t), ::q)},\n")
            append(" \"spans\":${list(r.spanStyles.map { "[${it.start},${it.end},\"${name(it.item)}\"]" }.sorted()) { it }},\n")
            append(" \"active\":${list(0..n) { p -> list(RichText.activeAt(t, TextRange(p)).map { it.name }.sorted(), ::q) }},\n")
            append(" \"pairs\":${list(0..n) { p -> list(RichText.emptyPairAt(TextFieldValue(t, TextRange(p)))) { "${it.first}" } }},\n")
            append(" \"enter\":${list(0..n) { p ->
                val new = TextFieldValue(t.substring(0, p) + "\n" + t.substring(p), TextRange(p + 1))
                v(RichText.continueList(TextFieldValue(t, TextRange(p)), new))
            }},\n")
            append(" \"toggles\":${list(toggles) { (a, b, f) ->
                val value = TextFieldValue(t, TextRange(a, b))
                val inline = f <= Fmt.Code
                "\n  [$a,$b,\"$f\",${v(if (inline) RichText.toggleInline(value, f) else RichText.toggleLine(value, f))}]"
            }}}")
        }
    }

    @Test fun richTextMatchesFixtures() {
        val now = texts.joinToString(",\n", "[\n", "\n]\n", transform = ::case)
        val file = File(dir, "richtext.json")
        if (update) file.writeText(now)
        assertEquals(file.readText().replace("\r\n", "\n"), now)
    }

    /** Both apps must open each other's encrypted backups. */
    @Test fun encryptedBackupsOpen() {
        val plain = File(dir, "backup.json").readText().replace("\r\n", "\n").toByteArray()
        val android = File(dir, "backup-android.neatly")
        if (update && !android.exists()) android.writeBytes(BackupCrypto.encrypt(plain, PASSWORD))
        assertArrayEquals(plain, BackupCrypto.decrypt(android.readBytes(), PASSWORD))
        assertArrayEquals(plain, BackupCrypto.decrypt(File(dir, "backup-windows.neatly").readBytes(), PASSWORD))
    }

    private companion object {
        /** Protects sample data only. */
        const val PASSWORD = "sample-påssword"
    }
}
