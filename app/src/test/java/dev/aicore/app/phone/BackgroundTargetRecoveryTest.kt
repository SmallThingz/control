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
}
