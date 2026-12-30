package dev.aicore.app.phone.browser

import org.junit.Assert.*
import org.junit.Test

class BrowserExternalReturnTest {
    @Test fun historyPrecedesExternalReturnAndNormalSemanticsRemain() {
        for (history in listOf(false, true)) {
            for (external in listOf(false, true)) {
                for (standalone in listOf(false, true)) {
                    for (document in listOf(false, true)) {
                        val expected = when {
                            history -> BackDestination.HISTORY
                            external -> BackDestination.RETURN_EXTERNAL
                            standalone -> BackDestination.EXIT
                            document -> BackDestination.CLOSE_TAB
                            else -> BackDestination.EXIT
                        }
                        assertEquals(expected, browserBackDestination(history, external, standalone, document))
                    }
                }
            }
        }
    }

    @Test fun consumesOnlyExactLatestExternalTabAndNeverTwice() {
        data class Tab(val address: String)
        val ordinary = Tab("same")
        val firstExternal = Tab("same")
        val nextExternal = Tab("same")
        val arrival = BrowserExternalReturn<Tab>()
        arrival.claim(firstExternal, BrowserExternalReturnMode.SAME_TASK)
        val firstReceipt = arrival.receiptFor(firstExternal)
        assertNotNull(firstReceipt)
        assertNull(arrival.receiptFor(ordinary))
        assertNull(arrival.take(ordinary))

        arrival.claim(nextExternal, BrowserExternalReturnMode.SEPARATE_TASK)
        assertNull(arrival.receiptFor(firstExternal))
        assertNull(arrival.take(firstExternal))
        assertNotSame(firstReceipt, arrival.receiptFor(nextExternal))
        arrival.retire(firstExternal)
        assertEquals(BrowserExternalReturnMode.SEPARATE_TASK, arrival.take(nextExternal))
        assertNull(arrival.take(nextExternal))
    }

    @Test fun explicitCloseAndNormalRelaunchRetireTheArrival() {
        val tab = Any()
        val arrival = BrowserExternalReturn<Any>()
        arrival.claim(tab, BrowserExternalReturnMode.SAME_TASK)
        val first = arrival.receiptFor(tab)
        arrival.retire(tab)
        assertNull(arrival.take(tab))
        arrival.claim(tab, BrowserExternalReturnMode.SAME_TASK)
        assertNotSame(first, arrival.receiptFor(tab))
        arrival.clear()
        assertNull(arrival.take(tab))
    }

    @Test fun exactLaunchModeSurvivesOnlyItsAdmittedReceipt() {
        val mode = BrowserExternalReturnMode.fromNewTaskFlag(false)
        val separate = BrowserExternalReturnMode.fromNewTaskFlag(true)
        assertEquals(BrowserExternalReturnMode.SAME_TASK, mode)
        assertEquals(BrowserExternalReturnMode.SEPARATE_TASK, separate)
        val ordinary = Any()
        val tab = Any()
        val arrival = BrowserExternalReturn<Any>()
        arrival.claim(tab, separate)
        val receipt = arrival.receiptFor(tab)!!
        assertEquals(separate, receipt.mode)
        // No root-state or URL guess can make another tab's arrival current.
        assertNull(arrival.take(ordinary))
        arrival.claim(ordinary, mode)
        assertNull(arrival.take(tab))
        assertEquals(mode, arrival.take(ordinary))
        assertNull(arrival.take(ordinary))
    }

    @Test fun staleMenuCannotReturnAfterAnArrivalWasReplacedOrHistoryChanged() {
        val tab = Any()
        val web = Any()
        val arrival = BrowserExternalReturn<Any>()
        fun current(history: Boolean = false) = BrowserNavigationMenuSnapshot(
            tab, web, 0,
            browserBackDestination(history, arrival.receiptFor(tab) != null, false, true),
            false,
            if (history) BrowserNavigationHistoryPosition(1, 2, "b", "a", null) else null,
            arrival.receiptFor(tab),
        )
        arrival.claim(tab, BrowserExternalReturnMode.SAME_TASK)
        val old = current()
        assertTrue(old.backEnabled)
        var calls = 0
        fun dispatch(opened: BrowserNavigationMenuSnapshot, now: BrowserNavigationMenuSnapshot) =
            opened.dispatchBack(now, { fail("unexpected history") }, { fail("unexpected close") }, { calls++ })
        dispatch(old, current(history = true))
        arrival.claim(tab, BrowserExternalReturnMode.SAME_TASK)
        dispatch(old, current())
        assertEquals(0, calls)
        val fresh = current()
        dispatch(fresh, current())
        assertEquals(1, calls)
        arrival.clear()
        dispatch(fresh, current())
        assertEquals(1, calls)
    }

