package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import smallthingz.ui.components.NativeFeedbackTone

class PhoneFeedbackQueueTest {
    @Test fun pressurePreservesUndeliveredHeadAndNewestTail() {
        val queue = PhoneFeedbackQueue(3)
        queue.add("requested failure")
        val head = requireNotNull(queue.head)
        queue.add("older tail")
        queue.add("newer tail")
        queue.add("latest tail")
        assertSame(head, queue.head)
        queue.acknowledge(head)
        assertEquals("newer tail", queue.head?.text)
        queue.acknowledge(requireNotNull(queue.head))
        assertEquals("latest tail", queue.head?.text)
        queue.acknowledge(requireNotNull(queue.head))
        assertNull(queue.head)
    }

    @Test fun sameMessageIsANewEventAndOldCompletionCannotConsumeIt() {
        val queue = PhoneFeedbackQueue()
        queue.add("Copied")
        val first = requireNotNull(queue.head)
        queue.add("Copied")
        queue.acknowledge(first)
        val second = requireNotNull(queue.head)
        assertNotSame(first, second)
        queue.acknowledge(first)
        assertSame(second, queue.head)
    }

    @Test fun routeRetirementInvalidatesOldCompletion() {
        val queue = PhoneFeedbackQueue()
        queue.add("old route")
        val old = requireNotNull(queue.head)
        queue.clear()
        queue.add("new route")
        val current = requireNotNull(queue.head)
        queue.acknowledge(old)
        assertSame(current, queue.head)
    }

    @Test fun singleSlotNeverOverwritesUndeliveredFailure() {
        val queue = PhoneFeedbackQueue(1)
        queue.add("requested failure")
        queue.add("ambient update")
        assertEquals("requested failure", queue.head?.text)
    }

    @Test fun obsoleteTailWarningDoesNotEraseUndeliveredError() {
        val queue = PhoneFeedbackQueue()
        queue.add("Apply failed")
        val error = requireNotNull(queue.head)
        queue.add("Back discards changes")
        queue.remove("Back discards changes")
        assertSame(error, queue.head)
        queue.acknowledge(error)
        assertNull(queue.head)
    }

    @Test fun removingVisibleWarningInvalidatesItsOldCompletionWithoutConsumingError() {
        val queue = PhoneFeedbackQueue()
        queue.add("Back discards changes")
        val warning = requireNotNull(queue.head)
        queue.add("Apply failed")
        queue.add("Back discards changes")
        queue.remove("Back discards changes")
        val error = requireNotNull(queue.head)
        assertEquals("Apply failed", error.text)
        queue.acknowledge(warning)
        assertSame(error, queue.head)
        queue.acknowledge(error)
        assertNull(queue.head)
    }

    @Test fun errorDurationUsesReferenceBoundsAndInfoRemainsShort() {
        assertEquals(2_800L, PhoneFeedbackQueue.Event("Info", NativeFeedbackTone.INFO).baseTimeoutMillis)
        assertEquals(2_800L, PhoneFeedbackQueue.Event("Saved", NativeFeedbackTone.SUCCESS).baseTimeoutMillis)
        assertEquals(4_500L, PhoneFeedbackQueue.Event("Failed", NativeFeedbackTone.ERROR).baseTimeoutMillis)
        assertEquals(10_000L, PhoneFeedbackQueue.Event("x".repeat(200), NativeFeedbackTone.ERROR).baseTimeoutMillis)
        assertEquals(20_000L, PhoneFeedbackQueue.Event("x".repeat(1000), NativeFeedbackTone.ERROR).baseTimeoutMillis)
    }
}
