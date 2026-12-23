package dev.aicore.app.phone

import dev.aicore.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class ControlTransferFeedbackTest {
    private val importSelectionErrors = listOf(
        R.string.rc_transfer_import_picker_failed,
        R.string.rc_transfer_backup_unavailable,
        R.string.rc_transfer_backup_invalid,
    )
    private val genericPickerFailure = R.string.rc_transfer_picker_failed
    private val restoreSuccess = R.string.rc_transfer_restore_success

    @Test fun syntheticSuccessAndFailureDeliverOnceAcrossRebindAndRecreation() {
        val process = ControlTransferFeedback()
        val shown = mutableListOf<Int>()
        process.offer(101)
        process.offer(202)
        val beforeDelivery = process.checkpoint()
        process.deliver({ false }, shown::add)
        assertTrue(shown.isEmpty())
        process.deliver({ true }, shown::add)
        assertEquals(listOf(101, 202), shown)
        repeat(3) { process.deliver({ true }, shown::add) }
        // Android may restore a Bundle captured before the resumed owner consumed the result.
        process.restore(beforeDelivery)
        process.deliver({ true }, shown::add)
        assertEquals(listOf(101, 202), shown)
        val recreated = ControlTransferFeedback()
        recreated.restore(process.checkpoint())
        recreated.deliver({ true }, shown::add)
        assertEquals(listOf(101, 202), shown)
    }

    @Test fun undeliveredOutcomeSurvivesRecreationAndFreshEqualOutcomeStillDelivers() {
        val before = ControlTransferFeedback().apply { offer(101) }
        val restored = ControlTransferFeedback()
        restored.restore(before.checkpoint())
        val shown = mutableListOf<Int>()
        restored.deliver({ true }, shown::add)
        restored.offer(101) // A different operation with the same result text.
        restored.deliver({ true }, shown::add)
        assertEquals(listOf(101, 101), shown)
    }

    @Test fun retiringImportSelectionErrorsPreservesUnrelatedOutcomesAndFreshErrors() {
        for (error in importSelectionErrors) {
            val feedback = ControlTransferFeedback()
            feedback.offer(genericPickerFailure)
            feedback.offer(error)
            feedback.offer(restoreSuccess)
            val older = feedback.checkpoint()

            feedback.retireImportSelectionErrors()
            assertEquals(older.consumedThrough, feedback.checkpoint().consumedThrough)
            feedback.offer(error)
            feedback.restore(older)

            val shown = mutableListOf<Int>()
            val expected = listOf(genericPickerFailure, restoreSuccess, error)
            feedback.deliver({ true }, shown::add)
            assertEquals(expected, shown)
            feedback.restore(older)
            feedback.deliver({ true }, shown::add)
            assertEquals(expected, shown)
        }
    }

    @Test fun selectionErrorRetirementSurvivesOutOfOrderAndLegacyCheckpointRestore() {
        for (error in importSelectionErrors) {
            val feedback = ControlTransferFeedback()
            feedback.offer(genericPickerFailure)
            feedback.offer(error)
            feedback.offer(restoreSuccess)
            val (sequence, consumed, pending) = feedback.checkpoint()
            val legacy = ControlTransferFeedback.Checkpoint(sequence, consumed, pending)
            assertEquals(0L, legacy.importSelectionErrorsRetiredThrough)
            feedback.retireImportSelectionErrors()
            feedback.offer(error)
            val newer = feedback.checkpoint()

            // A fresh owner can receive a legacy checkpoint before or after the current one.
            for (checkpoints in listOf(listOf(newer, legacy), listOf(legacy, newer))) {
                val recreated = ControlTransferFeedback()
                checkpoints.forEach(recreated::restore)
                val shown = mutableListOf<Int>()
                val expected = listOf(genericPickerFailure, restoreSuccess, error)
                recreated.deliver({ true }, shown::add)
                assertEquals(expected, shown)
                checkpoints.forEach(recreated::restore)
                recreated.deliver({ true }, shown::add)
                assertEquals(expected, shown)
            }
        }
    }

    @Test fun reentrantRenderCannotDeliverTheSameOutcomeTwice() {
        val feedback = ControlTransferFeedback().apply { offer(101) }
        val shown = mutableListOf<Int>()
        feedback.deliver({ true }) {
            shown.add(it)
            feedback.deliver({ true }, shown::add)
        }
        assertEquals(listOf(101), shown)
    }

    @Test fun focusLossDuringDeliveryRetainsTheNextOutcome() {
        val feedback = ControlTransferFeedback().apply { offer(101); offer(202) }
        val shown = mutableListOf<Int>()
        var focused = true
        feedback.deliver({ focused }) { shown.add(it); focused = false }
        assertEquals(listOf(101), shown)
        feedback.deliver({ true }, shown::add)
        assertEquals(listOf(101, 202), shown)
    }

    @Test fun rejectedDeliveryDoesNotConsumeAndZeroDoesNotCreateAnOutcome() {
        val feedback = ControlTransferFeedback().apply { offer(0); offer(202) }
        assertThrows(IllegalStateException::class.java) {
            feedback.deliver({ true }) { throw IllegalStateException("synthetic unavailable sink") }
        }
        val shown = mutableListOf<Int>()
        feedback.deliver({ true }, shown::add)
        assertEquals(listOf(202), shown)
        assertTrue(feedback.checkpoint().pending.isEmpty())
    }
}
