package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AppControlRecoveryTest {
    @Test fun anInteractiveWakeCanKeepCheckingUntilUnlockWithoutAdmittingInput() {
        val state = AppControlRecovery()
        assertFalse(state.canRetryReadiness(interactive = true))
        state.acknowledgeInitial(true, 1)
        state.suspend()
        val suspend = requireNotNull(state.next())
        state.acknowledge(suspend, false, 2)
        assertFalse(state.canRetryReadiness(interactive = false))
        assertTrue(state.canRetryReadiness(interactive = true))
        assertNull(state.next())
        state.want(true)
        assertEquals(AppControlRecovery.Transition(true, 2), state.next())
        state.revoke()
        state.resetRetryDelay()
        assertFalse(state.canRetryReadiness(interactive = true))
        assertFalse(state.admitted)
    }

    @Test fun freshWakeResetsTheBoundedReadinessBackoff() {
        val state = admitted()
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L, 30000L, 30000L),
            List(7) { state.nextRetryDelay() })
        state.resetRetryDelay()
        assertEquals(1000L, state.nextRetryDelay())
        assertEquals(2000L, state.nextRetryDelay())
        assertEquals(7L, state.epoch)
        assertTrue(state.admitted)
    }

    @Test fun wakePreservesNativeRetriesAfterRevocationAndWithoutBackgroundAdmission() {
        val state = admitted()
        assertTrue(state.shouldRetryAfterWake(pendingRetry = false, background = true))
        assertFalse(state.shouldRetryAfterWake(pendingRetry = false, background = false))
        assertTrue(state.shouldRetryAfterWake(pendingRetry = true, background = false))
        state.revoke()
        state.resetRetryDelay()
        assertFalse(state.shouldRetryAfterWake(pendingRetry = false, background = true))
        assertTrue(state.shouldRetryAfterWake(pendingRetry = true, background = true))
        assertTrue(state.shouldRetryAfterWake(pendingRetry = true, background = false))
        assertFalse(state.admitted)
        assertEquals(1000L, state.nextRetryDelay())
    }

    @Test fun aSessionWithoutInitialAdmissionCannotCreateResumeRequests() {
        val state = AppControlRecovery()
        state.want(true)
        assertFalse(state.admitted)
        assertFalse(state.enabled)
        assertNull(state.next())
        state.suspend()
        state.want(true)
        assertNull(state.next())
    }

    @Test fun suspendAndResumeEachRetireThePreviousEpoch() {
        val state = admitted()
        state.suspend()
        val suspend = requireNotNull(state.next())
        assertEquals(AppControlRecovery.Transition(false, 7), suspend)
        state.acknowledge(suspend, false, 8)
        assertTrue(state.admitted)
        assertFalse(state.enabled)
        assertNull(state.next())
        state.want(true)
        val resume = requireNotNull(state.next())
        assertEquals(AppControlRecovery.Transition(true, 8), resume)
        state.acknowledge(resume, true, 9)
        assertTrue(state.enabled)
        assertEquals(9L, state.epoch)
        assertNull(state.next())
    }

    @Test fun disabledInitialReplyNeedsExplicitDormantAdmission() {
        val state = AppControlRecovery()
        assertThrows(IllegalArgumentException::class.java) { state.acknowledgeInitial(false, 7) }
        assertFalse(state.admitted)
        assertEquals(0L, state.epoch)
        state.want(true)
        assertNull(state.next())
        state.acknowledgeInitial(false, 7, authorizedDormant = true)
        assertTrue(state.admitted)
        assertFalse(state.enabled)
        assertNull(state.next())
        state.want(true)
        assertEquals(AppControlRecovery.Transition(true, 7), state.next())
    }

    @Test fun screenOnBeforeSuspendReplyCannotSkipRetiringOldReferences() {
        val state = admitted()
        assertTrue(state.agentApprovalReady)
        state.suspend()
        assertFalse(state.agentApprovalReady)
        state.want(true)
        val suspend = requireNotNull(state.next())
        assertEquals(AppControlRecovery.Transition(false, 7), suspend)
        state.want(true)
        assertFalse(state.agentApprovalReady)
        assertSame(suspend, state.next())
        state.acknowledge(suspend, false, 8)
        val resume = requireNotNull(state.next())
        assertEquals(AppControlRecovery.Transition(true, 8), resume)
        assertFalse(state.agentApprovalReady)
        state.acknowledge(resume, true, 9)
        assertTrue(state.agentApprovalReady)
    }

    @Test fun lostRepliesRetryTheSamePendingTransitionForBothDirections() {
        val state = admitted()
        state.suspend()
        val suspend = requireNotNull(state.next())
        repeat(3) { assertSame(suspend, state.next()) }
        assertEquals(7L, state.epoch)
        state.acknowledge(suspend, false, 8)
        state.want(true)
        val resume = requireNotNull(state.next())
        repeat(3) { assertSame(resume, state.next()) }
        assertEquals(8L, state.epoch)
        state.acknowledge(resume, true, 9)
        assertNull(state.next())
    }

    @Test fun revocationWhileResumeIsPendingCannotRestoreLocalAdmission() {
        val state = admitted()
        state.suspend()
        val suspend = requireNotNull(state.next())
        state.acknowledge(suspend, false, 8)
        state.want(true)
        val resume = requireNotNull(state.next())
        state.revoke()
        state.want(true)
        assertFalse(state.admitted)
        assertSame(resume, state.next())
        // The bridge may already have accepted the in-flight resume; reconcile it, then retire it.
        state.acknowledge(resume, true, 9)
        assertFalse(state.admitted)
        val retire = requireNotNull(state.next())
        assertEquals(AppControlRecovery.Transition(false, 9), retire)
        state.acknowledge(retire, false, 10)
        state.want(true)
        assertFalse(state.admitted)
        assertFalse(state.enabled)
        assertNull(state.next())
    }

    @Test fun aSecondScreenOffDuringPendingResumeRequiresAnotherRetirement() {
        val state = admitted()
        state.suspend()
        val first = requireNotNull(state.next())
        state.acknowledge(first, false, 8)
        state.want(true)
        val resume = requireNotNull(state.next())
        state.suspend()
        state.want(true)
        state.acknowledge(resume, true, 9)
        val second = requireNotNull(state.next())
        assertEquals(AppControlRecovery.Transition(false, 9), second)
        state.acknowledge(second, false, 10)
        assertEquals(AppControlRecovery.Transition(true, 10), state.next())
    }

    @Test fun malformedOrStaleAcknowledgementsDoNotConsumeThePendingTransition() {
        val state = admitted()
        state.suspend()
        val sent = requireNotNull(state.next())
        for (epoch in listOf(-1L, 0L, 7L, 9L, Long.MAX_VALUE)) {
            assertThrows(IllegalStateException::class.java) { state.acknowledge(sent, false, epoch) }
            assertSame(sent, state.pending)
            assertEquals(7L, state.epoch)
            assertTrue(state.enabled)
        }
        assertThrows(IllegalStateException::class.java) { state.acknowledge(sent, true, 8) }
        assertThrows(IllegalStateException::class.java) {
            state.acknowledge(AppControlRecovery.Transition(false, 6), false, 7)
        }
        assertSame(sent, state.pending)
        state.acknowledge(sent, false, 8)
        assertThrows(IllegalStateException::class.java) { state.acknowledge(sent, false, 8) }
        assertEquals(8L, state.epoch)
        assertFalse(state.enabled)
    }

    @Test fun malformedInitialEpochAndEpochOverflowFailWithoutAdvancingState() {
        val state = AppControlRecovery()
        for (epoch in listOf(-1L, 0L)) {
            assertThrows(IllegalStateException::class.java) { state.acknowledgeInitial(true, epoch) }
            assertFalse(state.admitted)
            assertEquals(0L, state.epoch)
        }
        state.acknowledgeInitial(true, Long.MAX_VALUE)
        state.suspend()
        val sent = requireNotNull(state.next())
        assertThrows(ArithmeticException::class.java) { state.acknowledge(sent, false, Long.MIN_VALUE) }
        assertSame(sent, state.pending)
        assertEquals(Long.MAX_VALUE, state.epoch)
        assertThrows(IllegalStateException::class.java) { state.acknowledgeInitial(true, 1) }
    }

    @Test fun revocationBeforeInitialReplyCannotCreateAdmission() {
        val state = AppControlRecovery()
        state.revoke()
        state.acknowledgeInitial(true, 7)
        state.want(true)
        assertFalse(state.admitted)
        assertEquals(AppControlRecovery.Transition(false, 7), state.next())
    }

    @Test fun revocationBeforeDormantStartReplyCannotBeUndoneByLaterBinding() {
        val state = AppControlRecovery()
        state.revoke()
        state.acknowledgeInitial(false, 1, authorizedDormant = true)
        state.want(true)
        assertFalse(state.admitted)
        assertFalse(state.enabled)
        assertNull(state.next())
    }

    @Test fun admittedDormantStartWaitsForBindingWithoutReopeningThePairing() {
        val state = AppControlRecovery()
        state.suspend()
        state.acknowledgeInitial(false, 1, authorizedDormant = true)
        assertTrue(state.admitted)
        assertNull(state.next())
        state.want(true)
        val resume = requireNotNull(state.next())
        assertEquals(AppControlRecovery.Transition(true, 1), resume)
        state.acknowledge(resume, true, 2)
        assertTrue(state.enabled)
        assertTrue(state.admitted)
    }


    @Test fun dormantAdmissionWaitsForDurableApprovalBeforeResuming() {
        val state = AppControlRecovery()
        state.acknowledgeInitial(false, 1, authorizedDormant = true, requiresPersistence = true)
        assertTrue(state.admitted)
        assertTrue(state.needsPersistence)
        state.want(true)
        assertNull(state.next())

        state.confirmPersistence()
        assertFalse(state.needsPersistence)
        assertNull(state.next())
        state.want(true)
        assertEquals(AppControlRecovery.Transition(true, 1), state.next())
    }

    @Test fun revocationWinsOverConfirmationOfDormantPersistence() {
        val state = AppControlRecovery()
        state.acknowledgeInitial(false, 1, authorizedDormant = true, requiresPersistence = true)
        state.revoke()
        state.confirmPersistence()
        state.want(true)
        assertFalse(state.admitted)
        assertFalse(state.enabled)
        assertNull(state.next())
    }

    private fun admitted() = AppControlRecovery().apply { acknowledgeInitial(true, 7) }
}

