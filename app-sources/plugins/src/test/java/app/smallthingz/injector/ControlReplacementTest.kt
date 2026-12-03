package app.smallthingz.injector

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ControlReplacementTest {
    @get:Rule val folder = TemporaryFolder()

    private val manifest = PluginManifest.parse("""{"id":"fixture","name":"Fixture","version":"0.1.0",
        "description":"Fixture","backend":"app","runtime":"shell","hooks":{"run":"run.sh"}}""")
    private val oldPin = GithubReleasePin("https://github.com/example/plugins", "a".repeat(40), "old", "fixture.zip", "a".repeat(64), "plugin.json")
    private val newPin = oldPin.copy(commit = "b".repeat(40), tag = "new", sha256 = "b".repeat(64))
    private val old = InstalledPlugin(manifest, File("old"), File("state"), false, oldPin)
    private val request = ControlReplacement("fixture", "old", newPin, manifest)
    private val next = old.copy(directory = File("next"), sourcePin = newPin)
    private val unknown = JSONObject().put("status", "unknown")

    @Test fun requiresExpectedGenerationPublisherAndProvenAncestry() {
        requireControlReplacementSource(old, request) { CatalogCommitRelation.AHEAD }
        for (relation in listOf(CatalogCommitRelation.BEHIND, CatalogCommitRelation.UNKNOWN)) {
            assertThrows(IllegalArgumentException::class.java) { requireControlReplacementSource(old, request) { relation } }
        }
        for (changed in listOf(old.copy(directory = File("different")), old.copy(manifest = manifest.copy(id = "other")))) {
            assertThrows(IllegalStateException::class.java) { requireControlReplacementSource(changed, request) { error("Should not compare") } }
        }
        for (pin in listOf(newPin.copy(repository = "https://github.com/other/plugins"), newPin.copy(manifestPath = "other.json"))) {
            assertThrows(IllegalArgumentException::class.java) {
                requireControlReplacementSource(old, request.copy(release = pin)) { error("Should not compare") }
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            requireControlReplacementSource(old, request.copy(release = oldPin)) { error("Should not compare") }
        }
        requireControlReplacementSource(old, request.copy(release = newPin.copy(commit = oldPin.commit))) { error("Same commit") }
        requireControlReplacementSource(old.copy(sourcePin = null), request) { error("Legacy install has no ancestry pin") }
    }

    @Test fun fingerprintBindsEveryReviewedFieldButNotObjectKeyOrder() {
        val base = JSONObject().put("request_id", "one").put("plugin_id", "fixture").put("installation_id", "old")
            .put("release", newPin.toJson()).put("manifest", JSONObject().put("id", "fixture").put("description", "reviewed"))
        val reordered = JSONObject().apply { base.keys().asSequence().toList().reversed().forEach { put(it, base.get(it)) } }
        assertEquals(replacementFingerprint(base), replacementFingerprint(reordered))
        assertEquals(replacementFingerprint(base), replacementFingerprint(JSONObject(base.toString()).put("request_id", "two")))
        for (field in listOf("repository", "commit", "tag", "asset", "sha256", "manifestPath")) {
            val changed = JSONObject(base.toString()).apply { getJSONObject("release").put(field, "different") }
            assertNotEquals(replacementFingerprint(base), replacementFingerprint(changed))
        }
        assertNotEquals(replacementFingerprint(base), replacementFingerprint(JSONObject(base.toString()).put("installation_id", "new")))
        assertNotEquals(replacementFingerprint(base), replacementFingerprint(JSONObject(base.toString()).apply {
            getJSONObject("manifest").put("description", "different")
        }))
    }

    @Test fun revokedPreparationCancelsWithoutEnteringPublication() {
        val preparing = CountDownLatch(1)
        val prepared = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        var scope: ControlAccess.Scope? = ControlAccess.Scope.MANAGE
        val inspected = File(folder.root, "inspection-started")
        val control = CatalogReplacementControl { action ->
            ControlAccess.dispatchManagement({ scope }) { action(); true } == true
        }
        var publications = 0
        try {
            val result = executor.submit<JSONObject> {
                replaceControlPackage("replace", "fixture", control, { unknown }) {
                    control.authorized { Unit } // Earlier admission cannot carry a grant across preparation.
                    preparing.countDown()
                    check(prepared.await(2, SECONDS))
                    control.inspect(ProcessBuilder("/bin/sh", "-c", "echo launched > \"\$1\"", "fixture", inspected.path))
                    control.authorized { control.committing { publications++; next } }
                }
            }
            assertTrue(preparing.await(2, SECONDS))
            executor.submit { synchronized(ControlAccess) { scope = null } }.get(2, SECONDS)
            prepared.countDown()
            assertEquals("cancelled", result.get(2, SECONDS).getString("status"))
            assertFalse(inspected.exists())
            assertEquals(0, publications)
            assertFalse(control.started)
        } finally { prepared.countDown(); executor.shutdownNow() }
    }

    @Test fun inspectionCollectionDoesNotHoldManagementLock() {
        val started = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        val release = File(folder.root, "release")
        val control = CatalogReplacementControl { action ->
            ControlAccess.dispatchManagement({ ControlAccess.Scope.MANAGE }) {
                action()
                started.countDown()
                true
            } == true
        }
        try {
            val result = executor.submit<PluginOutput> {
                control.inspect(ProcessBuilder("/bin/sh", "-c",
                    "while [ ! -f \"\$1\" ]; do sleep 0.02; done; echo inspected", "fixture", release.path))
            }
            assertTrue(started.await(2, SECONDS))
            executor.submit { synchronized(ControlAccess) { assertTrue(release.createNewFile()) } }.get(2, SECONDS)
            assertEquals("inspected\n", result.get(2, SECONDS).text)
        } finally {
            release.createNewFile()
            executor.shutdownNow()
        }
    }

    @Test fun knownAdmissionFailureAndPostCommitLossHaveDifferentReceipts() {
        val control = CatalogReplacementControl { action -> action(); true }
        assertEquals("failed", replaceControlPackage("replace", "fixture", control, { unknown }) {
            control.authorized { error("Stale generation or blocked receipt") }
        }.getString("status"))
        assertFalse(control.started)
        var calls = 0
        assertSame(unknown, replaceControlPackage("replace", "fixture", control, { unknown }) {
            control.authorized { control.committing { calls++; error("Lost after publication/admission") } }
        })
        assertEquals(1, calls)
        assertTrue(control.started)
    }

    @Test fun successfulReplacementReportsTheNewInstallation() {
        val control = CatalogReplacementControl { action -> action(); true }
        val reply = replaceControlPackage("replace", "fixture", control, { unknown }) {
            control.authorized { control.committing { next } }
        }
        assertEquals("succeeded", reply.getString("status"))
        assertEquals("next", reply.getString("installation_id"))
        assertEquals("fixture", reply.getString("plugin_id"))
    }

    @Test fun verifiedPreviousReceiptIsTerminalEvenAfterConfigureAdmission() {
        val control = CatalogReplacementControl { action -> action(); true }
        val reply = replaceControlPackage("replace", "fixture", control, { unknown }) {
            control.committing { throw CatalogReplacementNotApplied("Previous applied configuration verified.") }
        }
        assertTrue(control.started)
        assertEquals("failed", reply.getString("status"))
    }

    @Test fun lossAfterActualPointerPublicationPreservesUnknownAndExposesExactActivePin() {
        val root = folder.newFolder("plugins")
        val store = PluginStore(root)
        val initial = store.install(archive("exit 0").inputStream())
        val bytes = archive("exit 1")
        val release = newPin.copy(sha256 = catalogDigest(bytes))
        val control = CatalogReplacementControl { action -> action(); true }
        val reply = replaceControlPackage("replace", manifest.id, control, { unknown }) {
            store.installChecked(bytes.inputStream(), true, manifest, initial.installationId,
                publication = { publish ->
                    control.authorized {
                        publish()
                        error("Lost reply after installing the replacement")
                    }
                }, verifiedPin = release, beforePublication = { control.committing {} })
        }
        assertSame(unknown, reply)
        val active = requireNotNull(PluginStore(root).get(manifest.id))
        assertNotEquals(initial.installationId, active.installationId)
        assertEquals(initial.stateDirectory, active.stateDirectory)
        assertEquals(release, GithubReleasePin.parse(active.publicStatus(includeSource = true).getJSONObject("source_pin")))
        assertFalse(active.publicStatus().has("source_pin"))
    }

    @Test fun changedPresentationPayloadFailsBeforeEnteringPointerPublication() {
        val store = PluginStore(folder.newFolder("presentation"))
        val initialBytes = archive("exit 0")
        val initial = store.installChecked(initialBytes.inputStream(), false, manifest, null, null,
            oldPin.copy(sha256 = catalogDigest(initialBytes)))
        store.setEnabled(manifest.id, true)
        val candidate = archive("exit 1")
        val control = CatalogReplacementControl { action -> action(); true }
        val reply = replaceControlPackage("replace", manifest.id, control, { unknown }) {
            store.installChecked(candidate.inputStream(), true, manifest, initial.installationId,
                publication = { publish -> control.authorized(publish) },
                verifiedPin = newPin.copy(sha256 = catalogDigest(candidate)), presentationOnly = true,
                beforePublication = { control.committing {} })
        }
        assertEquals("failed", reply.getString("status"))
        assertFalse(control.started)
        assertEquals(initial.installationId, store.get(manifest.id)?.installationId)
    }

    private fun archive(hook: String): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("plugin.json"))
            zip.write("""{"id":"fixture","name":"Fixture","version":"0.1.0","description":"Fixture",
                "backend":"app","runtime":"shell","hooks":{"run":"run.sh"}}""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("run.sh"))
            zip.write(hook.toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()
}
