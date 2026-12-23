package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundDozeRenewalTest {
    @Test fun onlyAcceptsRecognizedEffectiveLimitsWithinThePlatformDefault() {
        assertEquals(300_000L, backgroundDozeLimit(" max_temp_app_allowlist_duration_ms=+5m0s0ms\n\ncontrol-doze-read-complete"))
        assertEquals(60_001L, backgroundDozeLimit(" max_temp_app_whitelist_duration=+1m0s1ms\n\ncontrol-doze-read-complete"))
        assertNull(backgroundDozeLimit(" max_temp_app_allowlist_duration_ms=+5m0s1ms\ncontrol-doze-read-complete"))
        assertNull(backgroundDozeLimit(" max_temp_app_allowlist_duration_ms=-1m0s0ms\ncontrol-doze-read-complete"))
        assertNull(backgroundDozeLimit(" max_temp_app_allowlist_duration_ms=300000\ncontrol-doze-read-complete"))
        assertNull(backgroundDozeLimit("max_temp_app_allowlist_duration_ms=+5m0s0ms\nmax_temp_app_whitelist_duration=+5m0s0ms\ncontrol-doze-read-complete"))
    }

    @Test fun preservesAStillLongerTemporaryEntryAndRejectsAnIncompleteRead() {
        val limit = "max_temp_app_allowlist_duration_ms=+1m0s0ms"
        val complete = "control-doze-read-complete"
        assertNull(backgroundDozeLimit(limit))
        assertNull(backgroundDozeLimit("$limit\nUID=10533: +2m0s0ms - previous\n$complete"))
        assertEquals(60_000L, backgroundDozeLimit("$limit\nUID=10533: +45s0ms - previous\n$complete"))
        assertNull(backgroundDozeLimit("$limit\nUID=10533: unreadable\n$complete"))
    }

    @Test fun stopsBeforeDelayedLookupCanApplyALease() {
        val fixture = Fixture()
        fixture.renewal.renew()
        fixture.running = false
        assertFalse(requireNotNull(fixture.lookupApproved)())
        requireNotNull(fixture.queried)(300_000)
        assertNull(fixture.applied)
        assertNull(fixture.next)
    }

    @Test fun revocationOrReplacementBetweenTheStepsRequiresAFreshGrant() {
        val fixture = Fixture()
        fixture.renewal.renew()
        fixture.epoch++
        assertFalse(requireNotNull(fixture.lookupApproved)())
        requireNotNull(fixture.queried)(300_000)
        assertNull(fixture.applied)
        assertEquals(60_000L, fixture.delay)

        requireNotNull(fixture.next)()
        assertTrue(requireNotNull(fixture.lookupApproved)())
        requireNotNull(fixture.queried)(300_000)
        assertEquals(300_000L, fixture.applied)
    }

    @Test fun queuedRenewalIsInertAfterStopAndLateApplyCompletion() {
        val fixture = Fixture()
        fixture.renewal.renew()
        requireNotNull(fixture.queried)(300_000)
        requireNotNull(fixture.completed)(true)
        assertEquals(200_000L, fixture.delay)
        val scheduled = requireNotNull(fixture.next)
        fixture.running = false
        fixture.next = null
        assertFalse(requireNotNull(fixture.applyApproved)())
        requireNotNull(fixture.completed)(true)
        scheduled()
        assertNull(fixture.next)
        assertEquals(1, fixture.queries)
    }

    private class Fixture {
        var running = true
        var epoch = 0
        var queries = 0
        var lookupApproved: (() -> Boolean)? = null
        var queried: ((Long?) -> Unit)? = null
        var applyApproved: (() -> Boolean)? = null
        var applied: Long? = null
        var completed: ((Boolean) -> Unit)? = null
        var delay = 0L
        var next: (() -> Unit)? = null
        val renewal = BackgroundDozeRenewal(
            active = { running },
            authorization = { val original = epoch; { original == epoch } },
            readLimit = { approved, done ->
                queries++
                lookupApproved = approved
                queried = done
            },
            applyLease = { limit, approved, done ->
                applied = limit
                applyApproved = approved
                completed = done
            },
            schedule = { millis, task ->
                delay = millis
                next = task
            },
        )
    }
}
