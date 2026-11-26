package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserTabOrderTest {
    @Test
    fun movesForwardAfterTargetAndBackwardBeforeTarget() {
        val tabs = mutableListOf("A", "B", "C", "D")
        assertTrue(moveBrowserTab(tabs, "A", "C"))
        assertEquals(listOf("B", "C", "A", "D"), tabs)
        assertTrue(moveBrowserTab(tabs, "D", "C"))
        assertEquals(listOf("B", "D", "C", "A"), tabs)
        assertTrue(moveBrowserTab(tabs, "A", "B"))
        assertEquals(listOf("A", "B", "D", "C"), tabs)
    }

    @Test
    fun adjacentAccessibleMovesWorkAcrossRowBoundaries() {
        val tabs = mutableListOf(0, 1, 2, 3, 4, 5)
        assertTrue(moveBrowserTab(tabs, 1, 2))
        assertEquals(listOf(0, 2, 1, 3, 4, 5), tabs)
        assertTrue(moveBrowserTab(tabs, 1, 2))
        assertEquals((0..5).toList(), tabs)
    }

    @Test
    fun missingClosedAndSelfKeysDoNotChangeOrder() {
        val tabs = mutableListOf("A", "B", "C")
        assertFalse(moveBrowserTab(tabs, "A", "A"))
        assertFalse(moveBrowserTab(tabs, "closed", "B"))
        assertFalse(moveBrowserTab(tabs, "A", "closed"))
        assertEquals(listOf("A", "B", "C"), tabs)
        assertFalse(moveBrowserTab(mutableListOf(), "A", "B"))
        assertFalse(moveBrowserTab(mutableListOf("A"), "A", "A"))
    }

    @Test
    fun allSourceAndTargetSlotsRetainIdentityPayloadAndUnaffectedOrder() {
        class Tab(val title: String, val page: Any = Any(), val draft: Any = Any())
        for (size in 1..8) for (from in 0 until size) for (to in 0 until size) {
            // Equal titles are deliberately not tab identity.
            val original = List(size) { Tab("same title") }
            val tabs = original.toMutableList()
            val active = original[size / 2]
            assertEquals(from != to, moveBrowserTab(tabs, original[from], original[to]))
            assertSame(original[from], tabs[to])
            assertEquals(original.filter { it !== original[from] }, tabs.filter { it !== original[from] })
            assertEquals(size, tabs.size)
            assertEquals(size, tabs.toSet().size)
            assertSame(active, tabs[tabs.indexOf(active)])
            for (tab in original) {
                val retained = tabs.single { it === tab }
                assertSame(tab.page, retained.page)
                assertSame(tab.draft, retained.draft)
            }
        }
    }

    @Test
    fun sequentialRequestsResolveKeysAgainstCurrentOrder() {
        val tabs = mutableListOf("A", "B", "C", "D")
        moveBrowserTab(tabs, "A", "D")
        moveBrowserTab(tabs, "B", "A")
        assertEquals(listOf("C", "D", "A", "B"), tabs)
        tabs.remove("D")
        assertFalse(moveBrowserTab(tabs, "D", "B"))
        assertFalse(moveBrowserTab(tabs, "B", "D"))
        assertEquals(listOf("C", "A", "B"), tabs)
    }

    @Test
    fun closeAfterReorderRecordsNewSlotAndUndoRetainsHistoryAndProvenance() {
        val tabs = mutableListOf("A", "B", "C", "D")
        moveBrowserTab(tabs, "A", "C")
        val closed = ClosedBrowserTab<Any>()
        val history = Any()
        val provenance = BrowserPopupProvenance()
        closed.remember(tabs.indexOf("A"), false, true, history, provenance)
        tabs.remove("A")
        // Further moves must not consume or rewrite the existing undo entry.
        moveBrowserTab(tabs, "D", "B")
        assertTrue(closed.available)
        val saved = requireNotNull(closed.take())
        assertEquals(2, saved.index)
        assertSame(history, saved.history)
        assertSame(provenance, saved.popupProvenance)
        tabs.add(saved.insertionIndex(tabs.size), "A")
        assertEquals(listOf("D", "B", "A", "C"), tabs)
        assertFalse(closed.available)
    }

    @Test
    fun orderedSnapshotAndActiveIndexRoundTripAfterMovingActiveAndInactiveTabs() {
        val tabs = mutableListOf("A", "B", "C", "D")
        val active = "B"
        moveBrowserTab(tabs, active, "D")
        moveBrowserTab(tabs, "A", "C")
        // PhoneBrowserView.captureForRecreation uses this ordered list + active object's index.
        val savedTabs = tabs.toList()
        val savedActiveIndex = tabs.indexOf(active)
        val restored = savedTabs.toMutableList()
        assertEquals(listOf("C", "A", "D", "B"), restored)
        assertEquals(active, restored[savedActiveIndex])
    }
}
