package app.smallthingz.injector

import android.app.UiModeManager
import android.content.res.Configuration
import org.junit.Assert.*
import org.junit.Test
import smallthingz.ui.components.NativeThemeMode

/** Hold disk and main publication independently, without threads, timing assertions or Android. */
internal class ThemeTestQueue {
    private val work = mutableListOf<() -> Unit>()
    private val deliveries = mutableListOf<() -> Unit>()
    fun enqueue(action: () -> Unit) { work += action }
    fun dispatch(action: () -> Unit) { deliveries += action }
    fun runWork() { work.removeAt(0).invoke() }
    fun deliver(index: Int = 0) { deliveries.removeAt(index).invoke() }
    fun runNext() { runWork(); deliver() }
}

class InjectorThemeControllerTest {
    @Test fun independentDayAndNightOverrideOppositePackageResourceState() {
        val day = Configuration.UI_MODE_TYPE_CAR or Configuration.UI_MODE_NIGHT_NO
        val night = Configuration.UI_MODE_TYPE_DESK or Configuration.UI_MODE_NIGHT_YES
        for (fallback in listOf(day, night)) {
            val independentDay = injectorSystemNightMode(false, fallback)
            val independentNight = injectorSystemNightMode(true, fallback)
            assertFalse(InjectorThemePreferences.isDark(NativeThemeMode.SYSTEM, independentDay))
            assertTrue(InjectorThemePreferences.isDark(NativeThemeMode.SYSTEM, independentNight))
            for (system in listOf(independentDay, independentNight)) {
                assertFalse(InjectorThemePreferences.isDark(NativeThemeMode.LIGHT, system))
                assertTrue(InjectorThemePreferences.isDark(NativeThemeMode.DARK, system))
            }
        }
    }

    @Test fun absentIndependentSourceUsesDeliveredConfigurationForSystemPalette() {
        assertFalse(InjectorThemePreferences.isDark(NativeThemeMode.SYSTEM,
            injectorSystemNightMode(null, Configuration.UI_MODE_NIGHT_NO)))
        assertTrue(InjectorThemePreferences.isDark(NativeThemeMode.SYSTEM,
            injectorSystemNightMode(null, Configuration.UI_MODE_NIGHT_YES)))
        assertFalse(InjectorThemePreferences.isDark(NativeThemeMode.SYSTEM,
            injectorSystemNightMode(null, Configuration.UI_MODE_NIGHT_UNDEFINED)))
    }

    @Test fun packageMirrorUsesExactReferenceApiThresholdAndModes() {
        for (mode in NativeThemeMode.entries) {
            for (sdk in listOf(28, 30, 31)) {
                assertNull(injectorApplicationNightMode(mode, sdk, true))
                assertNull(injectorApplicationNightMode(mode, sdk, false))
            }
        }
        for (sdk in listOf(32, 36)) {
            assertEquals(UiModeManager.MODE_NIGHT_AUTO,
                injectorApplicationNightMode(NativeThemeMode.SYSTEM, sdk, true))
            assertEquals(UiModeManager.MODE_NIGHT_NO,
                injectorApplicationNightMode(NativeThemeMode.LIGHT, sdk, true))
            assertEquals(UiModeManager.MODE_NIGHT_YES,
                injectorApplicationNightMode(NativeThemeMode.DARK, sdk, true))
        }
    }

    @Test fun missingIndependentSourceClearsForcedMirrorForEveryAcceptedMode() {
        for (mode in NativeThemeMode.entries) {
            for (sdk in listOf(32, 36)) {
                assertEquals(UiModeManager.MODE_NIGHT_AUTO, injectorApplicationNightMode(mode, sdk, false))
            }
        }
    }

