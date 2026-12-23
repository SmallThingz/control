package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test
import smallthingz.ui.components.NativeThemeMode

class InjectorThemeCompletionTest {
    @Test fun supersededFailureAndSuccessCompleteWithTheirOwnResultsAfterPublication() {
        val queue = ThemeTestQueue()
        val failure = InjectorThemeWriteResult.Failed(IllegalStateException("Storage full"), false,
            SecurityException("Repair denied"))
        val completions = mutableListOf<Pair<String, InjectorThemeWriteResult>>()
        val owner = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, selected -> if (selected == NativeThemeMode.DARK) failure else InjectorThemeWriteResult.Saved },
            mirror = {}, execute = queue::enqueue, dispatch = queue::dispatch)
        owner.select(NativeThemeMode.DARK) { completions += "dark" to it }
        queue.runWork()
        assertFalse(owner.persistenceState.value.confirmed)
        owner.select(NativeThemeMode.LIGHT) {
            assertEquals(NativeThemeMode.LIGHT, owner.mode)
            completions += "light" to it
        }
        queue.runWork()
        assertTrue(completions.isEmpty())
        assertTrue(owner.persistenceState.value.confirmed)
        queue.deliver(1) // Deliberately deliver the newer success first.
        queue.deliver()
        assertEquals(listOf("light", "dark"), completions.map { it.first })
        assertSame(InjectorThemeWriteResult.Saved, completions[0].second)
        assertSame(failure, completions[1].second)
        assertEquals(NativeThemeMode.LIGHT, owner.mode)
        assertNull(owner.failure.value)
    }

    @Test fun completionObservesLatestFailurePublicationAndConfirmedRollback() {
        val queue = ThemeTestQueue()
        val result = InjectorThemeWriteResult.Failed(null, true)
        val owner = InjectorThemeController(NativeThemeMode.LIGHT,
            persist = { _, _ -> result }, mirror = { fail("Failed write mirrored") },
            execute = queue::enqueue, dispatch = queue::dispatch)
        var calls = 0
        owner.select(NativeThemeMode.DARK) {
            calls++
            assertSame(result, it)
            assertSame(result, owner.failure.value!!.result)
            assertEquals(NativeThemeMode.LIGHT, owner.mode)
            assertTrue(owner.persistenceState.value.confirmed)
        }
        assertEquals(0, calls)
        queue.runWork()
        assertEquals(0, calls)
        queue.deliver()
        assertEquals(1, calls)
    }

    @Test fun mirrorFailureDoesNotTurnDurablySavedThemeIntoFailedCompletion() {
        val queue = ThemeTestQueue()
        val events = mutableListOf<String>()
        val owner = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, _ -> events += "commit"; InjectorThemeWriteResult.Saved },
            mirror = { events += "mirror"; throw IllegalStateException("Platform refused") },
            execute = queue::enqueue, dispatch = queue::dispatch,
            onMirrorFailure = { events += "mirror_failure" })
        owner.select(NativeThemeMode.DARK) {
            assertSame(InjectorThemeWriteResult.Saved, it)
            assertEquals(NativeThemeMode.DARK, owner.mode)
            events += "complete"
        }
        queue.runNext()
        assertEquals(listOf("commit", "mirror", "mirror_failure", "complete"), events)
    }

    @Test fun confirmedRollbackRepairsSnapshotWithoutPublishingRejectedModeToCommittedUi() {
        val queue = ThemeTestQueue()
        var outcome: InjectorThemeWriteResult = InjectorThemeWriteResult.Failed(null, false)
        lateinit var owner: InjectorThemeController
        owner = InjectorThemeController(NativeThemeMode.LIGHT,
            persist = { previous, _ -> assertEquals(NativeThemeMode.LIGHT, previous); outcome },
            mirror = { selected ->
                assertEquals(selected, owner.committedState.value)
                assertEquals(InjectorThemePersistenceSnapshot(selected, true), owner.persistenceState.value)
            }, execute = queue::enqueue, dispatch = queue::dispatch)
        owner.select(NativeThemeMode.DARK)
        queue.runNext()
        val uncertain = owner.persistenceState.value
        assertEquals(InjectorThemePersistenceSnapshot(NativeThemeMode.LIGHT, false), uncertain)
        outcome = InjectorThemeWriteResult.Failed(null, true)
        owner.select(NativeThemeMode.SYSTEM)
        queue.runWork()
        assertEquals(InjectorThemePersistenceSnapshot(NativeThemeMode.LIGHT, true), owner.persistenceState.value)
        assertEquals(NativeThemeMode.LIGHT, owner.committedState.value)
        assertEquals(NativeThemeMode.SYSTEM, owner.mode) // Main publication still waits.
        assertFalse(uncertain.confirmed)
        queue.deliver()
        assertEquals(NativeThemeMode.LIGHT, owner.mode)
        outcome = InjectorThemeWriteResult.Saved
        owner.select(NativeThemeMode.DARK)
        queue.runNext()
        assertEquals(NativeThemeMode.DARK, owner.committedState.value)
    }
}
