package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationsTest {
    @Test
    fun scheduleIntervalUsesMinutesAndNeverReliesOnPlatformClamping() {
        assertEquals(900_000L, automationIntervalMillis(15))
        assertEquals(1_800_000L, automationIntervalMillis(30))
        assertEquals(604_800_000L, automationIntervalMillis(10_080))
        for (minutes in listOf(Int.MIN_VALUE, 0, 14, 10_081, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { automationIntervalMillis(minutes) }
        }
    }

    @Test
    fun storedConsentGatesJobDeliveryEvenAfterDisableAndReenable() {
        val initial = AutomationStore().add(AutomationAction.Haptics(true), 15).records.single()
        assertFalse(initial.acceptsJob(initial.version))
        assertEquals(AutomationSchedule.DISABLED, initial.status(initial.version).schedule)

        val firstEnable = initial.withEnabled(true)
        assertEquals(AutomationSchedule.NOT_SCHEDULED, firstEnable.status(null).schedule)
        assertEquals(AutomationSchedule.SCHEDULED, firstEnable.status(firstEnable.version).schedule)
        assertEquals(firstEnable.version, firstEnable.withEnabled(true).version)

        val disabled = firstEnable.withEnabled(false)
        val reenabled = disabled.withEnabled(true)
        assertFalse(disabled.acceptsJob(firstEnable.version))
        assertFalse(reenabled.acceptsJob(firstEnable.version))
        assertEquals(AutomationSchedule.NOT_SCHEDULED, reenabled.status(firstEnable.version).schedule)
        assertTrue(reenabled.acceptsJob(reenabled.version))
    }

    @Test
    fun localJsonRoundTripsAllActionsConsentAndLastResult() {
        val store = AutomationStore()
            .add(AutomationAction.LaunchApp("com.example.App_2"), 15)
            .add(AutomationAction.ScreenTimeout(600), 30)
            .add(AutomationAction.Haptics(false), 45)
        val launch = store.records.first().withEnabled(true).copy(
            lastResult = AutomationResult(1_795_000_000_000L, "Tap-to-open notification posted."),
        )
        val configured = store.copy(records = listOf(launch) + store.records.drop(1))

        val decoded = AutomationStore.decode(configured.encode())
        assertEquals(configured, decoded)
        assertTrue(decoded.records.first().acceptsJob(launch.version))
        assertNull(decoded.records.last().lastResult)
        assertFalse(decoded.records.last().automation.enabled)
    }

    @Test
    fun configurationRejectsIntentStringsWildcardsAndInvalidTimeouts() {
        for (name in listOf("", "com.example.*", "com.example/.Main", "intent:#Intent", " com.example", "a".repeat(256))) {
            assertThrows(IllegalArgumentException::class.java) {
                AutomationStore().add(AutomationAction.LaunchApp(name), 15)
            }
        }
        for (seconds in listOf(-1, 14, 601, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) {
                AutomationStore().add(AutomationAction.ScreenTimeout(seconds), 15)
            }
        }
    }

    @Test
    fun storedActionsRejectUnknownActionsCoercionsAndExtraFields() {
        val saved = AutomationStore().add(AutomationAction.Haptics(true), 15).encode()
        val invalidActions = listOf(
            JSONObject().put("shell", "echo hi"),
            JSONObject().put("haptics", "true"),
            JSONObject().put("screenTimeout", 15.5),
            JSONObject().put("launchApp", "com.example/.Main"),
            JSONObject().put("launchApp", "com.example").put("intentAction", "android.intent.action.VIEW"),
        )
        for (action in invalidActions) {
            val json = JSONObject(saved)
            json.getJSONArray("workflows").getJSONObject(0).put("action", action)
            assertThrows(IllegalArgumentException::class.java) { AutomationStore.decode(json.toString()) }
        }
    }

    @Test
    fun storedListRejectsDuplicateIdsAndInconsistentConsent() {
        val saved = AutomationStore().add(AutomationAction.Haptics(false), 15).encode()
        val duplicate = JSONObject(saved)
        val entries = duplicate.getJSONArray("workflows")
        entries.put(entries.getJSONObject(0))
        assertThrows(IllegalArgumentException::class.java) { AutomationStore.decode(duplicate.toString()) }

        val unconfirmed = JSONObject(saved)
        unconfirmed.getJSONArray("workflows").getJSONObject(0).put("enabled", true)
        assertThrows(IllegalArgumentException::class.java) { AutomationStore.decode(unconfirmed.toString()) }
    }

    @Test
    fun storeIsBoundedAndNeverReusesARemovedWorkflowsJobId() {
        var store = AutomationStore()
        repeat(MAX_AUTOMATIONS) { store = store.add(AutomationAction.ScreenTimeout(60), 15) }
        assertThrows(IllegalStateException::class.java) {
            store.add(AutomationAction.ScreenTimeout(60), 15)
        }

        val removedId = store.records.last().automation.id
        val retained = store.remove(removedId)
        val reloaded = AutomationStore.decode(retained.encode())
        assertThrows(IllegalStateException::class.java) { reloaded.requireRecord(removedId) }
        val newRecord = reloaded.add(AutomationAction.ScreenTimeout(60), 15).records.last()
        assertTrue(newRecord.automation.id > removedId)
        assertFalse(newRecord.automation.enabled)
    }
}
