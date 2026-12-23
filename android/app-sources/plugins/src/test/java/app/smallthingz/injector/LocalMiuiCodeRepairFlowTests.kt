package app.smallthingz.injector

import android.app.Application
import android.app.job.JobScheduler
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Looper
import android.provider.Settings
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.PosixFilePermission
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode

/** Real host publication/submit/worker/settlement; only process transport is simulated.
 * Fixture provenance is synthetic, not evidence of actual 466d bytes or phone execution.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class,
    instrumentedPackages = ["app.smallthingz.injector.PluginProcess", "app.smallthingz.injector.CapabilityAccess"],
    shadows = [CodeRepairUnexpectedProcess::class, CodeRepairUnexpectedRoot::class])
@LooperMode(LooperMode.Mode.PAUSED)
class LocalMiuiCodeRepairFlowTest {
    private lateinit var app: Application
    private lateinit var runtime: PluginRuntime
    private lateinit var db: SQLiteDatabase
    private lateinit var store: PluginStore
    private lateinit var io: RepairIo
    private lateinit var old: InstalledPlugin
    private lateinit var pin: ReviewedLocalMiuiPackage
    private lateinit var args: JSONObject
    private lateinit var savedState: Map<String, String>
    private lateinit var oldRow: List<String?>
    private val requests = mutableListOf<String>()
    private var sequence = 0
    private var expectedOrdinaryRootCalls = 0
    private val boot = "f392625b-745c-46af-b48b-09779f0c8cb8"
    private val journalHash = "c".repeat(64)
    private val migrationHash = "d".repeat(64)
    private val originalKey = "original-unknown-enable"
    private val publicationKey = "code-publication"
    private val hook = "#!/system/bin/sh\nexit 99\n"
    private val payload = "fixture payload digest inventory\n"
    private fun field(name: String) = PluginRuntime::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Before fun setup() {
        app = RuntimeEnvironment.getApplication()
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7)
        CodeRepairUnexpectedProcess.calls.clear()
        CodeRepairUnexpectedRoot.calls.clear()
        CodeRepairUnexpectedRoot.ordinaryReady = false
        val bytes = archive(BUDGET_MIUI_ZIP_SHA256)
        pin = ReviewedLocalMiuiPackage(localMiuiDigest(bytes), "b".repeat(40), BUDGET_MIUI_ZIP_SHA256,
            bytes.size, localMiuiDigest(hook.toByteArray()), localMiuiDigest(payload.toByteArray()))
        io = RepairIo()
        runtime = PluginRuntime(app, listOf(pin), io) // Empty store: no startup controller to recover.
        db = field("db").get(runtime) as SQLiteDatabase
        store = PluginStore(app)
        val installed = store.installChecked(archive(LOCAL_MIUI_ZIP_SHA256).inputStream(), false, null, null, null, null)
        // Seed only the synthetic *pre-existing* local pointer. All candidate publication uses real APIs.
        val budget = requireNotNull(reviewedLocalMiuiPackage(BUDGET_MIUI_ZIP_SHA256))
        val provenance = LocalPackageProvenance(budget.sha256, budget.sourceCommit,
            UUID.randomUUID().toString(), budget.predecessorSha256, "prior-publication", boot, journalHash)
        pointer().writeText(listOf(installed.installationId, installed.stateDirectory.name,
            JSONObject().put("localMiui", provenance.toJson()).toString(), installed.approvalId).joinToString("\n", postfix = "\n"))
        runtime.approveInstallation(MIUI_RETENTION_ID, installed.installationId)
        store.setEnabled(MIUI_RETENTION_ID, true)
        store.suppressRefresh(requireNotNull(store.get(MIUI_RETENTION_ID)))
        old = requireNotNull(store.get(MIUI_RETENTION_ID))
        store.claimRun(MIUI_RETENTION_ID).use {
            PluginInputs.publishAcknowledged(old, mapOf("note" to "Saved Français\nsecond line"), reset = false)
        }
        File(old.stateDirectory, "txn.journal").writeText("opaque original controller journal fixture")
        File(old.stateDirectory, "txn-update.journal").writeText("opaque original migration fixture")
        seedUnknown(originalKey, old.installationId)
        oldRow = row(originalKey)
        savedState = stateFiles()
        val evidence = LocalMiuiCodeOnlyEvidence(old.stateDirectory.name, old.approvalId, originalKey,
            receiptDigest(originalKey), migrationHash)
        args = JSONObject().put("plugin_id", MIUI_RETENTION_ID).put("installation_id", old.installationId)
            .put("boot_id", boot).put("journal_sha256", journalHash).put("predecessor_sha256", BUDGET_MIUI_ZIP_SHA256)
            .put("sha256", pin.sha256).put("source_commit", pin.sourceCommit)
            .put("zip_base64", Base64.getEncoder().encodeToString(bytes)).put("code_only_pending_enable", evidence.toJson())
    }

    @After fun cleanup() {
        try {
            requests.forEach { await(it) }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Unexpected generic process path: ${CodeRepairUnexpectedProcess.calls}", CodeRepairUnexpectedProcess.calls.isEmpty())
            assertEquals("Only explicitly expected ordinary existing-root readiness checks",
                List(expectedOrdinaryRootCalls) { "root" }, CodeRepairUnexpectedRoot.calls.toList())
        } finally {
            CodeRepairUnexpectedRoot.ordinaryReady = false
            (field("nativeObservation").get(null) as? Closeable)?.close()
            field("nativeObservation").set(null, null)
            (field("journal").get(null) as? SQLiteOpenHelper)?.close()
            field("journal").set(null, null)
            field("recovered").setBoolean(null, false)
            field("sessionsRecovered").setBoolean(null, false)
            if (::app.isInitialized) writable(File(app.filesDir, "plugins/objects"))
        }
    }

    @Test fun codePublicationPreservesStateAndOriginalReceiptWithoutEnableOrScheduling() {
        assertThrows(IllegalArgumentException::class.java) { LocalMiuiHandoff.parse(args) }
        val candidate = publish()
        assertNotEquals(old.installationId, candidate.installationId)
        assertTrue(candidate.enabled)
        assertTrue(candidate.refreshSuppressed)
        assertFalse(candidate.requestedOn)
        assertEquals(old.approvalId, candidate.approvalId)
        assertEquals(old.stateDirectory, candidate.stateDirectory)
        assertNull(candidate.sourcePin)
        assertEquals(pin.sha256, candidate.localProvenance?.sha256)
        assertEquals(listOf("stage", "passive"), io.events.toList())
        assertTrue(io.ordered.isEmpty())
        assertTrue(io.ordinary.isEmpty())
        assertFalse(PluginJobService.hasLocalMiuiInterval(app, candidate))
        assertTrue(app.getSystemService(JobScheduler::class.java).allPendingJobs.isEmpty())
        assertEquals(1, runtime.listReceipts(MIUI_RETENTION_ID).size)
        assertPreserved()
        val calls = io.events.toList()
        assertEquals(candidate, runtime.repairPublishedLocalMiui(publicationKey, control()) { it })
        assertEquals(calls, io.events.toList()) // Lost publication response is not an Enable retry.
        assertPreserved()
    }

    @Test fun verifiedRecoveryThenOrdinaryDisableAndEnableKeepsOriginalUnknownAndRefreshCoverage() {
        val candidate = publish()
        io.replies.add(Reply.APPLIED)
        assertEquals("success", execute("enable").status)
        assertHealthy(candidate)
        val orderedCalls = io.ordered.toList()
        assertEquals(1, orderedCalls.size)
        // Keep runHook's real root-readiness gate; simulate only its already-authorized answer.
        CodeRepairUnexpectedRoot.ordinaryReady = true
        expectedOrdinaryRootCalls = 2
        assertEquals("success", execute("disable").status)
        assertFalse(requireNotNull(store.get(MIUI_RETENTION_ID)).enabled)
        assertFalse(PluginJobService.hasLocalMiuiInterval(app, candidate))
        assertEquals("success", execute("enable").status)
        assertEquals(listOf("disable", "enable"), io.ordinary.map { it.first })
        assertEquals(listOf("root", "root"), CodeRepairUnexpectedRoot.calls.toList())
        assertEquals(orderedCalls, io.ordered.toList()) // Completed recovery must not be entered again.
        assertHealthy(candidate)
        assertPreserved()
    }

    @Test fun uncertainResultStaysUnknownAndFreshOnUsesDurableTransactionNotOldReceiptReplay() {
        val candidate = publish()
        io.replies.add(Reply.UNKNOWN)
        val unknown = execute("enable")
        assertEquals("unknown", unknown.status)
        val unknownRow = row(unknown.key)
        val first = io.ordered.single()
        assertTrue(requireNotNull(store.get(MIUI_RETENTION_ID)).refreshSuppressed)
        assertFalse(refreshEligible(candidate))
        assertEquals(0L, count("local_miui_ordered_verifications"))
        assertEquals(unknown, runtime.execute(MIUI_RETENTION_ID, "enable", unknown.key))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, io.ordered.size)
        runtime = PluginRuntime(app, listOf(pin), io)
        assertEquals(1, io.ordered.size) // Reopening runtime itself dispatches nothing.
        io.replies.add(Reply.APPLIED)
        assertEquals("success", execute("enable").status)
        val second = io.ordered.last()
        assertEquals(first.transaction, second.transaction)
        assertNotEquals(first.attempt, second.attempt)
        assertEquals(listOf("ORDERED_ENABLE1", "ORDERED_ENABLE1"), io.ordered.map { it.protocol })
        assertEquals(unknownRow, row(unknown.key))
        assertHealthy(candidate)
        assertPreserved()
    }

    @Test fun retiredRootContinuesOnceWithinSameOnAndPersistsChosenChild() {
        val candidate = publish()
        io.replies.addAll(listOf(Reply.RETIRED, Reply.REPLAN, Reply.APPLIED))
        val result = execute("enable")
        assertEquals("success", result.status)
        assertEquals(listOf("ORDERED_ENABLE1", "ORDERED_INSPECT_RETIRED1", "ORDERED_CONTINUE1"), io.ordered.map { it.protocol })
        assertEquals(setOf(result.key), io.ordered.map { it.key }.toSet())
        assertEquals(1L, count("local_miui_ordered_children"))
        assertNotEquals(io.ordered.first().transaction, io.ordered.last().transaction)
        assertTrue(io.ordinary.isEmpty())
        assertHealthy(candidate)
        assertPreserved()
    }

    @Test fun unknownChildFreshOnReusesExactChildWithoutAnotherClassificationOrFallback() {
        val candidate = publish()
        io.replies.addAll(listOf(Reply.RETIRED, Reply.REPLAN, Reply.UNKNOWN))
        val unknown = execute("enable")
        assertEquals("unknown", unknown.status)
        val retained = row(unknown.key)
        val child = io.ordered.last()
        assertEquals(0L, count("local_miui_ordered_verifications"))
        assertFalse(refreshEligible(candidate))
        runtime = PluginRuntime(app, listOf(pin), io)
        io.replies.add(Reply.APPLIED)
        assertEquals("success", execute("enable").status)
        val resumed = io.ordered.last()
        assertEquals("ORDERED_CONTINUE1", resumed.protocol)
        assertEquals(child.transaction, resumed.transaction)
        assertEquals(child.phase, resumed.phase)
        assertNotEquals(child.attempt, resumed.attempt)
        assertEquals(1, io.ordered.count { it.protocol == "ORDERED_INSPECT_RETIRED1" })
        assertEquals(1L, count("local_miui_ordered_children"))
        assertTrue(io.ordinary.isEmpty())
        assertEquals(retained, row(unknown.key))
        assertHealthy(candidate)
        assertPreserved()
    }

    @Test fun revokedApprovalRefusesOnWithoutTransportOrStateLoss() {
        publish()
        check(app.getSharedPreferences("plugin-execution-approval", Context.MODE_PRIVATE).edit().remove(MIUI_RETENTION_ID).commit())
        val calls = io.events.toList()
        assertEquals("fail", execute("enable").status)
        assertEquals(calls, io.events.toList())
        assertTrue(requireNotNull(store.get(MIUI_RETENTION_ID)).refreshSuppressed)
        assertPreserved(checkApproval = false)
    }

    @Test fun staleSelectedGenerationRefusesOnWithoutCreatingARecoveryLineage() {
        publish()
        val calls = io.events.toList()
        assertEquals("fail", execute("enable", selectedGeneration = old.installationId).status)
        assertEquals(calls, io.events.toList())
        assertNull(LocalMiuiOrderedEnableJournal(db).read())
        assertPreserved()
    }

    @Test fun wrongPassiveDigestKeepsPublicationUnresolvedAndRepairNeverEnables() {
        io.wrongPassiveDigest = true
        assertThrows(IllegalStateException::class.java) { publish() }
        assertEquals(old.installationId, store.get(MIUI_RETENTION_ID)?.installationId)
        assertTrue(io.ordered.isEmpty())
        assertEquals(0L, scalar("SELECT published FROM local_miui_code_publications WHERE key=?", publicationKey))
        assertPreserved()
        io.wrongPassiveDigest = false
        val candidate = requireNotNull(runtime.repairPublishedLocalMiui(publicationKey, control()) { it })
        assertTrue(candidate.refreshSuppressed)
        assertTrue(io.ordered.isEmpty())
        assertTrue(io.ordinary.isEmpty())
        assertFalse(PluginJobService.hasLocalMiuiInterval(app, candidate))
        assertPreserved()
    }

    private fun publish(): InstalledPlugin = runtime.replaceLocalMiui(
        LocalMiuiHandoff.parse(args, readStaged = null, codeOnlyPackages = listOf(pin)), publicationKey, control())
    private fun control() = CatalogReplacementControl { action -> action(); true }
    private fun pointer() = File(app.filesDir, "plugins/installed/$MIUI_RETENTION_ID")
    private fun execute(event: String, selectedGeneration: String? = null): PluginReceipt {
        val key = "ui-$event-${++sequence}"
        requests.add(key)
        runtime.execute(MIUI_RETENTION_ID, event, key, selectedGeneration)
        return await(key)
    }
    private fun await(key: String): PluginReceipt {
        repeat(500) {
            shadowOf(Looper.getMainLooper()).idle()
            runtime.status(key)?.takeIf { it.status !in setOf("running", "waiting") }?.let {
                try { store.claimRun(MIUI_RETENTION_ID).close(); return it } catch (_: PluginBusy) { }
            }
            Thread.sleep(10)
        }
        throw AssertionError("Runtime worker did not finish $key; transport=${io.events}")
    }
    private fun assertHealthy(candidate: InstalledPlugin) {
        val current = requireNotNull(store.get(MIUI_RETENTION_ID))
        assertEquals(candidate.installationId, current.installationId)
        assertTrue(current.requestedOn)
        val snapshot = runtime.snapshot(MIUI_RETENTION_ID)
        assertTrue(snapshot.enabled)
        assertFalse(snapshot.refreshSuppressed)
        assertFalse(snapshot.busy)
        assertFalse(snapshot.error)
        assertNull(snapshot.refreshIssue)
        assertTrue(PluginJobService.hasLocalMiuiInterval(app, current))
        assertTrue(refreshEligible(current))
    }
    private fun refreshEligible(plugin: InstalledPlugin): Boolean = PluginRuntime::class.java
        .getDeclaredMethod("automaticRefreshEligible", InstalledPlugin::class.java, String::class.java)
        .apply { isAccessible = true }.invoke(runtime, plugin, "@job/${plugin.installationId}/packages/fixture") as Boolean
    private fun assertPreserved(checkApproval: Boolean = true) {
        assertEquals(oldRow, row(originalKey))
        assertEquals(savedState, stateFiles())
        assertTrue(old.directory.isDirectory)
        assertEquals(hook, File(old.directory, "hook.sh").readText())
        if (checkApproval) assertEquals(old.approvalId,
            app.getSharedPreferences("plugin-execution-approval", Context.MODE_PRIVATE).getString(MIUI_RETENTION_ID, null))
        assertTrue(io.ordered.all { !File(it.permit).exists() })
    }
    private fun stateFiles() = old.stateDirectory.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(old.stateDirectory).path to localMiuiDigest(it.readBytes()) }
    private fun seedUnknown(key: String, generation: String) {
        db.insertOrThrow("receipts", null, ContentValues().apply {
            put("key", key); put("id", MIUI_RETENTION_ID); put("event", "enable"); put("status", "unknown")
            put("message", "MIUI Enable exited with code 1. Recovery remains unconfirmed.")
            put("log", "Original unmodified evidence\nsecond line"); put("generation", generation); put("boot", 7); put("revision", 17)
        })
    }
    private fun row(key: String): List<String?> = db.rawQuery("SELECT * FROM receipts WHERE key=?", arrayOf(key)).use {
        check(it.moveToFirst()); (0 until it.columnCount).map { column -> if (it.isNull(column)) null else it.getString(column) }
    }
    private fun receiptDigest(key: String): String = db.rawQuery(
        "SELECT key,id,event,status,message,log,generation,boot,revision FROM receipts WHERE key=?", arrayOf(key)).use {
        check(it.moveToFirst()); val array = JSONArray()
        for (i in 0..8) array.put(if (it.isNull(i)) JSONObject.NULL else if (i >= 7) it.getLong(i) else it.getString(i))
        localMiuiDigest(array.toString().toByteArray())
    }
    private fun scalar(sql: String, vararg args: String): Long = db.rawQuery(sql, args).use { check(it.moveToFirst()); it.getLong(0) }
    private fun count(table: String) = scalar("SELECT COUNT(*) FROM $table")
    private fun archive(from: String): ByteArray {
        val manifest = """{"id":"$MIUI_RETENTION_ID","name":"MIUI fixture","version":"0.1.0","description":"Host fixture",
          "backend":"root","runtime":"shell","hooks":{"enable":"hook.sh","disable":"hook.sh","configure":"hook.sh","run":"hook.sh"},
          "liveUpdate":{"fromSha256":"$from","inspect":"hook.sh"},"triggers":{"boot":true,"intervalMinutes":15,"packageChanges":true},
          "ui":{"inputs":[{"id":"note","label":"Note","type":"text","default":"saved"}]}}"""
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, text) in listOf("plugin.json" to manifest, "hook.sh" to hook, "payload.sha256" to payload)) {
                zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }
    private fun writable(file: File) {
        if (Files.isDirectory(file.toPath(), NOFOLLOW_LINKS)) { file.setWritable(true, true); file.listFiles()?.forEach(::writable) }
        else if (Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) file.setWritable(true, true)
    }

    private enum class Reply { APPLIED, UNKNOWN, RETIRED, REPLAN }
    private data class Invocation(val protocol: String, val transaction: String, val attempt: String,
        val phase: List<String>, val key: String, val permit: String)
    private inner class RepairIo : LocalMiuiCodeRepairIo {
        val events = CopyOnWriteArrayList<String>()
        val ordered = CopyOnWriteArrayList<Invocation>()
        val ordinary = CopyOnWriteArrayList<Pair<String, String>>()
        val replies = java.util.concurrent.LinkedBlockingQueue<Reply>()
        var wrongPassiveDigest = false
        override fun rootReady() = true
        override fun ordinaryHook(plugin: InstalledPlugin, hook: String, event: String, requestKey: String): PluginOutput {
            check(plugin.installationId == store.get(MIUI_RETENTION_ID)?.installationId)
            check(plugin.localProvenance?.sha256 == pin.sha256 && hook == "hook.sh" && event in setOf("disable", "enable"))
            check(runtime.status(requestKey)?.status == "running")
            ordinary.add(event to requestKey); events.add("ordinary:$event")
            return PluginOutput(0, "ordinary $event acknowledged\n".toByteArray())
        }
        override fun collect(builder: ProcessBuilder, stderr: File?, start: (ProcessBuilder) -> Process): PluginOutput {
            // Never invoke start: all shell/FD/process evidence here is a transport simulation.
            check(builder.command().size == 3 && builder.command().take(2) == listOf("su", "-c"))
            val script = builder.command()[2]
            fun value(name: String): String = requireNotNull(Regex("(?:^|\\s)${Regex.escape(name)}=(?:'([^']*)'|\"([^\"]*)\"|([^\\s]+))")
                .find(script)).groupValues.drop(1).first { it.isNotEmpty() }
            if (!script.contains("export INJECTOR_EVENT=")) {
                check(script.contains("unzip -oq") && !script.contains("./hook.sh") && stderr == null)
                check(builder.redirectInput().file()?.length()?.let { it > 0 } == true)
                events.add("stage"); return PluginOutput(0, byteArrayOf())
            }
            val generation = value("INJECTOR_PLUGIN_DIR").substringAfterLast('/')
            if (script.contains("INJECTOR_CODE_ONLY_PENDING_ENABLE=1")) {
                check(value("INJECTOR_EVENT") == "inspect-update" && stderr == null)
                events.add("passive")
                val digest = if (wrongPassiveDigest) "e".repeat(64) else journalHash
                return PluginOutput(0, "PENDING_ENABLE_JOURNAL1 ${value("INJECTOR_UPDATE_ID")} $boot $generation $digest $migrationHash ENABLE hide_self\n".toByteArray())
            }
            check(value("INJECTOR_EVENT") == "enable" && stderr != null)
            val protocol = value("INJECTOR_ORDERED_PROTOCOL")
            check(protocol in setOf("ORDERED_ENABLE1", "ORDERED_INSPECT_RETIRED1", "ORDERED_CONTINUE1"))
            val attempt = value("INJECTOR_EXPLICIT_ENABLE_ID")
            val transaction = value("INJECTOR_ORDERED_REQUEST_ID")
            val permit = File(value("INJECTOR_ORDERED_PERMIT"))
            check(permit.canonicalFile.parentFile == app.cacheDir.canonicalFile && !Files.isSymbolicLink(permit.toPath()))
            check(Files.getPosixFilePermissions(permit.toPath()) == setOf(PosixFilePermission.OWNER_READ))
            val bytes = permit.readBytes()
            check(localMiuiDigest(bytes) == value("INJECTOR_ORDERED_PERMIT_SHA256"))
            val lines = bytes.toString(Charsets.US_ASCII).trimEnd('\n').split('\n')
            check(bytes.last() == '\n'.code.toByte() && lines.size == if (protocol == "ORDERED_CONTINUE1") 14 else 10)
            check(lines[1] == attempt && lines[2] == generation && lines[3] == old.stateDirectory.name)
            check(lines[4] == boot && lines[6] == transaction && lines[7] == journalHash && lines[8] == migrationHash && lines[9] == pin.sha256)
            // Reopen SQLite to prove the lineage and attempt exist outside an uncommitted caller transaction.
            val key = SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READONLY).use { disk ->
                val root = disk.rawQuery("SELECT body FROM local_miui_ordered_enable WHERE id=?", arrayOf(MIUI_RETENTION_ID)).use {
                    check(it.moveToFirst()); LocalMiuiOrderedEnableReservation.parse(JSONObject(it.getString(0)))
                }
                check(root.binding.predecessorKey == originalKey && root.binding.predecessorReceiptSha256 == receiptDigest(originalKey))
                check(lines[5] == root.binding.predecessorOperationId && root.binding.generation == generation)
                if (protocol == "ORDERED_CONTINUE1") disk.rawQuery("SELECT body FROM local_miui_ordered_children WHERE child_id=?", arrayOf(transaction)).use {
                    check(it.moveToFirst()); val child = LocalMiuiOrderedContinuation.parse(JSONObject(it.getString(0)))
                    check(child.parentId == lines[10] && child.disposition.phase.name == lines[11] &&
                        child.disposition.liveSha256 == lines[12] && child.disposition.parentIntentSha256 == lines[13])
                } else check(root.transactionId == transaction)
                disk.rawQuery("SELECT key,transaction_id,generation FROM local_miui_ordered_attempts WHERE attempt_id=?", arrayOf(attempt)).use {
                    check(it.moveToFirst() && it.getString(1) == transaction && it.getString(2) == generation); it.getString(0)
                }
            }
            check(runtime.status(key)?.status == "running")
            val invocation = Invocation(protocol, transaction, attempt, lines.drop(10), key, permit.path)
            ordered.add(invocation); events.add(protocol)
            stderr.writeText("fixture diagnostics for $attempt\n")
            val suffix = "$attempt $boot $generation ${lines[5]} $transaction $journalHash $migrationHash"
            return when (requireNotNull(replies.poll()) { "Unexpected extra protocol dispatch: $protocol" }) {
                Reply.APPLIED -> { check(protocol != "ORDERED_INSPECT_RETIRED1"); PluginOutput(0, "ORDERED_ENABLE_APPLIED1 $suffix\n".toByteArray()) }
                Reply.RETIRED -> { check(protocol != "ORDERED_INSPECT_RETIRED1"); PluginOutput(76, "ORDERED_ENABLE_RETIRED1 $suffix\n".toByteArray()) }
                Reply.UNKNOWN -> PluginOutput(1, "partial unconfirmed worker output\n".toByteArray())
                Reply.REPLAN -> { check(protocol == "ORDERED_INSPECT_RETIRED1"); PluginOutput(0,
                    "ORDERED_ENABLE_DISPOSITION1 $suffix REPLAN ${"e".repeat(64)} ${"f".repeat(64)}\n".toByteArray()) }
            }
        }
    }
}

/** Fail closed if a regression escapes the injected transport; these shadows never launch a process. */
@Implements(className = "app.smallthingz.injector.PluginProcess", isInAndroidSdk = false)
internal class CodeRepairUnexpectedProcess {
    @Implementation fun staged(input: File, installation: String, token: String, hook: String, runtime: String,
        event: String, su: Boolean, inputs: String, permit: File?, lockStaged: Boolean,
        explicitEnableId: String?, refreshChallenge: String?, localMiuiPackage: ReviewedLocalMiuiPackage?): PluginOutput {
        calls.add(event); error("Generic backend is forbidden in code-repair flow fixture")
    }
    @Implementation fun start(builder: ProcessBuilder): Process {
        calls.add("start"); error("Process launch is forbidden in code-repair flow fixture")
    }
    companion object { val calls = CopyOnWriteArrayList<String>() }
}

