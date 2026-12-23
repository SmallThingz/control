package app.smallthingz.injector

import android.app.ApplicationExitInfo
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginDetailInstallationTest {
    private val manifest = PluginManifest.parse("""{
        "id":"selection","name":"Selection","version":"0.1.0","description":"Fixture",
        "backend":"app","runtime":"shell","hooks":{"enable":"hook","disable":"hook"}
    }""")
    private val plugin = InstalledPlugin(manifest, File("installation-a"), File("state"), false)
    private val unknown = PluginReceipt("unfinished", manifest.id, "configure", "unknown", "Unconfirmed", 7)
    private val selected = PluginDetailState(manifest = manifest, installed = plugin, inputs = mapOf("value" to "old"),
        receipt = unknown, error = true, restoreAvailable = true)

    @Test fun successorRetiresControlsWithoutAdoptingItOrDiscardingUnknownReceipt() {
        val retired = detailInstallationObservation(selected, manifest.id, "installation-b")
        assertTrue(retired.removed)
        assertNull(retired.installed)
        assertNull(retired.inputs)
        assertFalse(retired.restoreAvailable)
        assertSame(unknown, retired.receipt)
        assertTrue(retired.error)
        assertSame(retired, detailInstallationObservation(retired, manifest.id, plugin.installationId))
    }

    @Test fun removalOnResumeRetiresTheSelectionAndPendingToggleIntent() {
        val retired = detailInstallationObservation(selected.copy(loading = "Enabling…", loadingEnabled = true),
            manifest.id, null)
        assertTrue(retired.removed)
        assertNull(retired.loading)
        assertNull(retired.requestedEnabled)
        assertNull(retired.installed)
    }

    @Test fun sameInstallationAndUnrelatedPluginEventsRetainDraftOwner() {
        assertSame(selected, detailInstallationObservation(selected, manifest.id, plugin.installationId))
        assertSame(selected, detailInstallationObservation(selected, "other-plugin", "installation-b"))
        val unopened = PluginDetailState()
        assertSame(unopened, detailInstallationObservation(unopened, manifest.id, null))
    }

    @Test fun ownReplacementWaitsForAdoptionThenChecksIdentityWithoutReplayingIt() {
        val replacing = selected.copy(replacing = true, loading = "Replacing…")
        assertSame(replacing, detailInstallationObservation(replacing, manifest.id, "installation-b"))
        val successor = plugin.copy(directory = File("installation-b"))
        val adopted = selected.copy(installed = successor)
        assertSame(adopted, detailInstallationObservation(adopted, manifest.id, successor.installationId))
        // A failed publication leaving the old UI must still retire when B is actually active.
        assertTrue(detailInstallationObservation(selected, manifest.id, successor.installationId).removed)
    }
}

class PluginForegroundRecoveryTest {
    private val desired = DesiredSession("gen", "owner", "enable", 7, 0, 100, "previous")
    private val enable = PluginReceipt("enable", "plugin", "enable", "success", "", 1)
    private val lost = PluginReceipt("@session/owner/lost/plugin", "plugin", "disable", "unknown", "", 2)
    private val restore = PluginReceipt(desired.restoreKey, "plugin", "disable", "running", "", 3)
    private val start = PluginReceipt(desired.startKey, "plugin", "enable", "running", "", 4)

    private fun needed(intents: List<DesiredSession>, exits: List<RecoveryExit> = emptyList(), sdk: Int = 36) =
        recoveryHostNeeded(intents, "current", 7, 200, sdk, exits)

    @Test fun nativeRunOnlyPluginEnableDoesNotInventAnAcquisition() {
        val manifest = PluginManifest.parse("""{"id":"native-run","name":"Native run","version":"1",
            "description":"Explicit run only","backend":"app","runtime":"native",
            "hooks":{"run":"acquire.json","disable":"release.json"}}""")
        assertNull(nativeAcquisitionHook(manifest.hooks, "enable"))
        assertNull(nativeAcquisitionHook(manifest.hooks, "disable"))
        assertEquals("acquire.json", nativeAcquisitionHook(manifest.hooks, "run"))
        assertEquals("enable.json", nativeAcquisitionHook(manifest.hooks.copy(enable = "enable.json"), "enable"))
    }

