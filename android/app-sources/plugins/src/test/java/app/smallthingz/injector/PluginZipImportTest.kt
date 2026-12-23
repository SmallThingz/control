package app.smallthingz.injector

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginZipImportTest {
    @get:Rule val temp = TemporaryFolder()
    private val raw = """{"id":"zip-plugin","name":"ZIP plugin","version":"0.1.0","description":"Fixture",
        "backend":"root","runtime":"binary","hooks":{"enable":"worker","disable":"worker","configure":"worker"},
        "session":{"protocol":"stdin-lease-v1","hook":"worker"},
        "ui":{"inputs":[{"id":"limit","label":"Limit","type":"slider","min":0,"max":100,"default":80}]}}"""
    private fun archive(hook: String = "old", manifest: String = raw) = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            for ((name, text) in listOf("plugin.json" to manifest, "worker" to hook)) {
                zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
            }
        }
    }.toByteArray()

    private class Fixture(val store: PluginStore, val importer: PluginZipImport, val old: InstalledPlugin, val cache: File)
    private fun fixture(): Fixture {
        val store = PluginStore(temp.newFolder())
        val bytes = archive()
        val pin = GithubReleasePin("https://github.com/example/plugins", "a".repeat(40), "fixture", "fixture.zip",
            catalogDigest(bytes), "plugin.json")
        val old = store.installChecked(bytes.inputStream(), false, PluginManifest.parse(raw), null, null, pin)
        PluginInputs.save(store, old, mapOf("limit" to 73))
        val cache = temp.newFolder()
        return Fixture(store, PluginZipImport(store, cache), old, cache)
    }

    @Test fun duplicateSelectionOnlyReviewsThenExplicitReplacementKeepsInputsAndDropsCatalogPin() {
        val f = fixture()
        val bytes = archive("new")
        val selection = f.importer.select(bytes.inputStream())
        val review = requireNotNull(selection.review)
        assertEquals(f.old.installationId, review.installationId)
        assertEquals(f.old.installationId, f.store.get("zip-plugin")!!.installationId)
        assertEquals(f.old.sourcePin, f.store.get("zip-plugin")!!.sourcePin)
        assertEquals("old", File(f.old.directory, "worker").readText())
        assertEquals(73, PluginInputs.loadValues(requireNotNull(selection.plugin))["limit"])
        assertEquals(0, f.cache.listFiles()!!.size)
        var publications = 0
        val next = f.importer.replace(review, bytes.inputStream()) { publish ->
            f.store.claimRun("zip-plugin").use { publications++; publish() }
        }
        assertEquals(1, publications)
        assertNotEquals(f.old.installationId, next.installationId)
        assertEquals(f.old.stateDirectory, next.stateDirectory)
        assertEquals(73, PluginInputs.loadValues(next)["limit"])
        assertEquals("new", File(next.directory, "worker").readText())
        assertFalse(next.enabled)
        assertNull(next.sourcePin)
        assertFalse(next.approvedBy(f.old.approvalId))
        assertEquals("worker", next.manifest.hooks.configure)
        assertEquals(0, f.cache.listFiles()!!.size)
    }

    @Test fun changedHookBytesWithSameManifestRejectBeforePublication() {
        val f = fixture()
        val review = requireNotNull(f.importer.select(archive("reviewed").inputStream()).review)
        var publications = 0
        assertThrows(IllegalStateException::class.java) {
            f.importer.replace(review, archive("different").inputStream()) { publications++; it() }
        }
        assertEquals(0, publications)
        assertEquals(f.old.installationId, f.store.get("zip-plugin")!!.installationId)
        assertEquals(73, PluginInputs.loadValues(f.old)["limit"])
        assertEquals(0, f.cache.listFiles()!!.size)
    }

    @Test fun staleGenerationCannotOverwriteAReplacementEvenWithIdenticalReviewedBytes() {
        val f = fixture()
        val bytes = archive("reviewed")
        val review = requireNotNull(f.importer.select(bytes.inputStream()).review)
        val newer = f.store.install(archive("concurrent").inputStream(), replace = true)
        assertThrows(IllegalStateException::class.java) {
            f.importer.replace(review, bytes.inputStream()) { publish -> f.store.claimRun("zip-plugin").use { publish() } }
        }
        assertEquals(newer.installationId, f.store.get("zip-plugin")!!.installationId)
        assertEquals("concurrent", File(newer.directory, "worker").readText())
        assertEquals(73, PluginInputs.loadValues(newer)["limit"])
    }

    @Test fun publicationRechecksReceiptAdmissionAndDoesNotEraseOldStateOnFailure() {
        val f = fixture()
        val bytes = archive("reviewed")
        val review = requireNotNull(f.importer.select(bytes.inputStream()).review)
        for (status in listOf("unknown", "running", "waiting")) {
            val history = listOf(PluginReceipt("pending", "zip-plugin", "disable", status, "", 2))
            assertThrows(IllegalStateException::class.java) {
                f.importer.replace(review, bytes.inputStream()) { publish ->
                    f.store.claimRun("zip-plugin").use {
                        replacementReceiptBlock(history, restorationManaged = true)?.let { error(it) }
                        publish()
                    }
                }
            }
            assertEquals(f.old.installationId, f.store.get("zip-plugin")!!.installationId)
            assertEquals(73, PluginInputs.loadValues(f.old)["limit"])
        }
        val failedAfterUnknown = listOf(PluginReceipt("uncertain", "zip-plugin", "disable", "unknown", "", 2),
            PluginReceipt("failed", "zip-plugin", "disable", "fail", "", 3))
        assertNotNull(replacementReceiptBlock(failedAfterUnknown, restorationManaged = true))
        // A definite pre-dispatch failure alone is not an uncertain side effect.
        assertNull(replacementReceiptBlock(failedAfterUnknown.takeLast(1), restorationManaged = true))
    }

    @Test fun enabledManualReplacementIsUnavailableAndStoreRejectsEvenIfCalledDirectly() {
        val f = fixture()
        f.store.setEnabled("zip-plugin", true)
        val bytes = archive("new")
        val selection = f.importer.select(bytes.inputStream())
        val state = PluginDetailState(installed = selection.plugin, replacement = selection.review!!.manifest,
            replacementIsZip = true)
        assertFalse(state.canReviewReplacement)
        assertThrows(IllegalStateException::class.java) {
            f.importer.replace(selection.review, bytes.inputStream()) { it() }
        }
        assertEquals(f.old.installationId, f.store.get("zip-plugin")!!.installationId)
    }

    @Test fun newZipStillInstallsWithoutInventingAReplacementOrCatalogPin() {
        val store = PluginStore(temp.newFolder())
        val cache = temp.newFolder()
        val selection = PluginZipImport(store, cache).select(archive().inputStream())
        val plugin = requireNotNull(selection.plugin)
        assertNull(selection.review)
        assertNull(plugin.sourcePin)
        assertFalse(plugin.enabled)
        assertEquals(plugin.installationId, store.get("zip-plugin")!!.installationId)
        assertEquals(0, cache.listFiles()!!.size)
    }

    private class FreshFixture(val root: File, val cache: File) {
        val store = PluginStore(root)
        val importer = PluginZipImport(store, cache)
        fun detachedReview(bytes: ByteArray): PluginZipReview =
            importer.select(bytes.inputStream(), reviewNew = true).use { requireNotNull(it.review) }
        fun snapshot(): Map<String, List<Byte>?> = root.walkTopDown().associate {
            it.relativeTo(root).path to if (it.isFile) it.readBytes().toList() else null
        }
    }

    private fun freshFixture() = FreshFixture(temp.newFolder(), temp.newFolder())

    @Test fun hostedFreshReviewOwnsOnlyOneSnapshotUntilDiscardWithoutWritingStore() {
        val f = freshFixture()
        val before = f.snapshot()
        val bytes = archive("reviewed")
        val selection = f.importer.select(bytes.inputStream(), reviewNew = true)
        val review = requireNotNull(selection.review)
        assertNull(selection.plugin)
        assertNull(review.installationId)
        assertEquals(PluginManifest.parse(raw), review.manifest)
        assertEquals(catalogDigest(bytes), review.sha256)
        assertEquals(before, f.snapshot())
        assertArrayEquals(bytes, f.cache.listFiles()!!.single().readBytes())
        selection.close()
        assertTrue(f.cache.listFiles()!!.isEmpty())
        // Closing an abandoned review only releases its snapshot; a new importer sees absence.
        assertNull(PluginStore(f.root).get(review.manifest.id))
        assertEquals(before, f.snapshot())
    }

    @Test fun explicitFreshInstallPublishesOnlyTheReviewedDisabledPackage() {
        val f = freshFixture()
        val bytes = archive("reviewed")
        val review = f.detachedReview(bytes)
        val installed = f.importer.install(review, bytes.inputStream())
        assertEquals(review.manifest, installed.manifest)
        assertEquals("reviewed", File(installed.directory, "worker").readText())
        assertFalse(installed.enabled)
        assertNull(installed.sourcePin)
        assertEquals(installed, PluginStore(f.root).get(review.manifest.id))
        assertTrue(f.cache.listFiles()!!.isEmpty())
    }

    @Test fun changedSuppliedArchiveOrManifestFailsWithoutWritingStore() {
        val f = freshFixture()
        val bytes = archive("reviewed")
        val review = f.detachedReview(bytes)
        val before = f.snapshot()
        for (changed in listOf(archive("different"), archive("reviewed", raw.replace("0.1.0", "0.2.0")))) {
            assertThrows(IllegalStateException::class.java) { f.importer.install(review, changed.inputStream()) }
            assertEquals(before, f.snapshot())
            assertTrue(f.cache.listFiles()!!.isEmpty())
        }
        // Independently exercise the reviewed-manifest check even with the correct archive digest.
        val inconsistent = review.copy(manifest = PluginManifest.parse(raw.replace("0.1.0", "0.2.0")))
        assertThrows(IllegalStateException::class.java) { f.importer.install(inconsistent, bytes.inputStream()) }
        assertEquals(before, f.snapshot())
    }

    @Test fun installAppearingDuringConfirmationReadCannotBeReplacedOrLoseItsInputs() {
        val f = freshFixture()
        val bytes = archive("reviewed")
        val review = f.detachedReview(bytes)
        var competing: InstalledPlugin? = null
        // Real store publication interleaves with the confirming URI read, after review has returned.
        // No publication/admission gate is mocked and the importer may never convert this to Replace.
        val input = object : java.io.ByteArrayInputStream(bytes) {
            override fun read(target: ByteArray, offset: Int, length: Int): Int {
                if (competing == null) {
                    competing = f.store.install(archive("concurrent").inputStream()).also {
                        PluginInputs.save(f.store, it, mapOf("limit" to 61))
                    }
                }
                return super.read(target, offset, length)
            }
        }
        assertThrows(IllegalStateException::class.java) { f.importer.install(review, input) }
        val current = requireNotNull(f.store.get("zip-plugin"))
        assertEquals(requireNotNull(competing).installationId, current.installationId)
        assertEquals("concurrent", File(current.directory, "worker").readText())
        assertEquals(61, PluginInputs.loadValues(current)["limit"])
        assertFalse(current.enabled)
        assertTrue(f.cache.listFiles()!!.isEmpty())
        assertEquals(1, File(f.root, "objects").listFiles()!!.size)
    }

    @Test fun freshReviewCannotAuthorizeReplacementAndReplacementReviewCannotAuthorizeFreshInstall() {
        val fresh = freshFixture()
        val bytes = archive()
        val review = fresh.detachedReview(bytes)
        var publications = 0
        assertThrows(IllegalStateException::class.java) {
            fresh.importer.replace(review, bytes.inputStream()) { publications++; it() }
        }
        assertEquals(0, publications)
        assertTrue(fresh.store.list().isEmpty())
        val existing = fixture()
        val duplicate = existing.importer.select(bytes.inputStream(), reviewNew = true)
        assertEquals(existing.old, duplicate.plugin)
        assertEquals(existing.old.installationId, duplicate.review!!.installationId)
        assertThrows(IllegalStateException::class.java) {
            existing.importer.install(duplicate.review, bytes.inputStream())
        }
        assertEquals(existing.old, existing.store.get("zip-plugin"))
        assertEquals(73, PluginInputs.loadValues(existing.old)["limit"])
        duplicate.close()
        assertTrue(existing.cache.listFiles()!!.isEmpty())
    }

    @Test fun nonReplacingPublicationRechecksAbsenceEvenAfterStoreStagingStarts() {
        val f = freshFixture()
        val bytes = archive("reviewed")
        val review = f.detachedReview(bytes)
        assertNull(f.store.get(review.manifest.id))
        var competing: InstalledPlugin? = null
        val input = object : java.io.ByteArrayInputStream(bytes) {
            override fun read(target: ByteArray, offset: Int, length: Int): Int {
                if (competing == null) {
                    competing = f.store.install(archive("winner").inputStream()).also {
                        PluginInputs.save(f.store, it, mapOf("limit" to 64))
                    }
                }
                return super.read(target, offset, length)
            }
        }
        // Exercise the actual final Store primitive used by importer.install, with publication
        // interleaved after the early absence check. No substitute lock or publication callback.
        assertThrows(IllegalStateException::class.java) {
            f.store.installChecked(input, false, review.manifest)
        }
        val current = requireNotNull(f.store.get(review.manifest.id))
        assertEquals(requireNotNull(competing).installationId, current.installationId)
        assertEquals("winner", File(current.directory, "worker").readText())
        assertEquals(64, PluginInputs.loadValues(current)["limit"])
        assertEquals(1, File(f.root, "objects").listFiles()!!.size)
        assertFalse(f.root.listFiles()!!.any { it.name.endsWith(".zip") })
    }

    @Test fun acceptedSnapshotLeasesOutliveReviewAndLastReleaseDeletesWithoutAnotherCopy() {
        val f = freshFixture()
        val bytes = archive("snapshot")
        val selection = f.importer.select(bytes.inputStream(), reviewNew = true)
        val owner = requireNotNull(selection.archive)
        val first = owner.acquire()
        val second = owner.acquire()
        try {
            val path = f.cache.listFiles()!!.single()
            selection.close()
            selection.close()
            assertThrows(IllegalStateException::class.java) { owner.acquire() }
            assertArrayEquals(bytes, path.readBytes())
            val installed = f.importer.install(requireNotNull(selection.review), first)
            assertEquals("snapshot", File(installed.directory, "worker").readText())
            assertFalse(installed.enabled)
            first.close()
            first.close()
            assertEquals(listOf(path), f.cache.listFiles()!!.toList())
            second.close()
            assertFalse(path.exists())
        } finally { first.close(); second.close(); selection.close() }
    }

    @Test fun corruptedRetainedSnapshotRejectsWithoutStoreWritesAndStillReleases() {
        val f = freshFixture()
        val before = f.snapshot()
        f.importer.select(archive("reviewed").inputStream(), reviewNew = true).use { selection ->
            requireNotNull(selection.archive).acquire().use { lease ->
                f.cache.listFiles()!!.single().writeBytes(archive("corrupted"))
                assertThrows(IllegalStateException::class.java) {
                    f.importer.install(requireNotNull(selection.review), lease)
                }
            }
            assertEquals(before, f.snapshot())
        }
        assertTrue(f.cache.listFiles()!!.isEmpty())
    }

    @Test fun retainedDuplicateUsesOriginalSnapshotAndKeepsGenerationAndInputGuards() {
        val f = fixture()
        f.importer.select(archive("replacement").inputStream(), reviewNew = true).use { selection ->
            val review = requireNotNull(selection.review)
            requireNotNull(selection.archive).acquire().use { lease ->
                selection.close()
                val next = f.importer.replace(review, lease) { publish ->
                    f.store.claimRun("zip-plugin").use { publish() }
                }
                assertEquals("replacement", File(next.directory, "worker").readText())
                assertEquals(73, PluginInputs.loadValues(next)["limit"])
                assertEquals(f.old.stateDirectory, next.stateDirectory)
                assertFalse(next.enabled)
                assertNull(next.sourcePin)
                assertThrows(IllegalStateException::class.java) {
                    f.importer.replace(review, lease) { publish ->
                        f.store.claimRun("zip-plugin").use { publish() }
                    }
                }
                assertEquals(next, f.store.get("zip-plugin"))
            }
        }
        assertTrue(f.cache.listFiles()!!.isEmpty())
    }

    @Test fun externalStreamCloseFailureCannotStrandAnUndeliveredSnapshot() {
        val f = freshFixture()
        val before = f.snapshot()
        val input = object : java.io.ByteArrayInputStream(archive()) {
            override fun close() { throw java.io.IOException("Source close failed") }
        }
        assertThrows(java.io.IOException::class.java) { f.importer.select(input, reviewNew = true) }
        assertTrue(f.cache.listFiles()!!.isEmpty())
        assertEquals(before, f.snapshot())
    }

    @Test fun cleanupFailureCannotMaskOperationResultAndReleaseRemainsIdempotent() {
        val f = freshFixture()
        val bytes = archive("committed")
        val review = f.detachedReview(bytes)
        val path = File(f.cache, "cleanup-failure.zip").apply { writeBytes(bytes) }
        var attempts = 0
        val owner = PluginZipArchive(object : File(path.path) {
            override fun delete(): Boolean { attempts++; throw SecurityException("Fixture cleanup failure") }
        })
        val lease = owner.acquire()
        owner.close()
        assertEquals(0, attempts)
        val result = lease.use { f.importer.install(review, it) }
        assertEquals(result, f.store.get("zip-plugin"))
        assertEquals("committed", File(result.directory, "worker").readText())
        assertFalse(result.enabled)
        lease.close(); owner.close()
        assertEquals(1, attempts)
        assertThrows(IllegalStateException::class.java) { owner.acquire() }
    }
}
