package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class TermuxReadinessPhaseTest {
    @Test fun usesForegroundStartFromAndroidOWithoutTryingOrdinaryStart() {
        val result = dispatchTermuxRunCommandService(
            26,
            startForegroundService = { "foreground" },
            startService = { error("ordinary start must not run") },
        )
        assertEquals("foreground", result)
    }

    @Test fun usesOrdinaryStartBeforeAndroidO() {
        val result = dispatchTermuxRunCommandService(
            25,
            startForegroundService = { error("foreground API must not run") },
            startService = { "ordinary" },
        )
        assertEquals("ordinary", result)
    }

    @Test fun propagatesForegroundRejectionWithoutTryingOrdinaryStart() {
        val rejection = IllegalStateException("fixture rejection")
        val thrown = runCatching {
            dispatchTermuxRunCommandService(
                35,
                startForegroundService = { throw rejection },
                startService = { error("ordinary start must not run after rejection") },
            )
        }.exceptionOrNull()
        org.junit.Assert.assertSame(rejection, thrown)
    }

    @Test fun distinguishesTermuxInternalFailureAndMalformedCallback() {
        assertEquals(TermuxReadinessPhase.CALLBACK_MALFORMED, termuxReadinessCallbackPhase(null, 0))
        assertEquals(TermuxReadinessPhase.TERMUX_INTERNAL_ERROR, termuxReadinessCallbackPhase(1, null))
        assertEquals(TermuxReadinessPhase.CALLBACK_MALFORMED, termuxReadinessCallbackPhase(-1, null))
        assertEquals(TermuxReadinessPhase.CALLBACK_MALFORMED, termuxReadinessCallbackPhase(-1, -1))
        assertEquals(TermuxReadinessPhase.CALLBACK_RECEIVED, termuxReadinessCallbackPhase(-1, 0))
    }

    @Test fun preservesExactSuccessfulPathAndReportsRejectedAliasesWithoutExposingThem() {
        assertEquals(TermuxReadinessPhase.VERIFIED,
            termuxReadinessCwdPhase(0, "/data/data/com.termux/files/home\r\n"))
        assertEquals(TermuxReadinessPhase.CWD_OWNER_ALIAS,
            termuxReadinessCwdPhase(0, "/data/user/0/com.termux/files/home\n"))
        assertEquals(TermuxReadinessPhase.CALLBACK_MALFORMED, termuxReadinessCwdPhase(0, null))
        assertEquals(TermuxReadinessPhase.CWD_OTHER,
            termuxReadinessCwdPhase(0, "/synthetic/foreign/path\n"))
        assertEquals(TermuxReadinessPhase.PWD_EXIT_NONZERO,
            termuxReadinessCwdPhase(1, "/data/data/com.termux/files/home\n"))
    }
}