    @Test fun confirmedRunRecoveryKeepsItsEventAndItsOnceOnlyReceiptFence() {
        val run = enable.copy(event = "run")
        val recoveryRun = start.copy(event = "run")
        assertEquals("run", desired.nativeStartEvent(listOf(run)))
        assertEquals(RecoveryStep.START, dispatch(recoveryRun, listOf(run, recoveryRun)))
        assertEquals(RecoveryStep.STOP, dispatch(start, listOf(run, start)))
        assertEquals(RecoveryStep.STOP, dispatch(recoveryRun, listOf(enable, recoveryRun)))
        assertEquals(RecoveryStep.STOP, dispatch(recoveryRun, listOf(run.copy(status = "unknown"), recoveryRun)))
        assertEquals(RecoveryStep.STOP, dispatch(recoveryRun, listOf(recoveryRun)))
        assertEquals(RecoveryStep.STOP, dispatch(recoveryRun, listOf(run, recoveryRun), saved = null))
        assertEquals(RecoveryStep.STOP, dispatch(recoveryRun, listOf(run, recoveryRun), generation = "other"))
        assertEquals(RecoveryStep.STOP, dispatch(recoveryRun, listOf(run, recoveryRun), approved = false))
        val completed = recoveryRun.copy(status = "success")
        assertEquals(RecoveryStep.STOP, desired.step("gen", true, 7, 200, listOf(run, completed), false, null))
        // The next process may recover the successor only from its own confirmed Run receipt.
        val successor = desired.copy(owner = "next", request = completed.key)
        assertEquals("run", successor.nativeStartEvent(listOf(run, completed)))
        assertEquals(RecoveryStep.START, successor.step("gen", true, 7, 200, listOf(run, completed), false, null))
        assertEquals("success", run.status)
    }

    @Test fun runRecoveryDeferralDoesNotAuthorizeAnEnableOrAnUnconfirmedRetry() {
        val run = enable.copy(event = "run")
        val deferred = start.copy(event = "run", status = "cancelled")
        val retry = start.copy(key = desired.nativeStartKey(listOf(run, deferred)), event = "run", revision = 5)
        assertEquals(RecoveryStep.START, dispatch(retry, listOf(run, deferred, retry)))
        for (state in listOf("success", "unknown", "fail", "running")) {
            assertEquals(RecoveryStep.STOP, dispatch(retry, listOf(run, deferred.copy(status = state), retry)))
        }
        assertEquals(RecoveryStep.STOP, dispatch(retry.copy(event = "enable"), listOf(run, deferred, retry.copy(event = "enable"))))
    }

    @Test fun zeroEnabledOrExplicitlyStoppedOwnersNeverNeedAKeepalive() {
        // Periodic-only enabled plugins contribute no DesiredSession: persisted jobs own their work.
        assertFalse(needed(emptyList()))
        assertTrue(needed(listOf(desired)))
        // Removing exactly the stopped owner's intent immediately eliminates bootstrap authority.
        val intents = mutableListOf(desired)
        intents.removeAll { it.owner == desired.owner }
        assertFalse(needed(intents))
        assertFalse(needed(listOf(desired.copy(process = "current"))))
        assertFalse(needed(listOf(desired.copy(boot = 6))))
        assertFalse(needed(listOf(desired.copy(deadline = 200))))
        assertFalse(needed(listOf(desired.copy(deferred = true))))
    }

