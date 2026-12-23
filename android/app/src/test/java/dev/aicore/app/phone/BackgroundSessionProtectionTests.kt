package dev.aicore.app.phone

import dev.aicore.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundSessionProtectionTest {
    @Test fun wakeIsHeldOnlyForTheCurrentAcknowledgedSession() {
        val events = mutableListOf<String>()
        val protection = BackgroundSessionProtection<Any> {
            events += "acquired"
            AutoCloseable { events += "released" }
        }

        assertNull(protection.update(null))
        assertTrue(events.isEmpty())
        val session = Any()
        assertNull(protection.update(session, admitted = false))
        assertTrue(events.isEmpty())
        val lease = requireNotNull(protection.update(session))
        assertSame(lease, protection.update(session))
        assertTrue(lease.isActive())
        assertEquals(listOf("acquired"), events)

        protection.clear()
        protection.clear()
        assertFalse(lease.isActive())
        assertEquals(listOf("acquired", "released"), events)
    }

    @Test fun replacementInvalidatesOldLeaseBeforeAcquiringNewWake() {
        val events = mutableListOf<String>()
        val protection = BackgroundSessionProtection<Any> {
            events += "acquired"
            AutoCloseable { events += "released" }
        }

        val old = requireNotNull(protection.update(Any()))
        val next = requireNotNull(protection.update(Any()))
        assertFalse(old.isActive())
        assertTrue(next.isActive())
        assertEquals(listOf("acquired", "released", "acquired"), events)
    }

    @Test fun notificationLossRevokesEvenIfTheSamePairingIsStillConnected() {
        var held = false
        val protection = BackgroundSessionProtection<Any> {
            held = true
            AutoCloseable { held = false }
        }
        val session = Any()
        val lease = requireNotNull(protection.update(session))
        assertTrue(held)

        assertNull(protection.update(session, admitted = false))
        assertFalse(held)
        assertFalse(lease.isActive())
    }

    @Test fun notificationShowsReadyForALiveLeaseBehindSecureKeyguard() {
        val protection = BackgroundSessionProtection<Any> { null }
        val lease = requireNotNull(protection.update(Any()))
        val canRestore = phoneActionUnlocked(userUnlocked = true, deviceLocked = true,
            keyguardShowing = true, keyguardSecure = true, allowNonsecureKeyguard = true)

        assertFalse(canRestore)
        assertEquals(R.string.rc_background_locked,
            backgroundAvailabilityMessage(userUnlocked = false, liveLease = lease.isActive(), canRestore = canRestore))
        assertEquals(R.string.rc_background_ready,
            backgroundAvailabilityMessage(userUnlocked = true, liveLease = lease.isActive(), canRestore = canRestore))
        protection.clear()
        assertEquals(R.string.rc_background_locked,
            backgroundAvailabilityMessage(userUnlocked = true, liveLease = lease.isActive(), canRestore = canRestore))
        assertEquals(R.string.rc_background_ready,
            backgroundAvailabilityMessage(userUnlocked = true, liveLease = lease.isActive(), canRestore = true))
    }

    @Test fun unavailableWakeLockStillProvidesRevocableSessionScope() {
        var attempts = 0
        val protection = BackgroundSessionProtection<Any> { attempts++; null }
        val session = Any()
        val lease = requireNotNull(protection.update(session))
        assertSame(lease, protection.update(session))
        assertEquals(1, attempts)
        assertTrue(lease.isActive())
        assertNull(protection.update(null))
        assertFalse(lease.isActive())
    }
}

class BackgroundTargetRecoveryTest {
    @Test fun lockedReadinessStartsNoTargetProbeOrExecutableSession() {
        var unlocked = false
        var connected = false
        fun restore() = revalidateBackgroundTargets(setOf("android"), { unlocked },
            termux = { error("Termux was never approved") },
            root = { error("Root was never approved") },
            shizukuUid = { error("Shizuku was never approved") },
        ) { targets, uid ->
            assertEquals(setOf("android"), targets)
            assertNull(uid)
            connected = true
        }
        restore()
        assertFalse(connected)
        unlocked = true
        restore()
        assertTrue(connected)
    }

