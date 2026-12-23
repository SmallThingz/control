package app.smallthingz.injector

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.Lifecycle
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import sun.misc.Unsafe

class PluginRuntimeStateTest {
    private fun state(status: String, revision: Long, enabled: Boolean = false, event: String = "enable") =
        PluginRuntimeState("plugin", "installation", enabled,
            PluginReceipt("request", "plugin", event, status, status, revision))

    @Test fun eligibleRestoreRequiresExistingApprovalBeforeDisableDispatch() {
        val selected = state("fail", 4).copy(restoreAvailable = true)
        val manifest = PluginManifest.parse("""{"id":"plugin","name":"Fixture","version":"1","description":"Fixture",
            "backend":"app","runtime":"shell","hooks":{"enable":"apply.sh","disable":"restore.sh"}}""")
        val plugin = InstalledPlugin(manifest, java.io.File("installation"), java.io.File("state"), false)
        val grants = mutableMapOf<String, String>()
        var reads = 0
        var dispatches = 0
        fun restore(current: InstalledPlugin = plugin) =
            selected.withRestoreApproval("installation", 4, current, { id -> reads++; grants[id] }) { dispatches++ }

        val error = assertThrows(IllegalStateException::class.java) { restore() }
        assertTrue(error.message.orEmpty().contains("requires execution approval"))
        assertTrue(grants.isEmpty())
        assertEquals(0, dispatches)
        grants["plugin"] = "another-grant"
        assertThrows(IllegalStateException::class.java) { restore() }
        assertEquals(mapOf("plugin" to "another-grant"), grants)
        grants["plugin"] = plugin.approvalId
        assertThrows(IllegalStateException::class.java) { restore(plugin.copy(directory = java.io.File("successor"))) }
        assertEquals(0, dispatches)
        restore()
        assertEquals(mapOf("plugin" to plugin.approvalId), grants)
        assertEquals(3, reads)
        assertEquals(1, dispatches)
    }

    @Test fun originalListenerAndObserverFollowWaitingThroughRootDispatchAndCompletion() {
        val queue = mutableListOf<() -> Unit>()
        val events = PluginRuntimeEvents { queue.add(it) }
        val receipts = mutableListOf<String>()
        val observed = mutableListOf<PluginRuntimeState>()
        events.request("request") { receipts.add(it.status) }
        events.observe("plugin", listOf(state("running", 1)), observed::add)
        events.emit(state("waiting", 2))
        // Probe completion adds its job callback without replacing the original listener.
        var jobFinished = 0
        events.request("request") { if (it.status !in setOf("running", "waiting")) jobFinished++ }
        events.emit(state("running", 3))
        events.emit(state("success", 4, enabled = true))
        queue.toList().forEach { it() }
        assertEquals(listOf("waiting", "running", "success"), receipts)
        assertEquals(listOf("running", "waiting", "running", "success"), observed.map { it.receipt!!.status })
        assertEquals(1, jobFinished)
        assertTrue(observed.last().enabled)
        assertFalse(observed.last().busy)
        assertFalse(observed.last().waiting)
    }

    @Test fun lifecycleCloseFencesAlreadyQueuedCallbacksAndReopenGetsCurrentState() {
        val queue = mutableListOf<() -> Unit>()
        val events = PluginRuntimeEvents { queue.add(it) }
        val closed = mutableListOf<PluginRuntimeState>()
        val subscription = events.observe("plugin", listOf(state("waiting", 1)), closed::add)
        events.emit(state("running", 2))
        subscription.close()
        val reopened = mutableListOf<PluginRuntimeState>()
        events.observe("plugin", listOf(state("success", 3, enabled = true)), reopened::add)
        queue.forEach { it() }
        assertTrue(closed.isEmpty())
        assertEquals(listOf("success"), reopened.map { it.receipt!!.status })
    }

    @Test fun failedDisableDistinguishesRequestedFromAppliedAndReportsError() {
        val result = state("fail", 2, enabled = true, event = "disable")
        assertTrue(result.enabled)
        assertEquals(false, result.requestedEnabled)
        assertTrue(result.error)
        assertFalse(result.busy)
        assertFalse(result.waiting)
    }