    @Test fun packageUpdateAndStickyProcessLossCanRecoverButForceStopCannot() {
        for (reason in listOf(ApplicationExitInfo.REASON_PACKAGE_UPDATED, ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_CRASH)) {
            assertTrue(needed(listOf(desired), listOf(RecoveryExit(reason, 101))))
        }
        for (reason in listOf(ApplicationExitInfo.REASON_USER_STOPPED, ApplicationExitInfo.REASON_USER_REQUESTED)) {
            assertFalse(needed(listOf(desired), listOf(RecoveryExit(reason, 101))))
        }
        // Before API 34 USER_REQUESTED also describes updates. Preserve the conservative fence.
        assertFalse(needed(listOf(desired), listOf(RecoveryExit(ApplicationExitInfo.REASON_USER_REQUESTED, 101)), 33))
    }

    @Test fun anotherServiceInTheSameProcessCannotBootstrapOrConsumeNativeRecoveryIntent() {
        val saved = desired.copy(process = "current", deadline = 5_000, nativeDuration = "1800",
            screenOffBehavior = "pause")
        val before = saved.copy()
        // Coordinator.begin filters eligibleSessions through this gate before creating a
        // runtime/recovery request, so no failed acquire or later-history veto is manufactured.
        assertFalse(needed(listOf(saved)))
        assertEquals(before, saved)
        // Actual process loss leaves the existing ordinary same-boot recovery policy intact.
        assertTrue(recoveryHostNeeded(listOf(saved), "next-process", 7, 200, 36, emptyList()))
        assertEquals(RecoveryStep.START, saved.step("gen", true, 7, 200, listOf(enable), false, null))
    }

    private fun dispatch(operation: PluginReceipt, history: List<PluginReceipt>, root: Boolean = false,
                         owner: String? = null, saved: DesiredSession? = desired, active: Boolean = true,
                         generation: String = "gen", approved: Boolean = true): RecoveryStep =
        recoveryDispatchStep(desired, saved, active, generation, approved, 7, 200, history, root, owner, operation)

    @Test fun nativeStartupRechecksExactDurableIntentApprovalAndRequest() {
        val history = listOf(enable, start)
        assertEquals(RecoveryStep.START, dispatch(start, history))
        assertEquals(RecoveryStep.STOP, dispatch(start, history, saved = null))
        assertEquals(RecoveryStep.STOP, dispatch(start, history, saved = desired.copy(owner = "successor")))
        assertEquals(RecoveryStep.STOP, dispatch(start, history, saved = desired.copy(request = "different")))
        assertEquals(RecoveryStep.STOP, dispatch(start, history, active = false))
        assertEquals(RecoveryStep.STOP, dispatch(start, history, generation = "replacement"))
        assertEquals(RecoveryStep.STOP, dispatch(start, history, approved = false))
        assertEquals(RecoveryStep.STOP, dispatch(start, listOf(start)))
        assertEquals(RecoveryStep.STOP, dispatch(start, listOf(enable.copy(status = "unknown"), start)))
        val arbitrary = start.copy(key = "new-user-request")
        assertEquals(RecoveryStep.STOP, dispatch(arbitrary, listOf(enable, arbitrary)))
        val stop = start.copy(key = "explicit-stop", event = "disable", status = "success", revision = 5)
        assertEquals(RecoveryStep.STOP, dispatch(start, history + stop))
    }

    @Test fun rootUpdateRestoresOnceThenStartsOnlyItsOneSuccessor() {
        val history = mutableListOf(enable, lost, restore)
        val originals = history.take(2)
        assertEquals(RecoveryStep.RESTORE, dispatch(restore, history, root = true, owner = desired.owner))
        // Success alone is insufficient until the journal is retired.
        history[2] = restore.copy(status = "success")
        history += start
        assertEquals(RecoveryStep.STOP, dispatch(start, history, root = true, owner = desired.owner))
        assertEquals(RecoveryStep.START, dispatch(start, history, root = true))
        history[3] = start.copy(status = "success")
        assertEquals(RecoveryStep.STOP, dispatch(history[3], history, root = true))
        assertEquals(RecoveryStep.STOP, desired.step("gen", true, 7, 200, history, true, null, true))
        assertEquals(originals, history.take(2))
    }

