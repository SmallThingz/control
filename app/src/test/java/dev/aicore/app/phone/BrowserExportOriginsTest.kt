package dev.aicore.app.phone

import org.junit.Assert.assertEquals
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

    @Test fun boundsOriginsWithOneExtraEntryToDetectTruncation() {
        val stored = (0 until maxBrowserExportOrigins + 10).map { "https://site$it.example" }.toSet()

        assertEquals(maxBrowserExportOrigins + 1, browserExportOrigins(stored).size)
    }
}
