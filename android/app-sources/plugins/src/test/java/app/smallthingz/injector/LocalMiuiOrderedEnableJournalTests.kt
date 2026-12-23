package app.smallthingz.injector

import android.database.sqlite.SQLiteDatabase
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Identity/persistence only. No plugin handler, permissions, service, root or process execution. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class LocalMiuiOrderedEnableJournalTest {
    @get:Rule val temp = TemporaryFolder()
    private val generation = "db4569b7-af5a-43ac-8564-830b738f0601"
    private val boot = "f392625b-745c-46af-b48b-09779f0c8cb8"
    private val transaction = "ad0f1d26-eead-47f3-a4ec-8bff6f0f5d8e"
    private fun binding() = LocalMiuiOrderedEnableBinding(generation,
        "97c56c33-70cf-4d01-a6e7-ac31b94a6ce2", "674d5644-5f18-42ce-aadb-91bc9da4144c",
        "a".repeat(64), boot, "311f9bc3-f3cb-47a0-b5a5-b1d212bd2aef", "original-enable",
        "b".repeat(64), "c".repeat(64), "d".repeat(64))

    @Test fun exactPassiveLineOnlyAndCodeOnlyArtifactsStayDistinct() {
        val line = "PENDING_ENABLE_JOURNAL1 $transaction $boot $generation ${"c".repeat(64)} ${"d".repeat(64)} ENABLE hide_self\n"
        assertEquals(LocalMiuiPendingEnableJournal("c".repeat(64), "d".repeat(64), "hide_self"),
            LocalMiuiPendingEnableJournal.parse(line, transaction, boot, generation))
        listOf(line.trimEnd(), line + "\n", line.replace(" ENABLE ", " DISABLE "),
            line.replace("hide_self", "other"), line.replace(" ", "  "),
            line.replace("PENDING_ENABLE_JOURNAL1", "APPLIED"), line.replace("\n", "\r\n"),
            line.replace("c".repeat(64), "C".repeat(64))).forEach {
            assertThrows(Exception::class.java) { LocalMiuiPendingEnableJournal.parse(it, transaction, boot, generation) }
        }
        assertThrows(Exception::class.java) { LocalMiuiPendingEnableJournal.parse(line, generation, boot, generation) }
        assertThrows(Exception::class.java) { LocalMiuiPendingEnableJournal.parse(line, transaction, generation, generation) }
        assertThrows(Exception::class.java) { LocalMiuiPendingEnableJournal.parse(line, transaction, boot, boot) }
        val pin = REVIEWED_LOCAL_MIUI_CODE_ONLY_PACKAGES.single()
        assertEquals("14fec4f61e3a2d01131491e05cd695b1820635896c9a639196dcd389f7e8d5d6", pin.sha256)
        assertEquals("5a6321b9e3418e767f35e00cd0b3e2936a772de7", pin.sourceCommit)
        assertEquals(BUDGET_MIUI_ZIP_SHA256, pin.predecessorSha256)
        assertEquals(47_210, pin.size)
        assertFalse(REVIEWED_LOCAL_MIUI_PACKAGES.any { it.sha256 == pin.sha256 })
        val evidence = LocalMiuiCodeOnlyEvidence(generation, boot, "original-enable",
            "b".repeat(64), "d".repeat(64))
        for (historical in REVIEWED_LOCAL_MIUI_PACKAGES) {
            val args = JSONObject().put("plugin_id", MIUI_RETENTION_ID).put("installation_id", generation)
                .put("boot_id", boot).put("journal_sha256", "c".repeat(64))
                .put("sha256", historical.sha256).put("code_only_pending_enable", evidence.toJson())
            assertThrows(IllegalArgumentException::class.java) {
                LocalMiuiHandoff.parse(args) { error("Historical code-only request must refuse before reading") }
            }
        }
    }

    @Test fun strictReservationRoundTripAndMalformedIdentityRefusal() {
        val record = LocalMiuiOrderedEnableReservation(binding(), transaction)
        assertEquals(record, LocalMiuiOrderedEnableReservation.parse(JSONObject(record.toJson().toString())))
        val invalid = listOf<(JSONObject) -> Unit>(
            { it.put("extra", true) }, { it.put("transactionId", "1-1-1-1-1") },
            { it.getJSONObject("binding").put("journalSha256", "") },
            { it.getJSONObject("binding").put("generation", "../generation") },
            { it.getJSONObject("binding").put("predecessorKey", "old\nkey") },
            { it.getJSONObject("binding").put("packageSha256", JSONObject.NULL) },
            { it.getJSONObject("binding").put("extra", true) },
            { it.getJSONObject("binding").put("predecessorKey", transaction) },
        )
        invalid.forEach { change ->
            val json = record.toJson(); change(json)
            assertThrows(Exception::class.java) { LocalMiuiOrderedEnableReservation.parse(json) }
        }
    }

    @Test fun lostReplyAndFreshUiAttemptReuseSameCommittedIdentityWithoutChangingOldReceipt() {
        val file = temp.newFile()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE receipts(key TEXT PRIMARY KEY,status TEXT,log TEXT,revision INTEGER)")
            db.execSQL("INSERT INTO receipts VALUES('original-enable','unknown','original log',17)")
            val journal = LocalMiuiOrderedEnableJournal(db)
            assertEquals(transaction, journal.reserve(binding()) { transaction }.transactionId)
        }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val reopened = LocalMiuiOrderedEnableJournal(db)
            val stored = reopened.reserve(binding()) { error("A fresh UI attempt must not allocate a new transaction") }
            assertEquals(transaction, stored.transactionId)
            assertEquals(stored, reopened.read())
            db.rawQuery("SELECT status,log,revision FROM receipts WHERE key='original-enable'", null).use {
                assertTrue(it.moveToFirst()); assertEquals("unknown", it.getString(0))
                assertEquals("original log", it.getString(1)); assertEquals(17, it.getInt(2))
                assertFalse(it.moveToNext())
            }
        }
    }

    @Test fun changedBindingsRefuseWithoutReplacingTheLineage() {
        SQLiteDatabase.openOrCreateDatabase(temp.newFile(), null).use { db ->
            val journal = LocalMiuiOrderedEnableJournal(db)
            val original = journal.reserve(binding()) { transaction }
            listOf(binding().copy(generation = boot), binding().copy(state = boot), binding().copy(approval = boot),
                binding().copy(packageSha256 = "e".repeat(64)), binding().copy(boot = generation),
                binding().copy(predecessorGeneration = boot), binding().copy(predecessorKey = "fresh-key"),
                binding().copy(predecessorReceiptSha256 = "e".repeat(64)),
                binding().copy(journalSha256 = "e".repeat(64)), binding().copy(migrationSha256 = "e".repeat(64)))
                .forEach { changed ->
                    assertThrows(IllegalStateException::class.java) {
                        journal.reserve(changed) { error("Changed lineage must not allocate") }
                    }
                    assertEquals(original, journal.read())
                }
        }
    }

    @Test fun allocationFailureNestedTransactionAndCorruptIndexCannotReturnAnIdentity() {
        SQLiteDatabase.openOrCreateDatabase(temp.newFile(), null).use { db ->
            val journal = LocalMiuiOrderedEnableJournal(db)
            assertThrows(IllegalStateException::class.java) { journal.reserve(binding()) { error("allocation failed") } }
            assertNull(journal.read())
            db.beginTransaction()
            try {
                assertThrows(IllegalStateException::class.java) { journal.reserve(binding()) { transaction } }
            } finally { db.endTransaction() }
            assertNull(journal.read())
            journal.reserve(binding()) { transaction }
            db.execSQL("UPDATE local_miui_ordered_enable SET transaction_id=?", arrayOf(generation))
            assertThrows(IllegalStateException::class.java) { journal.read() }
            assertThrows(IllegalStateException::class.java) { journal.reserve(binding()) { transaction } }
        }
    }
}

class LocalMiuiRecoveryRecordTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun jsonRoundTripPreservesEveryReceiptAndBinding() {
        val fixture = fixture()
        val record = fixture.record
        assertEquals(record, LocalMiuiRecoveryRecord.parse(JSONObject(record.toJson().toString())))
        assertEquals(record, LocalMiuiRecoveryRecord.parse(record.toJson()))
        assertEquals(record.failures, LocalMiuiRecoveryRecord.parse(record.toJson()).failures)
    }

    @Test fun recordRejectsInvalidIdentitiesHashesAndReceiptFields() {
        val record = fixture().record
        val malformed = listOf<(JSONObject) -> Unit>(
            { it.put("extra", true) },
            { it.put("before", "../object") },
            { it.put("after", record.before) },
            { it.put("state", "1-1-1-1-1") },
            { it.put("approval", record.approval.uppercase()) },
            { it.getJSONObject("oldPin").put("sha256", "A".repeat(64)) },
            { it.getJSONObject("oldPin").put("commit", "A".repeat(40)) },
            { it.getJSONObject("oldPin").put("unexpected", false) },
            { it.getJSONObject("provenance").put("predecessorGeneration", UUID.randomUUID().toString()) },
            { it.getJSONObject("provenance").put("predecessorSha256", "d".repeat(64)) },
            { it.getJSONArray("failures").getJSONObject(0).put("extra", 1) },
            { it.getJSONArray("failures").getJSONObject(0).put("revision", "1600") },
            { it.getJSONArray("failures").getJSONObject(0).put("revision", 1.5) },
            { it.getJSONArray("failures").getJSONObject(0).put("revision", 0) },
            { it.getJSONArray("failures").getJSONObject(0).put("message", 12) },
            { it.getJSONArray("failures").getJSONObject(0).put("event", JSONObject.NULL) },
            { it.getJSONArray("failures").getJSONObject(0).put("status", "") },
            { it.getJSONArray("failures").getJSONObject(0).put("key", "\u0000") },
            { it.getJSONArray("failures").put(it.getJSONArray("failures").getJSONObject(0)) },
            { it.put("failures", org.json.JSONArray()) },
        )
        for (change in malformed) {
            val json = record.toJson()
            change(json)
            assertThrows(Exception::class.java) { LocalMiuiRecoveryRecord.parse(json) }
        }
    }

    @Test fun reopenBeforeAndAfterPublicationPreservesInputsAndNeverMutatesStorage() {
        val fixture = fixture()
        val store = PluginStore(fixture.root)
        val snapshot = snapshot(fixture.root)
        val (old, candidate) = store.localRecoveryObjects(fixture.record)
        assertEquals(fixture.old, old)
        assertEquals(fixture.candidate, candidate)
        assertNull(candidate.sourcePin)
        assertEquals(fixture.record.provenance, candidate.localProvenance)
        assertEquals(snapshot, snapshot(fixture.root))
        val inputs = File(old.stateDirectory, ".injector-inputs.json").readBytes()
        store.claimRun(MIUI_RETENTION_ID).use { store.publishLocalMiui(old, candidate) }
        val published = snapshot(fixture.root)
        val reconstructed = PluginStore(fixture.root).localRecoveryObjects(fixture.record)
        assertEquals(old to candidate, reconstructed)
        assertEquals(candidate, PluginStore(fixture.root).get(MIUI_RETENTION_ID))
        assertEquals(published, snapshot(fixture.root))
        assertArrayEquals(inputs, File(candidate.stateDirectory, ".injector-inputs.json").readBytes())
        assertEquals(mapOf("input" to "saved value"), PluginInputs.loadValues(candidate))
    }

    @Test fun retainedCandidateSurvivesAnUncertainReservationBeforePublication() {
        val fixture = fixture()
        val bytes = archive("reserved candidate", fixture.record.oldPin.sha256)
        val provenance = fixture.record.provenance.copy(sha256 = digest(bytes))
        val request = LocalMiuiHandoff(fixture.old.installationId, provenance.predecessorSha256,
            provenance.sha256, provenance.sourceCommit, provenance.bootId, provenance.journalSha256, bytes)
        lateinit var durableJson: String
        fixture.store.claimRun(MIUI_RETENTION_ID).use {
            assertThrows(java.io.IOException::class.java) {
                fixture.store.stageLocalMiui(request, provenance) { candidate, retain ->
                    retain()
                    durableJson = fixture.record.copy(after = candidate.installationId, provenance = provenance)
                        .toJson().toString()
                    throw java.io.IOException("Reservation committed but completion was lost")
                }
            }
        }
        val reopened = PluginStore(fixture.root)
        val record = LocalMiuiRecoveryRecord.parse(JSONObject(durableJson))
        val (old, candidate) = reopened.localRecoveryObjects(record)
        assertEquals(fixture.old, old)
        assertEquals(old, reopened.get(MIUI_RETENTION_ID))
        assertEquals(record.after, candidate.installationId)
        assertTrue(candidate.directory.isDirectory)
    }

    @Test fun stalePointerAndSuppressionRejectWithoutWriting() {
        val fixture = fixture()
        val store = fixture.store
        val record = fixture.record
        val staleBefore = UUID.randomUUID().toString()
        for (changed in listOf(record.copy(before = staleBefore,
                provenance = record.provenance.copy(predecessorGeneration = staleBefore)), record.copy(after = UUID.randomUUID().toString()),
            record.copy(state = UUID.randomUUID().toString()), record.copy(approval = UUID.randomUUID().toString()),
            record.copy(oldPin = record.oldPin.copy(tag = "other")))) {
            val before = snapshot(fixture.root)
            assertThrows(Exception::class.java) { store.localRecoveryObjects(changed) }
            assertEquals(before, snapshot(fixture.root))
        }
        store.suppressRefresh(fixture.old)
        assertThrows(IllegalStateException::class.java) { store.localRecoveryObjects(record) }
        store.resumeRefresh(fixture.old)
        store.setEnabled(MIUI_RETENTION_ID, false)
        assertThrows(IllegalStateException::class.java) { store.localRecoveryObjects(record) }
        store.setEnabled(MIUI_RETENTION_ID, true)
        store.publishLocalMiui(fixture.old, fixture.candidate)
        assertThrows(IllegalStateException::class.java) {
            store.localRecoveryObjects(record.copy(provenance = record.provenance.copy(requestKey = "other")))
        }
    }

    @Test fun missingMutableLinkedAndWrongIdentityObjectsAreRejected() {
        val mutations = listOf<(Fixture) -> Unit>(
            { f ->
                f.candidate.directory.setWritable(true)
                File(f.candidate.directory, "hook.sh").delete()
                f.candidate.directory.setWritable(false, false)
            },
            { File(it.candidate.directory, "hook.sh").setWritable(true) },
            { it.candidate.directory.setWritable(true) },
            { f ->
                val hook = File(f.candidate.directory, "hook.sh")
                f.candidate.directory.setWritable(true)
                hook.delete()
                Files.createSymbolicLink(hook.toPath(), File(f.old.directory, "hook.sh").toPath())
                f.candidate.directory.setWritable(false, false)
            },
            { f ->
                val manifest = File(f.candidate.directory, "plugin.json")
                manifest.setWritable(true)
                manifest.writeText(manifest.readText().replace(MIUI_RETENTION_ID, "other-plugin"))
                manifest.setWritable(false, false)
            },
            { f ->
                val manifest = File(f.candidate.directory, "plugin.json")
                manifest.setWritable(true)
                manifest.writeText(manifest.readText().replace("\"name\":\"MIUI\"", "\"name\":\"Changed\""))
                manifest.setWritable(false, false)
            },
            { f ->
                val manifest = File(f.old.directory, "plugin.json")
                manifest.setWritable(true)
                manifest.writeText(manifest.readText().replace(MIUI_RETENTION_ID, "other-plugin"))
                manifest.setWritable(false, false)
            },
        )
        for (mutate in mutations) {
            val fixture = fixture()
            mutate(fixture)
            val before = snapshot(fixture.root)
            assertThrows(Exception::class.java) { fixture.store.localRecoveryObjects(fixture.record) }
            assertEquals(before, snapshot(fixture.root))
        }
    }

    private fun snapshot(root: File): Map<String, String> = Files.walk(root.toPath()).use { paths ->
        paths.iterator().asSequence().associate { path ->
            val permissions = Files.getPosixFilePermissions(path, NOFOLLOW_LINKS).sortedBy { it.name }.joinToString()
            val value = when {
                Files.isSymbolicLink(path) -> "link " + Files.readSymbolicLink(path)
                Files.isDirectory(path) -> "directory"
                else -> digest(Files.readAllBytes(path))
            }
            root.toPath().relativize(path).toString() to "$permissions $value"
        }
    }

    private fun fixture(): Fixture {
        val root = temp.newFolder()
        val store = PluginStore(root)
        val oldBytes = archive("old")
        val pin = GithubReleasePin("https://github.com/SmallThingz/injector-plugins", "a".repeat(40), "tag", "miui.zip",
            digest(oldBytes), "plugins/$MIUI_RETENTION_ID/plugin.json")
        val installed = store.installChecked(oldBytes.inputStream(), false, null, null, null, pin)
        store.claimRun(MIUI_RETENTION_ID).use {
            PluginInputs.publishAcknowledged(installed, mapOf("input" to "saved value"), reset = false)
        }
        store.setEnabled(MIUI_RETENTION_ID, true)
        val old = requireNotNull(store.get(MIUI_RETENTION_ID))
        val bytes = archive("candidate", pin.sha256)
        val provenance = LocalPackageProvenance(digest(bytes), "b".repeat(40), old.installationId, pin.sha256,
            "recovery-request", UUID.randomUUID().toString(), "c".repeat(64))
        val request = LocalMiuiHandoff(old.installationId, pin.sha256, provenance.sha256, provenance.sourceCommit,
            provenance.bootId, provenance.journalSha256, bytes)
        val candidate = store.claimRun(MIUI_RETENTION_ID).use {
            store.stageLocalMiui(request, provenance) { next, retain -> next.also { retain() } }
        }
        val record = LocalMiuiRecoveryRecord(old.installationId, candidate.installationId, old.stateDirectory.name,
            old.approvalId, pin, provenance, listOf(LocalMiuiRecoveryReceipt(
                "@job/${old.installationId}/packages/fixture", 1600, "interval", "fail",
                "Hook exited with code 137. Side effects may have occurred.")))
        return Fixture(root, store, old, candidate, record)
    }

    private fun archive(payload: String, fromSha256: String = "e".repeat(64)): ByteArray {
        val manifest = """{"id":"$MIUI_RETENTION_ID","name":"MIUI","version":"0.1.0","description":"Fixture",
            "runtime":"shell","backend":"root","hooks":{"enable":"hook.sh","disable":"hook.sh","configure":"hook.sh"},
            "liveUpdate":{"fromSha256":"$fromSha256","inspect":"hook.sh"},
            "ui":{"inputs":[{"id":"input","label":"Input","type":"text","default":"example"}]}}"""
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((path, value) in listOf("plugin.json" to manifest, "hook.sh" to payload)) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private data class Fixture(val root: File, val store: PluginStore, val old: InstalledPlugin,
                               val candidate: InstalledPlugin, val record: LocalMiuiRecoveryRecord)
}