    @Test fun failedSeparateTaskMovePreservesExactTabUntilSuccessfulRetry() {
        val tab = Any()
        val arrival = BrowserExternalReturn<Any>()
        arrival.claim(tab, BrowserExternalReturnMode.SEPARATE_TASK)
        val receipt = arrival.receiptFor(tab)!!
        val events = mutableListOf<String>()
        val attempt = BrowserExternalBackAttempt(receipt.mode,
            { arrival.receiptFor(tab) === receipt },
            { if (arrival.take(tab, receipt) != null) { events += "close"; true } else false })
        fun back(success: Boolean) = attempt.returnVia(
            ownerCurrent = { true }, finishSameTask = { fail("unexpected finish") },
            moveSeparateTask = { events += "move"; success },
            onCommitted = { events += "commit" }, onUnavailable = { events += "feedback" },
        )
        assertFalse(back(false))
        assertSame(receipt, arrival.receiptFor(tab))
        assertEquals(listOf("move", "feedback"), events)
        assertTrue(back(true))
        assertEquals(listOf("move", "feedback", "move", "close", "commit"), events)
        assertNull(arrival.receiptFor(tab))
        assertFalse(back(true))
        assertEquals(5, events.size)
    }

    @Test fun reentrantSeparateTaskMoveCannotConsumeReplacementTabOrReceipt() {
        val tab = Any(); val successor = Any()
        val arrival = BrowserExternalReturn<Any>()
        for (replacement in listOf(tab, successor)) {
            arrival.claim(tab, BrowserExternalReturnMode.SEPARATE_TASK)
            val receipt = arrival.receiptFor(tab)!!
            val attempt = BrowserExternalBackAttempt(receipt.mode,
                { arrival.receiptFor(tab) === receipt },
                { arrival.take(tab, receipt) != null })
            assertFalse(attempt.returnVia({ true }, { fail("unexpected finish") }, {
                arrival.claim(replacement, BrowserExternalReturnMode.SAME_TASK); true
            }, { fail("successor commit") }, { fail("unexpected feedback") }))
            assertNotNull(arrival.receiptFor(replacement))
            assertNotSame(receipt, arrival.receiptFor(replacement))
            assertNull(arrival.take(tab, receipt))
            assertNotNull(arrival.receiptFor(replacement))
        }
    }

    @Test fun sameTaskClosesBeforeFinishingAndStaleOwnerNeverMovesOrFinishes() {
        val tab = Any(); val arrival = BrowserExternalReturn<Any>()
        arrival.claim(tab, BrowserExternalReturnMode.SAME_TASK)
        val receipt = arrival.receiptFor(tab)!!
        val events = mutableListOf<String>()
        val attempt = BrowserExternalBackAttempt(receipt.mode,
            { arrival.receiptFor(tab) === receipt },
            { if (arrival.take(tab, receipt) != null) { events += "close"; true } else false })
        var owner = false
        fun back() = attempt.returnVia({ owner }, { events += "finish" },
            { fail("unexpected move"); false }, { events += "commit" }, { fail("unexpected feedback") })
        assertFalse(back())
        assertSame(receipt, arrival.receiptFor(tab))
        assertTrue(events.isEmpty())
        owner = true
        assertTrue(back())
        assertEquals(listOf("close", "commit", "finish"), events)
        assertFalse(back())
    }

    @Test fun ownerReplacementDuringSuccessfulMoveOrSameTaskCommitCannotCleanSuccessor() {
        var owner = true
        var commits = 0
        val separate = BrowserExternalBackAttempt(BrowserExternalReturnMode.SEPARATE_TASK, { true }, { commits++; true })
        assertFalse(separate.returnVia({ owner }, { fail("unexpected finish") }, { owner = false; true },
            { fail("retired owner commit") }, { fail("unexpected feedback") }))
        assertEquals(0, commits)
        owner = true
        val same = BrowserExternalBackAttempt(BrowserExternalReturnMode.SAME_TASK, { true }, { commits++; owner = false; true })
        assertFalse(same.returnVia({ owner }, { fail("successor finish") }, { fail("unexpected move"); false },
            {}, { fail("unexpected feedback") }))
        assertEquals(1, commits)
    }

}
