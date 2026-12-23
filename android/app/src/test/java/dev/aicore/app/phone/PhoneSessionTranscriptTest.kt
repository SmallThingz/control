package dev.aicore.app.phone

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSessionTranscriptTest {

    @Test fun shellOutputUsesARedactedCopyAndDoesNotChangeTheResult() {
        val history = PhoneCommandHistory(enqueueMain = {})
        val transcript = PhoneSessionTranscript(history.startSession(listOf("fixture-secret")))
        val command = ShellCommand("/bin/sh", emptyList(), "/tmp")
        transcript.queue(PhoneAction("shell", "termux", "shell_exec", command = command))
        val report = JSONObject().put("output", "fixture-secret\nvisible\nincomplete-token")
            .put("truncated", true).put("exit_code", 3)
        transcript.finish("shell", "completed", report, "shell_result")

        val row = history.snapshot().single()
        assertEquals("[redacted]\nvisible", row.output)
        assertTrue(row.outputOmitted)
        assertEquals(3, row.exitCode)
        assertEquals("fixture-secret\nvisible\nincomplete-token", report.getString("output"))
    }
    @Test fun captureFailureMarksOutputOmittedAfterSuccessfulExitWithoutChangingIt() {
        val history = PhoneCommandHistory(enqueueMain = {})
        val transcript = PhoneSessionTranscript(history.startSession())
        transcript.queue(start("snapshot"))
        transcript.finish("snapshot", "completed", started(), "process_result")
        transcript.observe(PhoneProcesses.Observations(0,
            mapOf("snapshot" to PhoneProcesses.Termination(0, null)), emptyMap()))
        assertFalse(history.snapshot().single().outputOmitted)

        transcript.observe(PhoneProcesses.Observations(0, emptyMap(), emptyMap(), setOf("snapshot")))
        val captured = history.snapshot().single()
        assertTrue(captured.outputOmitted)
        assertEquals(PhoneCommandPhase.SUCCEEDED, captured.phase)
        assertEquals(0, captured.exitCode)

        transcript.queue(start("live"))
        transcript.finish("live", "completed", started().put("running", false)
            .put("output_closed", true).put("output_end", "read_error").put("exit_code", 0), "process_result")
        val live = history.snapshot().last()
        assertTrue(live.outputOmitted)
        assertEquals(PhoneCommandPhase.SUCCEEDED, live.phase)
        assertEquals(0, live.exitCode)
    }


    @Test fun processOutputKeepsOnlyTheRedactedCompleteLinesFromTheStart() {
        val history = PhoneCommandHistory(enqueueMain = {})
        val transcript = PhoneSessionTranscript(history.startSession(listOf("fixture-secret")))
        transcript.queue(start("first"))
        transcript.finish("first", "completed",
            started().put("cursor", 0).put("lost_before", 0).put("text", "fixture-secret\npartial"), "process_result")
        val read = PhoneProcessRequest.Io("first", "read", JSONObject().put("op", "read").put("cursor", 24))
        transcript.queue(PhoneAction("read-first", "android", "process_io", process = read))
        transcript.finish("read-first", "completed",
            started().put("type", "read").put("cursor", 24).put("lost_before", 0).put("text", "continuation\n"),
            "process_result")
        val row = history.snapshot().single()
        assertEquals("[redacted]", row.output)
        assertTrue(row.outputOmitted)
    }
    @Test fun overlappingStartsKeepTheirRowsWhenTheyCompleteInReverseOrder() {
        val history = PhoneCommandHistory(enqueueMain = {})
        val transcript = PhoneSessionTranscript(history.startSession())
        transcript.queue(start("first"))
        transcript.dispatched("first")
        transcript.queue(start("second"))
        transcript.dispatched("second")
        assertEquals(listOf(PhoneCommandPhase.RUNNING, PhoneCommandPhase.RUNNING), phases(history))

        transcript.finish("second", "completed", started(), "process_result")
        transcript.finish("first", "completed", started(), "process_result")
        transcript.observe(PhoneProcesses.Observations(0,
            mapOf("second" to PhoneProcesses.Termination(0, null)), emptyMap()))
        assertEquals(listOf(PhoneCommandPhase.RUNNING, PhoneCommandPhase.SUCCEEDED), phases(history))

        val read = PhoneProcessRequest.Io("first", "read", JSONObject().put("op", "read").put("cursor", 0))
        transcript.queue(PhoneAction("read-first", "android", "process_io", process = read))
        transcript.dispatched("read-first")
        transcript.finish("read-first", "completed",
            JSONObject().put("type", "read").put("running", false).put("exit_code", 7), "process_result")
        assertEquals(listOf(PhoneCommandPhase.FAILED, PhoneCommandPhase.SUCCEEDED), phases(history))
        assertEquals(listOf(7, 0), history.snapshot().map { it.exitCode })
    }

    @Test fun withdrawalAndRevokedStatusAffectOnlyTheMatchingWork() {
        val history = PhoneCommandHistory(enqueueMain = {})
        val transcript = PhoneSessionTranscript(history.startSession())
        transcript.queue(start("queued"))
        transcript.queue(start("revoked"))
        transcript.dispatched("revoked")
        transcript.queue(start("other"))
        transcript.dispatched("other")

        transcript.withdraw("queued")
        transcript.finish("revoked", "completed", started(), "process_result")
        transcript.observe(PhoneProcesses.Observations(0, emptyMap(), mapOf("revoked" to null)))
        assertEquals(listOf(PhoneCommandPhase.CANCELLED, PhoneCommandPhase.UNKNOWN, PhoneCommandPhase.RUNNING),
            phases(history))
        transcript.finish("other", "completed", started().put("running", false).put("exit_code", 0), "process_result")
        assertEquals(listOf(PhoneCommandPhase.CANCELLED, PhoneCommandPhase.UNKNOWN, PhoneCommandPhase.SUCCEEDED),
            phases(history))
    }

    @Test fun stopPreservesConfirmedResultsAndRejectsLateUpdates() {
        val history = PhoneCommandHistory(enqueueMain = {})
        val transcript = PhoneSessionTranscript(history.startSession())
        transcript.queue(start("finished"))
        transcript.dispatched("finished")
        transcript.finish("finished", "completed",
            started().put("running", false).put("exit_code", 0), "process_result")
        transcript.queue(start("pending"))
        transcript.dispatched("pending")
        transcript.close()
        transcript.finish("pending", "completed",
            started().put("running", false).put("exit_code", 0), "process_result")
        assertEquals(listOf(PhoneCommandPhase.SUCCEEDED, PhoneCommandPhase.UNKNOWN), phases(history))

        val replacement = PhoneSessionTranscript(history.startSession())
        replacement.queue(start("pending"))
        transcript.withdraw("pending")
        assertEquals(listOf(PhoneCommandPhase.QUEUED), phases(history))
    }

    @Test fun processStartRecordsSelectedFolderReportedAgentAndObservedUidWithoutSecrets() {
        val secret = "synthetic-session-credential"
        val history = PhoneCommandHistory(enqueueMain = {})
        val transcript = PhoneSessionTranscript(history.startSession(listOf(secret)))
        val command = processStartBody().put("argv", JSONArray().put("ordinary words").put(secret))
            .put("agent", "/root/council_state-4")
        val request = PhoneProcessRequest.parse("process_start", command)
        transcript.queue(PhoneAction("labeled", "android", "process_start", expectedUid = 10238, process = request))
        transcript.dispatched("labeled")
        val queued = history.snapshot().single()
        assertEquals("/work/example", queued.workingDirectory)
        assertEquals("/root/council_state-4", queued.agentLabel)
        assertEquals("android", queued.mode)
        assertTrue(queued.summary.contains("ordinary words"))
        assertFalse(queued.summary.contains(secret))
        assertEquals(null, queued.executionUid)

        transcript.finish("labeled", "completed",
            started().put("running", false).put("exit_code", 0).put("uid", 10238), "process_result")
        val finished = history.snapshot().single()
        assertEquals(queued.id, finished.id)
        assertEquals(10238, finished.executionUid)
        assertEquals(PhoneCommandPhase.SUCCEEDED, finished.phase)
    }

    @Test fun agentLabelAcceptsOptionalTextOnlyOnProcessStart() {
        val absent = PhoneProcessRequest.parse("process_start", processStartBody()) as PhoneProcessRequest.Start
        assertEquals(null, absent.agent)
        for (invalid in listOf(JSONObject.NULL, true, "", " padded", "bad\nlabel", "bad\u202elabel", "x".repeat(65))) {
            assertThrows(IllegalArgumentException::class.java) {
                PhoneProcessRequest.parse("process_start", processStartBody().put("agent", invalid))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            PhoneProcessRequest.parse("process_io", JSONObject().put("runner_id", "0".repeat(32))
                .put("op", "read").put("cursor", 0).put("agent", "reported"))
        }
    }

    private fun processStartBody() = JSONObject().put("executable", "/system/bin/echo")
        .put("argv", JSONArray()).put("cwd", "/work/example").put("yield_ms", 0).put("limit", 64)

    private fun phases(history: PhoneCommandHistory) = history.snapshot().map { it.phase }

    private fun started() = JSONObject().put("type", "started").put("running", true)

    private fun start(id: String): PhoneAction {
        val request = PhoneProcessRequest.parse("process_start", JSONObject().put("executable", "/system/bin/true")
            .put("argv", JSONArray()).put("cwd", "/").put("yield_ms", 0).put("limit", 64))
        return PhoneAction(id, "android", "process_start", process = request)
    }
}
