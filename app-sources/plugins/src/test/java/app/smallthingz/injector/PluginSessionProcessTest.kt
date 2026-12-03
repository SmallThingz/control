package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

class PluginSessionProcessTest {
    @get:Rule val folder = TemporaryFolder()
    private fun host(script: String, base: File) = script
        .replace("/data/local/tmp", base.path).replace("base=/data/local;", "base=" + base.path + ";")
        .replace("home=/data/local/", "home=" + base.path + "/").replace("/system/bin/sh", "/bin/sh")
        .replace("[ \"\u0024(id -u)\" = 0 ] || exit 126", ":")
        .replace("[ \"\u0024uid\" = 0 ] || exit 126", ":")

    @Test fun stagingCannotRunHookAndLiveProcessReceivesActualPipe() {
        val source = folder.newFolder("plugin")
        val hook = File(source, "hook.sh")
        hook.writeText("""
            [ "§LC_ALL/§INJECTOR_SESSION_PROTOCOL/§INJECTOR_SESSION_LEASE_SECONDS/§INJECTOR_EVENT" = C/stdin-lease-v1/15/monitor ] || exit 8
            IFS=' ' read -r command nonce seq
            [ "§command" = HEARTBEAT ] && [ "§nonce" = "§INJECTOR_SESSION_ID" ] && [ "§seq" = 1 ] || exit 9
            printf 'READY %s\nACK %s 1\n' "§nonce" "§nonce"
            while IFS=' ' read -r command nonce seq; do
                [ "§command" != STOP ] || break
                printf 'ACK %s %s\n' "§nonce" "§seq"
            done
            printf 'RESTORED %s\n' "§INJECTOR_SESSION_ID"
        """.trimIndent().replace('§', '$'))
        val archive = folder.newFile("plugin.zip")
        PluginProcess.archive(source, archive)
        val install = UUID.randomUUID().toString()
        val state = UUID.randomUUID().toString()
        val nonce = UUID.randomUUID().toString()
        val base = folder.newFolder("backend")
        val stage = host(PluginProcess.stageOnlyScript(install, state, false), base)
        assertFalse(stage.contains("INJECTOR_EVENT"))
        val result = PluginProcess.finish(ProcessBuilder("/bin/sh", "-c", stage).redirectInput(archive))
        assertEquals(result.text, 0, result.code)
        assertTrue(File(base, "injector-$state/$install/hook.sh").isFile)
        val live = PluginProcess.sessionScript(install, state, "hook.sh", nonce)
        assertFalse(live.contains("cat >"))
        assertFalse(live.contains("/dev/null"))
        val process = ProcessBuilder("/bin/sh", "-c", host(live, base)).redirectErrorStream(true).start()
        val session = PluginSessionSupervisor(process, nonce)
        session.ready.get(3, TimeUnit.SECONDS)
        assertTrue(session.stop().get(3, TimeUnit.SECONDS).restored)
    }

    @Test fun binarySessionPreservesThePipeAndRestoreClosesIt() {
        val source = folder.newFolder("binary")
        File("/bin/cat").copyTo(File(source, "worker"))
        val archive = folder.newFile("binary.zip")
        PluginProcess.archive(source, archive)
        val install = UUID.randomUUID().toString()
        val state = UUID.randomUUID().toString()
        val nonce = UUID.randomUUID().toString()
        val base = folder.newFolder("binary-backend")
        val stage = host(PluginProcess.stageOnlyScript(install, state, false), base)
        assertEquals(0, PluginProcess.finish(ProcessBuilder("/bin/sh", "-c", stage).redirectInput(archive)).code)
        val live = PluginProcess.sessionScript(install, state, "worker", nonce, runtime = "binary")
        assertTrue(live.contains("exec './worker'"))
        assertFalse(live.contains("exec /system/bin/sh"))
        val worker = ProcessBuilder("/bin/sh", "-c", host(live, base)).start()
        try {
            worker.outputStream.use { it.write("pipe checkpoint\n".toByteArray()) }
            assertTrue(worker.waitFor(3, TimeUnit.SECONDS))
            assertEquals(0, worker.exitValue())
            assertEquals("pipe checkpoint\n", worker.inputStream.bufferedReader().readText())
        } finally {
            worker.destroyForcibly()
        }
        val restore = PluginProcess.restoreSessionScript(install, state, "worker", nonce, "{}", runtime = "binary")
        assertTrue(restore.contains("exec './worker'"))
        val result = PluginProcess.finish(ProcessBuilder("/bin/sh", "-c", host(restore, base)).redirectInput(archive))
        assertEquals(0, result.code)
        assertEquals("", result.text)
    }

