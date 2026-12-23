package app.smallthingz.injector

import android.content.SharedPreferences
import android.content.res.Configuration
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import smallthingz.ui.components.NativeThemeMode

class ControlAppSettingsTest {
    @Test fun readsPreferenceEffectiveThemeAndAvailableModesWithoutWriting() {
        val fixture = Fixture()
        val day = fixture.read().getJSONObject("theme")
        assertEquals("system", day.getString("mode"))
        assertEquals("system", day.getString("saved_mode"))
        assertEquals("light", day.getString("effective"))
        assertTrue(day.getBoolean("persistence_confirmed"))
        assertEquals(listOf("system", "light", "dark"), day.getJSONArray("available_modes").let {
            (0 until it.length()).map(it::getString)
        })
        fixture.systemUiMode = Configuration.UI_MODE_TYPE_CAR or Configuration.UI_MODE_NIGHT_YES
        assertEquals("dark", fixture.read().getJSONObject("theme").getString("effective"))
        assertEquals(0, fixture.commits)
    }

    @Test fun eachModeCompletesOnlyAfterDurableWriteAndUiDeliveryAndReloads() {
        val fixture = Fixture()
        for ((mode, code) in listOf("dark" to 2, "light" to 1, "system" to 0)) {
            val replies = mutableListOf<JSONObject>()
            fixture.request(mode, replies::add)
            assertTrue(replies.isEmpty())
            val pending = fixture.read().getJSONObject("theme")
            assertEquals(mode, pending.getString("mode"))
            fixture.queue.runWork()
            assertTrue(replies.isEmpty())
            assertEquals(code, fixture.durable[InjectorThemePreferences.KEY])
            fixture.queue.deliver()
            val reply = replies.single()
            assertEquals("succeeded", reply.getString("status"))
            assertEquals(mode, reply.getString("requested_mode"))
            assertTrue(reply.getBoolean("persisted"))
            assertEquals(mode, reply.getJSONObject("theme").getString("saved_mode"))
            assertEquals(InjectorThemePreferences.decode(code), InjectorThemePreferences.read(fixture.preferences))
            assertEquals(true, fixture.durable["onboarding_done"])
            assertEquals(2, fixture.durable.size)
        }
        assertEquals(3, fixture.commits)
        assertEquals(listOf(NativeThemeMode.DARK, NativeThemeMode.LIGHT, NativeThemeMode.SYSTEM), fixture.mirrors)
    }

    @Test fun explicitModesIgnoreSystemAndSystemResolvesAgainAtCompletion() {
        val fixture = Fixture()
        for (mode in listOf("dark", "light")) {
            fixture.request(mode) {}
            fixture.queue.runNext()
            for (system in listOf(Configuration.UI_MODE_NIGHT_YES, Configuration.UI_MODE_NIGHT_NO)) {
                fixture.systemUiMode = system
                assertEquals(mode, fixture.read().getJSONObject("theme").getString("effective"))
            }
        }
        var reply: JSONObject? = null
        fixture.request("system") { reply = it }
        fixture.queue.runWork()
        fixture.systemUiMode = Configuration.UI_MODE_NIGHT_YES
        fixture.queue.deliver()
        assertEquals("dark", reply!!.getJSONObject("theme").getString("effective"))
    }

    @Test fun failedWriteWithConfirmedRollbackReportsFailureAndRetainedMode() {
        val fixture = Fixture(1)
        fixture.outcomes += listOf(false, true)
        var reply: JSONObject? = null
        fixture.request("dark") { reply = it }
        fixture.queue.runNext()
        assertEquals("failed", reply!!.getString("status"))
        assertFalse(reply!!.getBoolean("persisted"))
        assertTrue(reply!!.getBoolean("rollback_confirmed"))
        assertEquals("light", reply!!.getJSONObject("theme").getString("mode"))
        assertEquals("light", reply!!.getJSONObject("theme").getString("saved_mode"))
        assertTrue(reply!!.getJSONObject("theme").getBoolean("persistence_confirmed"))
        assertEquals(1, fixture.durable[InjectorThemePreferences.KEY])
        assertTrue(fixture.mirrors.isEmpty())
    }