    @Test fun interruptedOrRivalRecoveryCannotBeExcludedFromAdmission() {
        for (status in listOf("running", "waiting", "unknown", "fail", "cancelled")) {
            val history = listOf(enable, lost, restore.copy(status = status), start)
            assertEquals(RecoveryStep.STOP, dispatch(start, history, root = true))
        }
        val rival = start.copy(key = "@recovery/other/start", revision = 5)
        assertEquals(RecoveryStep.STOP, dispatch(start, listOf(enable, start, rival)))
        assertEquals(RecoveryStep.STOP, dispatch(start, listOf(enable)))
    }

    @Test fun journalProvenanceDoesNotRelaxTheReservedReceiptOrUserStopFence() {
        val confirmed = enable.copy(generation = "gen")
        val reserved = start.copy(generation = "gen")
        val history = listOf(confirmed, reserved.copy())
        assertEquals(RecoveryStep.START, dispatch(reserved, history))
        // The former null-generation reservation must still fail: the caller must reserve
        // the same generation as the journal, rather than ignoring provenance here.
        for (changed in listOf(reserved.copy(generation = null), reserved.copy(generation = "other"),
            reserved.copy(revision = reserved.revision + 1), reserved.copy(status = "success"),
            reserved.copy(id = "other"), reserved.copy(message = "different"))) {
            assertEquals(RecoveryStep.STOP, dispatch(changed, history))
        }
        assertEquals(RecoveryStep.STOP, dispatch(reserved, history, generation = "replacement"))
        assertEquals(RecoveryStep.STOP, dispatch(reserved, history, approved = false))
        assertEquals(RecoveryStep.STOP, dispatch(reserved, history, saved = null))
        assertEquals(RecoveryStep.STOP, dispatch(reserved, history, active = false))
        val stopped = reserved.copy(key = "user-disable", event = "disable", status = "success", revision = 5)
        val rival = reserved.copy(key = "@recovery/other/start", revision = 5)
        assertEquals(RecoveryStep.STOP, dispatch(reserved, history + stopped))
        assertEquals(RecoveryStep.STOP, dispatch(reserved, history + rival))
        val restoring = restore.copy(generation = "gen")
        assertEquals(RecoveryStep.RESTORE, dispatch(restoring, listOf(confirmed, restoring.copy()),
            root = true, owner = desired.owner))
        assertEquals(RecoveryStep.STOP, dispatch(restoring.copy(generation = null), listOf(confirmed, restoring),
            root = true, owner = desired.owner))
    }

    @Test fun legacyBatteryReceiptRequiresIndependentExactOwnerOrRestorationProof() {
        fun matches(receiptGeneration: String?, journalGeneration: String? = null, owner: String? = null,
                    restored: String? = null, root: Boolean = true) = recoveryRequestGenerationMatches(
            receiptGeneration, desired, root, journalGeneration, owner, restored)
        assertTrue(matches("gen"))
        assertFalse(matches("old", "gen", "owner", "gen"))
        assertFalse(matches(null))
        assertTrue(matches(null, "gen", "owner"))
        assertFalse(matches(null, "gen", "other"))
        assertFalse(matches(null, "old", "owner"))
        assertTrue(matches(null, restored = "gen"))
        assertFalse(matches(null, restored = "old"))
        assertFalse(matches(null, "gen", "owner", root = false))
    }
}

class PluginInstallationContractTest {
    @get:Rule val temp = TemporaryFolder()