class LocalMiuiRecoverySettlementTest {
    @Test fun linksExcludeOnlyReviewedFailuresAfterCommittedVerifiedSuccess() {
        val generation = "c4b376d4-64e5-41ab-9c00-50919618bddb"
        val candidate = "9f44cd3e-c71a-48b1-b5ef-a98dd1e1a2c3"
        val query = PACKAGE_REFRESH_UNRESTORED.replace("\n", " ")
        val activeQuery = PACKAGE_REFRESH_ACTIVE_WORK.replace("\n", " ")
        val requests = listOf("@job/$candidate/packages/next", "@job/$candidate/interval/2000")
        val guards = listOf("running", "waiting", "unknown", "fail")
        fun admission(label: String) = requests.joinToString("\n") { key ->
            """
                .parameter set ?3 '$key'
                SELECT 'admission','$label','$key',(SELECT count(*) FROM ($activeQuery)),
                    (SELECT count(*) FROM ($query)),(SELECT count(*) FROM local_miui_recoveries);
            """.trimIndent()
        }
        val candidateAdmission = """
            .parameter set ?2 '$candidate'
            ${admission("clear")}
            ${guards.joinToString("\n") { status ->
                """
                    INSERT INTO receipts VALUES('@job/$candidate/packages/fresh',?1,?2,'interval','$status',
                        'Hook exited with code 1. Side effects may have occurred.','fresh',1700);
                    ${admission(status)}
                    DELETE FROM receipts WHERE key='@job/$candidate/packages/fresh';
                """.trimIndent()
            }}
            SELECT 'retained',group_concat(revision,',') FROM
                (SELECT revision FROM receipts WHERE revision IN (1600,1651) ORDER BY revision);
            SELECT 'proof-generation',generation FROM receipts WHERE key='local';
            .parameter set ?2 '$generation'
        """.trimIndent()
        val sql = """
            CREATE TABLE receipts(key TEXT UNIQUE,id TEXT,generation TEXT,event TEXT,status TEXT,message TEXT,log TEXT,revision INTEGER);
            CREATE TABLE configure_dispatch(key TEXT,superseded_by TEXT);
            CREATE TABLE verified_session_receipts(key TEXT PRIMARY KEY,verification TEXT);
            CREATE TABLE local_miui_recoveries(id TEXT PRIMARY KEY,key TEXT,body TEXT);
            .parameter set ?1 '$MIUI_RETENTION_ID'
            .parameter set ?2 '$generation'
            INSERT INTO receipts VALUES('@job/$generation/packages/original',?1,?2,'interval','fail',
                'Hook exited with code 1. Side effects may have occurred.','original',1600);
            INSERT INTO receipts VALUES('old-enable',?1,?2,'enable','unknown',
                'MIUI Enable exited with code 1. Recovery remains unconfirmed.','old recovery',1651);
            INSERT INTO receipts VALUES('local',?1,?2,'enable','running','Recovering MIUI','',1662);
            INSERT INTO local_miui_recoveries VALUES(?1,'local','reserved candidate');
            SELECT 'before',group_concat(revision,',') FROM (SELECT revision FROM ($query) ORDER BY revision);
            BEGIN;
            UPDATE receipts SET status='success',message='$MIUI_REFRESH_VERIFIED',revision=1663 WHERE key='local';
            INSERT INTO verified_session_receipts VALUES('@job/$generation/packages/original','local'),('old-enable','local');
            DELETE FROM local_miui_recoveries WHERE key='local';
            ROLLBACK;
            SELECT 'reservation',count(*) FROM local_miui_recoveries;
            SELECT 'rollback',group_concat(revision,',') FROM (SELECT revision FROM ($query) ORDER BY revision);
            BEGIN;
            UPDATE receipts SET status='success',message='$MIUI_REFRESH_VERIFIED',revision=1663 WHERE key='local';
            INSERT INTO verified_session_receipts VALUES('@job/$generation/packages/original','local'),('old-enable','local');
            DELETE FROM local_miui_recoveries WHERE key='local';
            COMMIT;
            SELECT 'settled',count(*) FROM ($query);
            SELECT 'reservation',count(*) FROM local_miui_recoveries;
            SELECT 'original',status,revision,log FROM receipts WHERE key='old-enable';
            $candidateAdmission
            UPDATE receipts SET message='Completed enable' WHERE key='local';
            SELECT 'ordinary',count(*) FROM ($query);
            UPDATE receipts SET message='$MIUI_REFRESH_VERIFIED',status='unknown' WHERE key='local';
            SELECT 'unknown-proof',count(*) FROM ($query) WHERE key<>'local';
            UPDATE receipts SET status='success',generation='other' WHERE key='local';
            SELECT 'other-generation',count(*) FROM ($query);
            UPDATE receipts SET generation=?2 WHERE key='local';
            UPDATE receipts SET message='Hook timed out. Side effects may have occurred.' WHERE key='old-enable';
            SELECT 'unreviewed-timeout',revision FROM ($query);
        """.trimIndent().lines().joinToString("\n", postfix = "\n") { it.trimStart() }
        val process = ProcessBuilder("sqlite3", "-batch", "-bail", ":memory:").redirectErrorStream(true).start()
        process.outputStream.bufferedWriter().use { it.write(sql) }
        val text = process.inputStream.bufferedReader().readText()
        assertEquals(text, 0, process.waitFor())
        val lines = text.trim().lines()
        val admissions = lines.filter { it.startsWith("admission|") }
        assertEquals(2 * (1 + guards.size), admissions.size)
        val plugin = InstalledPlugin(PluginManifest.parse("""
            {"id":"$MIUI_RETENTION_ID","name":"MIUI","version":"0.1.0","description":"Fixture",
             "backend":"root","runtime":"shell","hooks":{"enable":"hook","disable":"hook","run":"hook"},
             "triggers":{"intervalMinutes":15,"packageChanges":true}}
        """.trimIndent()), File(candidate), File("state"), true)
        assertNull(plugin.manifest.session)
        // submit checks the pending table for all events; manual Run does not use the automatic history barrier.
        assertFalse(usesPackageRefreshBarrier(plugin, "run", "manual-run"))
        for (line in admissions) {
            val row = line.split('|')
            val label = row[1]
            assertTrue(row[2] in requests)
            assertTrue(usesPackageRefreshBarrier(plugin, "interval", row[2]))
            val expected = when (label) {
                "clear" -> listOf("0", "0", "0")
                "running", "waiting" -> listOf("1", "0", "0")
                "unknown", "fail" -> listOf("0", "1", "0")
                else -> error("Unexpected admission case: $line")
            }
            assertEquals(line, expected, row.drop(3))
            assertEquals(line, label == "clear", packageRefreshEligible(plugin, candidate, approved = true,
                blocked = row.drop(3).any { it != "0" }))
        }
        assertEquals(listOf("before|1600,1651", "reservation|1", "rollback|1600,1651",
            "settled|0", "reservation|0", "original|unknown|1651|old recovery",
            "retained|1600,1651", "proof-generation|$generation", "ordinary|2",
            "unknown-proof|2", "other-generation|2", "unreviewed-timeout|1651"),
            lines.filterNot { it.startsWith("admission|") })
    }
}

