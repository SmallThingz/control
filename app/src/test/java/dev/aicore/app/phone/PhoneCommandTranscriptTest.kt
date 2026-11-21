package dev.aicore.app.phone

import java.util.ArrayDeque
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneCommandTranscriptTest {
    private val main = ArrayDeque<() -> Unit>()
    private fun history(capacity: Int = 100) = PhoneCommandHistory(capacity) { task -> main.addLast(task) }

    @Test fun updatesSameRowAndIgnoresLateRunningOrConflictingTerminalResults() {
        val history = history()
        val session = history.startSession()
        val id = session.begin("termux", "process_start", "/test/git", listOf("status", "--short"))
        session.update(id, PhoneCommandPhase.RUNNING, exitCode = 0)
        assertNull(history.snapshot().single().exitCode)
        session.update(id, PhoneCommandPhase.QUEUED)
        assertEquals(PhoneCommandPhase.RUNNING, history.snapshot().single().phase)

        session.update(id, PhoneCommandPhase.FAILED)
        session.update(id, PhoneCommandPhase.FAILED, exitCode = 7)
        session.update(id, PhoneCommandPhase.RUNNING)
        session.update(id, PhoneCommandPhase.SUCCEEDED, exitCode = 0)
        val final = history.snapshot().single()
        assertEquals(id, final.id)
        assertEquals("git status --short", final.summary)
        assertEquals(PhoneCommandPhase.FAILED, final.phase)
        assertEquals(7, final.exitCode)
    }

    @Test fun unknownCanBeRefinedWithAnObservedTerminalResult() {
        val history = history()
        val session = history.startSession()
        val id = session.begin("android", "process_start", "/test/sh")
        session.update(id, PhoneCommandPhase.UNKNOWN, exitCode = -1, signal = 65)
        assertEquals(PhoneCommandPhase.UNKNOWN, history.snapshot().single().phase)
        assertNull(history.snapshot().single().exitCode)
        assertNull(history.snapshot().single().signal)
        session.update(id, PhoneCommandPhase.UNKNOWN, exitCode = 23)
        session.update(id, PhoneCommandPhase.CANCELLED, signal = 15)
        assertNull(history.snapshot().single().exitCode)
        assertEquals(15, history.snapshot().single().signal)
        assertEquals(PhoneCommandPhase.CANCELLED, history.snapshot().single().phase)
    }

    @Test fun boundsHistoryAndRejectsStaleSessionWorkWithoutReusingIds() {
        val history = history(3)
        val old = history.startSession()
        val ids = (1..4).map { requireNotNull(old.begin("root", "read")) }
        old.update(ids.first(), PhoneCommandPhase.SUCCEEDED)
        assertEquals(ids.drop(1), history.snapshot().map { it.id })
        val next = history.startSession()
        assertTrue(history.snapshot().isEmpty())
        assertNull(old.begin("root", "write"))
        val id = requireNotNull(next.begin("android", "mcp_call"))
        old.update(id, PhoneCommandPhase.FAILED)
        old.close()
        assertTrue(id > ids.last())
        assertEquals(PhoneCommandPhase.QUEUED, history.snapshot().single().phase)
        next.close()
        assertEquals(PhoneCommandPhase.UNKNOWN, history.snapshot().single().phase)
        assertNull(next.begin("android", "mcp_call"))
    }

    @Test fun omittedCountTracksEvictionsInTheDeliveredSnapshotAndResetsBetweenSessions() {
        val history = history(2)
        val delivered = mutableListOf<PhoneCommandSnapshot>()
        val observer = history.observe { delivered.add(it) }
        val first = history.startSession()
        val oldest = first.begin("termux", "file_read")
        val second = first.begin("termux", "file_write")
        val full = history.snapshot()
        assertEquals(0L, full.omittedCount)
        val newest = first.begin("termux", "file_patch")
        first.begin("termux", "process_io")
        first.update(oldest, PhoneCommandPhase.SUCCEEDED)
        main.removeFirst().invoke()
        val capped = delivered.last()
        assertEquals(listOf(second, newest), capped.map { it.id })
        assertEquals(1L, capped.omittedCount)
        assertEquals(0L, full.omittedCount)

        first.close()
        assertEquals(1L, history.snapshot().omittedCount)
        val next = history.startSession()
        next.begin("android", "mcp_call")
        main.removeFirst().invoke()
        assertEquals(0L, delivered.last().omittedCount)
        assertEquals(1, delivered.last().size)
        assertEquals(1L, capped.omittedCount)
        observer.close()
    }

    @Test fun stopPreservesConfirmedResultsAndMarksOnlyUnfinishedRowsUnknown() {
        val history = history()
        val session = history.startSession()
        val done = session.begin("termux", "shell_exec", "/bin/true")
        val running = session.begin("android", "process_start", "/bin/sleep")
        session.begin("android", "mcp_call")
        session.update(done, PhoneCommandPhase.SUCCEEDED, exitCode = 0)
        session.update(running, PhoneCommandPhase.RUNNING)
        session.close()
        session.update(running, PhoneCommandPhase.CANCELLED, signal = 9)
        val rows = history.snapshot()
        assertEquals(listOf(PhoneCommandPhase.SUCCEEDED, PhoneCommandPhase.UNKNOWN, PhoneCommandPhase.UNKNOWN), rows.map { it.phase })
        assertEquals(0, rows.first().exitCode)
        assertNull(rows[1].signal)
        history.startSession()
        assertTrue(history.snapshot().isEmpty())
    }

    @Test fun observersReceiveBoundedSnapshotsOnTheirQueueAndCanUnsubscribe() {
        val history = history()
        val session = history.startSession()
        val delivered = mutableListOf<List<PhoneCommandEntry>>()
        val subscription = history.observe { delivered.add(it) }
        assertEquals(listOf(emptyList<PhoneCommandEntry>()), delivered)
        val producer = Thread {
            repeat(110) {
                val id = session.begin("android", "read")
                session.update(id, PhoneCommandPhase.RUNNING)
                session.update(id, PhoneCommandPhase.SUCCEEDED)
            }
        }
        producer.start()
        producer.join()
        assertEquals(1, main.size)
        assertEquals(1, delivered.size)
        val late = mutableListOf<List<PhoneCommandEntry>>()
        val second = history.observe { late.add(it) }
        main.removeFirst().invoke()
        assertEquals(100, delivered.last().size)
        assertEquals(1, late.size)
        assertTrue(delivered.last().zipWithNext().all { (a, b) -> a.id < b.id })
        assertTrue(delivered.last().all { it.phase == PhoneCommandPhase.SUCCEEDED })

        val last = delivered.last().last()
        session.update(last.id, PhoneCommandPhase.SUCCEEDED)
        assertTrue(main.isEmpty())
        session.close()
        assertEquals(100, history.snapshot().size)
        assertTrue(main.isEmpty())
        val next = history.startSession()
        subscription.close()
        main.removeFirst().invoke()
        assertEquals(2, delivered.size)
        assertTrue(late.last().isEmpty())
        second.close()
        next.begin("android", "read")
        assertTrue(main.isEmpty())
    }

    @Test fun pollingDiscoveryAndInteractiveIoNeverCreateCommandRows() {
        val history = history()
        val session = history.startSession()
        val id = session.begin("termux", "process_start", "/bin/sleep", listOf("1"))
        for (operation in listOf("job", "process_io", "process_read", "process_write", "process_eof", "process_stop",
                "mcp_providers", "mcp_tools", "execution_status", "browser_open")) {
            assertNull(session.begin("termux", operation))
        }
        session.update(id, PhoneCommandPhase.SUCCEEDED, exitCode = 0)
        assertEquals(id, history.snapshot().single().id)
        assertEquals(0, history.snapshot().single().exitCode)
    }

    @Test fun summariesOnlyUseFixedVocabularyAndHidePayloadsAndPaths() {
        val history = history()
        val session = history.startSession()
        val privateValue = "private-fixture-1234"
        session.begin("termux", "process_start", "/$privateValue/bash", listOf("-lc", "git status; echo $privateValue"))
        session.begin("android", "shell_exec", "/bin/python3", listOf("-c", "-V"))
        session.begin("termux", "process_start", "/bin/git", listOf("show", "status", privateValue))
        session.begin("root", "process_start", "/$privateValue/program", listOf(privateValue))
        session.begin(privateValue, "file_read", "/$privateValue", listOf(privateValue))
        session.begin("android", "file_write", privateValue, listOf(privateValue))
        session.begin("android", "mcp_call", privateValue, listOf(privateValue))
        assertNull(session.begin("android", privateValue, privateValue, listOf(privateValue)))
        val rows = history.snapshot()
        assertEquals(listOf("bash -lc …", "python3 -c …", "git show …", "Run command", "Read file",
            "Write file", "Call MCP tool"), rows.map { it.summary })
        assertEquals("control", rows[4].mode)
        assertFalse(rows.toString().contains(privateValue))
    }

    @Test fun displaysKnownCargoSubcommandsAndSuppressesArbitraryTasksAndOperands() {
        val history = history()
        val session = history.startSession()
        for (verb in listOf("test", "check", "build", "clippy", "fmt")) {
            session.begin("termux", "process_start", "/usr/bin/cargo", listOf(verb))
        }
        session.begin("termux", "process_start", "/usr/bin/cargo", listOf("test", "--release", "-p", "private-fixture"))
        session.begin("termux", "process_start", "/usr/bin/cargo", listOf("private-fixture"))
        assertEquals(listOf("cargo test", "cargo check", "cargo build", "cargo clippy", "cargo fmt",
            "cargo test --release …", "cargo …"), history.snapshot().map { it.summary })
    }
}
