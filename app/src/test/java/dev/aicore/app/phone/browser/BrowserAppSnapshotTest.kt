package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserAppSnapshotTest {
    private val app = BrowserApp("report", "Report", "<form><input></form>", "1".repeat(32))
    private val opened = BrowserAppSnapshot(app)

    @Test fun identicalPutAndTitleChangesKeepTheExistingDocument() {
        for (record in listOf(app.copy(), app.copy(title = "New title"))) {
            assertEquals(BrowserAppResolution.KEEP_VIEW,
                resolveBrowserApp(app.originId, opened, null, BrowserAppSnapshot(record)))
        }
    }

    @Test fun changedHtmlUnderSameInstallationRequiresANewDocument() {
        assertEquals(BrowserAppResolution.LOAD, resolveBrowserApp(app.originId, opened, null,
            BrowserAppSnapshot(app.copy(html = "<p>Updated</p>"))))
    }

    @Test fun deletionOrReinstallationReturnsToListFromViewerOrStaleRow() {
        val reinstalled = BrowserAppSnapshot(app.copy(originId = "2".repeat(32)))
        for (displayed in listOf(null, opened)) {
            assertEquals(BrowserAppResolution.RETURN_TO_LIST,
                resolveBrowserApp(app.originId, displayed, null, null))
            assertEquals(BrowserAppResolution.RETURN_TO_LIST,
                resolveBrowserApp(app.originId, displayed, null, reinstalled))
        }
    }

    @Test fun failedSnapshotRemainsLatchedUntilExplicitRetryOrChangedHtml() {
        assertEquals(BrowserAppResolution.WAIT_FOR_RETRY,
            resolveBrowserApp(app.originId, null, opened.revision, BrowserAppSnapshot(app.copy(title = "New title"))))
        assertEquals(BrowserAppResolution.LOAD,
            resolveBrowserApp(app.originId, null, null, opened))
        assertEquals(BrowserAppResolution.LOAD,
            resolveBrowserApp(app.originId, null, opened.revision, BrowserAppSnapshot(app.copy(html = "<p>Fixed</p>"))))
    }
}
