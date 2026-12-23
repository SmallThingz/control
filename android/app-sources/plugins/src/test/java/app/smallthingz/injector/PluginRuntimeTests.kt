package app.smallthingz.injector

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginProcessCollectionTest {
    private class FaultStream(
        text: String = "before failure\n",
        val readFailure: IOException? = null,
        val availableFailure: IOException? = null,
        val closeFailure: IOException? = null
    ) : InputStream() {
        private val bytes = text.toByteArray()
        private var offset = 0
        var closed = false

        override fun available(): Int {
            if (offset == bytes.size && availableFailure != null) throw availableFailure
            return bytes.size - offset + if (readFailure != null) 1 else 0
        }
        override fun read(): Int {
            if (offset < bytes.size) return bytes[offset++].toInt() and 255
            if (readFailure != null) throw readFailure
            return -1
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (offset == bytes.size) return read()
            val size = minOf(len, bytes.size - offset)
            bytes.copyInto(b, off, offset, offset + size)
            offset += size
            return size
        }
        override fun close() {
            closed = true
            if (closeFailure != null) throw closeFailure
        }
    }

    private class Child(
        val input: InputStream,
        var alive: Boolean = false,
        val code: Int = 0,
        val acquireFailure: IOException? = null,
        val destroyFailure: RuntimeException? = null,
        val waitFailure: InterruptedException? = null
    ) : Process() {
        var destroyAttempted = false
        override fun getInputStream(): InputStream = acquireFailure?.let { throw it } ?: input
        override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun isAlive() = alive
        override fun exitValue(): Int {
            check(!alive)
            return code
        }
        override fun waitFor(): Int = exitValue()
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            if (waitFailure != null) throw waitFailure
            return !alive
        }
        override fun destroy() { alive = false }
        override fun destroyForcibly(): Process {
            destroyAttempted = true
            if (destroyFailure != null) throw destroyFailure
            alive = false
            return this
        }
    }

    @Test fun startFailureRemainsKnownUndispatched() {
        assertThrows(IOException::class.java) {
            PluginProcess.finish(ProcessBuilder("/nonexistent-injector-collection-test/program"))
        }
    }

    @Test fun observedExit137AndOutputRemainAnOrdinaryResult() {
        val stream = FaultStream("Killed \n")
        val result = PluginProcess.collect(Child(stream, code = 137))
        assertEquals(137, result.code)
        assertEquals("Killed \n", result.text)
        assertTrue(stream.closed)
    }

    @Test fun challengedExitWaitsForPipeEofAndRetainsOnlyBoundedOutput() {
        val chunks = ArrayDeque(listOf("terminal proof\n", "late output\n"))
        var writerClosed = false
        val result = PluginProcess.collectInventory(Child(FaultStream(), code = 75), { writerClosed = true }) { buffer, remaining ->
            assertTrue(writerClosed)
            assertTrue(remaining in 1..90_000)
            val next = chunks.removeFirstOrNull()?.toByteArray()
            next?.copyInto(buffer)
            next?.size ?: 0
        }
        assertEquals(75, result.code)
        assertEquals("terminal proof\nlate output\n", result.text)
    }

    @Test fun inheritedWriterCannotKeepAReaderAlivePastTheSingleDeadline() {
        val child = Child(FaultStream(), alive = true)
        var reads = 0
        var now = 0L
        val error = assertThrows(PluginUnknown::class.java) {
            PluginProcess.collectInventory(child, {}, { now }) { buffer, _ ->
                reads++
                buffer[0] = 'x'.code.toByte()
                now = TimeUnit.SECONDS.toNanos(91)
                1
            }
        }
        assertEquals(1, reads)
        assertEquals("x", error.partial.toString(Charsets.UTF_8))
        assertTrue(child.destroyAttempted)
    }

    @Test fun readFailureRetainsCapturedBytesAndPrimaryCause() {
        val read = IOException("read failed")
        val close = IOException("close failed")
        val stream = FaultStream(readFailure = read, closeFailure = close)
        val child = Child(stream, alive = true)
        val error = assertThrows(PluginUnknown::class.java) { PluginProcess.collect(child) }
        assertSame(read, error.cause)
        assertEquals("before failure\n", error.partial.toString(Charsets.UTF_8))
        assertArrayEquals(arrayOf(close), error.suppressed)
        assertTrue(child.destroyAttempted)
        assertTrue(stream.closed)
    }

    @Test fun availableFailureAfterOutputIsUnconfirmed() {
        val available = IOException("available failed")
        val error = assertThrows(PluginUnknown::class.java) {
            PluginProcess.collect(Child(FaultStream(availableFailure = available), alive = true))
        }
        assertSame(available, error.cause)
        assertEquals("before failure\n", error.partial.toString(Charsets.UTF_8))
    }

    @Test fun streamAcquisitionAfterStartIsUnconfirmedAndAttemptsCleanup() {
        val acquire = IOException("stream acquisition failed")
        val child = Child(FaultStream(), alive = true, acquireFailure = acquire)
        val error = assertThrows(PluginUnknown::class.java) { PluginProcess.collect(child) }
        assertSame(acquire, error.cause)
        assertTrue(child.destroyAttempted)
    }

    private fun completedExitSurvivesCloseFailure(code: Int) {
        val close = IOException("close failed")
        val diagnostics = mutableListOf<Exception>()
        val result = PluginProcess.collect(Child(FaultStream(closeFailure = close), code = code),
            cleanupDiagnostic = diagnostics::add)
        assertEquals(code, result.code)
        assertEquals("before failure\n", result.text)
        assertEquals(listOf(close), diagnostics)
    }

    @Test fun knownExitZeroRemainsKnownAfterCloseFailure() {
        completedExitSurvivesCloseFailure(0)
    }

    @Test fun knownExit137RemainsKnownAfterCloseFailure() {
        completedExitSurvivesCloseFailure(137)
    }

    @Test fun cleanupDiagnosticFailureCannotChangeKnownResult() {
        val result = PluginProcess.collect(Child(FaultStream(closeFailure = IOException("close failed"))),
            cleanupDiagnostic = { throw IllegalStateException("diagnostic sink failed") })
        assertEquals(0, result.code)
        assertEquals("before failure\n", result.text)
    }

    @Test fun exitDuringDeadlineCheckIsCollectedWithItsFinalOutputAndActualCode() {
        for (code in listOf(0, 137)) {
            var pending = ByteArrayInputStream("verified\n".toByteArray())
            val input = object : InputStream() {
                override fun available() = pending.available()
                override fun read() = pending.read()
                override fun read(b: ByteArray, off: Int, len: Int) = pending.read(b, off, len)
            }
            val child = Child(input, alive = true, code = code)
            var ticks = 0
            val result = PluginProcess.collect(child, nanoTime = {
                if (ticks++ == 0) 0L else {
                    pending = ByteArrayInputStream("final output\n".toByteArray())
                    child.alive = false
                    TimeUnit.SECONDS.toNanos(90)
                }
            })
            assertEquals(code, result.code)
            assertEquals("verified\nfinal output\n", result.text)
            assertFalse(child.destroyAttempted)
        }
    }

    @Test fun timeoutSurvivesBothCleanupFailuresWithCapturedOutput() {
        val destroy = IllegalStateException("destroy failed")
        val close = IOException("close failed")
        val stream = FaultStream(closeFailure = close)
        val child = Child(stream, alive = true, destroyFailure = destroy)
        var ticks = 0
        val error = assertThrows(PluginUnknown::class.java) {
            PluginProcess.collect(child, nanoTime = {
                if (ticks++ == 0) 0L else TimeUnit.SECONDS.toNanos(90)
            })
        }
        assertEquals("Hook timed out. Side effects may have occurred.", error.message)
        assertEquals("before failure\n", error.partial.toString(Charsets.UTF_8))
        assertArrayEquals(arrayOf(destroy, close), error.suppressed)
        assertTrue(stream.closed)
    }

    @Test fun cancellationRemainsPrimaryAndStillAttemptsBothCleanups() {
        val cancel = CancellationException("stop staging")
        val destroy = IllegalStateException("destroy failed")
        val close = IOException("close failed")
        val stream = FaultStream(closeFailure = close)
        val child = Child(stream, alive = true, destroyFailure = destroy)
        val error = assertThrows(CancellationException::class.java) {
            PluginProcess.collect(child, stopped = { throw cancel })
        }
        assertSame(cancel, error)
        assertArrayEquals(arrayOf(destroy, close), error.suppressed)
        assertTrue(stream.closed)
    }

    @Test fun stopPredicateKeepsCancellationClassification() {
        val child = Child(FaultStream(), alive = true)
        val error = assertThrows(CancellationException::class.java) {
            PluginProcess.collect(child, stopped = { true })
        }
        assertEquals("Stopped while collecting process completion", error.message)
        assertTrue(child.destroyAttempted)
    }

    @Test fun interruptedWaitIsUnconfirmedAndPreservesInterruptAndOutput() {
        val interrupted = InterruptedException("wait interrupted")
        val child = Child(FaultStream(), alive = true, waitFailure = interrupted)
        try {
            val error = assertThrows(PluginUnknown::class.java) { PluginProcess.collect(child) }
            assertSame(interrupted, error.cause)
            assertEquals("before failure\n", error.partial.toString(Charsets.UTF_8))
            assertTrue(Thread.currentThread().isInterrupted)
            assertTrue(child.destroyAttempted)
        } finally { Thread.interrupted() }
    }
}

