package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
