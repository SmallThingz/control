package dev.aicore.app.phone.crossapp

import dev.aicore.app.phone.UiActionObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossAppActionObservationTest {
    @Test fun latePlatformAcknowledgementAndTimeoutProduceOneUnknownInEitherOrder() {
        for (platformReplyFirst in listOf(true, false)) {
            var now = 19L
            val observation = observation { now }
            assertTrue(observation.tryDispatch())
            now = 20L
            val receipts = mutableListOf<CrossAppOutcome>()
            val platformReply = { observation.finish(CrossAppOutcome.COMPLETED)?.let { receipts.add(it.outcome) } }
            val timeout = { observation.finish(CrossAppOutcome.CANCELLED, timedOut = true)?.let { receipts.add(it.outcome) } }
            if (platformReplyFirst) {
                platformReply()
                timeout()
            } else {
                timeout()
                platformReply()
            }
            assertEquals(listOf(CrossAppOutcome.UNKNOWN), receipts)
        }
    }

    @Test fun expiryBeforeDispatchCancelsTheRequestAndRejectsInput() {
        var now = 19L
        val observation = observation { now }
        now = 20L
        assertFalse(observation.tryDispatch())
        assertEquals(CrossAppOutcome.CANCELLED, observation.finish(CrossAppOutcome.CANCELLED, timedOut = true)?.outcome)
        assertNull(observation.finish(CrossAppOutcome.UNAVAILABLE))
        assertFalse(observation.tryDispatch())
    }

    @Test fun aLateSnapshotCancelsWithoutReportingUnknownInput() {
        val observation = observation { 20L }
        assertEquals(CrossAppOutcome.CANCELLED, observation.finish(CrossAppOutcome.COMPLETED)?.outcome)
    }

    @Test fun cleanupSuppressesLateCallbacksAndDisablesAnyFurtherDispatch() {
        for (dispatched in listOf(false, true)) {
            val observation = observation { 19L }
            if (dispatched) assertTrue(observation.tryDispatch())
            observation.close()
            assertFalse(observation.tryDispatch())
            assertNull(observation.finish(CrossAppOutcome.COMPLETED))
            assertNull(observation.finishCrossApp(null))
            assertNull(observation.finish(CrossAppOutcome.CANCELLED, timedOut = true))
        }
    }

    @Test fun aLostCallbackAfterInputCannotReportSafeToRetryUnavailable() {
        for (outcome in listOf(null, CrossAppOutcome.UNAVAILABLE, CrossAppOutcome.CANCELLED,
            CrossAppOutcome.DENIED, CrossAppOutcome.FAILED)) {
            val observation = observation { 19L }
            assertTrue(observation.tryDispatch())
            val receipt = observation.finishCrossApp(outcome)
            assertEquals(CrossAppOutcome.UNKNOWN, receipt?.outcome)
            assertEquals(false, receipt?.expired)
            assertNull(observation.finishCrossApp(CrossAppOutcome.COMPLETED))
            assertFalse(observation.tryDispatch())
        }
    }

    @Test fun aMissingCallbackBeforeInputIsUnavailableAndClosesDispatch() {
        val observation = observation { 19L }
        assertEquals(CrossAppOutcome.UNAVAILABLE, observation.finishCrossApp(null)?.outcome)
        assertFalse(observation.tryDispatch())
    }

    @Test fun aLostCallbackAtExpiryDistinguishesDispatchedInput() {
        for (dispatched in listOf(false, true)) {
            var now = 19L
            val observation = observation { now }
            if (dispatched) assertTrue(observation.tryDispatch())
            now = 20L
            val receipt = observation.finishCrossApp(null)
            assertEquals(if (dispatched) CrossAppOutcome.UNKNOWN else CrossAppOutcome.CANCELLED, receipt?.outcome)
            assertEquals(true, receipt?.expired)
            assertFalse(observation.tryDispatch())
        }
    }

    @Test fun aVerifiedCompletionBeforeDeadlineStaysCompletedAfterInput() {
        val observation = observation { 19L }
        assertTrue(observation.tryDispatch())
        assertEquals(CrossAppOutcome.COMPLETED, observation.finishCrossApp(CrossAppOutcome.COMPLETED)?.outcome)
    }

    private fun observation(elapsedRealtime: () -> Long) = UiActionObservation(20L, elapsedRealtime,
        cancelled = CrossAppOutcome.CANCELLED, unknown = CrossAppOutcome.UNKNOWN)
}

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

    @Test fun targetedNodeMatchesAcrossMovementButRejectsSemanticReplacement() {
        val moved = CrossAppBounds(100, 120, 140, 160)
        assertTrue(item.matches(item.copy(bounds = moved), allowMove = true))
        assertFalse(item.matches(item.copy(bounds = moved), allowMove = false))
        assertFalse(item.matches(item.copy(bounds = moved, label = "Another control"), allowMove = true))
        assertFalse(item.matches(item.copy(bounds = moved, path = listOf(1)), allowMove = true))
        assertFalse(item.matches(item.copy(bounds = moved, identity = ObservedIdentity(9)), allowMove = true))
        assertFalse(item.matches(item.copy(bounds = moved, inputFingerprint = "changed"), allowMove = true))
        assertFalse(item.matches(item.copy(bounds = moved, stateFingerprint = "new state"), allowMove = true))
        assertFalse(item.matches(item.copy(bounds = moved, actions = setOf(CrossAppOperation.SET_TEXT)), allowMove = true))
        val navigation = item.copy(navigation = true)
        assertFalse(navigation.matches(navigation, allowMove = true))
    }

    @Test fun targetIdentityKeepsDisplayUidAndWindowLifetimeSeparateFromBounds() {
        val identity = CrossAppWindowIdentity(3, 10032, 2, ObservedIdentity(8), "root-node")
        val target = window.copy(target = identity)
        assertTrue(target.matches(target.copy(bounds = CrossAppBounds(100, 200, 300, 400))))
        assertFalse(target.matches(target.copy(id = 2)))
        assertFalse(target.matches(target.copy(packageName = "other.app")))
        assertFalse(target.matches(target.copy(target = identity.copy(displayId = 4))))
        assertFalse(target.matches(target.copy(target = identity.copy(packageUid = 10033))))
        assertFalse(target.matches(target.copy(target = identity.copy(windowGeneration = 3))))
        assertFalse(target.matches(target.copy(target = identity.copy(root = ObservedIdentity(9)))))
    }

    @Test fun windowInventoryDistinguishesUnfocusedWindowsAndDropsExpiredOrOldReferences() {
        val first = window.copy(target = CrossAppWindowIdentity(3, 10032, 1, ObservedIdentity(8), null))
        val second = first.copy(id = 2, target = first.target?.copy(root = ObservedIdentity(9)))
        val inventory = CrossAppWindowReferences()
        val items = inventory.share(listOf(
            CrossAppWindowObservation(first, 2, 0),
            CrossAppWindowObservation(second, 2, 0),
        ), 1)
        assertEquals(2, items.size)
        assertFalse(items[0].focused)
        assertTrue(items[1].focused)
        assertNotEquals(items[0].ref, items[1].ref)
        assertEquals(first, inventory.find(items[0].ref, 2)?.window)
        assertNull(CrossAppWindowReferences().find(items[0].ref, 2))
        val replacement = inventory.share(listOf(CrossAppWindowObservation(second, 2, 2)), 2).single()
        assertNull(inventory.find(items[0].ref, 2))
        assertEquals(second, inventory.find(replacement.ref, 3)?.window)
        val expiresAt = 2 + CrossAppReferences.lifetimeMillis
        assertEquals(expiresAt, inventory.find(replacement.ref, expiresAt - 1)?.expiresAt)
        assertNull(inventory.find(replacement.ref, 2 + CrossAppReferences.lifetimeMillis))
    }

    @Test fun snapshotsAndNodeActionsHaveDifferentRequestShapes() {
        assertNull(CrossAppRequest("one", CrossAppOperation.SNAPSHOT).ref)
        assertNull(CrossAppRequest("one", CrossAppOperation.WINDOWS).ref)
        assertEquals("window", CrossAppRequest("one", CrossAppOperation.SNAPSHOT, windowRef = "window").windowRef)
        assertThrows(IllegalArgumentException::class.java) {
            CrossAppRequest("one", CrossAppOperation.CLICK, "node", windowRef = "window")
        }
        assertThrows(IllegalArgumentException::class.java) {
            CrossAppRequest("one", CrossAppOperation.WINDOWS, windowRef = "window")
        }
        assertThrows(IllegalArgumentException::class.java) { CrossAppRequest("one", CrossAppOperation.CLICK) }
        assertThrows(IllegalArgumentException::class.java) { CrossAppRequest("one", CrossAppOperation.SNAPSHOT, "stale") }
    }
}