    @Test fun explicitRestoreIsFiniteDevNullWithScopedMarkerAndDiagnostics() {
        val source = folder.newFolder("restore")
        File(source, "restore.sh").writeText("""
            [ "§INJECTOR_EVENT/§LC_ALL/§INJECTOR_SESSION_LEASE_SECONDS" = disable/C/15 ] || exit 5
            if read unexpected; then exit 6; fi
            printf 'verified restoration diagnostic\n' >&2
            printf 'RESTORED %s\n' "§INJECTOR_SESSION_ID"
        """.trimIndent().replace('§', '$'))
        val zip = folder.newFile("restore.zip")
        PluginProcess.archive(source, zip)
        val nonce = UUID.randomUUID().toString()
        val script = PluginProcess.restoreSessionScript(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
            "restore.sh", nonce, "{}")
        val output = PluginProcess.finish(ProcessBuilder("/bin/sh", "-c", host(script, folder.newFolder("state"))).redirectInput(zip))
        assertEquals(output.text, 0, output.code)
        assertEquals(1, output.text.lineSequence().count { it == "RESTORED $nonce" })
        assertTrue(output.text.contains("verified restoration diagnostic"))
    }

    @Test fun inspectionUsesStagedHookAndRequiresOneExactTypedReply() {
        val nonce = UUID.randomUUID().toString()
        val script = PluginProcess.sessionScript(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
            "worker", nonce, runtime = "binary", inspect = true)
        assertTrue(script.contains("INJECTOR_EVENT=inspect"))
        for (mutation in listOf("chmod", "mkdir", "unzip", "INJECTOR_EVENT=disable"))
            assertFalse(script.contains(mutation))
        fun read(line: String, code: Int = 0) = SessionInspection.read(PluginOutput(code, line.toByteArray()), nonce)
        for (state in SessionInspection.entries)
            assertEquals(state, read("INSPECTED $nonce ${state.name}\n"))
        for (bad in listOf("RESTORED $nonce\n", "INSPECTED wrong RESTORED\n",
                "INSPECTED $nonce RESTORED\nextra\n", "INSPECTED $nonce ACTIVE"))
            assertEquals(SessionInspection.UNREADABLE, read(bad))
        assertEquals(SessionInspection.UNREADABLE, read("INSPECTED $nonce RESTORED\n", 1))
    }

    @Test fun onlyVerifiedRestorationCanRetireAStaleOwner() {
        var restorations = 0
        val retire = { restorations++; Unit }
        assertThrows(SessionStillActive::class.java) { SessionInspection.ACTIVE.reconcile(false, retire) }
        for (state in listOf(SessionInspection.EXTERNALLY_CHANGED, SessionInspection.UNREADABLE))
            assertThrows(PluginUnknown::class.java) { state.reconcile(false, retire) }
        assertTrue(SessionInspection.ACTIVE.reconcile(true, retire))
        assertThrows(IllegalStateException::class.java) { SessionInspection.RESTORED.reconcile(true, retire) }
        assertEquals(0, restorations)
        assertFalse(SessionInspection.RESTORED.reconcile(false, retire))
        assertEquals(1, restorations)
    }

    @Test fun inspectedOwnerSurvivesDeathBeforePublicationAndSuccessorSurvivesAfterIt() {
        val prior = owner("old", "generation")
        val successor = owner("new", "generation")
        val prefs = OwnerPreferences(prior)

        assertThrows(SimulatedProcessDeath::class.java) {
            PluginRuntime.SessionOwnerRecord.publish(prefs.memory, "old", "generation", successor) {
                assertEquals(prior, prefs.disk)
                throw SimulatedProcessDeath()
            }
        }
        assertEquals(prior, prefs.disk)

        assertThrows(SimulatedProcessDeath::class.java) {
            PluginRuntime.SessionOwnerRecord.publish(prefs.memory, "old", "generation", successor) {
                prefs.commit(it)
                throw SimulatedProcessDeath()
            }
        }
        assertEquals(listOf(successor), prefs.writes)
        assertEquals(successor, prefs.disk)
    }

    @Test fun configureAndDisableKeepInspectionProofThroughTerminalReceiptCommit() {
        for (event in listOf("configure", "disable")) {
            val prefs = OwnerPreferences(owner("old", "generation"))
            val receipt = PluginReceipt("key", "battery", event, "running", "submitted")
            var durableReceipt = receipt
            val retire = { nonce: String ->
                assertEquals("success", durableReceipt.status)
                PluginRuntime.SessionOwnerRecord.clear(prefs.memory, nonce, "generation", prefs::commit)
            }
            assertThrows(SimulatedProcessDeath::class.java) {
                PluginRuntime.SessionOwnerRecord.finish("old", { throw SimulatedProcessDeath() }, retire)
            }
            assertEquals(owner("old", "generation"), prefs.disk)
            PluginRuntime.SessionOwnerRecord.finish("old", { receipt.copy(status = "unknown") }, retire)
            assertEquals(owner("old", "generation"), prefs.disk)
            PluginRuntime.SessionOwnerRecord.finish("old", {
                assertEquals(owner("old", "generation"), prefs.disk)
                receipt.copy(status = "success").also { durableReceipt = it }
            }, retire)
            assertNull(prefs.disk)
        }
    }