class PluginProcessTest {
    @org.junit.Test fun hookEnvironmentKeepsTheHostAndroidProfile() {
        org.junit.Assert.assertEquals("1", PluginProcess.inputEnvironment("{}").getValue("INJECTOR_ANDROID_USER"))
    }

    @get:Rule val folder = TemporaryFolder()

    @Test fun settingsInspectorReceivesCommittedInputsAndHostProfile() {
        val base = folder.newFolder("inspection-inputs")
        val generation = UUID.randomUUID().toString()
        val state = UUID.randomUUID().toString()
        val challenge = UUID.randomUUID().toString()
        val dir = File(base, "injector-$state/$generation").apply { mkdirs() }
        File(dir, "plugin.json").writeText("{}")
        File(dir, "worker").apply {
            writeText("""#!/bin/sh
                set -eu
                [ "${'$'}INJECTOR_EVENT" = inspect ]
                [ "${'$'}INJECTOR_ANDROID_USER" = 1 ]
                [ "${'$'}INJECTOR_INPUT_applications" = app.saved.one,app.saved.two ]
                printf '%s\n' "${'$'}INJECTOR_INPUTS" "INSPECTED ${'$'}INJECTOR_INSPECT_ID CONSISTENT"
            """.trimIndent())
            setExecutable(true)
        }
        val saved = JSONObject().put("applications", "app.saved.one,app.saved.two").toString()
        val script = PluginProcess.settingsInspectionScript(generation, state, "worker", challenge, saved)
            .replace("/data/local", base.path).replace("$(id -u)", "0")
        val result = PluginProcess.finish(ProcessBuilder("/bin/sh", "-c", script))
        assertEquals(0, result.code)
        assertEquals("$saved\nINSPECTED $challenge CONSISTENT\n", result.text)
    }

