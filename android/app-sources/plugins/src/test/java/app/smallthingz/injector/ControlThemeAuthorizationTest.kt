package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test
import smallthingz.ui.components.NativeThemeMode

/** Hold persistence independently of selection: the check must guard the actual queued write. */
class ControlThemeAuthorizationTest {
    @Test fun deniedWriteDoesNotClaimPreviouslyUncertainStorageWasRestored() {
        val queue = ThemeTestQueue()
        var writes = 0
        var result: InjectorThemeWriteResult? = null
        val controller = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, _ ->
                writes++
                InjectorThemeWriteResult.Failed(IllegalStateException("Storage unavailable"), false)
            },
            mirror = {}, execute = queue::enqueue, dispatch = queue::dispatch)
        controller.select(NativeThemeMode.DARK)
        queue.runNext()
        assertFalse(controller.persistenceState.value.confirmed)

        controller.select(NativeThemeMode.LIGHT, beforePersist = { throw SecurityException("Revoked") }) {
            result = it
        }
        queue.runNext()
        assertEquals(1, writes)
        assertFalse(controller.persistenceState.value.confirmed)
        assertFalse((result as InjectorThemeWriteResult.Failed).rollbackConfirmed)
        assertNull(controller.failure.value)
    }

    @Test fun revokedBetweenSelectionAndPersistenceNeverWritesMirrorsOrOffersUiRetry() {
        val queue = ThemeTestQueue()
        var allowed = true
        var writes = 0
        var mirrors = 0
        var checks = 0
        var result: InjectorThemeWriteResult? = null
        val controller = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, _ -> writes++; InjectorThemeWriteResult.Saved },
            mirror = { mirrors++ }, execute = queue::enqueue, dispatch = queue::dispatch)
        controller.select(NativeThemeMode.DARK, beforePersist = {
            checks++
            if (!allowed) throw SecurityException("Original grant revoked")
        }) { result = it }
        assertEquals(0, checks)
        assertEquals(NativeThemeMode.DARK, controller.mode)
        allowed = false
        queue.runNext()
        assertEquals(1, checks)
        assertEquals(0, writes)
        assertEquals(0, mirrors)
        assertEquals(NativeThemeMode.SYSTEM, controller.mode)
        assertEquals(NativeThemeMode.SYSTEM, controller.persistenceState.value.mode)
        assertNull(controller.failure.value)
        assertTrue((result as InjectorThemeWriteResult.Failed).rollbackConfirmed)
    }

    @Test fun allowedWriteChecksImmediatelyBeforePersistAndCompletesAfterPublish() {
        val queue = ThemeTestQueue()
        val events = mutableListOf<String>()
        val controller = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, _ -> events += "persist"; InjectorThemeWriteResult.Saved },
            mirror = { events += "mirror" }, execute = queue::enqueue, dispatch = queue::dispatch)
        controller.select(NativeThemeMode.DARK, beforePersist = { events += "job check" }) {
            assertEquals(InjectorThemeWriteResult.Saved, it)
            events += "complete"
        }
        assertTrue(events.isEmpty())
        queue.runWork()
        assertEquals(listOf("job check", "persist", "mirror"), events)
        queue.deliver()
        assertEquals(listOf("job check", "persist", "mirror", "complete"), events)
    }

    @Test fun failedAuthorizationStorageDoesNotWriteOrOverwriteALaterUiSelection() {
        val queue = ThemeTestQueue()
        val writes = mutableListOf<NativeThemeMode>()
        val controller = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, selected -> writes += selected; InjectorThemeWriteResult.Saved },
            mirror = {}, execute = queue::enqueue, dispatch = queue::dispatch)
        controller.select(NativeThemeMode.DARK, beforePersist = { error("Grant store unavailable") })
        controller.select(NativeThemeMode.LIGHT) // Ordinary UI has no SDK authorization dependency.
        queue.runNext()
        assertTrue(writes.isEmpty())
        assertEquals(NativeThemeMode.LIGHT, controller.mode)
        queue.runNext()
        assertEquals(listOf(NativeThemeMode.LIGHT), writes)
        assertEquals(NativeThemeMode.LIGHT, controller.persistenceState.value.mode)
        assertNull(controller.failure.value)
    }
}
