package app.smallthingz.injector

import app.smallthingz.injector.PrivilegedBackends.Backend.DHIZUKU
import app.smallthingz.injector.PrivilegedBackends.Backend.SHIZUKU
import app.smallthingz.injector.PrivilegedBackends.State
import app.smallthingz.injector.PrivilegedBackends.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionBackendFeedbackTest {
    @Test fun launchFailureSurvivesAnUnrelatedCallbackAndClearsOnRecovery() {
        val feedback = PermissionBackendFeedback()
        val callback = feedback::onStatusChanged
        val failure = "Could not open the Shizuku approval prompt."

        callback(SHIZUKU, Status(State.ERROR, failure))
        callback(DHIZUKU, Status(State.NEEDS_PERMISSION, "Dhizuku is active. Request access to continue."))
        assertEquals(failure, feedback.message)
        assertTrue("UNKNOWN must visibly announce Not verified, distinct from an unchecked denial",
            capabilityRowPresentation(Capability.SHIZUKU, CapabilityState.UNKNOWN, busy = false).showStatus)

        callback(SHIZUKU, Status(State.REQUESTING, "Waiting for Shizuku approval."))
        assertNull(feedback.message)
        callback(SHIZUKU, Status(State.DENIED, "Shizuku did not grant access.", canRequest = true))
        assertNull(feedback.message)
        assertFalse(capabilityRowPresentation(Capability.SHIZUKU, CapabilityState.DENIED, busy = false).showStatus)

        val timeout = "Shizuku did not return a permission result."
        callback(SHIZUKU, Status(State.DENIED, timeout, canRequest = true))
        assertEquals(timeout, feedback.message)
        callback(SHIZUKU, Status(State.GRANTED, "Shizuku access granted."))
        assertNull(feedback.message)
    }

    @Test fun latestDistinctFailureHasOneNoticeAndRetryClearsItsOldReason() {
        val feedback = PermissionBackendFeedback()
        val callback = feedback::onStatusChanged
        val shizuku = Status(State.ERROR, "Could not check Shizuku. Check that its service is running.")
        val dhizuku = Status(State.ERROR, "Could not confirm Dhizuku access. Check authorization in Dhizuku.")

        callback(SHIZUKU, shizuku)
        callback(DHIZUKU, dhizuku)
        callback(SHIZUKU, shizuku)
        assertEquals(dhizuku.detail, feedback.message)
        feedback.clear(DHIZUKU)
        assertEquals(shizuku.detail, feedback.message)
        callback(SHIZUKU, Status(State.NEEDS_PERMISSION, "Shizuku is running. Request access to continue."))
        assertNull(feedback.message)
    }
}
