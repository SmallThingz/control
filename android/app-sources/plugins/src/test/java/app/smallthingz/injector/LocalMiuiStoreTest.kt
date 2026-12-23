package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLClassLoader
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalMiuiStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun publishedPointerRoundTripsWithoutInventingAReleasePin() {
        val fixture = fixture()
        val savedInputs = mapOf("input" to "Fran\u00e7ais\nsecond line")
        fixture.store.claimRun(MIUI_RETENTION_ID).use {
            PluginInputs.publishAcknowledged(fixture.old, savedInputs, reset = false)
        }
        val stateFile = File(fixture.old.stateDirectory, ".injector-inputs.json")
        val before = stateFile.readBytes()
        val next = fixture.stage { candidate, retain ->
            fixture.store.publishLocalMiui(fixture.old, candidate).also { retain() }
        }
        val reopened = requireNotNull(PluginStore(fixture.root).get(MIUI_RETENTION_ID))
        assertEquals(next, reopened)
        assertEquals(savedInputs, PluginInputs.loadValues(reopened))
        assertArrayEquals(before, File(reopened.stateDirectory, stateFile.name).readBytes())
        assertEquals(fixture.provenance, next.localProvenance)
        assertNull(next.sourcePin)
        assertEquals(fixture.old.approvalId, next.approvalId)
        assertEquals(fixture.old.stateDirectory, next.stateDirectory)
        assertTrue(next.requestedOn)
        assertEquals("saved", File(next.stateDirectory, "prior").readText())
        assertEquals("successor", File(next.directory, "hook.sh").readText())
        assertTrue(fixture.old.directory.isDirectory)
    }

    @Test fun digestMismatchAndUnretainedFailureLeaveOnlyThePredecessor() {
        val fixture = fixture()
        val changed = fixture.request(bytes = fixture.bytes.copyOf().also { it[0] = 0 })
        assertThrows(IllegalArgumentException::class.java) {
            fixture.store.stageLocalMiui(changed, fixture.provenance) { _, _ -> throw AssertionError("Unexpected handoff") }
        }
        assertThrows(IllegalStateException::class.java) {
            fixture.stage { _, _ -> error("Stopped before publication") }
        }
        assertEquals(fixture.old, PluginStore(fixture.root).get(MIUI_RETENTION_ID))
        assertEquals(listOf(fixture.old.installationId), File(fixture.root, "objects").list()!!.toList())
    }

    @Test fun recoveryRetriesFailedPostRenameIndexSyncBeforeSettlement() {
        val fixture = fixture()
        var syncs = 0
        val store = PluginStore(fixture.root, null) { index ->
            syncs++
            if (syncs < 3) throw java.io.IOException("Injected index sync failure")
            java.nio.channels.FileChannel.open(index.toPath(), java.nio.file.StandardOpenOption.READ)
                .use { it.force(true) }
        }
        lateinit var next: InstalledPlugin
        store.claimRun(MIUI_RETENTION_ID).use {
            assertThrows(java.io.IOException::class.java) {
                store.stageLocalMiui(fixture.request(), fixture.provenance) { candidate, retain ->
                    next = candidate
                    store.publishLocalMiui(fixture.old, candidate).also { retain() }
                }
            }
        }
        assertEquals(next, PluginStore(fixture.root).get(MIUI_RETENTION_ID))
        store.claimRun(MIUI_RETENTION_ID).use {
            assertThrows(IllegalStateException::class.java) {
                store.confirmLocalDurability(next.copy(approvalId = "stale"))
            }
            assertEquals(1, syncs)
            assertThrows(java.io.IOException::class.java) { store.confirmLocalDurability(next) }
            store.confirmLocalDurability(next)
        }
        assertEquals(3, syncs)
        assertEquals(next, PluginStore(fixture.root).get(MIUI_RETENTION_ID))
    }

    @Test fun lostCallbackAfterRenameKeepsPublishedObjectEvenWithoutRetain() {
        val fixture = fixture()
        lateinit var next: InstalledPlugin
        assertThrows(IllegalStateException::class.java) {
            fixture.stage { candidate, _ ->
                next = fixture.store.publishLocalMiui(fixture.old, candidate)
                error("Lost publication reply before retain")
            }
        }
        assertEquals(next, PluginStore(fixture.root).get(MIUI_RETENTION_ID))
        assertTrue(next.directory.isDirectory)
    }

    @Test fun stoppedAndAlreadyLocalPredecessorsCannotStageOrPublish() {
        val fixture = fixture()
        fixture.store.suppressRefresh(fixture.old)
        assertThrows(IllegalStateException::class.java) {
            fixture.stage { _, _ -> throw AssertionError("Unexpected handoff") }
        }
        fixture.store.resumeRefresh(fixture.old)
        assertThrows(IllegalStateException::class.java) {
            fixture.stage { candidate, _ ->
                fixture.store.suppressRefresh(fixture.old)
                fixture.store.publishLocalMiui(fixture.old, candidate)
            }
        }
        assertEquals(fixture.old.installationId, fixture.store.get(MIUI_RETENTION_ID)?.installationId)
        fixture.store.resumeRefresh(fixture.old)
        val local = fixture.stage { candidate, retain ->
            fixture.store.publishLocalMiui(fixture.old, candidate).also { retain() }
        }
        val nextProvenance = fixture.provenance.copy(predecessorGeneration = local.installationId,
            predecessorSha256 = fixture.provenance.sha256)
        assertThrows(IllegalStateException::class.java) {
            fixture.store.stageLocalMiui(nextProvenance.request(fixture.bytes), nextProvenance) { _, _ ->
                throw AssertionError("Unexpected handoff")
            }
        }
        assertThrows(IllegalStateException::class.java) {
            fixture.store.publishLocalMiui(local, local.copy(localProvenance = nextProvenance))
        }
        assertEquals(local, fixture.store.get(MIUI_RETENTION_ID))
    }

    @Test fun staleReopenedCandidateCannotReplaceNewGenerationWithSameApprovalAndState() {
        val fixture = fixture()
        val staged = fixture.stage { candidate, retain -> candidate.also { retain() } }
        fixture.store.setEnabled(MIUI_RETENTION_ID, false)
        fixture.store.claimRun(MIUI_RETENTION_ID).use {
            fixture.store.installChecked(fixture.oldBytes.inputStream(), true, fixture.old.manifest,
                fixture.old.installationId, { publish -> publish() }, fixture.old.sourcePin)
        }
        fixture.store.setEnabled(MIUI_RETENTION_ID, true)

        val reopened = PluginStore(fixture.root)
        val current = requireNotNull(reopened.get(MIUI_RETENTION_ID))
        assertNotEquals(fixture.old.installationId, current.installationId)
        assertEquals(fixture.old.sourcePin, current.sourcePin)
        assertEquals(fixture.old.approvalId, current.approvalId)
        assertEquals(fixture.old.stateDirectory, current.stateDirectory)
        assertTrue(staged.directory.isDirectory)
        reopened.claimRun(MIUI_RETENTION_ID).use {
            assertThrows(IllegalStateException::class.java) { reopened.publishLocalMiui(fixture.old, staged) }
        }
        assertEquals(current, reopened.get(MIUI_RETENTION_ID))
    }

    @Test fun processDeathEitherSideOfRenameLeavesAReadablePointer() {
        for (publish in listOf(false, true)) {
            val fixture = fixture()
            val zip = temp.newFile().apply { writeBytes(fixture.bytes) }
            val process = ProcessBuilder(
                File(System.getProperty("java.home"), "bin/java").path,
                "-cp", childClasspath(), LocalMiuiStoreCrashChild::class.java.name,
                fixture.root.path, zip.path, fixture.provenance.toJson().toString(), publish.toString(),
            ).redirectErrorStream(true).start()
            try {
                val exit = process.waitFor()
                assertEquals(process.inputStream.bufferedReader().readText(), 77, exit)
            } finally { process.destroyForcibly() }
            val reopened = requireNotNull(PluginStore(fixture.root).get(MIUI_RETENTION_ID))
            if (publish) {
                assertEquals(fixture.provenance, reopened.localProvenance)
                assertNotEquals(fixture.old.installationId, reopened.installationId)
                assertEquals("successor", File(reopened.directory, "hook.sh").readText())
            } else assertEquals(fixture.old, reopened)
            assertEquals(fixture.old.approvalId, reopened.approvalId)
            assertEquals("saved", File(reopened.stateDirectory, "prior").readText())
        }
    }

    private fun childClasspath(): String {
        val urls = generateSequence(javaClass.classLoader) { it.parent }
            .filterIsInstance<URLClassLoader>().flatMap { it.urLs.asSequence() }
        val sources = sequenceOf(javaClass, PluginStore::class.java, LocalMiuiHandoff::class.java,
            JSONObject::class.java, Unit::class.java, android.content.Context::class.java)
            .mapNotNull { it.protectionDomain.codeSource?.location }
        return (sources + urls).filter { it.protocol == "file" }.distinct()
            .joinToString(File.pathSeparator) { File(it.toURI()).path }
    }

    private fun fixture(): Fixture {
        val root = temp.newFolder()
        val store = PluginStore(root)
        val oldBytes = archive("predecessor")
        val pin = GithubReleasePin(PluginCatalog.DEFAULT_CATALOG.url, "a".repeat(40), "tag", "miui.zip",
            digest(oldBytes), "plugins/$MIUI_RETENTION_ID/plugin.json")
        val predecessor = store.installChecked(oldBytes.inputStream(), false, null, null, null, pin)
        store.setEnabled(MIUI_RETENTION_ID, true)
        val old = requireNotNull(store.get(MIUI_RETENTION_ID))
        assertEquals(pin, old.sourcePin)
        assertNull(old.localProvenance)
        assertEquals(predecessor.installationId, old.installationId)
        File(old.stateDirectory, "prior").writeText("saved")
        val bytes = archive("successor")
        val provenance = LocalPackageProvenance(digest(bytes), "b".repeat(40), old.installationId, pin.sha256,
            "test-request", UUID.randomUUID().toString(), "c".repeat(64))
        return Fixture(root, store, old, oldBytes, bytes, provenance)
    }

    private fun archive(payload: String): ByteArray {
        val json = """{"id":"$MIUI_RETENTION_ID","name":"MIUI","version":"0.1.0","description":"Fixture",
            "runtime":"shell","backend":"root","hooks":{"enable":"hook.sh","disable":"hook.sh","configure":"hook.sh"},
            "ui":{"inputs":[{"id":"input","label":"Input","type":"text","default":"example"}]}}"""
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { zip ->
            for ((path, text) in listOf("plugin.json" to json, "hook.sh" to payload)) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return buffer.toByteArray()
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private class Fixture(val root: File, val store: PluginStore, val old: InstalledPlugin, val oldBytes: ByteArray,
                          val bytes: ByteArray, val provenance: LocalPackageProvenance) {
        fun request(bytes: ByteArray = this.bytes) = provenance.request(bytes)

        fun stage(handoff: (InstalledPlugin, () -> Unit) -> InstalledPlugin): InstalledPlugin =
            store.claimRun(MIUI_RETENTION_ID).use { store.stageLocalMiui(request(), provenance, handoff) }
    }
}

private fun LocalPackageProvenance.request(bytes: ByteArray) =
    LocalMiuiHandoff(predecessorGeneration, predecessorSha256, sha256, sourceCommit, bootId, journalSha256, bytes)

internal object LocalMiuiStoreCrashChild {
    @JvmStatic fun main(args: Array<String>) {
        val store = PluginStore(File(args[0]))
        val provenance = LocalPackageProvenance.parse(JSONObject(args[2]))
        val request = provenance.request(File(args[1]).readBytes())
        val old = requireNotNull(store.get(MIUI_RETENTION_ID))
        store.claimRun(MIUI_RETENTION_ID).use {
            store.stageLocalMiui(request, provenance) { candidate, _ ->
                if (args[3].toBooleanStrict()) store.publishLocalMiui(old, candidate)
                Runtime.getRuntime().halt(77)
                error("Crash fixture did not exit")
            }
        }
    }
}