    private fun archive(default: String = ""): ByteArray {
        val manifest = JSONObject("""{"id":"contract","name":"Contract","version":"0.1.0","description":"Fixture",
            "backend":"app","runtime":"shell","hooks":{"run":"run.sh"},
            "ui":{"inputs":[{"id":"note","label":"Note","type":"text","default":""}]}}""")
        manifest.getJSONObject("ui").getJSONArray("inputs").getJSONObject(0).put("default", default)
        assertTrue(manifest.toString().toByteArray().size < 65536)
        return ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                for ((name, content) in listOf("plugin.json" to manifest.toString(), "run.sh" to "exit 0")) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(content.toByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray()
    }

    @Test fun rejectsOversizedDefaultsBeforePublishingOrReplacing() {
        val store = PluginStore(temp.newFolder())
        assertThrows(IllegalArgumentException::class.java) { store.install(archive("x".repeat(40000)).inputStream()) }
        assertTrue(store.list().isEmpty())
        val old = store.install(archive().inputStream())
        for (default in listOf("x".repeat(40000), "\u00e9".repeat(16379))) {
            assertTrue(JSONObject().put("note", default).toString().toByteArray().size > 32768)
            assertThrows(IllegalArgumentException::class.java) {
                store.install(archive(default).inputStream(), replace = true)
            }
            assertEquals(old, store.get("contract"))
            assertEquals("", PluginInputs.load(old).getString("note"))
        }
    }

    @Test fun acceptsExactlyFittingUtf8Defaults() {
        val value = "\u00e9".repeat(16378) + "x"
        assertEquals(32768, JSONObject().put("note", value).toString().toByteArray().size)
        val store = PluginStore(temp.newFolder())
        val plugin = store.install(archive(value).inputStream())
        assertEquals(value, PluginInputs.load(plugin).getString("note"))
        assertEquals(value, PluginInputs.reset(store, plugin)["note"])
    }

    @Test fun olderOversizedDefaultsDoNotHideInstalledPlugins() {
        val store = PluginStore(temp.newFolder())
        val installed = store.install(archive().inputStream())
        val manifest = File(installed.directory, "plugin.json")
        val old = JSONObject(manifest.readText())
        old.getJSONObject("ui").getJSONArray("inputs").getJSONObject(0).put("default", "x".repeat(40000))
        check(manifest.setWritable(true))
        manifest.writeText(old.toString())
        assertEquals(listOf("contract"), store.list().map { it.manifest.id })
        assertThrows(IllegalArgumentException::class.java) { PluginInputs.load(store.get("contract")!!) }
    }

    private fun readInputs(plugin: InstalledPlugin, projection: String? = null): JSONObject {
        val args = JSONObject().put("plugin_id", "contract")
        if (projection != null) args.put("projection", projection)
        val request = JSONObject("""{"jsonrpc":"2.0","id":"read","method":"tools/call","params":{
            "name":"get_plugin_inputs","arguments":{},
            "_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28",
            "io.modelcontextprotocol/clientCapabilities":{}}}}""")
        request.getJSONObject("params").put("arguments", args)
        val response = handleStatusRpc(request.toString(), false) { tool, submitted ->
            assertEquals(PluginTool.GET_INPUTS, tool)
            plugin.publicInputs(submitted.optString("projection", "all"))
        }
        assertTrue(response.toByteArray().size <= 65536)
        return JSONObject(response)
    }

    @Test fun largeSchemaAndValuesCanBeReadSeparatelyWithoutLoss() {
        val value = "\u00e9".repeat(16378) + "x"
        val store = PluginStore(temp.newFolder())
        val plugin = store.install(archive(value).inputStream())
        assertTrue(readInputs(plugin).getJSONObject("error").getString("message").contains("projection"))
        val schema = readInputs(plugin, "schema").getJSONObject("result").getJSONObject("structuredContent")
        val values = readInputs(plugin, "values").getJSONObject("result").getJSONObject("structuredContent")
        assertFalse(schema.has("values"))
        assertFalse(values.has("schema"))
        assertEquals(value, schema.getJSONObject("schema").getJSONArray("inputs").getJSONObject(0).getString("default"))
        assertEquals(value, values.getJSONObject("values").getString("note"))
    }

    @Test fun escapedValuesAreNeitherTruncatedNorDroppedFromCompactReplies() {
        val store = PluginStore(temp.newFolder())
        val plugin = store.install(archive().inputStream())
        val value = "\u0001".repeat(5000)
        PluginInputs.save(store, plugin, mapOf("note" to value))
        val result = readInputs(plugin).getJSONObject("result")
        assertEquals(value, result.getJSONObject("structuredContent").getJSONObject("values").getString("note"))
    }

    @Test fun savedInputsRemainReadableThroughTheRpcEnvelope() {
        val store = PluginStore(temp.newFolder())
        val plugin = store.install(archive().inputStream())
        val value = "x".repeat(32750)
        PluginInputs.save(store, plugin, mapOf("note" to value))
        assertEquals(32761, File(plugin.stateDirectory, ".injector-inputs.json").length())
        val request = """{"jsonrpc":"2.0","id":"read","method":"tools/call","params":{
            "name":"get_plugin_inputs","arguments":{"plugin_id":"contract"},
            "_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28",
            "io.modelcontextprotocol/clientCapabilities":{}}}}"""
        val response = handleStatusRpc(request, false) { tool, _ ->
            assertEquals(PluginTool.GET_INPUTS, tool)
            plugin.publicInputs()
        }
        assertTrue(response.toByteArray().size <= 65536)
        val reply = JSONObject(response)
        assertFalse(reply.toString().take(200), reply.has("error"))
        val result = reply.getJSONObject("result")
        assertEquals(value, result.getJSONObject("structuredContent").getJSONObject("values").getString("note"))
        assertTrue(result.getJSONArray("content").getJSONObject(0).getString("text").isNotBlank())
    }

    @Test fun knownRejectionsReturnFailedAndKeepInstalledInventory() {
        val store = PluginStore(temp.newFolder())
        val zip = temp.newFile()
        fun install() = installControlPackage(store, zip, "install",
            authorize = { publish -> ControlAccess.dispatchManagement({ ControlAccess.Scope.MANAGE }, publish) },
            unknown = { fail("Rejection was misclassified as unknown"); JSONObject() })
        zip.writeBytes(byteArrayOf(97)) // Valid base64 YQ==, invalid ZIP.
        assertEquals("failed", install().getString("status"))
        assertTrue(store.list().isEmpty())
        zip.writeBytes(archive())
        assertEquals("succeeded", install().getString("status"))
        val original = store.get("contract")
        assertEquals("failed", install().getString("status"))
        assertEquals(original, store.get("contract"))
    }

    @Test fun stagingFailuresBeforePublicationAreKnownFailures() {
        val root = temp.newFolder()
        val store = PluginStore(root)
        val zip = temp.newFile().apply { writeBytes(archive()) }
        fun install(file: File) = installControlPackage(store, file, "install",
            authorize = { fail("Publication should not be reached"); null },
            unknown = { fail("No publication was attempted"); JSONObject() })
        assertEquals("failed", install(File(root, "missing.zip")).getString("status"))
        // Only this test's empty store is removed, simulating loss of its staging directory.
        for (directory in root.listFiles().orEmpty()) check(directory.delete())
        check(root.delete())
        assertEquals("failed", install(zip).getString("status"))
    }

    @Test fun failureAfterPublicationKeepsTheUnknownReceipt() {
        val store = PluginStore(temp.newFolder())
        val zip = temp.newFile().apply { writeBytes(archive()) }
        val unknown = JSONObject().put("request_id", "install").put("status", "unknown")
        val reply = installControlPackage(store, zip, "install", authorize = { publish ->
            publish()
            throw IOException("Lost acknowledgement after publication")
        }, unknown = { unknown })
        assertSame(unknown, reply)
        assertNotNull(store.get("contract"))
        assertFalse(store.get("contract")!!.enabled)
    }

    @Test fun missingGrantCannotPublishOrApproveAnInstallation() {
        val store = PluginStore(temp.newFolder())
        val zip = temp.newFile().apply { writeBytes(archive()) }
        val result = installControlPackage(store, zip, "install",
            authorize = { publish -> ControlAccess.dispatchManagement({ null }, publish) },
            unknown = { fail("Revocation is not uncertain"); JSONObject() })
        assertEquals("cancelled", result.getString("status"))
        assertTrue(store.list().isEmpty())
    }

    @Test fun revocationAndAccessReadsProceedWhilePreparationIsPaused() {
        val root = temp.newFolder()
        val store = PluginStore(root)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        var scope: ControlAccess.Scope? = ControlAccess.Scope.MANAGE
        val stream = object : ByteArrayInputStream(archive()) {
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                entered.countDown()
                check(release.await(2, SECONDS))
                return super.read(bytes, offset, length)
            }
        }
        try {
            val installation = executor.submit<Boolean> {
                try {
                    store.installFromControl(stream) { publish ->
                        ControlAccess.dispatchManagement({ scope }, publish)
                    }
                    false
                } catch (_: PluginInstallCancelled) { true }
            }
            assertTrue(entered.await(2, SECONDS))
            executor.submit {
                synchronized(ControlAccess) { scope = null }
            }.get(1, SECONDS)
            release.countDown()
            assertTrue(installation.get(2, SECONDS))
            assertTrue(store.list().isEmpty())
            assertTrue(File(root, "objects").list().orEmpty().isEmpty())
            assertTrue(File(root, "state").list().orEmpty().isEmpty())
        } finally {
            release.countDown()
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(2, SECONDS))
        }
    }

    @Test fun publicationAndRevocationHaveOneSerializedBoundary() {
        val store = PluginStore(temp.newFolder())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val revokeStarted = CountDownLatch(1)
        val revoked = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        var scope: ControlAccess.Scope? = ControlAccess.Scope.MANAGE
        try {
            val installation = executor.submit<InstalledPlugin> {
                store.installFromControl(archive().inputStream()) { publish ->
                    ControlAccess.dispatchManagement({ scope }) {
                        entered.countDown()
                        check(release.await(2, SECONDS))
                        publish()
                    }
                }
            }
            assertTrue(entered.await(2, SECONDS))
            val revocation = executor.submit {
                revokeStarted.countDown()
                synchronized(ControlAccess) { scope = null }
                revoked.countDown()
            }
            assertTrue(revokeStarted.await(2, SECONDS))
            assertFalse(revoked.await(100, MILLISECONDS))
            release.countDown()
            assertEquals("contract", installation.get(2, SECONDS).manifest.id)
            revocation.get(2, SECONDS)
            assertNull(ControlAccess.dispatchManagement({ scope }) { fail("Dispatch after revocation") })
        } finally {
            release.countDown()
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(2, SECONDS))
        }
    }

    @Test fun controlledPublicationStillRequiresThePluginClaim() {
        val store = PluginStore(temp.newFolder())
        store.claimRun("contract").use {
            val rejected = assertThrows(PluginInstallRejected::class.java) {
                store.installFromControl(archive().inputStream()) { publish -> publish() }
            }
            assertTrue(rejected.cause is PluginBusy)
        }
        assertTrue(store.list().isEmpty())
    }
}