class CrossAppTextControlsTest {
    private object Identity : CrossAppNodeIdentity
    private val bounds = CrossAppBounds(0, 0, 100, 40)
    private val window = CrossAppWindow("owned.fixture", 1, bounds)

    @Test fun passwordVariationsAndSensitiveControlsNeverBecomeEditable() {
        assertTrue(ordinaryEditable(true, false, false, 1))
        assertFalse(ordinaryEditable(false, false, false, 1))
        assertFalse(ordinaryEditable(true, true, false, 1))
        assertFalse(ordinaryEditable(true, false, true, 1))
        for (type in listOf(0x81, 0x91, 0xe1, 0x12, 0x20081)) {
            assertFalse(ordinaryEditable(true, false, false, type))
        }
    }

    @Test fun fillingAndEnterRequireTheirOwnCurrentAdvertisedPermission() {
        val field = CrossAppNode(listOf(0), null, "fixture", "EditText", bounds, "Owned note",
            setOf(CrossAppOperation.SET_TEXT), Identity, "private-fingerprint")
        val references = CrossAppReferences()
        val shown = references.share(CrossAppInspection(window, listOf(field)), 0).items.single()
        val fill = CrossAppRequest("fill", CrossAppOperation.SET_TEXT, shown.ref, "ordinary note")
        assertEquals(field, references.find(fill, 1)?.node)
        assertNull(references.find(CrossAppRequest("enter", CrossAppOperation.PRESS_ENTER, shown.ref), 1))
        assertNull(references.find(CrossAppRequest("click", CrossAppOperation.CLICK, shown.ref), 1))
        assertFalse(field == field.copy(inputFingerprint = "changed-by-user"))
        references.clear()
        assertNull(references.find(fill, 2))
        references.share(CrossAppInspection(window, listOf(field.copy(actions = setOf(CrossAppOperation.PRESS_ENTER)))), 3)
        assertNull(references.find(fill, 4))
    }

