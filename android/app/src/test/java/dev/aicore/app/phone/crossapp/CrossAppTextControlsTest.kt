package dev.aicore.app.phone.crossapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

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