@Implements(className = "app.smallthingz.injector.CapabilityAccess", isInAndroidSdk = false)
internal class CodeRepairUnexpectedRoot {
    @Implementation fun pluginRootReady(context: Context): Boolean {
        calls.add("root")
        check(ordinaryReady) { "Unexpected ordinary root readiness check" }
        return true // Qualified pre-existing root, without a probe/process or permission mutation.
    }
    @Implementation fun existingRootReady(context: Context): Boolean { calls.add("existing-root"); error("Unexpected root probe") }
    companion object {
        val calls = CopyOnWriteArrayList<String>()
        var ordinaryReady = false
    }
}

class LocalMiuiInspectionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun stagedInspectionChecksBootFormatAndBothCodeCopiesBeforeRunningTheReadOnlyHook() {
        val state = "74cc6212-a065-42b5-a4a3-ec5c64ce50c1"
        val generation = "138a9716-c0b2-44bc-ad39-94c05472eba4"
        val challenge = "017db854-a4d2-4434-85d3-60a59bd6c47e"
        val boot = File("/proc/sys/kernel/random/boot_id").readText().trim()
        val journalHash = "1".repeat(64)
        val objectDir = folder.newFolder("objects", generation)
        val manifest = """{"id":"miui-activity-retention","name":"MIUI","version":"0.1.0",
            "description":"Fixture","backend":"root","runtime":"shell","hooks":{"run":"hook.sh"}}"""
        File(objectDir, "plugin.json").writeText(manifest)
        File(objectDir, "hook.sh").writeText("""
            set -eu
            [ "${'$'}INJECTOR_EVENT" = inspect-state ]
            printf 'MIUI_STATE %s %s ACTIVE %s 12\n' "${'$'}INJECTOR_INSPECT_ID" '$boot' '$journalHash'
        """.trimIndent())
        File(objectDir, "payload.sha256").writeText("fixture")
        File(objectDir, "activity-lists.jar").writeText("fixture")
        val plugin = InstalledPlugin(PluginManifest.parse(manifest), objectDir, File(state), true)
        val home = folder.newFolder("staged")
        val staged = File(home, generation)
        objectDir.copyRecursively(staged)
        val journal = File(home, "state/txn.journal")
        check(journal.parentFile!!.mkdir())
        fun inspect(expectedBoot: String): PluginOutput {
            val command = PluginProcess.localMiuiInspection(plugin, expectedBoot, challenge).command().last()
                .replace("/data/local/injector-$state", home.absolutePath)
                .replace("/system/bin/sh", "/bin/sh")
            val child = ProcessBuilder("/bin/sh", "-c", command).redirectErrorStream(true).start()
            val output = child.inputStream.readBytes()
            return PluginOutput(child.waitFor(), output)
        }
        journal.writeText("TXN3")
        assertNotEquals(0, inspect(boot).code)
        journal.writeText("TXN2")
        assertNotEquals(0, inspect(challenge).code)
        val proof = inspect(boot)
        assertEquals(journalHash, miuiActiveJournal(proof, challenge, boot))
        assertNull(miuiActiveJournal(proof, generation, boot))
        File(staged, "activity-lists.jar").appendText("changed")
        assertNotEquals(0, inspect(boot).code)
    }
}