    @Test fun rootChecksContinueAtCappedLatencyHoursAfterBoot() {
        assertEquals(listOf(0L, 30_000L, 120_000L, 480_000L, 900_000L, 900_000L),
            (0..5).map { PluginJobService.backoff(it) })
        assertEquals(900_000L, PluginJobService.backoff(100))
    }

    @Test fun receiptCaptureIncludesEchoAndStderrOnFailure() {
        val result = PluginProcess.finish(ProcessBuilder("/bin/sh", "-c", "echo summary; echo diagnostic >&2; exit 7"))
        assertEquals(7, result.code)
        assertEquals("summary\ndiagnostic\n", result.text)
    }

    @Test fun outputLimitDoesNotBlockVerboseHook() {
        val result = PluginProcess.finish(ProcessBuilder("/bin/sh", "-c", "head -c 200000 /dev/zero"))
        assertEquals(0, result.code)
        assertEquals(65536, result.bytes.size)
    }

    @Test fun archivePreservesNestedAssetsAndEmptyDirectories() {
        val plugin = folder.newFolder("source")
        File(plugin, "assets").mkdir()
        File(plugin, "assets/data").writeText("state fixture")
        File(plugin, "empty").mkdir()
        val archive = folder.newFile("plugin.zip")
        PluginProcess.archive(plugin, archive)
        ZipFile(archive).use { zip ->
            assertEquals("state fixture", zip.getInputStream(zip.getEntry("assets/data")).bufferedReader().use { it.readText() })
            assertEquals(true, zip.getEntry("empty/").isDirectory)
        }
    }

