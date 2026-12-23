package com.example.neatly

import com.example.neatly.data.RichText
import com.example.neatly.security.DatabaseKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceTest {
    /** Must match what SQLCipher works out itself (PBKDF2-HMAC-SHA512, 256,000 rounds). */
    @Test fun fastKeyMatchesSqlCipherDerivation() {
        assertEquals(
            "x'c9001dc16ec998bc0b0b4f59a67ef57afceea1b10f59f8e7685d6ba7e22113be'",
            DatabaseKey.derive("0123456789abcdef".repeat(4), ByteArray(16) { it.toByte() }),
        )
    }

    @Test fun previewKeepsShortNotesWhole() {
        assertEquals("one\ntwo", RichText.previewSource("\n one\ntwo \n", 8))
        assertEquals("", RichText.previewSource("  \n ", 8))
    }

    @Test fun previewStopsJustPastTheVisibleLines() {
        val lines = (1..50).joinToString("\n") { "line $it" }
        assertEquals(5, RichText.previewSource(lines, 4).lines().size)
        assertTrue(RichText.previewSource("x".repeat(100_000), 4).length <= 1_000)
    }

    @Test fun firstLinkMatchesFullSearch() {
        val text = "see a file.txt, then example.com/page and https://b.org"
        assertEquals(RichText.links(text).first(), RichText.firstLink(text))
        assertNull(RichText.firstLink("no links here"))
    }
}