    @Test fun unknownIsAnErrorAndIsNeverConvertedToACompletion() {
        val queue = mutableListOf<() -> Unit>()
        val events = PluginRuntimeEvents { queue.add(it) }
        val receipts = mutableListOf<String>()
        events.request("request") { receipts.add(it.status) }
        events.emit(state("unknown", 2))
        events.emit(state("success", 3))
        queue.forEach { it() }
        assertEquals(listOf("unknown"), receipts)
        assertTrue(state("unknown", 2).error)
    }

    @Test fun cancellationNotifiesOriginalWaitingListenerWhileDisableIsRunning() {
        val events = PluginRuntimeEvents { it() }
        val original = mutableListOf<String>()
        val observed = mutableListOf<String>()
        events.request("request") { original.add(it.status) }
        events.observe(null, emptyList()) { observed.add(it.receipt!!.key) }
        val waiting = state("waiting", 1)
        events.emit(waiting)
        val disable = state("running", 2, event = "disable").copy(receipt =
            PluginReceipt("disable", "plugin", "disable", "running", "Submitted", 2))
        events.emit(disable, waiting.receipt!!.copy(status = "cancelled", revision = 3))
        assertEquals(listOf("waiting", "cancelled"), original)
        assertEquals(listOf("request", "disable"), observed)
    }

    @Test fun appliedStateNotificationsDoNotRepeatMutationCallbacks() {
        val events = PluginRuntimeEvents { it() }
        var callbacks = 0
        val applied = mutableListOf<Boolean>()
        events.request("request") { callbacks++ }
        events.observe(null, emptyList()) { applied.add(it.enabled) }
        events.emit(state("running", 1), request = null)
        events.emit(state("success", 2, enabled = true))
        events.emit(state("success", 2, enabled = false), request = null)
        assertEquals(1, callbacks)
        assertEquals(listOf(false, true, false), applied)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class PluginSessionAdmissionTest {
    @get:Rule val folder = TemporaryFolder()
    private val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").let {
        it.isAccessible = true
        it.get(null) as Unsafe
    }

    @Test fun approvedForegroundRunOnlyEnableReturnsFailedBeforeWorkerAdmission() {
        val manifest = """{"id":"run-session","name":"Session","version":"0.1.0","description":"Fixture",
            "backend":"root","runtime":"shell","hooks":{"run":"hook.sh","disable":"hook.sh"},
            "session":{"protocol":"stdin-lease-v1","hook":"hook.sh"},
            "ui":{"inputs":[{"id":"note","label":"Note","type":"text","default":""}]}}"""
        val archive = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                for ((name, text) in listOf("plugin.json" to manifest, "hook.sh" to "exit 0")) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
                }
            }
        }.toByteArray()
        val store = PluginStore(folder.newFolder())
        val plugin = store.install(archive.inputStream())
        PluginInputs.save(store, plugin, mapOf("note" to "offline edit"))
        var approvalReads = 0
        val approvals = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getString" -> {
                    assertEquals(plugin.manifest.id, args!![0])
                    approvalReads++
                    plugin.approvalId
                }
                else -> error("Unexpected approval operation: ${method.name}")
            }
        } as SharedPreferences
        // Exercise the production admission method without constructing Android services or a DB.
        // Its failure sink is the only substituted runtime operation.
        val app = RuntimeEnvironment.getApplication()
        // Ordinary app-owned requests have no integration receipt; keep the real lookup path.
        assertTrue(app.getSharedPreferences("integration_receipts", Context.MODE_PRIVATE).edit().clear().commit())
        val runtime = unsafe.allocateInstance(PluginRuntime::class.java) as PluginRuntime
        for ((name, value) in listOf("app" to app, "store" to store, "approvals" to approvals)) {
            PluginRuntime::class.java.getDeclaredField(name).apply { isAccessible = true }.set(runtime, value)
        }
        assertTrue(sessionWindowAllowsStart(Lifecycle.State.RESUMED, false, true, true, 0,
            true, true, false))
        val activity = unsafe.allocateInstance(Activity::class.java) as Activity
        val receipt = PluginReceipt("enable", plugin.manifest.id, "enable", "running", "Submitted")
        var failures = 0
        val reject: (String) -> PluginReceipt = { message ->
            failures++
            receipt.copy(status = "fail", message = message)
        }
        val submit = PluginRuntime::class.java.declaredMethods.single { it.name == "submitSession" }
            .apply { isAccessible = true }
        val result = submit.invoke(runtime, plugin, receipt, null, WeakReference(activity), null, null, null, reject) as PluginReceipt
        assertEquals(1, approvalReads)
        assertEquals(1, failures)
        assertEquals("fail", result.status)
        assertTrue(result.message.contains("require a live settings handler"))
        assertFalse(requireNotNull(store.get(plugin.manifest.id)).enabled)
        assertEquals("offline edit", PluginInputs.loadValues(plugin)["note"])
        val sessions = PluginRuntime::class.java.getDeclaredField("sessions").apply { isAccessible = true }.get(null) as Map<*, *>
        assertFalse(sessions.containsKey(plugin.manifest.id))
    }
}

