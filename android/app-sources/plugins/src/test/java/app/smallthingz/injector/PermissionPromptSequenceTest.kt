package app.smallthingz.injector

import app.smallthingz.injector.PermissionPromptSequence.Prompt
import app.smallthingz.injector.PermissionPromptSequence.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionPromptSequenceTest {
    private val services = setOf(Prompt.ROOT, Prompt.SHIZUKU, Prompt.DHIZUKU)
    private val android = setOf(Prompt.NOTIFICATIONS, Prompt.BATTERY)
    private val missing = Prompt.entries.associateWith { State.MISSING }

    @Test
    fun explicitPriorityPreservesSavedEnumNamesAndDeclarationOrder() {
        assertEquals(listOf("ROOT", "SHIZUKU", "DHIZUKU", "NOTIFICATIONS", "BATTERY"), Prompt.entries.map { it.name })
        val sequence = PermissionPromptSequence()
        assertEquals(Prompt.SHIZUKU, sequence.claimNext(missing, services.reversed().toSet(), interactive = true))
    }

    @Test
    fun followsServiceThenAndroidOrderAndRecordsEachClaimBeforeDispatch() {
        val sequence = PermissionPromptSequence()
        val persisted = mutableListOf<Set<Prompt>>()
        for (prompt in listOf(Prompt.SHIZUKU, Prompt.ROOT, Prompt.DHIZUKU, Prompt.NOTIFICATIONS, Prompt.BATTERY)) {
            val allowed = if (prompt in services) services else android
            assertEquals(prompt, sequence.claimNext(missing, allowed, interactive = true))
            assertEquals(prompt, sequence.pending)
            persisted += sequence.attempted
            assertTrue(prompt in persisted.last())
            assertTrue(sequence.complete(prompt))
        }
        assertEquals(Prompt.entries.toSet(), persisted.last())
        assertNull(sequence.claimNext(missing, Prompt.entries.toSet(), interactive = true))
    }

    @Test
    fun pageFilterDoesNotConsumePromptsOnOtherPage() {
        val sequence = PermissionPromptSequence()
        assertNull(sequence.claimNext(missing, emptySet(), interactive = true))
        assertEquals(Prompt.NOTIFICATIONS, sequence.claimNext(missing, android, interactive = true))
        sequence.complete(Prompt.NOTIFICATIONS)
        assertEquals(Prompt.SHIZUKU, sequence.claimNext(missing, services, interactive = true))
        assertEquals(setOf(Prompt.NOTIFICATIONS, Prompt.SHIZUKU), sequence.attempted)
    }

    @Test
    fun requiresBothResumeAndWindowFocusBeforeClaiming() {
        for (resumed in listOf(false, true)) {
            for (focused in listOf(false, true)) {
                val sequence = PermissionPromptSequence()
                val interactive = resumed && focused
                assertEquals(
                    if (interactive) Prompt.SHIZUKU else null,
                    sequence.claimNext(missing, services, interactive),
                )
                assertEquals(interactive, Prompt.SHIZUKU in sequence.attempted)
                val manual = PermissionPromptSequence()
                assertEquals(interactive, manual.claimManual(Prompt.BATTERY, interactive))
            }
        }
    }

    @Test
    fun pendingBlocksAutomaticAndManualClaimsEvenAfterChangingPage() {
        val sequence = PermissionPromptSequence()
        sequence.claimNext(missing, services, interactive = true)
        assertNull(sequence.claimNext(missing, android, interactive = true))
        assertFalse(sequence.claimManual(Prompt.BATTERY, interactive = true))
        assertEquals(Prompt.SHIZUKU, sequence.pending)
        assertEquals(setOf(Prompt.SHIZUKU), sequence.attempted)
    }

    @Test
    fun onlyMatchingCompletionReleasesPending() {
        val sequence = PermissionPromptSequence()
        assertFalse(sequence.complete(Prompt.ROOT))
        sequence.claimNext(missing, services, interactive = true)
        assertFalse(sequence.complete(Prompt.ROOT))
        assertEquals(Prompt.SHIZUKU, sequence.pending)
        assertTrue(sequence.complete(Prompt.SHIZUKU))
        assertEquals(Prompt.ROOT, sequence.claimNext(missing, services, interactive = true))
        assertFalse(sequence.complete(Prompt.SHIZUKU))
        assertEquals(Prompt.ROOT, sequence.pending)
    }

    @Test
    fun skipsGrantedUnavailableAndDeniedWithoutConsumingThem() {
        val sequence = PermissionPromptSequence()
        val status = mapOf(
            Prompt.ROOT to State.UNAVAILABLE,
            Prompt.SHIZUKU to State.GRANTED,
            Prompt.DHIZUKU to State.DENIED,
            Prompt.NOTIFICATIONS to State.GRANTED,
            Prompt.BATTERY to State.UNAVAILABLE,
        )
        assertNull(sequence.claimNext(status, Prompt.entries.toSet(), interactive = true))
        assertTrue(sequence.attempted.isEmpty())
    }

    @Test
    fun unknownRootIsEligibleWhileUnknownProvidersWaitForReadiness() {
        val sequence = PermissionPromptSequence()
        val unknown = Prompt.entries.associateWith { State.UNKNOWN }
        assertEquals(Prompt.ROOT, sequence.claimNext(unknown, services, interactive = true))
        sequence.complete(Prompt.ROOT)
        assertNull(sequence.claimNext(unknown, services, interactive = true))
        assertNull(sequence.claimNext(unknown, android, interactive = true))
        assertEquals(Prompt.SHIZUKU, sequence.claimNext(
            unknown + (Prompt.SHIZUKU to State.MISSING), services, interactive = true,
        ))
    }

    @Test
    fun absentStatusNeverStartsEvenRoot() {
        val sequence = PermissionPromptSequence()
        assertNull(sequence.claimNext(emptyMap(), Prompt.entries.toSet(), interactive = true))
        assertTrue(sequence.attempted.isEmpty())
    }

    @Test
    fun denialTimeoutOrLaunchFailureNeverAutomaticallyReplaysAttempt() {
        for (outcome in listOf(State.DENIED, State.UNKNOWN, State.MISSING)) {
            val sequence = PermissionPromptSequence()
            sequence.claimNext(missing, setOf(Prompt.ROOT), interactive = true)
            sequence.complete(Prompt.ROOT)
            assertNull(sequence.claimNext(mapOf(Prompt.ROOT to outcome), services, interactive = true))
            assertNull(sequence.claimNext(missing, setOf(Prompt.ROOT), interactive = true))
            assertEquals(Prompt.SHIZUKU, sequence.claimNext(missing, services, interactive = true))
        }
    }

    @Test
    fun reconstructionRetainsPendingUntilMatchingCompletion() {
        val original = PermissionPromptSequence()
        original.claimNext(missing, services, interactive = true)
        val restored = PermissionPromptSequence(original.attempted, original.pending)
        assertEquals(Prompt.SHIZUKU, restored.pending)
        assertEquals(setOf(Prompt.SHIZUKU), restored.attempted)
        assertNull(restored.claimNext(missing, services, interactive = true))
        assertFalse(restored.claimManual(Prompt.ROOT, interactive = true))
        assertTrue(restored.complete(Prompt.SHIZUKU))
        assertEquals(Prompt.ROOT, restored.claimNext(missing, services, interactive = true))
        assertFalse(restored.complete(Prompt.SHIZUKU))
        assertEquals(Prompt.ROOT, restored.pending)
    }

    @Test
    fun reconstructionRetainsPendingEvenIfSavedAttemptSetIsIncomplete() {
        val restored = PermissionPromptSequence(setOf(Prompt.ROOT), Prompt.SHIZUKU)
        assertEquals(Prompt.SHIZUKU, restored.pending)
        assertEquals(setOf(Prompt.ROOT, Prompt.SHIZUKU), restored.attempted)
        assertNull(restored.claimNext(missing, services, interactive = true))
        assertTrue(restored.complete(Prompt.SHIZUKU))
        assertEquals(Prompt.DHIZUKU, restored.claimNext(missing, services, interactive = true))
    }

    @Test
    fun explicitManualRetryReusesAttemptAndBlocksAutomaticOverlap() {
        val sequence = PermissionPromptSequence(attempted = setOf(Prompt.ROOT))
        assertNull(sequence.claimNext(missing, setOf(Prompt.ROOT), interactive = true))
        assertTrue(sequence.claimManual(Prompt.ROOT, interactive = true))
        assertEquals(Prompt.ROOT, sequence.pending)
        assertNull(sequence.claimNext(missing, android, interactive = true))
        assertTrue(sequence.complete(Prompt.ROOT))
        assertTrue(sequence.claimManual(Prompt.ROOT, interactive = true))
        assertEquals(setOf(Prompt.ROOT), sequence.attempted)
    }

    @Test
    fun inputSetAndSavedSnapshotsCannotChangeInternalAttemptHistory() {
        val input = mutableSetOf(Prompt.ROOT)
        val sequence = PermissionPromptSequence(input)
        val snapshot = sequence.attempted
        input.clear()
        sequence.claimNext(missing, services, interactive = true)
        assertEquals(setOf(Prompt.ROOT), snapshot)
        assertEquals(setOf(Prompt.ROOT, Prompt.SHIZUKU), sequence.attempted)
    }
}