    @Test fun unconfirmedRollbackIsUnknownAndReadStaysUncertainUntilConfirmedWrite() {
        val fixture = Fixture(1)
        fixture.outcomes += listOf(false, false)
        var reply: JSONObject? = null
        fixture.request("dark") { reply = it }
        fixture.queue.runNext()
        assertEquals("unknown", reply!!.getString("status"))
        assertFalse(reply!!.getBoolean("persisted"))
        assertFalse(reply!!.getBoolean("rollback_confirmed"))
        assertTrue(reply!!.getString("message").contains("Saved theme is uncertain."))
        assertEquals("light", fixture.read().getJSONObject("theme").getString("saved_mode"))
        assertFalse(fixture.read().getJSONObject("theme").getBoolean("persistence_confirmed"))
        // Even requesting the retained mode must commit; memory alone is not a durable receipt.
        fixture.request("light") { reply = it }
        assertEquals("unknown", reply!!.getString("status"))
        fixture.queue.runNext()
        assertEquals("succeeded", reply!!.getString("status"))
        assertTrue(fixture.read().getJSONObject("theme").getBoolean("persistence_confirmed"))
        assertEquals(3, fixture.commits)
    }

    @Test fun recoveryPublishesOneSavedModeAndConfirmationPairBeforeUiCommittedNotification() {
        val fixture = Fixture(1)
        val observed = mutableListOf<Pair<String, Boolean>>()
        val uiCommitted = mutableListOf<NativeThemeMode>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            // Unconfined collectors inspect each publication inline, including the interval
            // before committedState is updated. Mixing that older flow into MCP would fail.
            scope.launch {
                fixture.controller.persistenceState.collect { snapshot ->
                    val theme = fixture.read().getJSONObject("theme")
                    observed += theme.getString("saved_mode") to theme.getBoolean("persistence_confirmed")
                    assertEquals(snapshot.mode.name.lowercase(), theme.getString("saved_mode"))
                    assertEquals(snapshot.confirmed, theme.getBoolean("persistence_confirmed"))
                }
            }
            scope.launch {
                fixture.controller.committedState.collect { mode ->
                    uiCommitted += mode
                    assertEquals(mode, fixture.controller.persistenceState.value.mode)
                }
            }
            fixture.outcomes += listOf(false, false)
            fixture.request("dark") {}
            fixture.queue.runNext()
            val uncertain = fixture.controller.persistenceState.value
            fixture.request("dark") {}
            assertSame(uncertain, fixture.controller.persistenceState.value)
            fixture.queue.runWork()
            assertEquals(listOf("light" to true, "light" to false, "dark" to true), observed)
            assertEquals(listOf(NativeThemeMode.LIGHT, NativeThemeMode.DARK), uiCommitted)
            assertEquals(NativeThemeMode.LIGHT, uncertain.mode)
            assertFalse(uncertain.confirmed)
            fixture.queue.deliver()
        } finally {
            scope.cancel()
        }
    }

    @Test fun invalidModesNeverQueueOrWriteOrInvokeCompletion() {
        val fixture = Fixture()
        for (invalid in listOf("", "Dark", "DARK", " dark", "dark ", "auto")) {
            try {
                fixture.request(invalid) { fail("Invalid mode completed") }
                fail("Invalid mode accepted: $invalid")
            } catch (_: IllegalArgumentException) {}
        }
        assertEquals(0, fixture.commits)
        assertEquals("system", fixture.read().getJSONObject("theme").getString("mode"))
    }

    @Test fun delayedReceiptKeepsItsWriteResultSeparateFromNewerSelection() {
        val fixture = Fixture()
        var darkReply: JSONObject? = null
        fixture.request("dark") { darkReply = it }
        fixture.queue.runWork()
        fixture.request("light") {}
        fixture.queue.runWork()
        fixture.queue.deliver()
        assertEquals("dark", darkReply!!.getString("requested_mode"))
        assertEquals("succeeded", darkReply!!.getString("status"))
        assertTrue(darkReply!!.getBoolean("persisted"))
        assertEquals("light", darkReply!!.getJSONObject("theme").getString("mode"))
        assertEquals("light", darkReply!!.getJSONObject("theme").getString("saved_mode"))
        fixture.queue.deliver()
    }

    @Test fun failureReceiptKeepsBothCausesAndBoundsItsMessage() {
        val queue = ThemeTestQueue()
        var result = InjectorThemeWriteResult.Failed(IllegalStateException("Storage full"), false,
            SecurityException("Repair denied"))
        val owner = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, _ -> result }, mirror = {}, execute = queue::enqueue, dispatch = queue::dispatch)
        var reply: JSONObject? = null
        ControlAppSettings.requestTheme(owner, "dark", { Configuration.UI_MODE_NIGHT_NO }) { reply = it }
        queue.runNext()
        assertEquals("unknown", reply!!.getString("status"))
        assertTrue(reply!!.getString("message").contains("Storage full"))
        assertTrue(reply!!.getString("message").contains("Repair denied"))
        assertFalse(reply!!.getBoolean("message_truncated"))
        result = InjectorThemeWriteResult.Failed(IllegalStateException("x".repeat(5000)), true)
        ControlAppSettings.requestTheme(owner, "light", { Configuration.UI_MODE_NIGHT_NO }) { reply = it }
        queue.runNext()
        assertEquals("failed", reply!!.getString("status"))
        assertTrue(reply!!.getString("message").length <= 4096)
        assertTrue(reply!!.getBoolean("message_truncated"))
    }

    private class Fixture(initialCode: Int = 0) {
        val queue = ThemeTestQueue()
        val values = mutableMapOf<String, Any>(InjectorThemePreferences.KEY to initialCode, "onboarding_done" to true)
        val durable = values.toMutableMap()
        val outcomes = mutableListOf<Boolean>()
        val mirrors = mutableListOf<NativeThemeMode>()
        var commits = 0
        var systemUiMode = Configuration.UI_MODE_NIGHT_NO
        val preferences = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getInt" -> values[args!![0] as String] as? Int ?: args[1] as Int
                "edit" -> editor()
                else -> error("Unexpected preference call: ${method.name}")
            }
        } as SharedPreferences
        val controller = InjectorThemeController(InjectorThemePreferences.read(preferences),
            persist = { previous, selected -> InjectorThemePreferences.persist(preferences, previous, selected) },
            mirror = { mirrors += it }, execute = queue::enqueue, dispatch = queue::dispatch)

        fun read(): JSONObject = ControlAppSettings.read(controller, systemUiMode)
        fun request(mode: String, complete: (JSONObject) -> Unit) =
            ControlAppSettings.requestTheme(controller, mode, { systemUiMode }, complete)

        private fun editor(): SharedPreferences.Editor {
            val updates = mutableMapOf<String, Any>()
            return Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
                arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
                when (method.name) {
                    "putInt" -> { updates[args!![0] as String] = args[1] as Int; proxy }
                    "commit" -> {
                        values.putAll(updates)
                        commits++
                        val saved = if (outcomes.isEmpty()) true else outcomes.removeAt(0)
                        if (saved) durable.putAll(values)
                        saved
                    }
                    else -> error("Unexpected editor call: ${method.name}")
                }
            } as SharedPreferences.Editor
        }
    }
}