class PluginSessionManifestTest {
    @get:Rule val folder = TemporaryFolder()
    private fun source() = JSONObject("""{"id":"charge-test","name":"Charge test","version":"0.1","description":"Owned charge window","backend":"root","runtime":"shell","hooks":{"enable":"hook.sh","disable":"hook.sh","run":"hook.sh"},"session":{"protocol":"stdin-lease-v1","hook":"monitor.sh"}}""")

    @Test fun declaresOnlyExplicitRootSession() {
        val parsed = PluginManifest.parse(source().toString())
        assertEquals(PluginSessionSpec("stdin-lease-v1", "monitor.sh"), parsed.session)
        assertFalse(parsed.triggers.boot)
        assertNull(parsed.triggers.intervalMinutes)
        assertFalse(parsed.triggers.waitForRoot)
        assertNull(PluginManifest.parse(source().apply { remove("session") }.toString()).session)
    }

    @Test fun acceptsBinaryRootSessionWithDirectMonitorAndRestoreHooks() {
        val manifest = source().put("runtime", "binary")
            .put("hooks", JSONObject().put("enable", "worker").put("disable", "worker"))
            .put("session", JSONObject().put("protocol", "stdin-lease-v1").put("hook", "worker"))
        val parsed = PluginManifest.parse(manifest.toString())
        assertEquals("root", parsed.backend)
        assertEquals("binary", parsed.runtime)
        assertEquals(PluginSessionSpec("stdin-lease-v1", "worker"), parsed.session)
        assertEquals("worker", parsed.hooks.disable)
        for (backend in listOf("app", "shizuku")) {
            assertThrows(IllegalArgumentException::class.java) {
                PluginManifest.parse(manifest.put("backend", backend).toString())
            }
        }
    }

    @Test fun rejectsUnsupportedLifecycleAndBackend() {
        val bad = listOf(
            source().put("backend", "app"), source().put("backend", "shizuku"),
            source().put("runtime", "native"),
            source().put("triggers", JSONObject().put("boot", true)),
            source().put("triggers", JSONObject().put("intervalMinutes", 15)),
            source().put("triggers", JSONObject().put("waitForRoot", true)),
            source().apply { getJSONObject("hooks").remove("disable") },
        )
        bad.forEach { assertThrows(IllegalArgumentException::class.java) { PluginManifest.parse(it.toString()) } }
    }

    @Test fun rejectsMalformedProtocolAndHook() {
        val descriptors = listOf<Any>(true, "monitor.sh", JSONObject(),
            JSONObject().put("protocol", "unknown").put("hook", "monitor.sh"),
            JSONObject().put("protocol", "stdin-lease-v1").put("hook", "../monitor.sh"),
            JSONObject().put("protocol", "stdin-lease-v1").put("hook", "/monitor.sh"),
            JSONObject().put("protocol", "stdin-lease-v1").put("hook", "monitor.sh").put("restart", true))
        descriptors.forEach { assertThrows(IllegalArgumentException::class.java) {
            PluginManifest.parse(source().put("session", it).toString())
        } }
    }

    @Test fun cancellationTargetsOnlyStartedSessionEnable() {
        val manifest = PluginManifest.parse(source().toString())
        val receipt = PluginReceipt("test", manifest.id, "enable", "running", "Submitted", 1)
        val state = PluginDetailState(manifest = manifest, receipt = receipt)
        assertTrue(state.canCancelSessionStart)
        assertFalse(state.copy(manifest = manifest.copy(session = null)).canCancelSessionStart)
        assertFalse(state.copy(loading = "Saving…").canCancelSessionStart)
        assertFalse(state.copy(receipt = receipt.copy(event = "disable")).canCancelSessionStart)
        assertFalse(state.copy(receipt = receipt.copy(status = "unknown")).canCancelSessionStart)
    }