    @Test fun hookQuotesRemainLiteralAcrossInstallAndSecondInvocation() {
        val plugin = folder.newFolder("source")
        val hook = "a' b; touch injected"
        File(plugin, hook).writeText("printf '%s' \"\u0024INJECTOR_EVENT\" >> \"\u0024PLUGIN_STATE_DIR/events\"\n")
        val archive = folder.newFile("plugin.zip")
        PluginProcess.archive(plugin, archive)
        val installation = UUID.randomUUID().toString()
        val state = UUID.randomUUID().toString()
        val base = folder.newFolder("backend")
        for (event in listOf("enable", "disable")) {
            val script = PluginProcess.stageScript(installation, state, hook, "shell", event, false)
                .replace("/data/local/tmp", base.path).replace("base=/data/local;", "base=${base.path};")
                .replace("/system/bin/sh", "/bin/sh")
            val proc = ProcessBuilder("/bin/sh", "-c", script).directory(base).redirectInput(archive).start()
            assertEquals(proc.errorStream.bufferedReader().readText(), 0, proc.waitFor())
        }
        assertEquals("enabledisable", File(base, "injector-$state/state/events").readText())
        assertFalse(File(base, "injector-$state/$installation/injected").exists())
    }

    @Test fun explicitMiuiEnableReplacesInheritedValuesAndOtherHooksClearThem() {
        val base = folder.newFolder("explicit-enable-backend")
        val generation = UUID.randomUUID().toString()
        val state = UUID.randomUUID().toString()
        val request = UUID.randomUUID().toString()
        val dir = File(base, "injector-$state/$generation").apply { mkdirs() }
        File(dir, "hook.sh").writeText("""
            printf '%s\n' "${'$'}INJECTOR_EVENT" "${'$'}{INJECTOR_EXPLICIT_ENABLE_ID-unset}" \
                "${'$'}{INJECTOR_EXPLICIT_ENABLE_GENERATION-unset}"
        """.trimIndent())

        fun launch(event: String, enableId: String? = null): PluginOutput {
            val script = PluginProcess.stageScript(generation, state, "hook.sh", "shell", event, true,
                explicitEnableId = enableId)
                .replace("/data/local", base.path).replace("$(id -u)", "0").replace("/system/bin/sh", "/bin/sh")
            return PluginProcess.finish(ProcessBuilder("/bin/sh", "-c", script).apply {
                environment()["INJECTOR_EXPLICIT_ENABLE_ID"] = "inherited-id"
                environment()["INJECTOR_EXPLICIT_ENABLE_GENERATION"] = "inherited-generation"
            })
        }

        val enable = launch("enable", request)
        assertEquals(0, enable.code)
        assertEquals("enable\n$request\n$generation\n", enable.text)
        for (event in listOf("enable", "disable", "run", "boot", "interval", "configure")) {
            val ordinary = launch(event)
            assertEquals(0, ordinary.code)
            assertEquals("$event\nunset\nunset\n", ordinary.text)
        }
    }

