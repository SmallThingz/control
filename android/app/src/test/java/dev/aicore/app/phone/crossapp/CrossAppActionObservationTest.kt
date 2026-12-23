package dev.aicore.app.phone.crossapp

import dev.aicore.app.phone.UiActionObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