    @Test fun restartFallbackIsExplicitAndRequiresSupervisedStartAndRestore() {
        assertNull(PluginManifest.parse(source().toString()).settings)
        val declared = source().put("settings", JSONObject().put("fallback", "restart-session"))
        assertEquals(PluginSettingsSpec("restart-session"), PluginManifest.parse(declared.toString()).settings)
        for (invalid in listOf(
            JSONObject(declared.toString()).apply { remove("session") },
            JSONObject(declared.toString()).apply { getJSONObject("hooks").remove("enable") },
            JSONObject(declared.toString()).apply { getJSONObject("hooks").remove("disable") },
            source().put("settings", JSONObject().put("fallback", "restart")),
            source().put("settings", JSONObject().put("fallback", "restart-session").put("retryUnknown", true)),
            source().put("settings", JSONObject()),
        )) assertThrows(IllegalArgumentException::class.java) { PluginManifest.parse(invalid.toString()) }
    }

    @Test fun nativeSettingsKeepTheirInternalServiceContract() {
        val native = source().apply {
            remove("session")
            put("runtime", "native"); put("backend", "app")
        }
        assertNull(PluginManifest.parse(native.toString()).also { it.validateSettingsContract() }.settings)
        assertThrows(IllegalArgumentException::class.java) {
            PluginManifest.parse(native.put("settings", JSONObject().put("fallback", "restart-session")).toString())
        }
    }

    @Test fun missingSettingsContractIsRejectedBeforePublicationButLegacyStillLoads() {
        val manifest = source().put("ui", JSONObject("""{"inputs":[
            {"id":"enabled","label":"Option","type":"toggle","default":true}]}"""))
        fun archive(json: JSONObject): ByteArray = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                for ((name, text) in listOf("plugin.json" to json.toString(), "hook.sh" to "exit 0", "monitor.sh" to "exit 0")) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
                }
            }
        }.toByteArray()
        val store = PluginStore(folder.newFolder())
        // Old installed descriptors remain parseable, but a new candidate cannot publish silently.
        assertNull(PluginManifest.parse(manifest.toString()).hooks.configure)
        assertThrows(IllegalArgumentException::class.java) { store.install(archive(manifest).inputStream()) }
        assertTrue(store.list().isEmpty())
        val declared = JSONObject(manifest.toString()).put("settings", JSONObject().put("fallback", "restart-session"))
        val installed = store.install(archive(declared).inputStream())
        assertThrows(IllegalArgumentException::class.java) { store.install(archive(manifest).inputStream(), replace = true) }
        assertEquals(installed.installationId, store.get(installed.manifest.id)?.installationId)

        val oldDescriptor = File(installed.directory, "plugin.json")
        check(oldDescriptor.setWritable(true))
        oldDescriptor.writeText(manifest.toString())
        store.setEnabled(installed.manifest.id, true)
        val legacy = requireNotNull(store.get(installed.manifest.id))
        assertTrue(legacy.enabled)
        assertNull(legacy.manifest.settings)
        assertNull(legacy.manifest.hooks.configure)
    }

    @Test fun runOnlyOfflineEditsRemainValidButEnableRequiresASettingsHandler() {
        val raw = """{"id":"run-only","name":"Run","version":"0.1.0","description":"Fixture",
            "backend":"app","runtime":"shell","hooks":{"run":"run.sh"},
            "ui":{"inputs":[{"id":"note","label":"Note","type":"text","default":""}]}}"""
        val manifest = PluginManifest.parse(raw)
        manifest.validateSettingsContract()
        assertThrows(IllegalArgumentException::class.java) { manifest.validateSettingsContract(enabling = true) }
        val withHandler = manifest.copy(hooks = manifest.hooks.copy(configure = "configure.sh"))
        withHandler.validateSettingsContract(enabling = true)
    }

    @Test fun supervisedRunOnlyAlsoRequiresSettingsContractForEnable() {
        val raw = source().apply {
            getJSONObject("hooks").remove("enable")
            put("ui", JSONObject("""{"inputs":[{"id":"option","label":"Option","type":"toggle","default":true}]}"""))
        }
        val manifest = PluginManifest.parse(raw.toString())
        assertNotNull(manifest.session)
        manifest.validateSettingsContract()
        assertThrows(IllegalArgumentException::class.java) { manifest.validateSettingsContract(enabling = true) }
        manifest.copy(hooks = manifest.hooks.copy(configure = manifest.session!!.hook))
            .validateSettingsContract(enabling = true)
    }
}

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
