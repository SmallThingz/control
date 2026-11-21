package dev.aicore.app.phone

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlToolDataArchiveTest {
    @Test fun roundTripsMutableDataAndOnlyUsesDatabaseSnapshot() = fixture { root ->
        val files = directory(root, "files")
        val skills = directory(files, "skills")
        val custom = directory(skills, "custom")
        directory(custom, "empty")
        File(custom, "SKILL.md").writeText("custom")
        File(files, ".control-skills-initialized").createNewFile()
        File(files, ".control-skill-seed-orphan").createNewFile()
        File(files, "memory.json").writeText("{}")
        File(files, "memory.json.lock").createNewFile()
        File(files, topicsDatabase).writeText("uncheckpointed")
        File(files, "$topicsDatabase-wal").writeText("latest")
        val archive = File(root, "result.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            writeControlToolDataArchive(files, File(root, "snapshot"), zip, "{}".toByteArray()) { source, destination ->
                assertEquals("uncheckpointed", source.readText())
                assertFalse(destination.exists())
                destination.writeText(File(source.parentFile, "$topicsDatabase-wal").readText())
            }
        }
        ZipFile(archive).use { zip ->
            assertEquals(setOf(toolDataSettingsEntry, "skills/custom/SKILL.md", "skills/custom/empty/",
                ".control-skills-initialized", "memory.json", topicsDatabase), zip.entries().toList().map { it.name }.toSet())
        }
        val output = directory(root, "output")
        unpackControlToolDataArchive(archive, output) {}
        assertEquals("latest", File(output, topicsDatabase).readText())
        assertTrue(File(output, "skills/custom/empty").isDirectory)
    }

    @Test fun rejectsMalformedMixedAndEscapingArchives() = fixture { root ->
        for ((index, entry) in listOf("skills/../memory.json", "skills/look\\outside", "$topicsDatabase-wal",
            "browser-settings.json", "settings.json", "../outside").withIndex()) {
            val archive = archive(root, toolDataSettingsEntry, entry)
            val output = directory(root, "output-$index")
            assertThrows(IllegalArgumentException::class.java) {
                unpackControlToolDataArchive(archive, output) {}
            }
        }
        assertFalse(File(root, "outside").exists())
        val complete = archive(root, toolDataSettingsEntry)
        java.io.RandomAccessFile(complete, "rw").use { it.setLength(it.length() - 4) }
        assertThrows(Exception::class.java) { unpackControlToolDataArchive(complete, directory(root, "truncated")) {} }
    }

    @Test fun rejectsDestinationSymlinksAndExistingFiles() = fixture { root ->
        val archive = archive(root, toolDataSettingsEntry, "skills/custom/SKILL.md")
        val outside = directory(root, "outside")
        val output = directory(root, "output")
        Files.createSymbolicLink(File(output, "skills").toPath(), outside.toPath())
        assertThrows(IllegalArgumentException::class.java) { unpackControlToolDataArchive(archive, output) {} }
        assertTrue(outside.list().orEmpty().isEmpty())
        val existing = directory(root, "existing")
        File(existing, toolDataSettingsEntry).writeText("keep")
        assertThrows(IllegalArgumentException::class.java) { unpackControlToolDataArchive(archive, existing) {} }
        assertEquals("keep", File(existing, toolDataSettingsEntry).readText())
    }

    @Test fun honorsCancellationBeforeWritingAnEntry() = fixture { root ->
        val archive = archive(root, toolDataSettingsEntry)
        val output = directory(root, "output")
        assertThrows(InterruptedException::class.java) {
            unpackControlToolDataArchive(archive, output) { throw InterruptedException() }
        }
        assertTrue(output.list().orEmpty().isEmpty())
    }

    @Test fun allDataAndSidecarsReturnAfterSettingsWriteFails() = fixture { root ->
        val files = directory(root, "files")
        val pending = directory(root, "pending")
        val cache = directory(root, "cache")
        val incoming = directory(pending, toolDataPayload)
        File(files, "memory.json").writeText("old")
        File(files, topicsDatabase).writeText("old database")
        File(files, "$topicsDatabase-wal").writeText("old WAL")
        File(incoming, "memory.json").writeText("new")
        File(incoming, topicsDatabase).writeText("new database")
        File(incoming, ".control-skills-initialized").createNewFile()
        var settings = "old"
        assertThrows(IOException::class.java) {
            transactControlSettings(pending, cache, {
                captureOriginalToolData(pending, files)
                settings.toByteArray()
            }, {
                applyControlToolData(pending, files)
                assertEquals("new", File(files, "memory.json").readText())
                assertFalse(File(files, "$topicsDatabase-wal").exists())
                settings = "new"
                throw IOException("simulated settings failure")
            }, {
                rollbackControlToolData(pending, files)
                settings = it.toString(Charsets.UTF_8)
            })
        }
        assertEquals("old", settings)
        assertEquals("old", File(files, "memory.json").readText())
        assertEquals("old database", File(files, topicsDatabase).readText())
        assertEquals("old WAL", File(files, "$topicsDatabase-wal").readText())
        assertFalse(File(files, ".control-skills-initialized").exists())
        assertFalse(pending.exists())
    }

    @Test fun recoversAfterInterruptionBetweenStoreRenames() = fixture { root ->
        val files = directory(root, "files")
        val pending = directory(root, "pending")
        directory(pending, toolDataPayload)
        File(files, "memory.json").writeText("original")
        File(files, topicsDatabase).writeText("untouched")
        captureOriginalToolData(pending, files)
        val original = File(pending, "previous-tool-data/memory.json")
        Files.move(File(files, "memory.json").toPath(), original.toPath(), ATOMIC_MOVE)
        assertFalse(File(files, "memory.json").exists())
        repeat(2) { rollbackControlToolData(pending, files) }
        assertEquals("original", File(files, "memory.json").readText())
        assertEquals("untouched", File(files, topicsDatabase).readText())
    }

    @Test fun requiresNoBackgroundGrantAndNoRunningListenerForRestore() {
        assertFalse(canRestoreControlToolData(backgroundGrant = true, listenerRunning = false))
        assertFalse(canRestoreControlToolData(backgroundGrant = false, listenerRunning = true))
        assertFalse(canRestoreControlToolData(backgroundGrant = true, listenerRunning = true))
        assertTrue(canRestoreControlToolData(backgroundGrant = false, listenerRunning = false))
    }

    @Test fun failedStopPersistenceBlocksRestoreWithARecoverableGrant() {
        val grant = java.util.UUID.randomUUID()
        val saved = persistBackgroundRevocation({ error("write") }, { error("remove") }, { false })
        assertFalse(saved)
        // The local process may have stopped, while the saved grant would recover on restart.
        val stillRecoverable = backgroundGrantIsUnrevoked(grant, persisted = null)
        assertFalse(canRestoreControlToolData(backgroundGrant = stillRecoverable, listenerRunning = false))
        assertFalse(backgroundGrantIsUnrevoked(grant, persisted = grant.toString()))
    }

    private fun directory(parent: File, name: String): File =
        File(parent, name).apply { check(mkdir()) }

    private fun archive(root: File, vararg names: String): File =
        Files.createTempFile(root.toPath(), "input", ".zip").toFile().apply {
            ZipOutputStream(outputStream()).use { zip ->
                for (name in names) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write("{}".toByteArray())
                    zip.closeEntry()
                }
            }
        }

    private fun fixture(run: (File) -> Unit) {
        val root = Files.createTempDirectory("control-tool-data-test").toFile().canonicalFile
        try { run(root) } finally { removeControlTree(root) }
    }
}
