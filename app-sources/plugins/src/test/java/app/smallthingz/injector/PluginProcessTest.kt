package app.smallthingz.injector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile
import org.json.JSONObject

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
