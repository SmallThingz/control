package dev.aicore.app.phone.crossapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossAppReferencesTest {
    private data class ObservedIdentity(val id: Int) : CrossAppNodeIdentity

    private val bounds = CrossAppBounds(0, 0, 40, 40)
    private val window = CrossAppWindow("example.app", 1, bounds)
    private val item = CrossAppNode(listOf(0), null, null, "Button", bounds, "Open", setOf(CrossAppOperation.CLICK), ObservedIdentity(1))

    @Test fun approvesOnlyActionsPublishedForTheReference() {
        val references = CrossAppReferences()
        val preview = references.share(CrossAppInspection(window, listOf(item)), 0).items.single()
        assertEquals("Open", preview.label)
        assertEquals(setOf(CrossAppOperation.CLICK), preview.actions)
        assertEquals(item, references.find(CrossAppRequest("one", CrossAppOperation.CLICK, preview.ref), 1)?.node)
        assertNull(references.find(CrossAppRequest("two", CrossAppOperation.SCROLL_FORWARD, preview.ref), 1))
    }

    @Test fun newWindowOrRevocationInvalidatesPublishedReferences() {
        val references = CrossAppReferences()
        val old = references.share(CrossAppInspection(window, listOf(item)), 0).items.single()
        val oldReference = checkNotNull(references.find(CrossAppRequest("one", CrossAppOperation.CLICK, old.ref), 1))
        val replacementWindow = window.copy(id = 2)
        val replacement = references.share(CrossAppInspection(replacementWindow, listOf(item)), 1).items.single()
        assertNotEquals(old.ref, replacement.ref)
        assertFalse(references.retains(oldReference, 2))
        assertNull(references.find(CrossAppRequest("one", CrossAppOperation.CLICK, old.ref), 2))
        assertEquals(replacementWindow, references.find(CrossAppRequest("two", CrossAppOperation.CLICK, replacement.ref), 2)?.window)
        references.clear()
        assertNull(references.find(CrossAppRequest("two", CrossAppOperation.CLICK, replacement.ref), 2))
    }

    @Test fun heldReferencesExpireAndDoNotTransferBetweenSessions() {
        val references = CrossAppReferences()
        val inspection = CrossAppInspection(window, listOf(item))
        val preview = references.share(inspection, 100).items.single()
        val request = CrossAppRequest("one", CrossAppOperation.CLICK, preview.ref)
        val authority = checkNotNull(references.find(request, 100))
        val otherSession = CrossAppReferences().apply { share(inspection, 100) }
        assertFalse(otherSession.retains(authority, 100))
        assertTrue(references.retains(authority, authority.expiresAt - 1))
        assertFalse(references.retains(authority, authority.expiresAt))
        assertNull(references.find(request, authority.expiresAt))
    }

    @Test fun anotherFocusedAppCannotReuseAReferenceEvenWithTheSameWindowAndControl() {
        val references = CrossAppReferences()
        val first = references.share(CrossAppInspection(window, listOf(item)), 0).items.single()
        val old = checkNotNull(references.find(CrossAppRequest("old", CrossAppOperation.CLICK, first.ref), 1))
        references.clear()
        val nextWindow = window.copy(packageName = "other.app")
        val next = references.share(CrossAppInspection(nextWindow, listOf(item)), 2).items.single()
        assertFalse(references.retains(old, 3))
        assertNull(references.find(CrossAppRequest("stale", CrossAppOperation.CLICK, first.ref), 3))
        assertEquals(nextWindow, references.find(CrossAppRequest("new", CrossAppOperation.CLICK, next.ref), 3)?.window)
    }

    @Test fun sameLayoutDoesNotProveIdentityAndAmbiguousControlsAreOmitted() {
        val replacement = item.copy(identity = ObservedIdentity(2))
        assertNotEquals(item, replacement)
        assertEquals(emptyList<CrossAppNode>(), listOf(item, replacement.copy(label = " open ")).unambiguous(12))
        assertEquals(emptyList<CrossAppNode>(), listOf(item, item.copy(label = "Next")).unambiguous(12))
        assertEquals(listOf(item), listOf(item, replacement.copy(label = "Next")).unambiguous(1))
    }

    @Test fun anAppControlLabelDoesNotHideSystemNavigation() {
        val navigation = item.copy(label = "System navigation", identity = ObservedIdentity(2), navigation = true,
            actions = setOf(CrossAppOperation.BACK, CrossAppOperation.HOME, CrossAppOperation.RECENTS))
        val button = item.copy(label = "System navigation")
        val duplicate = button.copy(identity = ObservedIdentity(3))

        assertEquals(listOf(navigation, button), listOf(navigation, button).unambiguous(12))
        assertEquals(listOf(navigation), listOf(navigation, button, duplicate).unambiguous(12))
    }

    @Test fun snapshotsAndNodeActionsHaveDifferentRequestShapes() {
        assertNull(CrossAppRequest("one", CrossAppOperation.SNAPSHOT).ref)
        assertThrows(IllegalArgumentException::class.java) { CrossAppRequest("one", CrossAppOperation.CLICK) }
        assertThrows(IllegalArgumentException::class.java) { CrossAppRequest("one", CrossAppOperation.SNAPSHOT, "stale") }
    }
}
