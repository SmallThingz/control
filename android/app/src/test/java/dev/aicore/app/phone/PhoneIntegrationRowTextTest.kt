package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PhoneIntegrationRowTextTest {
    private val packageName = "example.integration"

    @Test fun descriptionReplacesPackageInTheCompactRow() {
        val text = phoneIntegrationRowText("Search saved recordings", packageName)
        assertEquals("Search saved recordings", text.summary)
        assertEquals(text.description, text.summary)
        assertFalse(text.summary.contains(packageName))
    }

    @Test fun absentOrNonDisplayableDescriptionShowsOnlyPackage() {
        for (description in listOf("", " \t\n", "\u0000\u202E\u202C\u2066\u2069")) {
            val text = phoneIntegrationRowText(description, packageName)
            assertEquals(packageName, text.summary)
            assertEquals("", text.description)
        }
    }

    @Test fun fullDescriptionIsRetainedForDetailsRatherThanClippedToPreviewLines() {
        val description = "A useful integration. ".repeat(20).trim()
        val text = phoneIntegrationRowText(description, packageName)
        assertEquals(description, text.description)
        assertEquals(description, text.summary)
    }

    @Test fun displayAndDetailsShareTheExistingUnicodeAndByteBound() {
        val retained = "😀".repeat(127) + "é"
        val text = phoneIntegrationRowText(retained + "€".repeat(100), packageName)
        assertEquals(retained, text.description)
        assertEquals(retained, text.summary)
    }
}
