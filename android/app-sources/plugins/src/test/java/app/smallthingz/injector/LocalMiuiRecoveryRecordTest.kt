package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
