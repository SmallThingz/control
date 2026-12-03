package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class RootAccessTest {
    @Test fun revokedQueuedRequestDoesNotPromptRememberOrRefreshCachedGrant() {
        val f = Fixture()
        val access = f.process()
        access.refresh(RootAccess.Request.EXPLICIT)
        f.drain()
        var allowed = true
        var checks = 0
        val request = access.refresh(RootAccess.Request.EXPLICIT) {
            checks++
            if (!allowed) throw SecurityException("Original job revoked")
        }
        assertEquals(0, checks)
        allowed = false
        f.now += 60_000L
        f.drain()
        assertTrue(request.isCompletedExceptionally)
        assertEquals(1, checks)
        assertEquals(1, f.checks)
        assertEquals(CapabilityState.UNKNOWN, access.state())
    }

    @Test fun rejectedExplicitContributorCannotOptInOrEscalatePassiveDiscovery() {
        for (ordinaryFirst in listOf(false, true)) {
            val f = Fixture()
            val access = f.process()
            var ordinary: CompletableFuture<CapabilityState>? = null
            if (ordinaryFirst) ordinary = access.refresh(RootAccess.Request.SETTINGS)
            val rejected = access.refresh(RootAccess.Request.EXPLICIT) { throw SecurityException("Revoked") }
            if (!ordinaryFirst) ordinary = access.refresh(RootAccess.Request.SETTINGS)
            f.drain()
            assertTrue(rejected.isCompletedExceptionally)
            assertEquals(CapabilityState.UNKNOWN, ordinary!!.get())
            assertFalse(f.chosen)
            assertEquals(0, f.checks)
        }
    }

    @Test fun rejectedSdkRequestDoesNotCancelOrdinaryExplicitRequestInEitherOrder() {
        for (ordinaryFirst in listOf(false, true)) {
            val f = Fixture()
            val access = f.process()
            var ordinary: CompletableFuture<CapabilityState>? = null
            if (ordinaryFirst) ordinary = access.refresh(RootAccess.Request.EXPLICIT)
            val rejected = access.refresh(RootAccess.Request.EXPLICIT) { throw SecurityException("Revoked") }
            if (!ordinaryFirst) ordinary = access.refresh(RootAccess.Request.EXPLICIT)
            f.drain()
            assertTrue(rejected.isCompletedExceptionally)
            assertEquals(CapabilityState.GRANTED, ordinary!!.get())
            assertTrue(f.chosen)
            assertEquals(1, f.checks)
            assertEquals(listOf(60_000L), f.waits)
        }
    }

    @Test fun guardedCallersCompleteIndividuallyAndAuthorizedJobOutlivesIdentity() {
        val f = Fixture()
        val access = f.process()
        val events = mutableListOf<String>()
        val accepted = access.refresh(RootAccess.Request.EXPLICIT) { events += "check" }
        val rejected = access.refresh(RootAccess.Request.EXPLICIT) { throw IllegalStateException("Store unavailable") }
        accepted.whenComplete { _, failure -> assertNull(failure); events += "released" }
        f.check = {
            assertEquals(listOf("check"), events)
            assertFalse(accepted.isDone)
            events += "identity"
            CapabilityState.DENIED
        }
        f.drain()
        assertEquals(listOf("check", "identity", "released"), events)
        assertEquals(CapabilityState.DENIED, accepted.get())
        assertTrue(rejected.isCompletedExceptionally)
        assertEquals(1, f.checks)
    }

    @Test fun revokedLateJoinCannotExtendOrdinaryPassiveWait() {
        val f = Fixture().apply { chosen = true }
        val access = f.process()
        val ordinary = access.refresh(RootAccess.Request.SETTINGS)
        f.wait = {
            val rejected = access.refresh(RootAccess.Request.EXPLICIT) { throw SecurityException("Revoked") }
            assertTrue(rejected.isCompletedExceptionally)
            false
        }
        f.drain()
        assertEquals(CapabilityState.UNKNOWN, ordinary.get())
        assertEquals(listOf(4_000L), f.waits)
    }

    @Test fun authorizedLateJoinSharesExistingIdentityAndCompletesAfterIt() {
        val f = Fixture().apply { chosen = true }
        val access = f.process()
        val ordinary = access.refresh(RootAccess.Request.SETTINGS)
        lateinit var joined: CompletableFuture<CapabilityState>
        var checks = 0
        f.check = {
            joined = access.refresh(RootAccess.Request.EXPLICIT) { checks++ }
            assertEquals(1, checks)
            assertFalse(joined.isDone)
            CapabilityState.GRANTED
        }
        f.drain()
        assertEquals(CapabilityState.GRANTED, ordinary.get())
        assertEquals(CapabilityState.GRANTED, joined.get())
        assertEquals(1, f.checks)
    }

    @Test fun soleRejectedRequestNeverRemembersConsentAndNextOrdinaryRequestWorks() {
        val f = Fixture()
        val access = f.process()
        val rejected = access.refresh(RootAccess.Request.EXPLICIT) { throw SecurityException("Revoked") }
        f.drain()
        assertTrue(rejected.isCompletedExceptionally)
        assertFalse(f.chosen)
        assertEquals(0, f.checks)
        assertNull(access.pendingResult())
        val next = access.refresh(RootAccess.Request.EXPLICIT)
        f.drain()
        assertEquals(CapabilityState.GRANTED, next.get())
        assertTrue(f.chosen)
        assertEquals(1, f.checks)
    }

    private class Fixture {
        var chosen = false
        var present = true
        var now = 1L
        var checks = 0
        var lookups = 0
        var updates = 0
        val waits = mutableListOf<Long>()
        var wait: (Long) -> Boolean = { true }
        var onTimeout: () -> Unit = {}
        var check: () -> CapabilityState = { CapabilityState.GRANTED }
        private val tasks = ArrayDeque<Runnable>()
        fun process() = RootAccess(Executor(tasks::addLast), { chosen }, { chosen = true },
            { lookups++; if (present) File("/fixture/su") else null },
            { _, awaitExit ->
                checks++
                if (awaitExit { timeout -> waits += timeout; wait(timeout) }) {
                    check()
                } else {
                    onTimeout()
                    CapabilityState.UNKNOWN
                }
            }, { now }, { updates++ })
        fun drain() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }
    }

    @Test fun pendingResultReattachesWithoutStartingAnotherCheck() {
        val fixture = Fixture()
        val access = fixture.process()
        assertNull(access.pendingResult())
        val first = access.refresh(RootAccess.Request.SETUP)
        assertSame(first, access.pendingResult())
        fixture.drain()
        assertEquals(CapabilityState.GRANTED, first.get())
        assertEquals(1, fixture.checks)
        assertNull(access.pendingResult())
    }

    @Test fun coldLaunchDoesNotInvokeManagerAndSettingsUsesPersistedChoiceAfterRestart() {
        val f = Fixture()
        val initial = f.process()
        assertEquals(CapabilityState.UNKNOWN, initial.state())
        val first = initial.refresh(RootAccess.Request.SETTINGS)
        assertFalse(first.isDone)
        f.drain()
        assertEquals(CapabilityState.UNKNOWN, first.get())
        assertEquals(0, f.checks)
        initial.refresh(RootAccess.Request.EXPLICIT)
        f.drain()
        assertTrue(f.chosen)
        assertEquals(listOf(60_000L), f.waits)
        val next = f.process()
        assertEquals(CapabilityState.UNKNOWN, next.state())
        assertEquals(1, f.checks)
        val settings = next.refresh(RootAccess.Request.SETTINGS)
        f.drain()
        assertEquals(CapabilityState.GRANTED, settings.get())
        assertEquals(2, f.checks)
    }

    @Test fun missingAtOptInIsRecheckedOnSettingsEntryAndGrantCanBeRevoked() {
        val f = Fixture()
        val access = f.process()
        f.present = false
        access.refresh(RootAccess.Request.EXPLICIT)
        f.drain()
        assertTrue(f.chosen)
        assertEquals(CapabilityState.UNAVAILABLE, access.state())
        f.present = true
        access.refresh(RootAccess.Request.SETTINGS)
        f.drain()
        assertEquals(CapabilityState.GRANTED, access.state())
        f.check = { CapabilityState.DENIED }
        access.refresh(RootAccess.Request.SETTINGS)
        f.drain()
        assertEquals(CapabilityState.DENIED, access.state())
        assertTrue(f.chosen)
        assertEquals(3, f.updates)
    }

    @Test fun approvedPluginCanRecoverAfterUnavailableWithoutAnExtraSettingsAction() {
        val f = Fixture()
        val access = f.process()
        f.present = false
        access.refresh(RootAccess.Request.PLUGIN)
        f.drain()
        assertFalse(f.chosen)
        assertEquals(CapabilityState.UNAVAILABLE, access.state())
        f.present = true
        access.refresh(RootAccess.Request.PLUGIN)
        f.drain()
        assertTrue(f.chosen)
        assertEquals(CapabilityState.GRANTED, access.state())
        f.now += 60_000
        assertEquals(CapabilityState.UNKNOWN, access.state())
        assertEquals(1, f.checks)
    }

    @Test fun settingsAndPluginShareAnInFlightCheckIncludingLateExplicitChoice() {
        val f = Fixture()
        val access = f.process()
        val first = access.refresh(RootAccess.Request.SETTINGS)
        assertSame(first, access.refresh(RootAccess.Request.PLUGIN))
        f.check = {
            assertSame(first, access.refresh(RootAccess.Request.EXPLICIT))
            CapabilityState.DENIED
        }
        assertFalse(f.chosen)
        f.drain()
        assertTrue(f.chosen)
        assertEquals(CapabilityState.DENIED, first.get())
        assertEquals(1, f.checks)
        assertEquals(listOf(4_000L), f.waits)
        assertEquals(1, f.lookups)
        assertEquals(1, f.updates)
    }

    @Test fun lateExplicitJoinAcceptsConsentAfterPassiveDeadlineOnTheSameProbe() {
        val worker = Executors.newSingleThreadExecutor()
        val passiveWaiting = CountDownLatch(1)
        val explicitJoined = CountDownLatch(1)
        val now = AtomicLong()
        val waits = mutableListOf<Long>()
        var probes = 0
        val consentAt = 8_000L
        val access = RootAccess(worker, { true }, {}, { File("/fixture/su") }, { _, awaitExit ->
            probes++
            val exited = awaitExit { timeout ->
                waits += timeout
                val until = now.get() + timeout
                if (waits.size == 1) {
                    now.set(until - 1)
                    passiveWaiting.countDown()
                    check(explicitJoined.await(5, TimeUnit.SECONDS))
                }
                now.set(minOf(until, consentAt))
                until >= consentAt
            }
            if (exited) CapabilityState.GRANTED else CapabilityState.UNKNOWN
        }, now::get, {})
        try {
            val passive = access.refresh(RootAccess.Request.SETTINGS)
            assertTrue(passiveWaiting.await(5, TimeUnit.SECONDS))
            assertSame(passive, access.refresh(RootAccess.Request.EXPLICIT))
            explicitJoined.countDown()
            assertEquals(CapabilityState.GRANTED, passive.get(5, TimeUnit.SECONDS))
            assertEquals(listOf(4_000L, 56_000L), waits)
            assertEquals(1, probes)
            assertEquals(CapabilityState.GRANTED, access.state())
        } finally {
            explicitJoined.countDown()
            worker.shutdownNow()
        }
    }

    @Test fun pluginJoinDoesNotEscalateAnInFlightPassiveWait() {
        val f = Fixture().apply { chosen = true }
        val access = f.process()
        val passive = access.refresh(RootAccess.Request.SETTINGS)
        f.wait = {
            assertSame(passive, access.refresh(RootAccess.Request.PLUGIN))
            false
        }
        f.drain()
        assertEquals(CapabilityState.UNKNOWN, passive.get())
        assertEquals(listOf(4_000L), f.waits)
        assertEquals(1, f.checks)
    }

    @Test fun explicitChoiceAfterPassiveTimeoutGetsAFreshCheck() {
        val f = Fixture().apply { chosen = true }
        val access = f.process()
        val passive = access.refresh(RootAccess.Request.SETTINGS)
        lateinit var explicit: CompletableFuture<CapabilityState>
        f.wait = { timeout -> timeout == 60_000L }
        f.onTimeout = {
            explicit = access.refresh(RootAccess.Request.EXPLICIT)
            assertNotSame(passive, explicit)
        }
        f.drain()
        assertEquals(CapabilityState.UNKNOWN, passive.get())
        assertEquals(CapabilityState.GRANTED, explicit.get(5, TimeUnit.SECONDS))
        assertEquals(listOf(4_000L, 60_000L), f.waits)
        assertEquals(2, f.checks)
        assertEquals(CapabilityState.GRANTED, access.state())
    }

    @Test fun passiveCompletionCannotOverwriteANewerPluginGrant() {
        val workers = Executors.newFixedThreadPool(2)
        val passiveFinishedLookup = CountDownLatch(1)
        val releasePassive = CountDownLatch(1)
        val firstCompletion = AtomicBoolean(true)
        val chosen = AtomicBoolean(false)
        val probes = AtomicInteger()
        val access = RootAccess(workers, chosen::get, { chosen.set(true) }, { File("/fixture/su") },
            { _, _ -> probes.incrementAndGet(); CapabilityState.GRANTED }, {
                if (firstCompletion.getAndSet(false)) {
                    passiveFinishedLookup.countDown()
                    check(releasePassive.await(5, TimeUnit.SECONDS))
                }
                1L
            }, {})
        try {
            val passive = access.refresh(RootAccess.Request.SETTINGS)
            assertTrue(passiveFinishedLookup.await(5, TimeUnit.SECONDS))
            assertEquals(CapabilityState.GRANTED, access.refresh(RootAccess.Request.PLUGIN).get(5, TimeUnit.SECONDS))
            releasePassive.countDown()
            assertEquals(CapabilityState.UNKNOWN, passive.get(5, TimeUnit.SECONDS))
            assertEquals(CapabilityState.GRANTED, access.state())
            assertTrue(chosen.get())
            assertEquals(1, probes.get())
        } finally {
            releasePassive.countDown()
            workers.shutdownNow()
        }
    }

    @Test fun errorsCompleteAllWaitersAndDoNotPoisonNextRequest() {
        val f = Fixture()
        val access = f.process()
        f.check = { throw IOException("Manager disappeared") }
        val first = access.refresh(RootAccess.Request.PLUGIN)
        assertSame(first, access.refresh(RootAccess.Request.SETTINGS))
        f.drain()
        assertEquals(CapabilityState.UNAVAILABLE, first.get())
        f.check = { throw IllegalStateException("Unexpected response") }
        val second = access.refresh(RootAccess.Request.PLUGIN)
        f.drain()
        assertEquals(CapabilityState.UNKNOWN, second.get())
        assertFalse(f.chosen)
        f.check = { CapabilityState.GRANTED }
        access.refresh(RootAccess.Request.PLUGIN)
        f.drain()
        assertEquals(CapabilityState.GRANTED, access.state())
        assertEquals(3, f.checks)
    }
}
