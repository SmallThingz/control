package dev.aicore.app.phone.mcp

import dev.aicore.app.phone.phoneIntegrationRowText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure production-entry regressions: no Android/provider discovery or grants. */
class AndroidMcpDescriptionFunctionalEmptyTest {
    @Test fun formatOnlyDescriptionsAreEmpty() {
        for (value in listOf("\u200B", "\uFEFF", "\u200C\u200D", "\u061C\u200E\u200F",
            "\u2060\u00AD", "\uD834\uDD73", "\uDB40\uDC01\uDB40\uDC20\uDB40\uDC7F")) {
            assertEquals("All-format metadata must be empty", "", normalizeAndroidMcpDescription(value))
        }
    }

    @Test fun whitespaceAndDroppedControlsDoNotMakeFormatsMeaningful() {
        assertEquals("", normalizeAndroidMcpDescription(" \t\u200B\u00A0\uFEFF\u3000\u200D\n"))
        assertEquals("", normalizeAndroidMcpDescription("\u202E\u200B\u0000\u2066\uFEFF\u2069"))
    }

    @Test fun meaningfulUnicodeKeepsItsFormattingSequences() {
        for (value in listOf(
            "👩\u200D💻", "👨\u200D👩\u200D👧\u200D👦", // Emoji ZWJ sequences.
            "می\u200Cروم", "क्\u200Dष", // Persian ZWNJ and Devanagari ZWJ.
            "\u061Cالعربية", "\u200Fשלום\u200E", "left\u2060right",
            "\uFEFFtext\u200B", "e\u0301", "🏴\uDB40\uDC67\uDB40\uDC62\uDB40\uDC7F",
        )) {
            assertEquals(value, normalizeAndroidMcpDescription(value))
        }
        assertEquals("\u200B text \uFEFF", normalizeAndroidMcpDescription("\u200B\ttext\n\uFEFF"))
    }

    @Test fun onlyRetainedContentCanMakeADescriptionMeaningful() {
        // 171 three-byte formats exhaust the byte ceiling before the visible suffix.
        assertEquals("", normalizeAndroidMcpDescription("\u200B".repeat(171) + "visible beyond budget"))
        // The visible suffix is outside the existing bounded input prefix.
        assertEquals("", normalizeAndroidMcpDescription("\u0000".repeat(4095) + "\u200Bvisible"))
        assertEquals("", normalizeAndroidMcpDescription("\u0000".repeat(4096) + "visible"))
    }

    @Test fun meaningfulFormattingStillUsesExistingByteAndCharacterBudgets() {
        val atByteLimit = "\u200B".repeat(170) + "ab"
        assertEquals(512, atByteLimit.toByteArray(Charsets.UTF_8).size)
        assertEquals(atByteLimit, normalizeAndroidMcpDescription(atByteLimit + "tail"))
        val atCharacterLimit = "x".repeat(499) + "\u200D"
        assertEquals(500, atCharacterLimit.codePointCount(0, atCharacterLimit.length))
        assertEquals(atCharacterLimit, normalizeAndroidMcpDescription(atCharacterLimit + "tail"))
        assertTrue(atCharacterLimit.toByteArray(Charsets.UTF_8).size <= 512)
    }

    @Test fun formatOnlyDescriptionFallsBackThroughActualRowText() {
        for (description in listOf("\u200B", "\uFEFF", " \u200D\u200C\u00A0")) {
            val row = phoneIntegrationRowText(description, "example.synthetic.integration")
            assertEquals("example.synthetic.integration", row.summary)
            assertEquals("", row.description)
        }
        val meaningful = "👩\u200D💻 tools"
        val row = phoneIntegrationRowText(meaningful, "example.synthetic.integration")
        assertEquals(meaningful, row.summary)
        assertEquals(meaningful, row.description)
    }

    @Test fun normalizedMixedFormattingIsStable() {
        for (raw in listOf("\u200B", " \uFEFF\t", "\u200B useful\ntext \u200D",
            "👩\u200D💻 ".repeat(100), "می\u200Cروم ".repeat(100))) {
            val normalized = normalizeAndroidMcpDescription(raw)
            assertEquals(normalized, normalizeAndroidMcpDescription(normalized))
            assertTrue(normalized.codePointCount(0, normalized.length) <= 500)
            assertTrue(normalized.toByteArray(Charsets.UTF_8).size <= 512)
        }
    }
}
