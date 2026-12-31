package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class BackgroundNotificationDeliveryTest {
    private val first = UUID(0, 1)
    private val second = UUID(0, 2)

    @Test fun repeatedStatusOnlyBuildsOneNotification() {
        val state = BackgroundNotificationDelivery()
        var publications = 0
        repeat(100) {
            if (state.needsDelivery(1, first)) {
                publications++
                state.delivered(1, first)
            }
        }
        assertEquals(1, publications)
    }

    @Test fun grantAndPresentationChangesAlwaysPublish() {
        val state = BackgroundNotificationDelivery()
        state.delivered(1, null)
        assertTrue(state.needsDelivery(1, first))
        state.delivered(1, first)
        assertTrue(state.needsDelivery(1, second))
        state.delivered(1, second)
        assertTrue(state.needsDelivery(2, second))
        state.delivered(2, second)
        assertFalse(state.needsDelivery(2, second))
    }

    @Test fun actualWakeAndConfigurationCanForceRefresh() {
        val state = BackgroundNotificationDelivery()
        state.delivered(1, first)
        assertTrue(state.needsDelivery(1, first, force = true))
        state.delivered(1, first)
        assertFalse(state.needsDelivery(1, first))
    }

    @Test fun permissionLossAndDetachInvalidateLastPublication() {
        val state = BackgroundNotificationDelivery()
        state.delivered(1, first)
        state.clear()
        assertTrue(state.needsDelivery(1, first))
    }

    @Test fun forcedSameKeyFailureInvalidatesPreviousSuccessfulPublication() {
        val state = BackgroundNotificationDelivery()
        state.delivered(1, first)
        assertTrue(state.needsDelivery(1, first, force = true))
        // Forced refresh throws: a normal repeat must still publish.
        assertTrue(state.needsDelivery(1, first))
        state.delivered(1, first)
        assertFalse(state.needsDelivery(1, first))
    }

    @Test fun failedPublicationDoesNotConsumePendingChange() {
        val state = BackgroundNotificationDelivery()
        state.delivered(1, first)
        assertTrue(state.needsDelivery(2, first))
        // notify throws: caller never records delivered().
        assertTrue(state.needsDelivery(2, first))
    }
}
