package dev.aicore.app.phone

import org.json.JSONObject

/** Routes the session's command updates on the presentation thread. */
internal class PhoneSessionTranscript(private val recorder: PhoneCommandRecorder) : AutoCloseable {
    private companion object {
        const val MAX_TRACKED_PROCESS_IO = 100
    }

    private data class Work(val row: Long?, val runner: String?, val startsProcess: Boolean, val showOutput: Boolean,
        var dispatched: Boolean = false)

    private val requests = mutableMapOf<String, Work>()
    private val transcriptRuns = mutableMapOf<String, Long>()
    private var transcriptProcessGeneration: Long? = null

    fun dispatched(id: String) {
        requests[id]?.let {
            it.dispatched = true
            recorder.update(it.row, PhoneCommandPhase.RUNNING)
        }
    }

    override fun close() {
        requests.clear()
        transcriptRuns.clear()
        recorder.close()
    }

    fun queue(action: PhoneAction) {
        if (action.id in requests) return

        val process = action.process
        val start = process as? PhoneProcessRequest.Start
        val command = action.command ?: start?.command
        val runner = when (process) {
            is PhoneProcessRequest.Start -> action.id
            is PhoneProcessRequest.Io -> process.runnerId
            null -> null
        }
        val fileOperation = action.file?.opt("op")
        val provider = action.providerRequest as? PhoneMcpProviderRequest.Call
        val row = when {
            command != null -> recorder.begin(action.target, action.name, command.executable, command.argv,
                workingDirectory = command.cwd, agentLabel = start?.agent)
            fileOperation is String && fileOperation in setOf("cd", "context", "read", "write", "patch") ->
                recorder.begin(action.target, "file_$fileOperation", operationTarget = action.file?.opt("path") as? String)
            provider != null -> recorder.begin(action.target, "mcp_call",
                operationTarget = "${provider.provider} · ${provider.tool}")
            else -> null
        }
        // Keep active correlations after row eviction so terminal receipts still settle session counters.
        transcriptRuns.entries.removeAll { !recorder.contains(it.value) }
        requests.entries.removeAll { (_, work) -> !recorder.contains(work.row ?: work.runner?.let(transcriptRuns::get)) }
        if (row != null) {
            requests[action.id] = Work(row, runner, start != null, command?.binaryTransfer != true)
        } else if (runner != null && runner in transcriptRuns) {
            // I/O actions do not have their own rows. Keep only recent correlations for their presentation updates.
            val ioRequests = requests.entries.filter { it.value.row == null }
            if (ioRequests.size >= MAX_TRACKED_PROCESS_IO) requests.remove(ioRequests.first().key)
            requests[action.id] = Work(null, runner, false, true)
        }
    }

    fun withdraw(id: String) {
        val work = requests.remove(id) ?: return
        val row = work.row ?: work.runner?.takeIf { work.dispatched }?.let(transcriptRuns::remove)
        recorder.update(row, if (work.dispatched) PhoneCommandPhase.UNKNOWN else PhoneCommandPhase.CANCELLED)
    }