    @Test fun failedPublicationRestoresExactPriorRecordForNormalStartupCleanup() {
        val prior = owner("old", "generation")
        val successor = owner("new", "generation")
        val prefs = OwnerPreferences(prior)
        prefs.failNext = true

        assertThrows(IllegalStateException::class.java) {
            PluginRuntime.SessionOwnerRecord.publish(prefs.memory, "old", "generation", successor, prefs::commit)
        }
        assertEquals(listOf(successor, prior), prefs.writes)
        assertEquals(prior, prefs.memory)
        assertEquals(prior, prefs.disk)

        PluginRuntime.SessionOwnerRecord.clear(prefs.memory, "old", "generation", prefs::commit)
        assertNull(prefs.disk)
    }

    @Test fun restoredOwnerPublishesFinalAvailabilityAfterDurableReceipt() {
        val prefs = OwnerPreferences(owner("old", "generation"))
        val queue = mutableListOf<() -> Unit>()
        val events = PluginRuntimeEvents { queue.add(it) }
        val observed = mutableListOf<PluginRuntimeState>()
        val receipt = PluginReceipt("restore", "battery", "disable", "success", "restored", 2)
        var durable = false
        fun state() = PluginRuntimeState("battery", "generation", false, receipt,
            restoreAvailable = prefs.memory != null)
        events.observe("battery", emptyList(), observed::add)

        PluginRuntime.SessionOwnerRecord.finish("old", {
            assertNotNull(prefs.disk)
            durable = true
            events.emit(state())
            receipt
        }, retire = { nonce ->
            assertTrue(durable)
            PluginRuntime.SessionOwnerRecord.clear(prefs.memory, nonce, "generation", prefs::commit)
        }, publishState = { events.emit(state(), request = null) })

        queue.forEach { it() }
        assertNull(prefs.disk)
        assertEquals(listOf(true, false), observed.map { it.restoreAvailable })
        assertEquals(state(), observed.last())
    }

    @Test fun unconfirmedRestorationDoesNotPublishRetirement() {
        val receipt = PluginReceipt("restore", "battery", "disable", "unknown", "unconfirmed", 2)
        PluginRuntime.SessionOwnerRecord.finish("old", { receipt },
            retire = { fail("Unknown restoration must retain ownership") },
            publishState = { fail("Unknown restoration has no retirement to publish") })
    }

    @Test fun staleStartupCannotPublishOverOrClearAnOwnerWithDifferentIdentity() {
        for (other in listOf(owner("new", "generation"), owner("old", "other-generation"))) {
            val prefs = OwnerPreferences(other)
            assertThrows(IllegalStateException::class.java) {
                PluginRuntime.SessionOwnerRecord.publish(prefs.memory, "old", "generation",
                    owner("successor", "generation"), prefs::commit)
            }
            PluginRuntime.SessionOwnerRecord.clear(prefs.memory, "old", "generation", prefs::commit)
            assertTrue(prefs.writes.isEmpty())
            assertEquals(other, prefs.disk)
        }
    }

    @Test fun failedCleanupKeepsTheProvenHandleAvailableForReinspection() {
        val prior = owner("old", "generation")
        val prefs = OwnerPreferences(prior)
        prefs.failNext = true

        assertThrows(IllegalStateException::class.java) {
            PluginRuntime.SessionOwnerRecord.clear(prefs.memory, "old", "generation", prefs::commit)
        }
        assertEquals(listOf(null, prior), prefs.writes)
        assertEquals(prior, prefs.memory)
        assertEquals(prior, prefs.disk)
    }

    private fun owner(nonce: String, generation: String) =
        """{"nonce":"$nonce","generation":"$generation","request":"original-request"}"""

    private class SimulatedProcessDeath : Error()

    private class OwnerPreferences(initial: String) {
        var disk: String? = initial
            private set
        var memory: String? = initial
            private set
        var failNext = false
        val writes = mutableListOf<String?>()

        fun commit(value: String?): Boolean {
            writes.add(value)
            memory = value
            if (failNext) {
                failNext = false
                return false
            }
            disk = value
            return true
        }
    }
}