    @Test fun textPayloadCannotRideOnAnotherOperationOrContainControlInput() {
        val ref = "fixture-ref"
        assertThrows(IllegalArgumentException::class.java) { CrossAppRequest("one", CrossAppOperation.SET_TEXT, ref) }
        assertThrows(IllegalArgumentException::class.java) { CrossAppRequest("one", CrossAppOperation.PRESS_ENTER, ref, "submit") }
        assertThrows(IllegalArgumentException::class.java) { CrossAppRequest("one", CrossAppOperation.SET_TEXT, ref, "bad\u0000text") }
        assertThrows(IllegalArgumentException::class.java) { CrossAppRequest("one", CrossAppOperation.SET_TEXT, ref, "x".repeat(4097)) }
        assertTrue(ordinaryUiText("owned\nfixture\ttext"))
        assertTrue(ordinaryUiText("😀".repeat(4096)))
    }

    @Test fun acceptedReplacementCompletesOnlyWhenTheFieldContainsTheRequestedText() {
        val requested = "abcdef"
        assertEquals(CrossAppOutcome.COMPLETED, textReplacementOutcome(requested) { requested })
        assertEquals(CrossAppOutcome.UNKNOWN, textReplacementOutcome(requested) { requested.take(4) })
        assertEquals(CrossAppOutcome.UNKNOWN, textReplacementOutcome(requested) { null })
        assertEquals(CrossAppOutcome.UNKNOWN, textReplacementOutcome(requested) { error("Node detached") })
        assertEquals(CrossAppOutcome.COMPLETED, textReplacementOutcome("") { "" })
        assertEquals(CrossAppOutcome.UNKNOWN, textReplacementOutcome("") { null })
    }
}
