package dev.aicore.app.phone.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidMcpDescriptionTest {
    @Test fun absentOrWhitespaceOnlyDescriptionIsEmpty() {
        assertEquals("", normalizeAndroidMcpDescription(""))
        assertEquals("", normalizeAndroidMcpDescription(" \t\n\r\u0085\u00a0\u2007\u202f\u3000"))
    }

    @Test fun collapsesAllUnicodeWhitespaceToAsciiSpaces() {
        val whitespace = listOf(
            0x09, 0x0a, 0x0b, 0x0c, 0x0d, 0x20, 0x85, 0xa0, 0x1680,
            0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006,
            0x2007, 0x2008, 0x2009, 0x200a, 0x2028, 0x2029, 0x202f, 0x205f, 0x3000,
        ).map { it.toChar() }.joinToString("")
        assertEquals("first second", normalizeAndroidMcpDescription("${whitespace}first${whitespace}second$whitespace"))
    }

    @Test fun removesNonWhitespaceIsoControls() {
        val controls = ((0..0x1f) + (0x7f..0x9f)).filter { it !in 0x09..0x0d && it != 0x85 }
            .map { it.toChar() }.joinToString("")
        assertEquals("firstsecond", normalizeAndroidMcpDescription("first${controls}second"))
    }

    @Test fun removesBidiFormattingWithoutRemovingVisibleText() {
        val bidi = ((0x202a..0x202e) + (0x2066..0x2069)).map { it.toChar() }.joinToString("")
        assertEquals("firstשלום second", normalizeAndroidMcpDescription("${bidi}first${bidi}שלום $bidi second$bidi"))
        assertEquals("", normalizeAndroidMcpDescription(bidi))
    }

    @Test fun leavesLinksMarkupAndCommandLikeTextAsLiteralText() {
        val literal = "[Tools](https://example.invalid) <b>hello</b> ; run --tool"
        assertEquals(literal, normalizeAndroidMcpDescription(literal))
    }

    @Test fun preservesVisibleUnicodeWithoutChangingNormalization() {
        val value = "Café e\u0301 東京 שלום 😀"
        assertEquals(value, normalizeAndroidMcpDescription(value))
    }

    @Test fun truncatesLongAsciiDescriptionAt512Bytes() {
        assertEquals("x".repeat(512), normalizeAndroidMcpDescription("x".repeat(100_000)))
    }

    @Test fun truncatesMultibyteTextOnlyAtFullCodePoints() {
        for (point in listOf("é", "€", "😀")) {
            val size = point.toByteArray(Charsets.UTF_8).size
            val expected = point.repeat(512 / size)
            assertEquals(expected, normalizeAndroidMcpDescription(point.repeat(600)))
            for (remaining in 0..size) {
                val prefix = "x".repeat(512 - remaining)
                assertEquals(
                    prefix + if (remaining == size) point else "",
                    normalizeAndroidMcpDescription(prefix + point + "tail"),
                )
            }
        }
    }

    @Test fun doesNotSkipAnOversizedCodePointToAppendLaterText() {
        assertEquals("x".repeat(511), normalizeAndroidMcpDescription("x".repeat(511) + "😀a"))
    }

    @Test fun normalizationPrecedesTheByteBudget() {
        val value = "\u2066\u0000\u3000".repeat(600) + "x".repeat(512)
        assertEquals("x".repeat(512), normalizeAndroidMcpDescription(value))
    }

    @Test fun trimsTrailingSpaceAfterTruncation() {
        val prefix = "x".repeat(510)
        assertEquals(prefix, normalizeAndroidMcpDescription(prefix + "\u3000😀"))
        assertEquals(prefix + " y", normalizeAndroidMcpDescription(prefix + "\u3000y"))
    }

    @Test fun discardsUnpairedSurrogatesAndPreservesPairs() {
        assertEquals("a😀b", normalizeAndroidMcpDescription("\ud800a😀b\udc00"))
    }

    @Test fun normalizedOutputIsStableAndWithinUtf8Limit() {
        val value = ("\u2066one\u2069\u00a0😀\n\u0000€\u3000").repeat(300)
        val normalized = normalizeAndroidMcpDescription(value)
        assertEquals(normalized, normalizeAndroidMcpDescription(normalized))
        assertTrue(normalized.toByteArray(Charsets.UTF_8).size <= 512)
        assertEquals(normalized, normalized.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8))
    }
}
