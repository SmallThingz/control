package dev.aicore.app.phone

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonalAppsBackupTest {
    @get:Rule val temporary = TemporaryFolder()
    private val files by lazy { temporary.newFolder("files") }
    private val privateRoot by lazy { temporary.newFolder("private") }
    private val repository by lazy { PersonalAppsRepository(files, privateRoot, "/target/home") }
    private val cache by lazy { temporary.newFolder("cache") }

    private fun selection() = PersonalAppsSelection.create("owner", "ssh://git@example.test/owner/apps.git", false, "/source/home")

    private fun generation(content: String): String {
        val id = UUID.randomUUID().toString()
        val app = File(repository.previews, "$id/notes").apply { mkdirs() }
        File(app, "index.html").writeText(content)
        File(app.parentFile, ".control-preview").writeText("1")
        return id
    }

    private fun export(): File {
        val archive = File(temporary.root, UUID.randomUUID().toString() + ".zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            writeControlToolDataArchive(files, File(temporary.root, "topics-snapshot"), zip,
                "{}".toByteArray(), repository = repository, snapshotTopics = { _, _ -> error("unexpected topics") })
        }
        return archive
    }

    private fun unpack(archive: File): Pair<File, JSONObject> {
        val pending = File(privateRoot, "control-settings-restore").apply { mkdirs() }
        val payload = File(pending, toolDataPayload).apply { mkdir() }
        unpackControlToolDataArchive(archive, payload) {}
        val settings = JSONObject(File(payload, toolDataSettingsEntry).readText())
        repository.validateBackup(settings, payload)
        return pending to settings
    }

    private fun restore(pending: File, settings: JSONObject, failAfterApply: Boolean = false) {
        var previous: String? = null
        try {
            repository.withBackupRestore(pending, repository.readBackup(settings)) { transfer ->
                transfer.checkForwardResume(cache)
                transactControlSettings(pending, cache, {
                    transfer.capture()
                    "{}".toByteArray()
                }, {
                    previous = transfer.apply()
                    if (failAfterApply) throw IOException("synthetic later settings failure")
                }, { transfer.rollback() })
            }
        } finally { repository.cleanupRetiredBackups() }
        if (settings.has(personalAppsBackupKey)) repository.notifyBackupRestored(previous)
    }

    @Test fun abandonedExportPinsExpireAndRepeatedImportsRetainOnlyPreviousAndLeasedGenerations() {
        val abandoned = generation("abandoned")
        val pins = File(privateRoot, "apps-repository/exports").apply { mkdirs() }
        val abandonedPin = File(pins, UUID.randomUUID().toString()).apply { writeText(abandoned) }
        val incompletePin = File(pins, UUID.randomUUID().toString()).apply { createNewFile() }
        val leased = generation("leased")
        repository.save(selection().copy(preview = leased), null)
        val lease = repository.pin(leased, taskId = 34)
        repository.cleanupPreviews(null)
        assertFalse(abandonedPin.exists())
        assertFalse(incompletePin.exists())
        assertFalse(File(repository.previews, abandoned).exists())
        var previous = leased
        repeat(3) {
            previous = requireNotNull(repository.read()?.preview)
            val (pending, settings) = unpack(export())
            restore(pending, settings)
        }
        assertEquals(setOf(leased, previous, repository.read()!!.preview), repository.previews.list()!!.toSet())
        assertEquals(lease, repository.pin(leased, lease, taskId = 34))
    }

    @Test fun archiveRoundTripUsesFreshGenerationAndTargetCheckoutAndPreservesLeases() {
        val original = generation("published")
        repository.save(selection().copy(preview = original), null)
        val lease = repository.pin(original, taskId = 24)
        val root = File(repository.previews, original)
        File(root, ".lock").writeText("host lock")
        File(root, ".notes.origin").writeText("local identity")
        File(root, "notes/.installation").writeText("host identity")
        val review = repository.reviewStage(lease, original).apply { writeText("local review") }
        repository.publishReview(lease)
        val origins = File(privateRoot, "browser-apps/.repository-origins/$original").apply { mkdirs() }
        File(origins, "local").writeText("retain")
        val archive = export()
        ZipFile(archive).use { zip ->
            val metadata = JSONObject(zip.getInputStream(zip.getEntry(toolDataSettingsEntry)).bufferedReader().use { it.readText() })
                .getJSONObject(personalAppsBackupKey)
            assertEquals(setOf("account", "remote", "authentication"), metadata.getJSONObject("selection").keys().asSequence().toSet())
            assertFalse(zip.entries().asSequence().any { it.name.contains(".installation") || it.name.contains(".origin") ||
                it.name.contains(".lock") || it.name.contains(".control-preview") || it.name.contains("review") })
        }
        val (pending, settings) = unpack(archive)
        restore(pending, settings)
        val restored = requireNotNull(repository.read())
        assertNotEquals(original, restored.preview)
        assertTrue(restored.checkout.startsWith("/target/home/"))
        assertEquals("published", File(repository.previewDirectory(), "notes/index.html").readText())
        assertEquals("1", File(repository.previewDirectory(), ".control-preview").readText())
        assertEquals(lease, repository.pin(original, lease, taskId = 24))
        assertEquals("local review", repository.reviewArchive(lease).readText())
        assertEquals("retain", File(origins, "local").readText())
        assertTrue(root.isDirectory)
        assertFalse(review.exists())
    }

    @Test fun exportPinsItsSelectionWhileAnotherPublicationAndCleanupProceed() {
        val first = generation("first")
        val selected = selection().copy(preview = first)
        repository.save(selected, null)
        repository.withBackupSnapshot { backup, directory ->
            val second = generation("second")
            repository.save(selected.copy(preview = second), selected)
            repository.cleanupPreviews(null)
            assertEquals(first, backup.selection?.preview)
            assertEquals("first", File(directory, "notes/index.html").readText())
        }
        repository.cleanupPreviews(null)
        assertFalse(File(repository.previews, first).exists())
    }

    @Test fun oldAbsentClearAndEmptyPreviewRemainDistinct() {
        val old = generation("old")
        val selected = selection().copy(preview = old)
        repository.save(selected, null)
        val lease = repository.pin(old, taskId = 31)
        fun staged(value: PersonalAppsBackup?): Pair<File, JSONObject> {
            val pending = File(privateRoot, "control-settings-restore").apply { mkdir() }
            val payload = File(pending, toolDataPayload).apply { mkdir() }
            val settings = JSONObject()
            value?.let { settings.put(personalAppsBackupKey, it.toJson()) }
            if (value?.hasPreview == true) File(payload, personalAppsBackupRoot).mkdir()
            repository.validateBackup(settings, payload)
            return pending to settings
        }
        staged(null).let { (pending, settings) -> restore(pending, settings) }
        assertEquals(selected, repository.read())
        assertEquals(lease, repository.pin(old, lease, taskId = 31))
        staged(PersonalAppsBackup(selection(), false)).let { (pending, settings) -> restore(pending, settings) }
        assertNotNull(repository.read())
        assertNull(repository.read()?.preview)
        staged(PersonalAppsBackup(selection(), true)).let { (pending, settings) -> restore(pending, settings) }
        assertNotNull(repository.read()?.preview)
        assertEquals(listOf(".control-preview"), repository.previewDirectory()!!.list()!!.toList())
        staged(PersonalAppsBackup(null, false)).let { (pending, settings) -> restore(pending, settings) }
        assertNull(repository.read())
        assertTrue(File(repository.previews, old).isDirectory)
        assertEquals(lease, repository.pin(old, lease, taskId = 31))
    }

    @Test fun captureBeforeRollbackMarkerPreservesOriginalAndCanResumeAfterOriginalRecord() {
        val old = generation("old")
        val selected = selection().copy(preview = old)
        repository.save(selected, null)
        val lease = repository.pin(old, taskId = 32)
        val original = File(files, "apps-repository.properties").readBytes()
        for (originalRecorded in listOf(false, true)) {
            val (pending, settings) = unpack(export())
            repository.withBackupRestore(pending, repository.readBackup(settings)) { transfer -> transfer.capture() }
            assertFalse(File(pending, "rollback").exists())
            assertArrayEquals(original, File(files, "apps-repository.properties").readBytes())
            if (originalRecorded) {
                writeTransferRecord(File(pending, "original.json"), "{}".toByteArray())
                restore(pending, settings)
                assertNotEquals(old, repository.read()?.preview)
            } else {
                assertThrows(IllegalStateException::class.java) { restore(pending, settings) }
                assertEquals(selected, repository.read())
            }
            assertFalse(pending.exists())
            assertEquals(lease, repository.pin(old, lease, taskId = 32))
            assertTrue(File(repository.previews, old).isDirectory)
        }
    }

    @Test fun laterFailureRestoresExactMetadataAndRetiresOnlyImportedGeneration() {
        val old = generation("old")
        repository.save(selection().copy(preview = old), null)
        val metadata = File(files, "apps-repository.properties")
        metadata.appendText("# retain exact original bytes\n")
        val original = metadata.readBytes()
        val (pending, settings) = unpack(export())
        assertThrows(IOException::class.java) { restore(pending, settings, failAfterApply = true) }
        assertArrayEquals(original, metadata.readBytes())
        assertEquals(listOf(old), repository.previews.list()!!.toList())
        assertFalse(pending.exists())
    }

    @Test fun forwardResumeRejectsAnInterveningSelectionWithoutRestoringStaleMetadata() {
        val old = generation("old")
        val selected = selection().copy(preview = old)
        repository.save(selected, null)
        val (pending, settings) = unpack(export())
        repository.withBackupRestore(pending, repository.readBackup(settings)) { transfer -> transfer.capture() }
        writeTransferRecord(File(pending, "original.json"), "{}".toByteArray())
        val current = selected.copy(preview = generation("changed during interruption"))
        repository.save(current, selected)
        val currentBytes = File(files, "apps-repository.properties").readBytes()
        assertThrows(IOException::class.java) { restore(pending, settings, failAfterApply = true) }
        assertEquals(current, repository.read())
        assertArrayEquals(currentBytes, File(files, "apps-repository.properties").readBytes())
        assertFalse(pending.exists())
    }

    @Test fun interruptedPublicationBlocksReadersWritersAndCleanupUntilIdempotentRollback() {
        val old = generation("old")
        val selected = selection().copy(preview = old)
        repository.save(selected, null)
        val (pending, settings) = unpack(export())
        repository.withBackupRestore(pending, repository.readBackup(settings)) { transfer ->
            transfer.capture()
            writeTransferRecord(File(pending, "original.json"), "{}".toByteArray())
            writeTransferRecord(File(pending, "rollback"), byteArrayOf(1))
            transfer.apply()
        }
        assertThrows(IllegalStateException::class.java) { repository.read() }
        assertThrows(IllegalStateException::class.java) { repository.save(selection(), selected) }
        repository.cleanupPreviews(null)
        assertTrue(File(repository.previews, old).isDirectory)
        val restarted = PersonalAppsRepository(files, privateRoot, "/target/home")
        restarted.withBackupRestore(pending, restarted.readBackup(settings)) { transfer ->
            transfer.rollback()
            transfer.rollback()
        }
        assertThrows(IOException::class.java) { restore(pending, settings) }
        assertEquals(selected, restarted.read())
        assertEquals(listOf(old), repository.previews.list()!!.toList())
    }

    @Test fun rejectsOrphanMismatchedUnknownAndIdentityPayloadsBeforeRestore() {
        val payload = temporary.newFolder("payload")
        val root = File(payload, personalAppsBackupRoot)
        root.mkdir()
        assertThrows(IllegalArgumentException::class.java) { repository.validateBackup(JSONObject(), payload) }
        for (backup in listOf(PersonalAppsBackup(null, false), PersonalAppsBackup(selection(), false))) {
            assertThrows(IllegalArgumentException::class.java) {
                repository.validateBackup(JSONObject().put(personalAppsBackupKey, backup.toJson()), payload)
            }
        }
        root.delete()
        val selected = JSONObject().put(personalAppsBackupKey, PersonalAppsBackup(selection(), true).toJson())
        assertThrows(IllegalArgumentException::class.java) { repository.validateBackup(selected, payload) }
        selected.getJSONObject(personalAppsBackupKey).put("version", 2)
        assertThrows(IllegalArgumentException::class.java) { repository.validateBackup(selected, payload) }
        selected.getJSONObject(personalAppsBackupKey).put("version", 1)
        File(root, "notes").mkdirs()
        File(root, "notes/index.html").writeText("app")
        File(root, "notes/.installation").writeText("foreign identity")
        assertThrows(IllegalArgumentException::class.java) { repository.validateBackup(selected, payload) }
    }

    @Test fun archiveRejectsGitPathsAndLinksWithoutFollowingThem() {
        val archive = File(temporary.root, "unsafe.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            for (name in listOf(toolDataSettingsEntry, "personal-apps/notes/.git/config")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write("{}".toByteArray())
                zip.closeEntry()
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            unpackControlToolDataArchive(archive, temporary.newFolder("unpack")) {}
        }
        val old = generation("app")
        repository.save(selection().copy(preview = old), null)
        Files.createSymbolicLink(File(repository.previews, "$old/notes/leak.js").toPath(),
            File(temporary.root, "unavailable").toPath())
        assertThrows(IllegalArgumentException::class.java) { export() }
    }
}