class PluginPresentationUpdateTest {
    @get:Rule val temp = TemporaryFolder()
    private val state by lazy { temp.newFolder() }
    private val raw = """{"id":"fixture","name":"Before","version":"1","description":"Before","backend":"app","runtime":"shell",
        "hooks":{"enable":"hook","disable":"hook"},"ui":{"inputs":[{"id":"apps","label":"Old","type":"text","default":""}]}}"""
    private val updated = raw.replace("Before", "After").replace("Old", "Apps").replace("\"text\"", "\"activities\"")
    private fun plugin(json: String): InstalledPlugin {
        val folder = temp.newFolder()
        File(folder, "plugin.json").writeText(json)
        File(folder, "hook").writeText("exit 0")
        File(folder, "asset").writeBytes(byteArrayOf(42, 0, -1))
        return InstalledPlugin(PluginManifest.parse(json), folder, state, true)
    }

    @Test fun acceptsPresentationAndPreservesExactActivitySetting() {
        val settings = File(state, ".injector-inputs.json")
        val saved = """{"apps":"example.app/.MainActivity","old":"keep"}"""
        settings.writeText(saved)
        requirePresentationOnlyUpdate(plugin(raw), plugin(updated))
        assertEquals(saved, settings.readText())
    }

    @Test fun acceptsOnlyManualToggleAdditionOrIconChange() {
        fun tile(icon: String) = JSONObject(updated).put("quickSettings",
            JSONObject().put("icon", icon).put("behavior", "toggle")).toString()
        requirePresentationOnlyUpdate(plugin(raw), plugin(tile("windows")))
        requirePresentationOnlyUpdate(plugin(tile("windows")), plugin(tile("plugin")))
        for (bad in listOf(tile("windows").replace("toggle", "cycle"),
            tile("windows").replace("\"behavior\"", "\"future\":true,\"behavior\""),
            tile("windows").replace("\"disable\":\"hook\"", "\"disable\":\"asset\""))) {
            assertThrows(IllegalArgumentException::class.java) { requirePresentationOnlyUpdate(plugin(raw), plugin(bad)) }
        }
        fun automatic(value: String) = JSONObject(value).put("triggers", JSONObject().put("boot", true)).toString()
        assertThrows(IllegalArgumentException::class.java) {
            requirePresentationOnlyUpdate(plugin(automatic(raw)), plugin(automatic(tile("windows"))))
        }
        assertThrows(IllegalArgumentException::class.java) { requirePresentationOnlyUpdate(plugin(tile("windows")), plugin(raw)) }
    }

