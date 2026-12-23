package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
