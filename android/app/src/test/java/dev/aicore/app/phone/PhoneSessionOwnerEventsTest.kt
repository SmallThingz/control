package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test

class PhoneSessionOwnerEventsTest {
    @Test fun committedSettingsEventCannotWakeOrCloseSuccessor() {
        val pending = mutableListOf<() -> Unit>()
        var oldEvents = 0
        var newEvents = 0
        val old = PhoneCommittedSettingsEvents.observe { current ->
            pending.add { if (current()) oldEvents++ }
        }
        val successor = try {
            assertTrue(old.isCurrent())
            PhoneCommittedSettingsEvents.changed()
            assertEquals(1, pending.size)
            PhoneCommittedSettingsEvents.observe { current ->
                pending.add { if (current()) newEvents++ }
            }
        } finally { old.close() }
        try {
            assertFalse(old.isCurrent()); assertTrue(successor.isCurrent())
            pending.removeAt(0).invoke()
            assertEquals(0, oldEvents)
            assertEquals(0, newEvents)
            PhoneCommittedSettingsEvents.changed()
            pending.removeAt(0).invoke()
            assertEquals(1, newEvents)
            PhoneCommittedSettingsEvents.changed()
            successor.close()
            pending.removeAt(0).invoke()
            assertEquals(1, newEvents)
            PhoneCommittedSettingsEvents.changed()
            assertTrue(pending.isEmpty())
        } finally { successor.close() }
    }

    @Test fun advisoryFailureCannotMaskCommitAndSameStaticStateIsObservableAfterLoss() {
        val failing = PhoneCommittedSettingsEvents.observe { error("owned queue failure") }
        try {
            PhoneCommittedSettingsEvents.changed() // advisory failure is contained
            assertTrue(failing.isCurrent())
        } finally { failing.close() }
        var listener = true
        val queued = mutableListOf<() -> Unit>()
        var deliveries = 0
        val events = PhoneStaticStateEvents<String> { listener }
        val registration = events.observe("owned-test") { _, current ->
            queued.add { if (current()) deliveries++ }
        }
        try {
            events.publish("connecting")
            listener = false
            events.publish("connecting")
            queued.removeAt(0).invoke()
            assertEquals(0, deliveries)
            listener = true
            events.publish("connecting")
            queued.removeAt(0).invoke()
            assertEquals(1, deliveries)
            events.publish("connecting")
            assertTrue(queued.isEmpty())
        } finally { registration.close() }
    }

    @Test fun staticStateChecksOriginalCredentialAndRegistrationAfterQueuedDelivery() {
        var listener: String? = "owned-test-1"
        var quick = false
        val events = PhoneStaticStateEvents<String> { !quick && listener == it }
        val pending = mutableListOf<() -> Unit>()
        val originalStates = mutableListOf<String>()
        val successorStates = mutableListOf<String>()
        val original = events.observe("owned-test-1") { state, current ->
            pending.add { if (current()) originalStates.add(state) }
        }
        events.publish("starting"); events.publish("starting")
        assertEquals(1, pending.size)
        listener = "owned-test-2"
        events.publish("connected") // not an original static owner
        assertEquals(1, pending.size)
        pending.removeAt(0).invoke()
        assertTrue(originalStates.isEmpty())

        val successor = events.observe("owned-test-2") { state, current ->
            pending.add { if (current()) successorStates.add(state) }
        }
        original.close()
        try {
            events.publish("connected"); events.publish("connected")
            assertEquals(1, pending.size)
            pending.removeAt(0).invoke()
            assertEquals(listOf("connected"), successorStates)
            events.publish("retrying")
            quick = true
            pending.removeAt(0).invoke()
            events.publish("stopped") // Quick must never publish static status
            assertTrue(pending.isEmpty())
            quick = false
            events.publish("starting")
            pending.removeAt(0).invoke()
            assertEquals(listOf("connected", "starting"), successorStates)
            events.publish("connected")
            successor.close()
            pending.removeAt(0).invoke()
            assertEquals(listOf("connected", "starting"), successorStates)
        } finally { successor.close() }
    }
}