class ControlThemeReceiptWriteTest {
    @Test fun successfulWritePublishesTerminalReceipt() {
        val writer = ControlThemeReceiptWrite()
        var stored = "unknown"
        assertTrue(writer.save("one", stored, "succeeded") { stored = it; true })
        assertEquals("succeeded", writer.read("one") { stored })
    }

    @Test fun throwingCommitAfterMemoryChangeAndThrowingRepairKeepUnknown() {
        val writer = ControlThemeReceiptWrite()
        var stored = "unknown"
        var calls = 0
        assertFalse(writer.save("one", stored, "succeeded") {
            if (calls++ == 0) stored = it
            throw IllegalStateException("Storage unavailable")
        })
        assertEquals("succeeded", stored) // Simulated unconfirmed preference memory.
        assertEquals("unknown", writer.read("one") { stored })
        assertEquals("unrelated", writer.read("two") { "unrelated" })
        assertEquals(2, calls)
    }

    @Test fun failedCommitRepairsUnknownAndLaterConfirmedCompletionCanReplaceIt() {
        val writer = ControlThemeReceiptWrite()
        var stored = "unknown"
        var calls = 0
        assertFalse(writer.save("one", stored, "succeeded") { stored = it; ++calls > 1 })
        assertEquals("unknown", stored)
        assertEquals("unknown", writer.read("one") { stored })
        assertTrue(writer.save("one", stored, "succeeded") { stored = it; true })
        assertEquals("succeeded", writer.read("one") { stored })
    }
}
