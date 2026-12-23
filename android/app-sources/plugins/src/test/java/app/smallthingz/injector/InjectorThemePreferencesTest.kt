package app.smallthingz.injector

import android.content.SharedPreferences
import android.content.res.Configuration
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import smallthingz.ui.components.NativeThemeMode

class InjectorThemePreferencesTest {
    @Test fun absentAndUnknownValuesFollowSystemWithoutWriting() {
        val store = PreferencesFixture()
        assertEquals(NativeThemeMode.SYSTEM, InjectorThemePreferences.read(store.preferences))
        for (invalid in listOf(-1, 17, "dark", true)) {
            store.values[InjectorThemePreferences.KEY] = invalid
            assertEquals(NativeThemeMode.SYSTEM, InjectorThemePreferences.read(store.preferences))
            assertEquals(invalid, store.values[InjectorThemePreferences.KEY])
        }
        assertEquals(0, store.writes)
    }

    @Test fun everySelectionReloadsFromStableCodeAndPreservesOtherSettings() {
        val store = PreferencesFixture()
        store.values["onboarding_done"] = true
        store.values["setup_prompt_pending"] = "BATTERY"
        for ((mode, code) in listOf(NativeThemeMode.DARK to 2, NativeThemeMode.LIGHT to 1,
            NativeThemeMode.SYSTEM to 0)) {
            InjectorThemePreferences.write(store.preferences, mode)
            assertEquals(code, store.values[InjectorThemePreferences.KEY])
            val reloaded = PreferencesFixture(store.values.toMutableMap())
            assertEquals(mode, InjectorThemePreferences.read(reloaded.preferences))
            assertEquals(true, reloaded.values["onboarding_done"])
            assertEquals("BATTERY", reloaded.values["setup_prompt_pending"])
            assertEquals(3, reloaded.values.size)
        }
        assertEquals(3, store.writes)
    }

    @Test fun systemTracksNightChangesAndExplicitModesRemainFixed() {
        val day = Configuration.UI_MODE_TYPE_CAR or Configuration.UI_MODE_NIGHT_NO
        val night = Configuration.UI_MODE_TYPE_DESK or Configuration.UI_MODE_NIGHT_YES
        assertFalse(InjectorThemePreferences.isDark(NativeThemeMode.SYSTEM, day))
        assertTrue(InjectorThemePreferences.isDark(NativeThemeMode.SYSTEM, night))
        assertFalse(InjectorThemePreferences.isDark(NativeThemeMode.SYSTEM, Configuration.UI_MODE_NIGHT_UNDEFINED))
        for (system in listOf(day, night, Configuration.UI_MODE_NIGHT_UNDEFINED)) {
            assertFalse(InjectorThemePreferences.isDark(NativeThemeMode.LIGHT, system))
            assertTrue(InjectorThemePreferences.isDark(NativeThemeMode.DARK, system))
            // The context override must not freeze UI type, locale, font scale or display density.
            assertEquals(Configuration.UI_MODE_NIGHT_NO,
                InjectorThemePreferences.nightMode(NativeThemeMode.LIGHT, system))
            assertEquals(Configuration.UI_MODE_NIGHT_YES,
                InjectorThemePreferences.nightMode(NativeThemeMode.DARK, system))
        }
    }

    @Test fun failedCommitDoesNotPublishOrMirrorUnacceptedMemoryAndRestoresOnlyThemeKey() {
        val store = PreferencesFixture(mutableMapOf(InjectorThemePreferences.KEY to 1,
            "onboarding_done" to true))
        val mirrors = mutableListOf<NativeThemeMode>()
        val queue = ThemeTestQueue()
        val owner = InjectorThemeController(InjectorThemePreferences.read(store.preferences),
            persist = { previous, selected -> InjectorThemePreferences.persist(store.preferences, previous, selected) },
            mirror = { mirrors += it }, execute = queue::enqueue, dispatch = queue::dispatch)
        store.commitResults += listOf(false, true)
        store.onCommit = {
            // Android has changed memory here, but durable acceptance has not happened.
            assertEquals(NativeThemeMode.LIGHT, owner.committedState.value)
            assertTrue(mirrors.isEmpty())
        }
        owner.select(NativeThemeMode.DARK)
        assertEquals(NativeThemeMode.DARK, owner.mode) // Immediate selector; no disk work yet.
        assertEquals(0, store.writes)
        queue.runNext()
        assertEquals(NativeThemeMode.LIGHT, owner.mode)
        assertEquals(1, store.values[InjectorThemePreferences.KEY])
        assertEquals(1, store.durableValues[InjectorThemePreferences.KEY])
        assertEquals(true, store.values["onboarding_done"])
        assertEquals(true, store.durableValues["onboarding_done"])
        assertTrue(mirrors.isEmpty())
    }

    @Test fun failedRollbackStillKeepsProcessAcceptedModeAndRepairsMemoryForLaterEdits() {
        val store = PreferencesFixture(mutableMapOf(InjectorThemePreferences.KEY to 2))
        val mirrors = mutableListOf<NativeThemeMode>()
        val queue = ThemeTestQueue()
        val owner = InjectorThemeController(NativeThemeMode.DARK,
            persist = { previous, selected -> InjectorThemePreferences.persist(store.preferences, previous, selected) },
            mirror = { mirrors += it }, execute = queue::enqueue, dispatch = queue::dispatch)
        store.commitResults += listOf(false, false)
        owner.select(NativeThemeMode.SYSTEM)
        queue.runNext()
        assertEquals(NativeThemeMode.DARK, owner.mode)
        assertEquals(2, store.values[InjectorThemePreferences.KEY])
        assertTrue(mirrors.isEmpty())
        owner.select(NativeThemeMode.LIGHT)
        queue.runNext()
        assertEquals(NativeThemeMode.LIGHT, owner.mode)
        assertEquals(1, store.durableValues[InjectorThemePreferences.KEY])
        assertEquals(listOf(NativeThemeMode.LIGHT), mirrors)
    }

