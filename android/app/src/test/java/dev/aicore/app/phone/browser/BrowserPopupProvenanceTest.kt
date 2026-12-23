package dev.aicore.app.phone.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPopupProvenanceTest {
    @Test
    fun undoneAutomaticChildCannotOpenAnotherAndStillCountsForItsOpener() {
        val settings = BrowserContentSettings(javaScript = true, blockPopups = false)
        val parent = BrowserPopupProvenance()
        val child = parent.child(userGesture = false, operation = 7)
        val closed = ClosedBrowserTab<String>()
        closed.remember(0, false, true, "history", child)
        val restored = requireNotNull(closed.take()).popupProvenance

        assertTrue(restored.openedByPage)
        assertTrue(restored.isAutomaticPopup)
        assertFalse(settings.allowsPageWindow(userGesture = false, openerIsAutomaticPopup = restored.isAutomaticPopup))
        assertTrue(settings.allowsPageWindow(userGesture = true, openerIsAutomaticPopup = restored.isAutomaticPopup))
        assertFalse(settings.allowsPageWindow(userGesture = false,
            hasLiveAutomaticChild = restored.isAutomaticChildOf(parent, operation = 7, restoredOpener = false)))
        assertTrue(settings.allowsPageWindow(userGesture = false,
            hasLiveAutomaticChild = restored.isAutomaticChildOf(parent, operation = 8, restoredOpener = false)))
    }

    @Test
    fun recreatedParentCountsItsChildWithoutReusingAnyDocumentOperation() {
        val parent = BrowserPopupProvenance()
        val automaticChild = parent.child(userGesture = false, operation = 7)
        val gestureChild = parent.child(userGesture = true, operation = 7)
        assertTrue(automaticChild.isAutomaticChildOf(parent, operation = 0, restoredOpener = true))
        assertFalse(automaticChild.isAutomaticChildOf(BrowserPopupProvenance(), operation = 7, restoredOpener = true))
        assertFalse(gestureChild.isAutomaticChildOf(parent, operation = 7, restoredOpener = true))
        assertTrue(gestureChild.openedByPage)
        assertFalse(gestureChild.isAutomaticPopup)
        assertFalse(parent.openedByPage)
    }
}
