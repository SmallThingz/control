package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test
import app.smallthingz.injector.SettingsPermissionResultRoutes.Kind

class SettingsPermissionResultRoutesTest {
    @Test fun anOccupiedRouteCannotBeReassignedToAnotherVisit() {
        val routes = SettingsPermissionResultRoutes()
        routes.reserve(Kind.BATTERY, "old")
        assertThrows(IllegalStateException::class.java) { routes.reserve(Kind.BATTERY, "new") }
        assertEquals("old", routes.owner(Kind.BATTERY))
        assertFalse(routes.canAttach("new"))
        routes.release(Kind.BATTERY, "new")
        assertEquals(1, routes.count(Kind.BATTERY))
        assertEquals("old", routes.complete(Kind.BATTERY))
        assertTrue(routes.canAttach("new"))
    }

    @Test fun bothKindsAndEveryKnownSameVisitLaunchRetainOwnershipUntilConsumed() {
        val routes = SettingsPermissionResultRoutes()
        routes.reserve(Kind.BATTERY, "old")
        routes.reserve(Kind.BATTERY, "old")
        routes.reserve(Kind.NOTIFICATIONS, "old")
        assertEquals("old", routes.complete(Kind.BATTERY))
        assertFalse(routes.canAttach(null))
        assertEquals("old", routes.complete(Kind.NOTIFICATIONS))
        assertFalse(routes.canAttach("new"))
        assertEquals("old", routes.complete(Kind.BATTERY))
        assertTrue(routes.canAttach(null))
        assertNull(routes.complete(Kind.BATTERY))
    }

    @Test fun aFailedSameVisitLaunchReleasesOnlyItsReservation() {
        val routes = SettingsPermissionResultRoutes()
        routes.reserve(Kind.NOTIFICATIONS, "visit")
        routes.reserve(Kind.NOTIFICATIONS, "visit")
        routes.release(Kind.NOTIFICATIONS, "visit")
        assertEquals(1, routes.count(Kind.NOTIFICATIONS))
        assertFalse(routes.canAttach(null))
        assertEquals("visit", routes.complete(Kind.NOTIFICATIONS))
        assertTrue(routes.canAttach(null))
    }

    @Test fun restoredCountsNeverInventOrExpireResults() {
        val routes = SettingsPermissionResultRoutes()
        routes.restore(Kind.BATTERY, "retired", 2)
        assertFalse(routes.canAttach(null))
        routes.complete(Kind.BATTERY)
        assertEquals(1, routes.count(Kind.BATTERY))
        assertFalse("A missing/coalesced callback must not silently free attribution", routes.canAttach("new"))
        assertThrows(IllegalStateException::class.java) { routes.restore(Kind.BATTERY, "new", 1) }
    }
}
