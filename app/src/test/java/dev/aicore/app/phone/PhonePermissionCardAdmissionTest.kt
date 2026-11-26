package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePermissionCardAdmissionTest {
    @Test fun unboundAndUnknownPermissionsCannotOpenSettings() {
        val admission = PhonePermissionCardAdmission()
        var requests = 0
        admission.request(true, true, true) { requests++ }
        assertFalse(admission.visible)
        admission.bind(null, canOpen = true)
        assertTrue(admission.visible)
        assertFalse(admission.canRequest)
        admission.request(true, true, true) { requests++ }
        assertEquals(0, requests)
    }

    @Test fun permissionUiRequestDoesNotGrantOrHideThePermission() {
        val admission = PhonePermissionCardAdmission()
        var requests = 0
        admission.bind(false, canOpen = true)
        admission.request(true, true, true) { requests++ }
        assertEquals(1, requests)
        assertTrue(admission.visible)
        assertTrue(admission.canRequest)
        admission.bind(true, canOpen = true)
        admission.request(true, true, true) { requests++ }
        assertFalse(admission.visible)
        assertFalse(admission.canRequest)
        assertEquals(1, requests)
    }

    @Test fun latestPermissionAndScreenAdmissionVetoPreviouslyEnabledActions() {
        val admission = PhonePermissionCardAdmission()
        val laterStates = listOf(
            Triple<Boolean?, Boolean, Boolean>(true, true, true),
            Triple(null, true, true),
            Triple(false, false, true),
            Triple(false, true, false),
        )
        var requests = 0
        for ((allowed, canOpen, shown) in laterStates) {
            admission.bind(false, canOpen = true)
            assertTrue(admission.canRequest)
            admission.bind(allowed, canOpen, shown)
            admission.request(true, true, true) { requests++ }
        }
        assertEquals(0, requests)
    }

    @Test fun windowAdmissionIsRecheckedAtDeliveryWithoutChangingPermissionState() {
        val admission = PhonePermissionCardAdmission()
        admission.bind(false, canOpen = true)
        var requests = 0
        admission.request(false, true, true) { requests++ }
        admission.request(true, false, true) { requests++ }
        admission.request(true, true, false) { requests++ }
        assertEquals(0, requests)
        assertTrue(admission.visible)
        admission.request(true, true, true) { requests++ }
        assertEquals(1, requests)
    }

    @Test fun closedOwnerCannotBeReboundOrReceiveLateActions() {
        val admission = PhonePermissionCardAdmission()
        admission.bind(false, canOpen = true)
        admission.close()
        admission.close()
        admission.bind(false, canOpen = true)
        var requests = 0
        admission.request(true, true, true) { requests++ }
        assertTrue(admission.isClosed)
        assertFalse(admission.visible)
        assertFalse(admission.canRequest)
        assertEquals(0, requests)
    }
}
