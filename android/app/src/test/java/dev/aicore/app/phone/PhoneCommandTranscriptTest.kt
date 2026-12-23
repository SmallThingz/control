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

    @Test fun completedCountsCoverTheWholeSessionBeyondTheRetainedHistoryCap() {
        val history = history(3)
        val session = history.startSession(emptyList())
        val terminalPhases = PhoneCommandPhase.entries.filter { it.terminal }
        repeat(120) { index ->
            val id = session.begin("android", "process_start", "/test/command")
            session.update(id, terminalPhases[index % terminalPhases.size])
        }
        val snapshot = history.snapshot()
        assertEquals(3, snapshot.size)
        assertEquals(117L, snapshot.omittedCount)
        assertEquals(0L, snapshot.pendingCount)
        assertEquals(120L, snapshot.completedCount)
    }

    @Test fun anEvictedActiveCommandStillFinishesAndPublishesItsCounterWithoutRetainingItsData() {
        val history = history(1)
        val session = history.startSession(emptyList())
        val evicted = session.begin("termux", "process_start", "/test/first")
        session.update(evicted, PhoneCommandPhase.RUNNING)
        val retained = session.begin("termux", "process_start", "/test/second")
        val before = history.snapshot()
        assertEquals(listOf(retained), before.map { it.id })
        assertEquals(2L, before.pendingCount)
        assertTrue(session.contains(evicted))
        session.output(evicted, "must not be retained")
        session.executionContext(evicted, 4321)
        assertEquals(before.retainedBytes, history.snapshot().retainedBytes)

        val delivered = mutableListOf<PhoneCommandSnapshot>()
        val observer = history.observe(delivered::add)
        session.update(evicted, PhoneCommandPhase.SUCCEEDED, exitCode = 0)
        while (main.isNotEmpty()) main.removeFirst().invoke()
        val after = delivered.last()
        assertEquals(before.toList(), after.toList())
        assertEquals(1L, after.pendingCount)
        assertEquals(1L, after.completedCount)
        assertEquals(2L, before.pendingCount)
        assertEquals(0L, before.completedCount)
        assertFalse(session.contains(evicted))
        session.update(evicted, PhoneCommandPhase.FAILED, exitCode = 1)
        session.update(evicted, PhoneCommandPhase.RUNNING)
        assertEquals(1L, history.snapshot().pendingCount)
        assertEquals(1L, history.snapshot().completedCount)
        observer.close()
    }

    @Test fun endingAndReplacingSessionsResolvesEvictedPendingCountsAndRejectsStaleOwners() {
        val history = history(2)
        val old = history.startSession(emptyList())
        val ids = (1..220).map { old.begin("android", "process_start", "/test/command") }
        assertEquals(2, history.snapshot().size)
        assertEquals(220L, history.snapshot().pendingCount)
        assertEquals(0L, history.snapshot().completedCount)
        old.close()
        val ended = history.snapshot()
        assertEquals(0L, ended.pendingCount)
        assertEquals(220L, ended.completedCount)
        assertTrue(ended.all { it.phase == PhoneCommandPhase.UNKNOWN })
        old.close()
        old.update(ids.first(), PhoneCommandPhase.SUCCEEDED)
        assertEquals(220L, history.snapshot().completedCount)

        val current = history.startSession(emptyList())
        assertEquals(0L, history.snapshot().pendingCount)
        assertEquals(0L, history.snapshot().completedCount)
        assertEquals(0L, history.snapshot().omittedCount)
        assertNull(old.begin("android", "process_start", "/test/stale"))
        val id = current.begin("android", "process_start", "/test/current")
        old.update(id, PhoneCommandPhase.SUCCEEDED)
        old.close()
        assertEquals(1L, history.snapshot().pendingCount)
        assertEquals(0L, history.snapshot().completedCount)
        assertTrue(current.contains(id))
    }

    @Test fun duplicateAndRefinedTerminalReceiptsDoNotChangeSessionCountsTwice() {
        val history = history()
        val session = history.startSession(emptyList())
        val id = session.begin("android", "process_start", "/test/command")
        session.update(id, PhoneCommandPhase.UNKNOWN)
        session.update(id, PhoneCommandPhase.FAILED, exitCode = 7)
        session.update(id, PhoneCommandPhase.FAILED, signal = 9)
        session.update(id, PhoneCommandPhase.SUCCEEDED, exitCode = 0)
        session.update(id, PhoneCommandPhase.RUNNING)
        val snapshot = history.snapshot()
        assertEquals(0L, snapshot.pendingCount)
        assertEquals(1L, snapshot.completedCount)
        assertEquals(PhoneCommandPhase.FAILED, snapshot.single().phase)
        assertEquals(7, snapshot.single().exitCode)
        assertEquals(9, snapshot.single().signal)
    }

    @Test fun generatedNoticesRetainTheirIdentityAcrossHistoryUpdates() {
        val history = history()
        val unavailableSecrets = history.startSession()
        unavailableSecrets.begin("android", "process_start", "/test/sh")
        assertEquals(PhoneCommandNotice.CREDENTIALS_UNAVAILABLE, history.snapshot().single().summaryNotice)

        val session = history.startSession(emptyList())
        val id = session.begin("android", "process_start")
        val original = history.snapshot().single()
        assertEquals("[command unavailable]", original.summary)
        assertEquals(PhoneCommandNotice.COMMAND_UNAVAILABLE, original.summaryNotice)
        session.executionContext(id, 1234)
        session.output(id, "literal output")
        session.update(id, PhoneCommandPhase.SUCCEEDED, exitCode = 0)
        val retained = history.snapshot().single()
        assertEquals(original.summary, retained.summary)
        assertEquals(original.summaryNotice, retained.summaryNotice)
        assertEquals("literal output", retained.output)
        assertEquals("localized notice", transcriptCommandText(retained, retained.summary) { "localized notice" })
        assertEquals("[command unavailable]", retained.summary)

        session.begin("android", "process_start", "/test/sh", List(257) { "arg" })
        assertEquals(PhoneCommandNotice.INPUT_TOO_LARGE, history.snapshot().last().summaryNotice)
        assertEquals("[truncated: input exceeds transcript limit]", history.snapshot().last().summary)
    }

    @Test fun literalSentinelTextIsNeverTreatedAsAnAppGeneratedNotice() {
        val session = history().startSession(emptyList())
        val markers = listOf("[command unavailable]", "[command hidden: credential storage unavailable]",
            "[truncated: input exceeds transcript limit]")
        for (marker in markers) {
            val literal = PhoneCommandEntry(1L, "android", marker, PhoneCommandPhase.RUNNING)
            assertNull(literal.summaryNotice)
            assertEquals(marker, transcriptCommandText(literal, marker) { error("Literal text must not be translated") })
            val preview = session.text.commandPreview(PhoneCommandKind.COMMAND, "/test/printf", listOf(marker), null)
            assertNull(preview.notice)
            assertTrue(preview.text.contains(marker))
        }
    }

    @Test fun updatesSameRowAndIgnoresLateRunningOrConflictingTerminalResults() {
        val history = history()
        val session = history.startSession(emptyList())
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
        assertEquals("/test/git status --short", final.summary)
        assertEquals(PhoneCommandPhase.FAILED, final.phase)
        assertEquals(7, final.exitCode)
    }

    @Test fun unknownCanBeRefinedWithAnObservedTerminalResult() {
        val history = history()
        val session = history.startSession(emptyList())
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
        val old = history.startSession(emptyList())
        val ids = (1..4).map { requireNotNull(old.begin("root", "read")) }
        old.update(ids.first(), PhoneCommandPhase.SUCCEEDED)
        assertEquals(ids.drop(1), history.snapshot().map { it.id })
        val next = history.startSession(emptyList())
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
        val first = history.startSession(emptyList())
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
        val next = history.startSession(emptyList())
        next.begin("android", "mcp_call")
        main.removeFirst().invoke()
        assertEquals(0L, delivered.last().omittedCount)
        assertEquals(1, delivered.last().size)
        assertEquals(1L, capped.omittedCount)
        observer.close()
    }

    @Test fun stopPreservesConfirmedResultsAndMarksOnlyUnfinishedRowsUnknown() {
        val history = history()
        val session = history.startSession(emptyList())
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
        history.startSession(emptyList())
        assertTrue(history.snapshot().isEmpty())
    }

    @Test fun observersReceiveBoundedSnapshotsOnTheirQueueAndCanUnsubscribe() {
        val history = history()
        val session = history.startSession(emptyList())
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
        val next = history.startSession(emptyList())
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
        val session = history.startSession(emptyList())
        val id = session.begin("termux", "process_start", "/bin/sleep", listOf("1"))
        for (operation in listOf("job", "process_io", "process_read", "process_write", "process_eof", "process_stop",
                "mcp_providers", "mcp_tools", "execution_status", "browser_open")) {
            assertNull(session.begin("termux", operation))
        }
        session.update(id, PhoneCommandPhase.SUCCEEDED, exitCode = 0)
        assertEquals(id, history.snapshot().single().id)
        assertEquals(0, history.snapshot().single().exitCode)
    }

    @Test fun completeCommandsIncludeExecutableAllArgumentsShellBodyAndFolder() {
        val history = history()
        val session = history.startSession(emptyList())
        val script = "cd '/a b'\nprintf '%s' complete"
        val id = session.begin("termux", "process_start", "/bin/bash", listOf("-lc", script, "", "tail"),
            workingDirectory = "/test path", agentLabel = "review/build", executionUid = 123)
        val row = history.snapshot().single()
        assertEquals("/bin/bash -lc '" + script.replace("'", "'\\''") + "' '' tail", row.summary)
        assertEquals("/test path", row.workingDirectory)
        assertEquals("review/build", row.agentLabel)
        assertEquals(123, row.executionUid)
        session.executionContext(id, 124)
        session.executionContext(id, -1)
        assertEquals(124, history.snapshot().single().executionUid)
        assertEquals(id, history.snapshot().single().id)
    }

    @Test fun redactsConfiguredMaterialAndExplicitCredentialsOnlyInDisplay() {
        val h = history()
        val secrets = listOf("fixture-bearer", "fixture-tunnel")
        val s = h.startSession(secrets)
        val body = "echo ok; DB_PASSWORD='fixture env'; curl -H 'Authorization: Bearer fixture-header' " +
            "sshpass -p fixture-ssh true; curl -ufixture-attached www.example.test; " +
            "https://fixture-user:fixture-pass@example.test/a; echo fixture-tunnel"
        val pem = "-----BEGIN OPENSSH PRIVATE KEY-----\nfixture-private\n-----END OPENSSH PRIVATE KEY-----"
        s.begin("termux", "process_start", "/fixture-bearer/bash", listOf("-lc", body, pem),
            workingDirectory = "/tmp/fixture-tunnel", agentLabel = "fixture-bearer")
        s.begin("termux", "process_start", "/bin/curl", listOf("-u", "fixture-cred", "--token=fixture-arg", "--password", "fixture-pw"))
        s.begin("termux", "process_start", "/bin/helper",
            listOf("--receipt-proof", "fixture-receipt", "cancel_proof=fixture-cancel",
                "--ref-proof=fixture-ref", "run_key=fixture-run", "request_key=fixture-key"))
        val rows = h.snapshot()
        assertFalse(rows.toString().contains("fixture"))
        assertTrue(rows.first().summary.contains("echo ok"))
        assertTrue(rows.first().summary.contains("example.test/a"))
        assertTrue(rows[1].summary.contains("--password"))
        assertNull(rows.first().agentLabel)
        assertEquals("/tmp/[redacted]", rows.first().workingDirectory)
    }

    @Test fun missingSecretsSuppressPrivateFieldsAndFileAndMcpBodiesAreNeverLogged() {
        val h = history()
        var s = h.startSession(null)
        s.begin("root", "process_start", "/private/cmd", listOf("hidden"), "/private/dir", "unknown-agent")
        assertFalse(h.snapshot().single().summary.contains("private"))
        assertNull(h.snapshot().single().workingDirectory)
        assertNull(h.snapshot().single().agentLabel)
        s = h.startSession(emptyList())
        s.begin("termux", "file_write", "/body", listOf("payload"), operationTarget = "/tmp/public")
        s.begin("android", "mcp_call", argv = listOf("payload"), operationTarget = "public/tool")
        assertEquals(listOf("Write file /tmp/public", "Call MCP tool public/tool"), h.snapshot().map { it.summary })
        assertTrue(h.snapshot().none { it.hasWorkingDirectory || it.agentLabel != null })
    }

    @Test fun respectsUtf8BudgetAndExplicitlyMarksOversizeWithoutRetainingRawSource() {
        val h = PhoneCommandHistory(capacity = 100, byteCapacity = 320) { main.addLast(it) }
        val s = h.startSession(emptyList())
        val large = "😀".repeat(200)
        repeat(4) {
            s.begin("termux", "process_start", "/bin/echo", listOf(large), workingDirectory = "/tmp")
        }
        val snapshot = h.snapshot()
        assertEquals(1, snapshot.size)
        assertEquals(3L, snapshot.omittedCount)
        val row = snapshot.single()
        assertTrue(row.summary.endsWith("[truncated]"))
        assertFalse(row.summary.contains('\ufffd'))
        assertEquals(listOf(row.summary, row.workingDirectory!!, row.mode).sumOf { it.toByteArray().size }, snapshot.retainedBytes)
        assertTrue(snapshot.retainedBytes <= 320)
        s.begin("termux", "process_start", "/bin/echo", listOf("a".repeat(70_000)))
        assertTrue(h.snapshot().last().summary.contains("truncated"))
    }

    @Test fun preservesFullNormalCommandAndDropsOldestByTotalBytesBeforeRowCap() {
        val h = history()
        val s = h.startSession(emptyList())
        val executable = "/bin/cmd"
        val folder = "/src"
        val argument = "x".repeat(12_288 - executable.toByteArray().size - folder.toByteArray().size)
        val command = ShellCommand(executable, listOf(argument), folder)
        repeat(99) { s.begin("termux", "process_start", command.executable, command.argv, workingDirectory = command.cwd) }
        val snapshot = h.snapshot()
        assertTrue(snapshot.size in 1..98)
        assertEquals(99L - snapshot.size, snapshot.omittedCount)
        assertTrue(snapshot.retainedBytes <= 1024 * 1024)
        assertTrue(snapshot.all { it.summary == "/bin/cmd " + argument })
    }

    @Test fun ignoresInvalidActorAndEscapesControlAndBidirectionalCharacters() {
        val h = history()
        val s = h.startSession(emptyList())
        for (agent in listOf("", "agent\ninjected", "a".repeat(32), "x".repeat(65), " leading")) {
            s.begin("root", "process_start", "/bin/cmd", listOf("a\u202eb\tc"), agentLabel = agent)
        }
        assertTrue(h.snapshot().all { it.agentLabel == null && it.summary.contains("a\\u202eb\\u0009c") })
    }
    @Test fun prefersEvictingCompletedRowsAndRejectsOutputForRetiredRows() {
        val history = history(2)
        val recorder = history.startSession(emptyList())
        val running = recorder.begin("termux", "process_start", "/bin/sleep")
        recorder.update(running, PhoneCommandPhase.RUNNING)
        val done = recorder.begin("termux", "shell_exec", "/bin/true")
        recorder.update(done, PhoneCommandPhase.SUCCEEDED)
        recorder.output(done, "retired")
        val next = recorder.begin("termux", "shell_exec", "/bin/ls")
        recorder.output(done, "late")
        assertEquals(listOf(running, next), history.snapshot().map { it.id })
        assertEquals(1L, history.snapshot().omittedCount)
        assertFalse(recorder.contains(done))
        assertTrue(history.snapshot().none { it.output != null })
    }

    @Test fun boundsRedactedOutputForAnActiveRowAndReleasesTheBudgetOnReplacement() {
        val history = PhoneCommandHistory(byteCapacity = 9 * 1024) { main.addLast(it) }
        val recorder = history.startSession(listOf("fixture-secret"))
        val running = recorder.begin("termux", "process_start", "/bin/echo")
        val second = recorder.begin("termux", "process_start", "/bin/date")
        recorder.update(running, PhoneCommandPhase.RUNNING)
        recorder.output(running, "😀".repeat(4000) + "\nfixture-secret")
        recorder.output(second, "a".repeat(4000))
        val snapshot = history.snapshot()
        val output = requireNotNull(snapshot.first().output)
        assertTrue(output.endsWith("[redacted]"))
        assertFalse(output.contains("fixture-secret"))
        assertFalse(output.contains('\uFFFD'))
        assertTrue(output.toByteArray().size <= 8 * 1024)
        assertTrue(snapshot.first().outputOmitted)
        assertEquals(9 * 1024, snapshot.retainedBytes)
        assertEquals(snapshot.sumOf { it.retainedBytes }, snapshot.retainedBytes)

        recorder.output(running, "replacement")
        assertTrue(history.snapshot().retainedBytes < snapshot.retainedBytes)
        assertEquals("replacement", history.snapshot().first().output)
        history.startSession(emptyList())
        recorder.output(running, "stale")
        assertEquals(0, history.snapshot().retainedBytes)
    }

    @Test fun masksOverlappingSecretsAndShortCredentialFlagsAfterOtherShellOptions() {
        val history = history()
        val recorder = history.startSession(listOf("abab"))
        val row = recorder.begin("termux", "shell_exec", "/bin/sh",
            listOf("-c", "curl -s -ualice:example -u bob:second -U'proxy:third' https://example.com; sshpass -v -p example ssh user@host; echo ababab"))
        recorder.output(row, "value ababab")
        val snapshot = history.snapshot().single()
        assertTrue(snapshot.summary.contains("curl -s -u[redacted] -u [redacted] -U[redacted] https://example.com"))
        assertTrue(snapshot.summary.contains("sshpass -v -p [redacted] ssh user@host"))
        assertFalse(snapshot.summary.contains("alice:"))
        assertFalse(snapshot.summary.contains("bob:"))
        assertFalse(snapshot.summary.contains("proxy:"))
        assertFalse(snapshot.summary.contains("-p example"))
        assertTrue(snapshot.summary.endsWith("echo [redacted]'"))
        assertEquals("value [redacted]", snapshot.output)
    }

    @Test fun reclaimsOutputBytesWhenARowIsEvicted() {
        val history = PhoneCommandHistory(capacity = 2, byteCapacity = 4096) { main.addLast(it) }
        val recorder = history.startSession(emptyList())
        val running = recorder.begin("termux", "process_start", "/bin/sleep")
        recorder.update(running, PhoneCommandPhase.RUNNING)
        val completed = recorder.begin("termux", "shell_exec", "/bin/echo")
        recorder.output(completed, "x".repeat(4096))
        recorder.update(completed, PhoneCommandPhase.SUCCEEDED)
        assertEquals(4096, history.snapshot().retainedBytes)

        val replacement = recorder.begin("termux", "shell_exec", "/bin/date")
        assertEquals(listOf(running, replacement), history.snapshot().map { it.id })
        assertTrue(history.snapshot().retainedBytes < 128)
        val output = "y".repeat(1000)
        recorder.output(replacement, output)
        assertEquals(output, history.snapshot().last().output)
    }

    @Test fun retainsOperationKindAlongsideTheRedactedSummary() {
        val history = history()
        val session = history.startSession(listOf("fixture-secret"))
        session.begin("root", "file_read", operationTarget = "/app/fixture-secret/state")
        session.begin("termux", "process_start", "/bin/echo", listOf("fixture-secret"))
        val entries = history.snapshot()
        assertEquals(listOf(PhoneCommandKind.READ_FILE, PhoneCommandKind.COMMAND), entries.map { it.kind })
        assertEquals(listOf("Read file '/app/[redacted]/state'", "/bin/echo '[redacted]'"), entries.map { it.summary })
        assertEquals(entries.sumOf { it.retainedBytes }, entries.retainedBytes)
    }

}
