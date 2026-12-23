package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BrowserExportOriginsTest {
    @Test fun exportsOnlyCanonicalHttpsOriginsInStableOrder() {
        val stored = linkedSetOf(
            "https://z.example:8443",
            "https://a.example",
            "https://a.example/path",
            "https://a.example?q=synthetic",
            "https://a.example#synthetic",
            "https://user@a.example",
            "http://a.example",
            "https://a.example:443",
        )

        assertEquals(listOf("https://a.example", "https://z.example:8443"), browserExportOrigins(stored))
    }

    @Test fun acceptsAnExceptionOnlyWhenItCanRoundTripThroughTheArchive() {
        val stored = (0 until maxBrowserExportOrigins - 1).map { "https://site$it.example" }.toSet()
        val origin = "https://new.example"
        val updated = checkNotNull(browserAdExceptionsAfterChange(stored, origin, blockAds = false))

        assertEquals(maxBrowserExportOrigins, updated.size)
        assertEquals(updated, exportBrowserAdExceptions(updated).toSet())
        assertNull(browserAdExceptionsAfterChange(updated, "https://extra.example", blockAds = false))
        assertEquals(updated, browserAdExceptionsAfterChange(updated, origin, blockAds = false))
        assertNull(browserAdExceptionsAfterChange(emptySet(), "$origin/path", blockAds = false))
    }

    @Test fun legacyExceptionsRemainRemovableAboveTheArchiveLimit() {
        val stored = (0 until maxBrowserExportOrigins + 2).map { "https://site$it.example" }.toSet()

        val updated = checkNotNull(browserAdExceptionsAfterChange(stored, "https://site0.example", blockAds = true))
        assertEquals(maxBrowserExportOrigins + 1, updated.size)
        assertNull(browserAdExceptionsAfterChange(updated, "https://extra.example", blockAds = false))
        assertThrows(IllegalArgumentException::class.java) { exportBrowserAdExceptions(updated) }

        val atLimit = checkNotNull(browserAdExceptionsAfterChange(updated, "https://site1.example", blockAds = true))
        assertEquals(maxBrowserExportOrigins, atLimit.size)
        assertEquals(atLimit, exportBrowserAdExceptions(atLimit).toSet())
    }

    @Test fun boundsOriginsWithOneExtraEntryToDetectTruncation() {
        val stored = (0 until maxBrowserExportOrigins + 10).map { "https://site$it.example" }.toSet()

        assertEquals(maxBrowserExportOrigins + 1, browserExportOrigins(stored).size)
    }
}