    @Test fun immediateSelectionDoesNotRunDiskOrMirrorUntilWorkerAdvances() {
        val queue = ThemeTestQueue()
        val events = mutableListOf<String>()
        val owner = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, selected -> events += "persist:$selected"; InjectorThemeWriteResult.Saved },
            mirror = { events += "mirror:$it" }, execute = queue::enqueue, dispatch = queue::dispatch)
        owner.select(NativeThemeMode.DARK)
        assertEquals(NativeThemeMode.DARK, owner.mode)
        assertEquals(NativeThemeMode.SYSTEM, owner.committedState.value)
        assertTrue(events.isEmpty())
        queue.runWork()
        assertEquals(NativeThemeMode.DARK, owner.committedState.value)
        assertEquals(listOf("persist:DARK", "mirror:DARK"), events)
        queue.deliver()
        assertEquals(NativeThemeMode.DARK, owner.mode)
    }

    @Test fun startupReconciliationQueuedAfterSelectionReadsTheNewDurableChoice() {
        val queue = ThemeTestQueue()
        val mirrors = mutableListOf<NativeThemeMode>()
        val owner = InjectorThemeController(NativeThemeMode.LIGHT,
            persist = { _, _ -> InjectorThemeWriteResult.Saved }, mirror = { mirrors += it },
            execute = queue::enqueue, dispatch = queue::dispatch)
        owner.select(NativeThemeMode.DARK)
        owner.reconcileLaunch()
        queue.runNext()
        queue.runWork()
        assertEquals(listOf(NativeThemeMode.DARK, NativeThemeMode.DARK), mirrors)
    }

    @Test fun startupBeforeSelectionMirrorsAcceptedValueThenNewDurableValueInOrder() {
        val queue = ThemeTestQueue()
        val events = mutableListOf<String>()
        val owner = InjectorThemeController(NativeThemeMode.DARK,
            persist = { _, selected -> events += "persist:$selected"; InjectorThemeWriteResult.Saved },
            mirror = { events += "mirror:$it" }, execute = queue::enqueue, dispatch = queue::dispatch)
        owner.reconcileLaunch()
        owner.select(NativeThemeMode.LIGHT)
        assertEquals(NativeThemeMode.LIGHT, owner.mode)
        assertTrue(events.isEmpty())
        queue.runWork() // Startup cannot mirror the uncommitted immediate selection.
        queue.runNext()
        assertEquals(listOf("mirror:DARK", "persist:LIGHT", "mirror:LIGHT"), events)
    }

    @Test fun rapidSelectionsKeepLatestPresentationWhileDurableMirrorsFollowWorkerOrder() {
        val queue = ThemeTestQueue()
        val mirrors = mutableListOf<NativeThemeMode>()
        val owner = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, _ -> InjectorThemeWriteResult.Saved }, mirror = { mirrors += it },
            execute = queue::enqueue, dispatch = queue::dispatch)
        owner.select(NativeThemeMode.DARK)
        owner.select(NativeThemeMode.LIGHT)
        owner.select(NativeThemeMode.SYSTEM)
        queue.runWork()
        queue.deliver()
        assertEquals(NativeThemeMode.SYSTEM, owner.mode)
        assertEquals(NativeThemeMode.DARK, owner.committedState.value)
        queue.runWork()
        queue.deliver()
        assertEquals(NativeThemeMode.SYSTEM, owner.mode)
        queue.runNext()
        assertEquals(NativeThemeMode.SYSTEM, owner.mode)
        assertEquals(NativeThemeMode.SYSTEM, owner.committedState.value)
        assertEquals(listOf(NativeThemeMode.DARK, NativeThemeMode.LIGHT, NativeThemeMode.SYSTEM), mirrors)
    }

    @Test fun failureOfOlderSelectionCannotRevertOrReportAgainstNewerSelection() {
        val queue = ThemeTestQueue()
        val mirrors = mutableListOf<NativeThemeMode>()
        val owner = InjectorThemeController(NativeThemeMode.LIGHT,
            persist = { _, selected -> if (selected != NativeThemeMode.DARK) InjectorThemeWriteResult.Saved
                else InjectorThemeWriteResult.Failed(null, rollbackConfirmed = true) }, mirror = { mirrors += it },
            execute = queue::enqueue, dispatch = queue::dispatch)
        owner.select(NativeThemeMode.DARK)
        queue.runWork() // Its failure publication waits on main.
        owner.select(NativeThemeMode.SYSTEM)
        queue.deliver()
        assertEquals(NativeThemeMode.SYSTEM, owner.mode)
        assertNull(owner.failure.value)
        queue.runNext()
        assertEquals(NativeThemeMode.SYSTEM, owner.committedState.value)
        assertEquals(listOf(NativeThemeMode.SYSTEM), mirrors)
    }

    @Test fun latestFailureRevertsToLastSuccessfulQueuedChoiceNotInitialTheme() {
        val queue = ThemeTestQueue()
        val mirrors = mutableListOf<NativeThemeMode>()
        val owner = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, selected -> if (selected != NativeThemeMode.LIGHT) InjectorThemeWriteResult.Saved
                else InjectorThemeWriteResult.Failed(null, rollbackConfirmed = true) }, mirror = { mirrors += it },
            execute = queue::enqueue, dispatch = queue::dispatch)
        owner.select(NativeThemeMode.DARK)
        owner.select(NativeThemeMode.LIGHT)
        queue.runNext()
        assertEquals(NativeThemeMode.LIGHT, owner.mode)
        queue.runNext()
        assertEquals(NativeThemeMode.DARK, owner.mode)
        assertEquals(NativeThemeMode.DARK, owner.committedState.value)
        assertEquals(listOf(NativeThemeMode.DARK), mirrors)
        assertEquals(NativeThemeMode.LIGHT, owner.failure.value?.requested)
        owner.reconcileLaunch()
        queue.runWork()
        assertEquals(listOf(NativeThemeMode.DARK, NativeThemeMode.DARK), mirrors)
    }

    @Test fun queuedOldSuccessCannotOverwriteNewSelectionAfterItsMainPublicationWasDelayed() {
        val queue = ThemeTestQueue()
        val owner = InjectorThemeController(NativeThemeMode.SYSTEM, persist = { _, _ -> InjectorThemeWriteResult.Saved }, mirror = {},
            execute = queue::enqueue, dispatch = queue::dispatch)
        owner.select(NativeThemeMode.DARK)
        queue.runWork()
        owner.select(NativeThemeMode.LIGHT)
        queue.deliver()
        assertEquals(NativeThemeMode.LIGHT, owner.mode)
        queue.runNext()
        assertEquals(NativeThemeMode.LIGHT, owner.committedState.value)
    }

    @Test fun platformMirrorRejectionCannotRollBackDurableThemeOrBlockNextSelection() {
        val queue = ThemeTestQueue()
        var rejectMirror = true
        val failures = mutableListOf<RuntimeException>()
        val mirrors = mutableListOf<NativeThemeMode>()
        val owner = InjectorThemeController(NativeThemeMode.SYSTEM, persist = { _, _ -> InjectorThemeWriteResult.Saved },
            mirror = {
                if (rejectMirror) throw IllegalStateException("platform rejected own-package mirror")
                mirrors += it
            }, execute = queue::enqueue, dispatch = queue::dispatch, onMirrorFailure = { failures += it })
        owner.select(NativeThemeMode.DARK)
        queue.runNext()
        assertEquals(NativeThemeMode.DARK, owner.mode)
        assertEquals(NativeThemeMode.DARK, owner.committedState.value)
        assertEquals(1, failures.size)
        rejectMirror = false
        owner.select(NativeThemeMode.SYSTEM)
        queue.runNext()
        assertEquals(NativeThemeMode.SYSTEM, owner.committedState.value)
        assertEquals(listOf(NativeThemeMode.SYSTEM), mirrors)
    }

    @Test fun immediateSystemSelectionUsesIndependentNightWhileOldDurableMirrorStillExists() {
        for (systemDark in listOf(false, true)) {
            for (explicit in listOf(NativeThemeMode.LIGHT, NativeThemeMode.DARK)) {
                val queue = ThemeTestQueue()
                val mirrors = mutableListOf<Int?>()
                val owner = InjectorThemeController(explicit, persist = { _, _ -> InjectorThemeWriteResult.Saved },
                    mirror = { mirrors += injectorApplicationNightMode(it, 32, true) },
                    execute = queue::enqueue, dispatch = queue::dispatch)
                owner.reconcileLaunch()
                queue.runWork()
                owner.select(NativeThemeMode.SYSTEM)
                val oldPackageConfig = if (explicit == NativeThemeMode.DARK) Configuration.UI_MODE_NIGHT_YES
                    else Configuration.UI_MODE_NIGHT_NO
                assertEquals(explicit, owner.committedState.value)
                assertEquals(systemDark, InjectorThemePreferences.isDark(owner.mode,
                    injectorSystemNightMode(systemDark, oldPackageConfig)))
                queue.runNext()
                assertEquals(UiModeManager.MODE_NIGHT_AUTO, mirrors.last())
            }
        }
    }
}