class LocalMiuiRecoveryTest {
    private val generation = "196994f6-1773-4dce-891e-3c363b7cd361"
    private val request = LocalMiuiPendingRecovery(1600, 1651)
    private val failed = LocalMiuiRecoveryReceipt("@job/$generation/packages/1", 1600, "interval", "fail", "failed")
    private val unknown = LocalMiuiRecoveryReceipt("caller-key", 1651, "enable", "unknown",
        "MIUI Enable exited with code 1. Recovery remains unconfirmed.")

    @Test fun exactReviewedPairIsRequired() {
        assertEquals(listOf(failed.key, unknown.key), request.reviewedKeys(listOf(unknown, failed), generation))
        for (rows in listOf(emptyList(), listOf(failed), listOf(failed, unknown, unknown.copy(revision = 1652)),
            listOf(failed, failed), listOf(failed.copy(revision = 1599), unknown),
            listOf(failed.copy(event = "enable"), unknown), listOf(failed.copy(status = "success"), unknown),
            listOf(failed.copy(key = "@job/other/packages/1"), unknown),
            listOf(failed.copy(key = "@job/$generation/interval/1"), unknown),
            listOf(failed, unknown.copy(status = "fail")), listOf(failed, unknown.copy(event = "interval")),
            listOf(failed, unknown.copy(message = "MIUI Enable timed out. Recovery remains unconfirmed.")),
            listOf(failed, unknown.copy(message = unknown.message + "\n")),
            listOf(failed, unknown.copy(message = unknown.message.replace("code 1", "code 137"))))) {
            assertNull(request.reviewedKeys(rows, generation))
        }
        assertNull(request.reviewedKeys(listOf(failed, unknown), "invalid"))
    }