class AppControlSettingsVisitTest {
    @Test
    fun externalSettingsGrantIsObservableWithoutAnActivityVisit() {
        val permission = AppControlPermissionEdge(initial = false)
        assertFalse(permission.observe(null))
        assertTrue(permission.observe(true))
        val first = permission.generation
        assertFalse(permission.observe(true))
        assertEquals(first, permission.generation)
        assertFalse(permission.observe(false))
        assertTrue(permission.observe(true))
        assertEquals(first + 2L, permission.generation)
    }

    @Test
    fun staleAdmissionAcknowledgementCannotEnableARevokedThenRegrantedScope() {
        val permission = AppControlPermissionEdge(initial = false)
        assertTrue(permission.observe(true))
        val sent = permission.generation
        assertTrue(permission.acceptsGrant(sent, granted = true))
        assertFalse(permission.acceptsGrant(sent, granted = false))

        assertFalse(permission.observe(false))
        assertTrue(permission.observe(true))
        assertFalse(permission.acceptsGrant(sent, granted = true))
        assertTrue(permission.acceptsGrant(permission.generation, granted = true))
    }

    @Test
    fun existingOrUnknownPermissionIsNotANewGrant() {
        assertFalse(AppControlPermissionEdge(initial = true).observe(true))
        assertFalse(AppControlPermissionEdge(initial = null).observe(true))
    }

    @Test
    fun activitySettingsVisitRetainsOnlyItsOriginalPresentationWithinTheDeadline() {
        val owner = Any()
        val visit = AppControlSettingsVisit(owner, 1200L)
        assertTrue(visit.covers(owner, 100L))
        assertFalse(visit.covers(Any(), 200L))
        assertFalse(visit.covers(null, 200L))
        assertFalse(visit.leftControl)
        visit.markLeft()
        assertTrue(visit.leftControl)
        assertTrue(visit.covers(owner, 1199L))
        assertFalse(visit.covers(owner, 1200L))
    }
}
