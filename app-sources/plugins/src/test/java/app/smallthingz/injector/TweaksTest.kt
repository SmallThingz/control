package app.smallthingz.injector

import app.smallthingz.injector.Tweak.Haptics
import app.smallthingz.injector.Tweak.Timeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TweaksTest {
    @Test
    fun applySavesOriginalValueBeforeWriting() {
        val system = FakeSystem(Timeout to "60000")
        val journal = FakeJournal()
        val controller = Tweaks(system, journal)
        val change = Change("60000", "120000")
        system.beforeWrite = { tweak, value ->
            assertEquals(Timeout, tweak)
            assertEquals("120000", value)
            assertEquals("60000", system.read(Timeout))
            assertEquals(change, journal.read(Timeout))
        }

        assertEquals(Outcome.Applied, controller.apply(Timeout, "120000"))

        assertEquals(listOf(Timeout to "120000"), system.writes)
        assertEquals(TweakState("120000", change), controller.state(Timeout))
        assertTrue(controller.state(Timeout).active)
    }

    @Test
    fun restoreWritesOriginalStringExactlyEvenOutsideApplyRange() {
        val original = "0012345"
        val system = FakeSystem(Timeout to original)
        val journal = FakeJournal()
        val controller = Tweaks(system, journal)
        assertEquals(Outcome.Applied, controller.apply(Timeout, "120000"))

        assertEquals(Outcome.Restored, controller.restore(Timeout))

        assertEquals(listOf(Timeout to "120000", Timeout to original), system.writes)
        assertEquals(TweakState(original, null), controller.state(Timeout))
    }

    @Test
    fun restoreRemovesAnOriginallyAbsentSetting() {
        val system = FakeSystem()
        val journal = FakeJournal()
        val controller = Tweaks(system, journal)
        assertEquals(Outcome.Applied, controller.apply(Haptics, "0"))
        assertEquals(Change(null, "0"), journal.read(Haptics))

        assertEquals(Outcome.Restored, controller.restore(Haptics))

        assertEquals(listOf(Haptics to "0", Haptics to null), system.writes)
        assertEquals(TweakState(null, null), controller.state(Haptics))
    }

    @Test
    fun applyingAnExistingValueWithoutARestorePointIsANoOp() {
        val system = FakeSystem(Haptics to "1")
        val journal = FakeJournal()
        val controller = Tweaks(system, journal)

        assertEquals(Outcome.AlreadyMatches, controller.apply(Haptics, "1"))

        assertTrue(system.writes.isEmpty())
        assertTrue(journal.saves.isEmpty())
    }

    @Test
    fun applyWhileActiveKeepsTheFirstSnapshot() {
        val system = FakeSystem(Timeout to "60000")
        val journal = FakeJournal()
        val controller = Tweaks(system, journal)
        assertEquals(Outcome.Applied, controller.apply(Timeout, "120000"))

        assertEquals(Outcome.AlreadyMatches, controller.apply(Timeout, "120000"))
        assertEquals(Outcome.Conflict, controller.apply(Timeout, "180000"))

        assertEquals(listOf(Timeout to "120000"), system.writes)
        assertEquals(listOf(Timeout to Change("60000", "120000")), journal.saves)
        assertEquals(TweakState("120000", Change("60000", "120000")), controller.state(Timeout))
    }

    @Test
    fun applyWithUnchangedReadBackCanBeRetried() {
        val system = FakeSystem(Timeout to "60000")
        val journal = FakeJournal()
        val controller = Tweaks(system, journal)
        val change = Change("60000", "120000")
        system.writesTakeEffect = false

        assertEquals(Outcome.Failed, controller.apply(Timeout, "120000"))
        assertEquals(TweakState("60000", change), controller.state(Timeout))

        system.writesTakeEffect = true
        val restarted = Tweaks(system, journal)
        assertEquals(Outcome.Applied, restarted.apply(Timeout, "120000"))
        assertEquals(TweakState("120000", change), restarted.state(Timeout))
        assertEquals(Outcome.Restored, restarted.restore(Timeout))
        assertEquals(TweakState("60000", null), restarted.state(Timeout))
    }

    @Test
    fun restoreAfterInterruptionBeforeSettingWriteOnlyClearsTheSnapshot() {
        val system = FakeSystem(Haptics to "1")
        val journal = FakeJournal()
        val controller = Tweaks(system, journal)
        journal.afterSave = { throw InterruptedException("Interrupted after saving the snapshot") }

        assertThrows(InterruptedException::class.java) { controller.apply(Haptics, "0") }
        assertEquals(TweakState("1", Change("1", "0")), controller.state(Haptics))
        assertTrue(system.writes.isEmpty())

        journal.afterSave = {}
        val restarted = Tweaks(system, journal)
        assertEquals(Outcome.Restored, restarted.restore(Haptics))
        assertEquals(Outcome.AlreadyMatches, restarted.restore(Haptics))
        assertTrue(system.writes.isEmpty())
        assertEquals(TweakState("1", null), restarted.state(Haptics))
    }

    @Test
    fun restoreKeepsSnapshotUntilTheOldValueIsReadBack() {
        val system = FakeSystem(Haptics to "1")
        val journal = FakeJournal()
        val controller = Tweaks(system, journal)
        assertEquals(Outcome.Applied, controller.apply(Haptics, "0"))
        system.writesTakeEffect = false

        assertEquals(Outcome.Failed, controller.restore(Haptics))
        assertEquals(TweakState("0", Change("1", "0")), controller.state(Haptics))
        assertEquals(listOf(Haptics to Change("1", "0")), journal.saves)

        system.writesTakeEffect = true
        assertEquals(Outcome.Restored, controller.restore(Haptics))
        assertEquals(TweakState("1", null), controller.state(Haptics))
    }

    @Test
    fun applyPreservesExternalChangeMadeWhileSavingTheSnapshot() {
        val system = FakeSystem(Timeout to "60000")
        val journal = FakeJournal()
        val controller = Tweaks(system, journal)
        journal.afterSave = { system.values[Timeout] = "90000" }

        assertEquals(Outcome.Conflict, controller.apply(Timeout, "120000"))

        assertTrue(system.writes.isEmpty())
        assertEquals(TweakState("90000", Change("60000", "120000")), controller.state(Timeout))
        assertTrue(controller.state(Timeout).conflict)
    }

    @Test
    fun applyAndRestorePreserveExternalRemovalUntilConflictIsForgotten() {
        val system = FakeSystem(Haptics to "1")
        val journal = FakeJournal()
        val controller = Tweaks(system, journal)
        assertEquals(Outcome.Applied, controller.apply(Haptics, "0"))
        system.values.remove(Haptics)

        assertEquals(Outcome.Conflict, controller.apply(Haptics, "0"))
        assertEquals(Outcome.Conflict, controller.restore(Haptics))
        assertEquals(TweakState(null, Change("1", "0")), controller.state(Haptics))
        assertTrue(controller.state(Haptics).conflict)

        assertTrue(controller.forget(Haptics))
        assertFalse(controller.state(Haptics).conflict)
        assertEquals(TweakState(null, null), controller.state(Haptics))
        assertEquals(listOf(Haptics to "0"), system.writes)
    }

    @Test
    fun failedSnapshotSavePreventsSettingWrite() {
        val system = FakeSystem(Haptics to "0")
        val journal = FakeJournal()
        val controller = Tweaks(system, journal)
        journal.failSaves = true

        assertEquals(Outcome.Failed, controller.apply(Haptics, "1"))

        assertEquals(listOf(Haptics to Change("0", "1")), journal.saves)
        assertTrue(system.writes.isEmpty())
        assertEquals(TweakState("0", null), controller.state(Haptics))
    }

    @Test
    fun restoreRetriesFailedJournalClearWithoutRewritingSetting() {
        val system = FakeSystem(Haptics to "1")
        val journal = FakeJournal()
        val controller = Tweaks(system, journal)
        val change = Change("1", "0")
        assertEquals(Outcome.Applied, controller.apply(Haptics, "0"))
        journal.failSaves = true

        assertEquals(Outcome.Failed, controller.restore(Haptics))
        assertEquals(TweakState("1", change), controller.state(Haptics))

        journal.failSaves = false
        val restarted = Tweaks(system, journal)
        assertEquals(Outcome.Restored, restarted.restore(Haptics))
        assertEquals(TweakState("1", null), restarted.state(Haptics))
        assertEquals(listOf(Haptics to "0", Haptics to "1"), system.writes)
        assertEquals(listOf(Haptics to change, Haptics to null, Haptics to null), journal.saves)
    }

    @Test
    fun invalidApplyValuesAreRejectedWithoutSavingOrWriting() {
        val system = FakeSystem(Timeout to "60000", Haptics to "1")
        val journal = FakeJournal()
        val controller = Tweaks(system, journal)
        val invalidValues = mapOf(
            Timeout to listOf("14000", "601000", "15001", "15.0", "2147483648", ""),
            Haptics to listOf("2", "-1", "00", " 1", "true", ""),
        )

        for ((tweak, values) in invalidValues) {
            for (value in values) {
                assertThrows("$tweak should reject '$value'", IllegalArgumentException::class.java) {
                    controller.apply(tweak, value)
                }
            }
        }

        assertEquals(TweakState("60000", null), controller.state(Timeout))
        assertEquals(TweakState("1", null), controller.state(Haptics))
        assertTrue(journal.saves.isEmpty())
        assertTrue(system.writes.isEmpty())
    }

    @Test
    fun timeoutAllowsBothRangeEndpoints() {
        assertTrue(Timeout.allows("15000"))
        assertTrue(Timeout.allows("600000"))
    }

    private class FakeSystem(vararg initialValues: Pair<Tweak, String>) : SystemValues {
        val values = mutableMapOf(*initialValues)
        val writes = mutableListOf<Pair<Tweak, String?>>()
        var beforeWrite: (Tweak, String?) -> Unit = { _, _ -> }
        var writesTakeEffect = true

        override fun read(tweak: Tweak): String? = values[tweak]

        override fun write(tweak: Tweak, value: String?): Boolean {
            writes += tweak to value
            beforeWrite(tweak, value)
            if (writesTakeEffect) {
                if (value == null) values.remove(tweak) else values[tweak] = value
            }
            return true
        }
    }

    private class FakeJournal : ChangeJournal {
        private val changes = mutableMapOf<Tweak, Change>()
        val saves = mutableListOf<Pair<Tweak, Change?>>()
        var failSaves = false
        var afterSave: () -> Unit = {}

        override fun read(tweak: Tweak): Change? = changes[tweak]

        override fun save(tweak: Tweak, change: Change?): Boolean {
            saves += tweak to change
            if (failSaves) return false
            if (change == null) changes.remove(tweak) else changes[tweak] = change
            afterSave()
            return true
        }
    }
}