    @Test fun recoveryChangesFingerprintWhileOmittedRecoveryKeepsExistingFingerprint() {
        val plain = LocalMiuiHandoff(generation, MIUI_INVENTORY_PACKAGE, LOCAL_MIUI_ZIP_SHA256,
            LOCAL_MIUI_SOURCE_COMMIT, generation, "a".repeat(64), byteArrayOf())
        val recovery = LocalMiuiHandoff(generation, MIUI_INVENTORY_PACKAGE, LOCAL_MIUI_ZIP_SHA256,
            LOCAL_MIUI_SOURCE_COMMIT, generation, "a".repeat(64), byteArrayOf(), request)
        assertEquals(listOf(generation, MIUI_INVENTORY_PACKAGE, LOCAL_MIUI_ZIP_SHA256,
            LOCAL_MIUI_SOURCE_COMMIT, generation, "a".repeat(64)).joinToString("\u0000"), plain.fingerprint())
        assertNotEquals(plain.fingerprint(), recovery.fingerprint())
    }

    @Test fun strictJsonPinsAndRoundTrip() {
        assertEquals(request, LocalMiuiPendingRecovery.parse(request.toJson()))
        for (bad in listOf(
            JSONObject().put("failed_receipt_revision", 1600),
            request.toJson().put("extra", true),
            request.toJson().put("failed_receipt_revision", "1600"),
            request.toJson().put("failed_receipt_revision", 1601),
            request.toJson().put("unknown_enable_receipt_revision", 1652),
            request.toJson().put("unknown_enable_receipt_revision", 1651.5),
            request.toJson().put("unknown_enable_receipt_revision", JSONObject.NULL))) {
            assertTrue(runCatching { LocalMiuiPendingRecovery.parse(bad) }.isFailure)
        }
    }
}