    @Test fun rejectsInvalidActivityEvenWhenNewSchemaWouldFallBack() {
        File(state, ".injector-inputs.json").writeText("""{"apps":"free form"}""")
        assertThrows(IllegalArgumentException::class.java) { requirePresentationOnlyUpdate(plugin(raw), plugin(updated)) }
    }

    @Test fun rejectsPayloadChangesIncludingSameSizeAndNonHookFiles() {
        val before = plugin(raw)
        for (mutate in listOf<(File) -> Unit>(
            { File(it, "asset").writeBytes(byteArrayOf(42, 1, -1)) },
            { File(it, "asset").delete() }, { File(it, "extra").writeText("") },
            { File(it, "hook").writeText("exit 1") }
        )) {
            val next = plugin(updated)
            mutate(next.directory)
            assertThrows(IllegalArgumentException::class.java) { requirePresentationOnlyUpdate(before, next) }
        }
    }

    @Test fun rejectsNewUnknownFieldsCapabilitiesAndInputs() {
        val before = plugin(raw)
        val mutations = listOf(updated.replace("\"version\"", "\"futureExecution\":true,\"version\""),
            updated.replace("\"ui\"", "\"triggers\":{\"boot\":true},\"ui\""),
            updated.replace("\"app\"", "\"root\""), updated.replace("\"enable\":\"hook\"", "\"enable\":\"asset\""),
            updated.replace("\"apps\"", "\"other\""), updated.replace("\"default\"", "\"future\":true,\"default\""))
        for (json in mutations) {
            assertThrows(IllegalArgumentException::class.java) { requirePresentationOnlyUpdate(before, plugin(json)) }
        }
    }

    @Test fun rejectsEvenIdenticalBinaryNativeAndSessionContracts() {
        val session = JSONObject(raw).put("backend", "root")
            .put("session", JSONObject().put("protocol", "stdin-lease-v1").put("hook", "hook")).toString()
        for (json in listOf(raw.replace("shell", "binary"), raw.replace("shell", "native"), session)) {
            assertThrows(IllegalArgumentException::class.java) { requirePresentationOnlyUpdate(plugin(json), plugin(json)) }
        }
    }
}
