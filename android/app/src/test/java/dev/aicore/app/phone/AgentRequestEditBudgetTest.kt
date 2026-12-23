package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test

class AgentRequestEditBudgetTest {
    companion object {
        @JvmStatic fun main(args: Array<String>) {
            val request = if (args.singleOrNull() == "boundary") org.junit.runner.Request.method(
                AgentRequestEditBudgetTest::class.java, "selectingChoiceAtTextBudgetStillAllowsIncrementalBackspace")
            else org.junit.runner.Request.aClass(AgentRequestEditBudgetTest::class.java)
            val result = org.junit.runner.JUnitCore().run(request)
            result.failures.forEach { System.err.println(it.trace) }
            println("RESULT run=${result.runCount} failures=${result.failureCount} ignored=${result.ignoreCount} assumptions=${result.assumptionFailureCount}")
            check(result.wasSuccessful() && result.runCount == if (args.singleOrNull() == "boundary") 1 else 2)
            check(result.ignoreCount == 0 && result.assumptionFailureCount == 0)
        }
    }
    @Test fun selectingChoiceAtTextBudgetStillAllowsIncrementalBackspace() {
        val option = AgentRequestOption("a".repeat(64), "Choice")
        val spec = AgentRequestSpec("Question", "Choose or type", "question", "overlay", 300, listOf(option))
        val item = AgentRequestSnapshot("0".repeat(32), "fixture", spec, "overlay", 30_000, "pending")
        var text = "🙂".repeat(1900)
        while (item.fitsAnswerBudget(AgentRequestAnswer(text = text + "🙂"))) text += "🙂"
        assertTrue(item.accepts(AgentRequestAnswer(text = text)))
        var selected = AgentRequestAnswer(option.id, text)
        assertFalse("Choice adds bytes beyond the envelope budget", item.accepts(selected))
        val firstDeletion = selected.copy(text = text.dropLast(2))
        assertFalse("First deletion intentionally remains over budget", item.fitsAnswerBudget(firstDeletion))
        assertTrue("One ordinary backspace must be admitted", item.permitsAnswerEdit(selected, firstDeletion))
        while (!item.fitsAnswerBudget(selected)) {
            val reduced = selected.copy(text = requireNotNull(selected.text).dropLast(2))
            assertTrue(item.permitsAnswerEdit(selected, reduced))
            selected = reduced
        }
        assertTrue("Submission becomes valid only after enough deletions", item.accepts(selected))
        assertEquals(option.id, selected.optionId)
    }

    @Test fun overBudgetRecoveryDoesNotAdmitGrowthUnsafeTextOrFinalCommit() {
        val spec = AgentRequestSpec("Question", "Choose or type", "question", "overlay", 300)
        val item = AgentRequestSnapshot("0".repeat(32), "fixture", spec, "overlay", 30_000, "pending")
        val oversized = AgentRequestAnswer(text = "🙂".repeat(2100))
        assertFalse(item.permitsAnswerEdit(oversized, oversized.copy(text = oversized.text + "x")))
        assertFalse(item.permitsAnswerEdit(oversized, AgentRequestAnswer(text = "bad\u202Etext")))
        assertFalse(item.permitsAnswerEdit(oversized, AgentRequestAnswer(text = "x".repeat(4001))))
        val smaller = oversized.copy(text = "🙂".repeat(2099))
        assertTrue(item.permitsAnswerEdit(oversized, smaller))
        assertFalse("Edit admission never relaxes submit validation", item.accepts(smaller))
    }
}
