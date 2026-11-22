package dev.aicore.app.phone

import org.json.JSONObject

/** Routes the session's command updates on the presentation thread. */
internal class PhoneSessionTranscript(private val recorder: PhoneCommandRecorder) : AutoCloseable {
    private data class Work(val row: Long?, val runner: String?, val startsProcess: Boolean,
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
        if (row != null || runner != null && runner in transcriptRuns) {
            requests[action.id] = Work(row, runner, start != null)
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
                        if (content?.opt("running") == true) {
                            if (work.startsProcess) transcriptRuns[runner] = row
                        } else {
                            finishTranscriptRun(runner, row, exitCode, signal)
                        }
                    }
                    "stopped" -> {
                        transcriptRuns.remove(runner)
                        recorder.update(row, PhoneCommandPhase.CANCELLED, exitCode, signal)
                    }
                    else -> if (work.startsProcess) recorder.update(row, PhoneCommandPhase.FAILED)
                }
            } else if (work.startsProcess || outcome in setOf("unknown", "unavailable")) {
                transcriptRuns.remove(runner)
                recorder.update(row, transcriptPhase(outcome))
            }
            return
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

    private fun finishTranscriptRun(runner: String, row: Long, exitCode: Int?, signal: Int?) {
        transcriptRuns.remove(runner)
        recorder.update(row, exitPhase(exitCode, signal), exitCode, signal)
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
            transcriptRuns[id]?.let { finishTranscriptRun(id, it, termination.exitCode, termination.signal) }
        }
        observations.retired.forEach { (id, termination) ->
            val row = transcriptRuns.remove(id) ?: return@forEach
            recorder.update(row, exitPhase(termination?.exitCode, termination?.signal),
                termination?.exitCode, termination?.signal)
        }
    }
}