    @Test fun nonEnableAndNonRootInvocationsRejectExplicitMiuiEnableId() {
        val generation = UUID.randomUUID().toString()
        val state = UUID.randomUUID().toString()
        val request = UUID.randomUUID().toString()
        for (event in listOf("disable", "run", "boot", "interval", "configure")) {
            assertThrows(IllegalArgumentException::class.java) {
                PluginProcess.stageScript(generation, state, "hook.sh", "shell", event, true, explicitEnableId = request)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            PluginProcess.stageScript(generation, state, "hook.sh", "shell", "enable", false, explicitEnableId = request)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PluginProcess.stageScript(generation, state, "hook.sh", "shell", "enable", true, explicitEnableId = "1-1-1-1-1")
        }
    }

    @Test fun revokedLateConfigureCannotWriteAfterInspectionAndFreshEdit() {
        val base = folder.newFolder("backend")
        val state = UUID.randomUUID().toString()
        val generation = UUID.randomUUID().toString()
        val challenge = UUID.randomUUID().toString()
        val dir = File(base, "injector-$state/$generation").apply { mkdirs() }
        File(dir, "plugin.json").writeText("{}")
        val worker = File(dir, "worker")
        worker.writeText("""#!/bin/sh
            set -eu
            # A fresh file description cannot acquire the lock held through exec.
            if flock -n plugin.json -c true; then exit 99; fi
            case "${'$'}INJECTOR_EVENT" in
                inspect) echo "INSPECTED ${'$'}INJECTOR_INSPECT_ID CONSISTENT" ;;
                enable|disable|run) echo "${'$'}INJECTOR_EVENT" >> writes ;;
                configure)
                    if [ "${'$'}INJECTOR_INPUT_value" = admitted ]; then
                        echo admitted
                        read release < gate
                    fi
                    echo "${'$'}INJECTOR_INPUT_value" >> writes ;;
            esac
        """.trimIndent())
        worker.setExecutable(true)
        fun local(script: String) = script.replace("/data/local", base.path).replace("$(id -u)", "0")
        fun configure(permit: File, value: String) = local(PluginProcess.stageScript(generation, state,
            "worker", "binary", "configure", true, JSONObject().put("value", value).toString(), permit))
        fun run(script: String) = PluginProcess.finish(ProcessBuilder("/bin/sh", "-c", script))
        val first = folder.newFile("first-permit")
        val next = folder.newFile("next-permit")
        val late = folder.newFile("late-permit")
        val delayedScript = configure(late, "late")
        val delayed = ProcessBuilder("/bin/sh", "-c", "echo waiting; read release\n$delayedScript").start()
        try {
            assertEquals("waiting", delayed.inputStream.bufferedReader().readLine())
            // One accepted write lost its host acknowledgement. Another child is delayed before flock.
            assertEquals(0, run(configure(first, "old")).code)
            check(first.delete())
            check(late.delete())
            val inspect = local(PluginProcess.settingsInspectionScript(generation, state, "worker", challenge))
            fun lifecycle(event: String, permit: File) = local(PluginProcess.stageScript(generation, state,
                "worker", "binary", event, true, permit = permit, lockStaged = true))
            val disable = lifecycle("disable", folder.newFile("disable-permit"))
            val gate = File(dir, "gate")
            assertEquals(0, ProcessBuilder("mkfifo", gate.path).start().waitFor())
            val admittedPermit = folder.newFile("admitted-permit")
            val admitted = ProcessBuilder("/bin/sh", "-c", configure(admittedPermit, "admitted")).start()
            try {
                assertEquals("admitted", admitted.inputStream.bufferedReader().readLine())
                check(admittedPermit.delete())
                assertFalse(run(disable).code == 0)
                assertFalse(run(inspect).code == 0)
                assertEquals(listOf("old"), File(dir, "writes").readLines())
                gate.writeText("release\n")
                assertEquals(0, admitted.waitFor())
            } finally {
                admitted.destroyForcibly()
            }
            val inspected = run(inspect)
            assertEquals(0, inspected.code)
            assertEquals("INSPECTED $challenge CONSISTENT\n", inspected.text)
            assertEquals(listOf("old", "admitted"), File(dir, "writes").readLines())
            assertEquals(0, run(configure(next, "new")).code)
            assertEquals(0, run(disable).code)
            delayed.outputStream.bufferedWriter().use { it.appendLine("release") }
            assertFalse(delayed.waitFor() == 0)
            assertEquals(listOf("old", "admitted", "new", "disable"), File(dir, "writes").readLines())
            for ((previous, successor) in listOf("run" to "disable", "enable" to "disable", "disable" to "enable")) {
                val permit = folder.newFile("late-$previous")
                val before = File(dir, "writes").readLines()
                val orphan = ProcessBuilder("/bin/sh", "-c",
                    "echo waiting; read release\n" + lifecycle(previous, permit)).start()
                try {
                    assertEquals("waiting", orphan.inputStream.bufferedReader().readLine())
                    check(permit.delete())
                    assertEquals(0, run(lifecycle(successor, folder.newFile("after-$previous"))).code)
                    orphan.outputStream.bufferedWriter().use { it.appendLine("release") }
                    assertFalse(orphan.waitFor() == 0)
                    assertEquals(before + successor, File(dir, "writes").readLines())
                } finally {
                    orphan.destroyForcibly()
                }
            }
        } finally {
            delayed.destroyForcibly()
        }
    }

    @Test fun appBinaryRejectedBeforeProcessStart() {
        assertThrows(IllegalArgumentException::class.java) {
            PluginProcess.app(folder.root, folder.root, "entry", "binary", "run")
        }
    }

    @Test fun inputsReachStagedHookAsLiteralValues() {
        val plugin = folder.newFolder("input-source")
        File(plugin, "run.sh").writeText("printf '%s\\n%s\\n%s' \"\u0024INJECTOR_INPUT_label\" \"\u0024INJECTOR_INPUT_limit\" \"\u0024INJECTOR_INPUT_enabled\"\n")
        val archive = folder.newFile("inputs.zip")
        PluginProcess.archive(plugin, archive)
        val label = "Two 'windows' \u0024HOME; `echo literal`\nSecond line"
        val values = JSONObject().put("label", label).put("limit", 3).put("enabled", true)
        val base = folder.newFolder("input-backend")
        val script = PluginProcess.stageScript(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
            "run.sh", "shell", "run", false, values.toString())
            .replace("/data/local/tmp", base.path).replace("base=/data/local;", "base=${base.path};")
            .replace("/system/bin/sh", "/bin/sh")
        val result = PluginProcess.finish(ProcessBuilder("/bin/sh", "-c", script).redirectInput(archive))
        assertEquals(0, result.code)
        assertEquals("$label\n3\ntrue", result.text)
        assertEquals(3, JSONObject(PluginProcess.inputEnvironment(values.toString()).getValue("INJECTOR_INPUTS")).getInt("limit"))
    }
}

class PluginRefreshRequestTest {
    private val manifest = PluginManifest.parse("""{
        "id":"miui-activity-retention","name":"Refresh","version":"0.1.0","description":"Fixture",
        "backend":"root","runtime":"shell","hooks":{"enable":"hook","disable":"hook","run":"hook"},
        "triggers":{"intervalMinutes":15,"packageChanges":true},
        "ui":{"inputs":[{"id":"query","label":"Query","type":"text","default":""}]}
    }""")
    private val initial = PluginDetailState(manifest = manifest, inputs = mapOf("query" to ""),
        installed = InstalledPlugin(manifest, File("generation-a"), File("state"), true), inputRevision = 4)