    @Test fun thrownPersistenceFailureKeepsPriorChoiceAndOtherSettings() {
        val store = PreferencesFixture(mutableMapOf(InjectorThemePreferences.KEY to 1,
            "setup_prompt_pending" to "BATTERY"))
        store.throwsRemaining = 1
        assertFalse(InjectorThemePreferences.write(store.preferences, NativeThemeMode.DARK))
        assertEquals(NativeThemeMode.LIGHT, InjectorThemePreferences.read(store.preferences))
        assertEquals("BATTERY", store.values["setup_prompt_pending"])
        assertEquals(1, store.durableValues[InjectorThemePreferences.KEY])
    }

    @Test fun acceptedSelectionPublishesOnlyAfterDurableCommitAndBeforeLaunchMirror() {
        val store = PreferencesFixture()
        lateinit var owner: InjectorThemeController
        val queue = ThemeTestQueue()
        val mirrors = mutableListOf<NativeThemeMode>()
        owner = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { previous, selected -> InjectorThemePreferences.persist(store.preferences, previous, selected) },
            mirror = { selected ->
                assertEquals(selected, owner.committedState.value)
                assertEquals(InjectorThemePreferences.encode(selected), store.durableValues[InjectorThemePreferences.KEY])
                mirrors += selected
            }, execute = queue::enqueue, dispatch = queue::dispatch)
        store.onCommit = {
            assertEquals(NativeThemeMode.SYSTEM, owner.committedState.value)
            assertTrue(mirrors.isEmpty())
        }
        owner.select(NativeThemeMode.DARK)
        assertEquals(NativeThemeMode.DARK, owner.state.value)
        assertEquals(NativeThemeMode.SYSTEM, owner.committedState.value)
        assertEquals(0, store.writes)
        queue.runNext()
        assertEquals(NativeThemeMode.DARK, owner.committedState.value)
        assertEquals(listOf(NativeThemeMode.DARK), mirrors)
    }

    @Test fun failedWriteAndRollbackRetainBothCausesAndDoNotClaimDurableRestoration() {
        val store = PreferencesFixture(mutableMapOf(InjectorThemePreferences.KEY to 1))
        val original = IllegalStateException("No space left for theme preference")
        val rollback = SecurityException("Preference directory is read-only")
        store.commitExceptions += listOf(original, rollback)
        val result = InjectorThemePreferences.persist(store.preferences, NativeThemeMode.LIGHT,
            NativeThemeMode.DARK) as InjectorThemeWriteResult.Failed
        assertSame(original, result.cause)
        assertSame(rollback, result.rollbackCause)
        assertFalse(result.rollbackConfirmed)
        // Memory has the prior choice, but this is explicitly NOT evidence of a durable repair.
        assertEquals(1, store.values[InjectorThemePreferences.KEY])
    }

    @Test fun unconfirmedCommitsWithoutExceptionsStillReportUncertainPersistence() {
        val store = PreferencesFixture(mutableMapOf(InjectorThemePreferences.KEY to 1))
        store.commitResults += listOf(false, false)
        val result = InjectorThemePreferences.persist(store.preferences, NativeThemeMode.LIGHT,
            NativeThemeMode.DARK) as InjectorThemeWriteResult.Failed
        assertEquals(null, result.cause)
        assertEquals(null, result.rollbackCause)
        assertFalse(result.rollbackConfirmed)
    }

    @Test fun successfulRepairIsDistinguishedFromTheRejectedRequestedWrite() {
        val store = PreferencesFixture(mutableMapOf(InjectorThemePreferences.KEY to 1))
        store.commitResults += listOf(false, true)
        val result = InjectorThemePreferences.persist(store.preferences, NativeThemeMode.LIGHT,
            NativeThemeMode.DARK) as InjectorThemeWriteResult.Failed
        assertTrue(result.rollbackConfirmed)
        assertEquals(1, store.durableValues[InjectorThemePreferences.KEY])
    }

    /** Exercise the Android preference interface without a device or a framework implementation. */
    private class PreferencesFixture(val values: MutableMap<String, Any> = mutableMapOf()) {
        var writes = 0
            private set
        val durableValues = values.toMutableMap()
        val commitResults = mutableListOf<Boolean>()
        val commitExceptions = mutableListOf<RuntimeException>()
        var throwsRemaining = 0
        var onCommit: (() -> Unit)? = null

        private fun editor(): SharedPreferences.Editor {
            val updates = mutableMapOf<String, Any>()
            return Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
                arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
                when (method.name) {
                    "putInt" -> { updates[args!![0] as String] = args[1] as Int; proxy }
                    "commit" -> {
                        values.putAll(updates)
                        writes++
                        onCommit?.invoke()
                        if (commitExceptions.isNotEmpty()) throw commitExceptions.removeAt(0)
                        if (throwsRemaining > 0) {
                            throwsRemaining--
                            throw IllegalStateException("persistence unavailable")
                        }
                        val saved = if (commitResults.isEmpty()) true else commitResults.removeAt(0)
                        if (saved) durableValues.putAll(values)
                        saved
                    }
                    else -> error("Unexpected editor call: ${method.name}")
                }
            } as SharedPreferences.Editor
        }

        val preferences: SharedPreferences = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getInt" -> values[args!![0] as String]?.let { it as Int } ?: args[1] as Int
                "edit" -> editor()
                else -> error("Unexpected preferences call: ${method.name}")
            }
        } as SharedPreferences
    }
}
