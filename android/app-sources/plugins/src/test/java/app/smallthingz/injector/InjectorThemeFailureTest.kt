package app.smallthingz.injector

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import smallthingz.ui.components.NativeThemeMode

class InjectorThemeFailureTest {
    @Test fun failedRequestedChoiceSurvivesClosedObserverAndIsReplayedToReplacement() {
        val queue = ThemeTestQueue()
        val cause = IllegalStateException("Storage unavailable")
        val owner = InjectorThemeController(NativeThemeMode.LIGHT,
            persist = { _, _ -> InjectorThemeWriteResult.Failed(cause, false) }, mirror = {},
            execute = queue::enqueue, dispatch = queue::dispatch)
        val departed = mutableListOf<InjectorThemeSaveFailure?>()
        val oldScope = CoroutineScope(Dispatchers.Unconfined)
        oldScope.launch { owner.failure.collect { departed += it } }
        owner.select(NativeThemeMode.DARK)
        oldScope.cancel() // Settings stops/closes before the worker completes.
        queue.runNext()
        assertEquals(listOf<InjectorThemeSaveFailure?>(null), departed)
        assertEquals(NativeThemeMode.LIGHT, owner.mode)
        val failure = checkNotNull(owner.failure.value)
        assertEquals(NativeThemeMode.DARK, failure.requested)
        assertSame(cause, failure.result.cause)
        assertFalse(failure.result.rollbackConfirmed)
        val replacement = mutableListOf<InjectorThemeSaveFailure?>()
        val newScope = CoroutineScope(Dispatchers.Unconfined)
        try {
            newScope.launch { owner.failure.collect { replacement += it } }
            assertEquals(listOf(failure), replacement)
        } finally { newScope.cancel() }
    }

    @Test fun retryTargetsFailedChoiceAndOnlySuccessfulWriteMirrorsIt() {
        val queue = ThemeTestQueue()
        val attempted = mutableListOf<NativeThemeMode>()
        val mirrored = mutableListOf<NativeThemeMode>()
        var fail = true
        val owner = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, selected ->
                attempted += selected
                if (fail) InjectorThemeWriteResult.Failed(null, false) else InjectorThemeWriteResult.Saved
            }, mirror = { mirrored += it }, execute = queue::enqueue, dispatch = queue::dispatch)
        owner.select(NativeThemeMode.DARK)
        queue.runNext()
        val failure = checkNotNull(owner.failure.value)
        assertTrue(mirrored.isEmpty())
        assertEquals(NativeThemeMode.SYSTEM, owner.mode)
        fail = false
        assertTrue(owner.retry(failure))
        assertNull(owner.failure.value)
        assertEquals(NativeThemeMode.DARK, owner.mode)
        assertEquals(NativeThemeMode.SYSTEM, owner.committedState.value)
        assertFalse("A retired Retry callback cannot enqueue the same failure again", owner.retry(failure))
        queue.runNext()
        assertEquals(listOf(NativeThemeMode.DARK, NativeThemeMode.DARK), attempted)
        assertEquals(listOf(NativeThemeMode.DARK), mirrored)
        assertEquals(NativeThemeMode.DARK, owner.committedState.value)
        assertNull(owner.failure.value)
    }

    @Test fun newSelectionInvalidatesOldFailureAndItsRetainedRetryCallback() {
        val queue = ThemeTestQueue()
        val owner = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, selected -> if (selected == NativeThemeMode.DARK)
                InjectorThemeWriteResult.Failed(null, true) else InjectorThemeWriteResult.Saved },
            mirror = {}, execute = queue::enqueue, dispatch = queue::dispatch)
        owner.select(NativeThemeMode.DARK)
        queue.runNext()
        val old = checkNotNull(owner.failure.value)
        owner.select(NativeThemeMode.LIGHT)
        assertNull(owner.failure.value)
        assertFalse(owner.retry(old))
        queue.runNext()
        assertEquals(NativeThemeMode.LIGHT, owner.mode)
        assertNull(owner.failure.value)
    }

    @Test fun failedRetryKeepsItsNewCauseAndUncertainty() {
        val queue = ThemeTestQueue()
        var result = InjectorThemeWriteResult.Failed(IllegalStateException("Write denied"), true)
        val owner = InjectorThemeController(NativeThemeMode.LIGHT,
            persist = { _, _ -> result }, mirror = {}, execute = queue::enqueue, dispatch = queue::dispatch)
        owner.select(NativeThemeMode.DARK)
        queue.runNext()
        val first = checkNotNull(owner.failure.value)
        result = InjectorThemeWriteResult.Failed(IllegalStateException("Device full"), false,
            IllegalStateException("Repair not confirmed"))
        assertTrue(owner.retry(first))
        queue.runNext()
        val next = checkNotNull(owner.failure.value)
        assertNotEquals(first.request, next.request)
        assertSame(result, next.result)
        assertFalse(owner.retry(first))
    }

    @Test fun uncertainFailureExplainsRequestedChoiceAndPreservesDistinctCausesWithoutClaimingRestoration() {
        val failure = InjectorThemeSaveFailure(1, NativeThemeMode.DARK,
            InjectorThemeWriteResult.Failed(IllegalStateException("No space left"), false,
                IllegalStateException("Repair denied")))
        assertEquals("Could not save Dark theme.\nNo space left\nSaved theme is uncertain.\nRepair denied",
            injectorThemeSaveError(failure, "Dark"))
        assertFalse(injectorThemeSaveError(failure, "Dark").contains("restored", ignoreCase = true))
    }

    @Test fun falseWithoutExceptionGetsAnActionableFailureAndNoInventedCause() {
        val uncertain = InjectorThemeSaveFailure(2, NativeThemeMode.SYSTEM,
            InjectorThemeWriteResult.Failed(null, false))
        assertEquals("Could not save System theme.\nSaved theme is uncertain.", injectorThemeSaveError(uncertain, "System"))
        val repaired = uncertain.copy(result = InjectorThemeWriteResult.Failed(null, true))
        assertEquals("Could not save System theme.", injectorThemeSaveError(repaired, "System"))
    }

    @Test fun repeatedCauseIsShownOnce() {
        val cause = IllegalStateException("Storage unavailable")
        val failure = InjectorThemeSaveFailure(3, NativeThemeMode.LIGHT,
            InjectorThemeWriteResult.Failed(cause, false, cause))
        val message = injectorThemeSaveError(failure, "Light")
        assertEquals(1, Regex("Storage unavailable").findAll(message).count())
    }
}