    @Test fun stopWhileTermuxProbeIsPendingPreventsRootProbeAndSessionStart() {
        var active = true
        var termuxReply: ((Boolean) -> Unit)? = null
        revalidateBackgroundTargets(setOf("android", "termux", "root"), { active },
            termux = { termuxReply = it },
            root = { error("Stop must prevent the next probe") },
            shizukuUid = { error("Shizuku was never approved") },
        ) { _, _ -> error("Stop must prevent a new bridge session") }
        active = false
        requireNotNull(termuxReply)(true)
    }

    @Test fun rejectedTargetsRemainDisabledAndShizukuCanRecoverLaterWithItsOwnUid() {
        val restored = mutableListOf<Pair<Set<String>, Int?>>()
        var shizukuUid = ROOT_UID
        fun revalidate() = revalidateBackgroundTargets(setOf("android", "termux", "shizuku"), { true },
            expectedShizukuUid = ANDROID_SHELL_UID,
            termux = { it(false) },
            root = { error("Root was never approved") },
            shizukuUid = { shizukuUid },
        ) { targets, uid -> restored += targets to uid }
        revalidate()
        shizukuUid = ANDROID_SHELL_UID
        revalidate()
        assertEquals(listOf(setOf("android") to null, setOf("android", "shizuku") to ANDROID_SHELL_UID), restored)
    }

    @Test fun serviceAddsLateShizukuToTheEstablishedAndroidSession() {
        var liveTargets: Set<String>? = null
        var shizukuUid: Int? = null
        val opened = mutableListOf<Set<String>>()
        val additions = mutableListOf<Pair<Set<String>, Int?>>()

        fun listenerReady() = refreshBackgroundTargets(setOf("android", "shizuku"), liveTargets, { true },
            expectedShizukuUid = ANDROID_SHELL_UID,
            termux = { error("Termux was never approved") },
            root = { error("Root was never approved") },
            shizukuUid = { shizukuUid },
        ) { targets, uid, existing ->
            if (!existing) {
                opened += targets
                liveTargets = targets
            } else if (targets.isNotEmpty()) {
                additions += targets to uid
                liveTargets = requireNotNull(liveTargets) + targets
            }
        }

        listenerReady()
        assertEquals(listOf(setOf("android")), opened)
        shizukuUid = ROOT_UID
        listenerReady()
        assertTrue(additions.isEmpty())
        shizukuUid = ANDROID_SHELL_UID
        listenerReady()
        listenerReady()

        assertEquals(listOf(setOf("shizuku") to ANDROID_SHELL_UID), additions)
        assertEquals(listOf(setOf("android")), opened)
        assertEquals(setOf("android", "shizuku"), liveTargets)
    }

    @Test fun liveRecoveryAcceptsOnlyThePreviouslyAdmittedBrokerIdentity() {
        val observed = listOf(ANDROID_SHELL_UID, ROOT_UID, 1000, null)
        for (pinned in listOf(ANDROID_SHELL_UID, ROOT_UID, null)) {
            val result = mutableListOf<Pair<Set<String>, Int?>>()
            for (uid in observed) {
                refreshBackgroundTargets(setOf("android", "shizuku"), setOf("android"), { true },
                    expectedShizukuUid = pinned,
                    termux = { error("Termux was never approved") },
                    root = { error("Root mode is independent of the Shizuku UID") },
                    shizukuUid = { uid },
                ) { targets, verifiedUid, existing ->
                    assertTrue(existing)
                    if (targets.isNotEmpty()) result += targets to verifiedUid
                }
            }
            val expected = if (pinned == null) emptyList() else listOf(setOf("shizuku") to pinned)
            assertEquals(expected, result)
        }
    }

    @Test fun aLateProbeCannotExtendTheRunAfterItsAdmissionIsRevoked() {
        var admitted = true
        var rootReply: ((Boolean) -> Unit)? = null
        refreshBackgroundTargets(setOf("android", "root"), setOf("android"), { admitted },
            termux = { error("Termux was never approved") },
            root = { rootReply = it },
            shizukuUid = { error("Shizuku was never approved") },
        ) { _, _, _ -> error("A revoked run cannot update its bridge") }

        admitted = false
        requireNotNull(rootReply)(true)
    }
}