    @Test fun flushWaitsForAllQueuedSavesAndRunsExactlyOnce() {
        val request = PluginRefreshRequest()
        var state = initial
        var runs = 0
        fun dispatch(saving: Boolean) = request.dispatch(state, true, saving,
            state.canRefreshApplications(hasUnsettledInputs = saving)) { runs++ }

        request.request(state) {
            state = state.copy(loading = "Saving…")
            dispatch(true) // save publishes synchronously inside flush
            assertEquals(0, runs)
        }
        dispatch(true)
        request.request(initial) { fail("A repeated press must not flush twice") }
        state = state.copy(loading = null, inputRevision = 5)
        dispatch(true) // another queued edit still owns the save transaction
        assertEquals(0, runs)
        state = state.copy(inputRevision = 6, inputs = mapOf("query" to "saved"))
        dispatch(false)
        dispatch(false)
        assertEquals(1, runs)
    }

    @Test fun failedUnknownAndInvalidEditsCannotRunLater() {
        for (outcome in listOf("fail", "unknown", "invalid")) {
            val request = PluginRefreshRequest()
            var runs = 0
            request.request(initial) {}
            request.dispatch(initial.copy(loading = "Saving…"), true, true, false) { runs++ }
            val failed = initial.copy(error = true,
                receipt = PluginReceipt("save", manifest.id, "configure", outcome, "", 1))
            request.dispatch(failed, true, false, false) { runs++ }
            request.dispatch(initial.copy(inputRevision = 5), true, false, true) { runs++ }
            assertEquals(outcome, 0, runs)
        }
    }

    @Test fun failedSettingsReadbackCancelsEvenWhileReadbackRemainsPending() {
        val request = PluginRefreshRequest()
        var runs = 0
        request.request(initial) {}
        request.dispatch(initial, true, true, false) { runs++ }
        request.dispatch(initial.copy(inputError = "Readback failed"), true, true, false) { runs++ }
        request.dispatch(initial.copy(inputRevision = 5), true, false, true) { runs++ }
        assertEquals(0, runs)
    }

