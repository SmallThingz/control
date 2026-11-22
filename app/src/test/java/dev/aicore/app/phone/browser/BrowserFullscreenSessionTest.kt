package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserFullscreenSessionTest {
    @Test
    fun hostExitRestoresBrowserBeforeCallbackAndSurvivesAReentrantHide() {
        val events = mutableListOf<String>()
        val owner = Any()
        val session = BrowserFullscreenSession<Any> { events += "restore" }
        assertTrue(session.show(owner, admitted = true) {
            events += "exit"
            assertFalse(session.dismiss(owner, requestExit = false))
        })

        assertTrue(session.dismiss())
        assertFalse(session.dismiss())
        assertFalse(session.isShowing)
        assertEquals(listOf("restore", "exit"), events)
    }

    @Test
    fun websiteExitClearsItsOwnViewWithoutRequestingAnotherExit() {
        var restored = 0
        var exitRequests = 0
        val session = BrowserFullscreenSession<Any> { restored++ }
        val activeTab = Any()
        assertTrue(session.show(activeTab, admitted = true) { exitRequests++ })

        assertFalse(session.dismiss(Any(), requestExit = false))
        assertTrue(session.isShowing)
        assertTrue(session.dismiss(activeTab, requestExit = false))
        assertFalse(session.isShowing)
        assertEquals(1, restored)
        assertEquals(0, exitRequests)
    }

    @Test
    fun sameDocumentHistoryChangesKeepFullscreenUntilItsDocumentNavigates() {
        var restored = 0
        var closed = 0
        val session = BrowserFullscreenSession<Any> { restored++ }
        val page = Any()
        assertTrue(session.show(page, admitted = true) { closed++ })

        session.navigationStarted(page, sameDocument = true)
        session.navigationStarted(page, sameDocument = true)
        session.navigationStarted(Any(), sameDocument = false)
        assertTrue(session.isShowing)
        assertEquals(0, restored)
        assertEquals(0, closed)

        session.navigationStarted(page, sameDocument = false)
        assertFalse(session.isShowing)
        assertEquals(1, restored)
        assertEquals(1, closed)
    }

    @Test
    fun backgroundAndOverlappingRequestsAreRejectedWithoutReleasingTheActiveView() {
        val events = mutableListOf<String>()
        val session = BrowserFullscreenSession<Any> { events += "restore" }
        val activeTab = Any()
        val backgroundTab = Any()

        assertFalse(session.show(backgroundTab, admitted = false) { events += "background" })
        assertFalse(session.isShowing)
        assertTrue(session.show(activeTab, admitted = true) { events += "exit active" })
        assertFalse(session.show(backgroundTab, admitted = true) { events += "overlapping" })
        assertFalse(session.dismiss(backgroundTab))
        assertTrue(session.isShowing)

        assertTrue(session.dismiss(activeTab))
        assertEquals(listOf("background", "overlapping", "restore", "exit active"), events)
    }
}