    fun finish(id: String, outcome: String, content: JSONObject?, key: String) {
        val work = requests.remove(id) ?: return
        val exitCode = content?.opt("exit_code") as? Int
        val signal = content?.opt("signal") as? Int
        val runner = work.runner
        if (key == "shell_result" || key == "file_result" || key == "process_result") {
            (content?.opt("uid") as? Int)?.let { uid ->
                recorder.executionContext(work.row ?: runner?.let(transcriptRuns::get), uid)
            }
        }
        if (runner != null) {
            val row = if (work.startsProcess) work.row else transcriptRuns[runner]
            if (row == null) return
            if (outcome == "completed" && key == "process_result") {
                when (content?.opt("type")) {
                    "started", "read" -> {
                        val page = requireNotNull(content)
                        val text = page.opt("text") as? String
                        val startsStream = (page.opt("cursor") as? Number)?.toLong() == 0L &&
                            (page.opt("lost_before") as? Number)?.toLong() == 0L
                        // Use an initial prefix with complete lines. Later pages can start inside a sensitive value.
                        if (work.showOutput && !text.isNullOrEmpty() && startsStream) {
                            recorder.output(row, text.substringBeforeLast('\n', missingDelimiterValue = ""), omitted = true)
                        } else if (work.showOutput && (!text.isNullOrEmpty() || ((page.opt("lost_before") as? Number)?.toLong() ?: 0) > 0)) {
                            recorder.output(row, null, omitted = true)
                        }
                        if (ProcessOutputEnd.parse(page) == ProcessOutputEnd.READ_ERROR)
                            recorder.output(row, null, omitted = true)
                        if (page.opt("running") == true) {
                            if (work.startsProcess) transcriptRuns[runner] = row
                        } else {
                            recorder.update(row, exitPhase(exitCode, signal), exitCode, signal)
                            if (page.opt("output_closed") == true && text.isNullOrEmpty() &&
                                page.opt("cursor") == page.opt("next_cursor")) transcriptRuns.remove(runner)
                            else if (work.startsProcess && recorder.contains(row)) transcriptRuns[runner] = row
                        }
                    }
                    "stopped" -> {
                        transcriptRuns.remove(runner)
                        recorder.update(row, PhoneCommandPhase.CANCELLED, exitCode, signal)
                    }
                    else -> if (work.startsProcess) recorder.update(row, PhoneCommandPhase.FAILED)
                }
            } else if (work.startsProcess) {
                transcriptRuns.remove(runner)
                recorder.update(row, transcriptPhase(outcome))
            } else if (outcome == "unknown" || outcome == "unavailable") {
                // An I/O receipt can precede retirement and does not establish the child's outcome.
                recorder.update(row, PhoneCommandPhase.UNKNOWN)
            }
            return
        }
        if (work.showOutput && outcome == "completed" && key == "shell_result" && content != null) {
            val truncated = content.opt("truncated") == true
            val output = content.opt("output") as? String
            val completeLines = if (truncated) output?.substringBeforeLast('\n', missingDelimiterValue = "") else output
            recorder.output(work.row, completeLines, truncated)
        }
        val phase = if (outcome != "completed") transcriptPhase(outcome) else when (key) {
            "shell_result" -> exitPhase(exitCode, signal)
            "file_result" -> if (content?.opt("status") == "ok") PhoneCommandPhase.SUCCEEDED else PhoneCommandPhase.FAILED
            "mcp_result" -> when (content?.opt("error")) {
                "provider_denied", "provider_forbidden", "provider_disabled" -> PhoneCommandPhase.DENIED
                "provider_unavailable", "provider_changed" -> PhoneCommandPhase.UNAVAILABLE
                "provider_result_too_large" -> PhoneCommandPhase.UNKNOWN
                else -> if (content?.opt("status") == "ok" && content.optJSONObject("value")?.opt("isError") != true)
                    PhoneCommandPhase.SUCCEEDED else PhoneCommandPhase.FAILED
            }
            else -> PhoneCommandPhase.UNKNOWN
        }
        recorder.update(work.row, phase, exitCode, signal)
    }

    private fun transcriptPhase(outcome: String): PhoneCommandPhase = when (outcome) {
        "denied" -> PhoneCommandPhase.DENIED
        "unavailable" -> PhoneCommandPhase.UNAVAILABLE
        "cancelled" -> PhoneCommandPhase.CANCELLED
        "needs_user" -> PhoneCommandPhase.NEEDS_USER
        "failed" -> PhoneCommandPhase.FAILED
        else -> PhoneCommandPhase.UNKNOWN
    }

    private fun exitPhase(exitCode: Int?, signal: Int?): PhoneCommandPhase = when {
        exitCode == 0 -> PhoneCommandPhase.SUCCEEDED
        exitCode != null || signal != null -> PhoneCommandPhase.FAILED
        else -> PhoneCommandPhase.UNKNOWN
    }

    fun observe(observations: PhoneProcesses.Observations?) {
        observations ?: return
        val previous = transcriptProcessGeneration
        transcriptProcessGeneration = observations.generation
        if (previous != null && previous != observations.generation) {
            transcriptRuns.values.forEach { recorder.update(it, PhoneCommandPhase.UNKNOWN) }
            transcriptRuns.clear()
        }
        observations.finished.forEach { (id, termination) ->
            transcriptRuns[id]?.let { row ->
                recorder.update(row, exitPhase(termination.exitCode, termination.signal), termination.exitCode, termination.signal)
            }
        }
        observations.outputCaptureFailures.forEach { id ->
            recorder.output(transcriptRuns[id], null, omitted = true)
        }
        observations.retired.forEach { (id, termination) ->
            val row = transcriptRuns.remove(id) ?: return@forEach
            recorder.update(row, exitPhase(termination?.exitCode, termination?.signal),
                termination?.exitCode, termination?.signal)
        }
    }
}