    @Test fun pauseGenerationChangeAndExplicitCancellationRetireThePress() {
        for (reason in listOf("pause", "generation", "cancel")) {
            val request = PluginRefreshRequest()
            var runs = 0
            request.request(initial) {}
            request.dispatch(initial, true, true, false) { runs++ }
            if (reason == "cancel") request.cancel()
            val changed = if (reason == "generation") initial.copy(
                installed = initial.installed!!.copy(directory = File("generation-b"))) else initial
            request.dispatch(changed.copy(inputRevision = 5), reason != "pause", false, true) { runs++ }
            request.dispatch(initial.copy(inputRevision = 6), true, false, true) { runs++ }
            assertEquals(reason, 0, runs)
        }
    }

    @Test fun cleanInputsRunImmediatelyAndInvalidUncommittedDraftsDoNotRun() {
        val request = PluginRefreshRequest()
        var runs = 0
        request.request(initial) {}
        request.dispatch(initial, true, false, true) { runs++ }
        assertEquals(1, runs)
        request.request(initial) {}
        request.dispatch(initial, true, false, false) { runs++ }
        request.dispatch(initial, true, false, true) { runs++ }
        assertEquals(1, runs)
    }

    @Test fun inactiveAccordionPressCannotFlushOrRunAfterReopening() {
        val request = PluginRefreshRequest()
        var runs = 0
        request.request(initial, active = false) { fail("A hidden or background card must not flush") }
        request.dispatch(initial, false, false, true) { runs++ }
        request.dispatch(initial, true, false, true) { runs++ }
        assertEquals(0, runs)

        request.request(initial, active = true) {}
        request.dispatch(initial, true, true, false) { runs++ }
        request.dispatch(initial, false, true, false) { runs++ } // collapse during save
        request.dispatch(initial.copy(inputRevision = 5), true, false, true) { runs++ }
        assertEquals(0, runs)
        request.request(initial.copy(inputRevision = 5), active = true) {}
        request.dispatch(initial.copy(inputRevision = 5), true, false, true) { runs++ }
        assertEquals(1, runs)
    }

    @Test fun descriptionOnlyAccordionRefreshNeedsNoInputEditor() {
        val noInputs = PluginManifest.parse("""{
            "id":"miui-activity-retention","name":"Refresh","version":"0.1.0","description":"Fixture",
            "backend":"root","runtime":"shell","hooks":{"enable":"hook","disable":"hook","run":"hook"},
            "triggers":{"intervalMinutes":15,"packageChanges":true},"ui":{"layout":"accordion"}
        }""")
        val state = PluginDetailState(manifest = noInputs,
            installed = InstalledPlugin(noInputs, File("generation-a"), File("state"), true))
        assertNull(state.inputs)
        assertTrue(state.showsApplicationRefresh)
        val request = PluginRefreshRequest()
        var runs = 0
        request.request(state, active = true) {} // no editor exists to flush
        repeat(2) {
            request.dispatch(state, true, false, state.canRefreshApplications(false)) { runs++ }
        }
        assertEquals(1, runs)
    }

    @Test fun disableWhileAccordionSaveIsPendingRetiresRefresh() {
        val request = PluginRefreshRequest()
        var runs = 0
        request.request(initial, active = true) {}
        request.dispatch(initial, true, true, false) { runs++ }
        val disabled = initial.copy(installed = initial.installed!!.copy(enabled = false), inputRevision = 5)
        request.dispatch(disabled, true, false, disabled.canRefreshApplications(false)) { runs++ }
        request.dispatch(initial.copy(inputRevision = 6), true, false, true) { runs++ }
        assertEquals(0, runs)
    }

    @Test fun unresolvedRefreshCancelsQueuedPressAndPreservesEnabledState() {
        val blocked = initial.copy(refreshIssue = REFRESH_BINDER_CAPACITY)
        assertTrue(blocked.installed!!.enabled)
        assertFalse(blocked.canRefreshApplications(false))
        assertEquals(REFRESH_BINDER_CAPACITY, pluginSettingsFeedback(blocked, false))
        val request = PluginRefreshRequest()
        var dispatched = 0
        request.request(blocked) { fail("Blocked refresh must not flush or dispatch") }
        request.request(initial) {}
        request.dispatch(blocked, true, false, false) { dispatched++ }
        request.dispatch(initial, true, false, true) { dispatched++ }
        assertEquals(0, dispatched)
    }
}
