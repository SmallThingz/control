package dev.aicore.app.phone

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class ControlBrowserArchiveTest {
    @Test fun unpacksBrowserFilesAndManifest() = withDirectory { directory ->
        val bytes = byteArrayOf(1, 2, 3)
        val archive = archive(directory, "app_webview/Default/data" to bytes, "browser-settings.json" to "{}".toByteArray())
        val output = File(directory, "output").apply { mkdir() }
        unpackControlBrowserArchive(archive, output) {}
        assertArrayEquals(bytes, File(output, "app_webview/Default/data").readBytes())
    }

    @Test fun rejectsUnexpectedEntriesTraversalAndMissingManifest() = withDirectory { directory ->
        for (entry in listOf("/absolute", "../outside", "app_webview/../../outside", "app_webview/./value", "other/file", "app_webview/a\\b")) {
            assertFalse(safeProfileEntry(entry))
        }
        val archive = archive(directory, "app_webview/missing-manifest" to byteArrayOf(0))
        val output = File(directory, "output").apply { mkdir() }
        assertThrows(IllegalArgumentException::class.java) { unpackControlBrowserArchive(archive, output) {} }
    }

    @Test fun requiresCompleteZipAndBoundsExpandedBytes() = withDirectory { directory ->
        val file = archive(directory, "browser-settings.json" to ByteArray(4))
        java.io.RandomAccessFile(file, "rw").use { it.setLength(it.length() - 8) }
        val output = File(directory, "output").apply { mkdir() }
        assertThrows(Exception::class.java) { unpackControlBrowserArchive(file, output) {} }
        assertThrows(IllegalArgumentException::class.java) {
            copyControlBytes(ByteArray(5).inputStream(), ByteArrayOutputStream(), 4, {})
        }
    }

    @Test fun rejectsDuplicatesAndHonorsCancellationDuringStaging() = withDirectory { directory ->
        val first = "app_webview/first"
        val second = "app_webview/other"
        val file = archive(directory, first to byteArrayOf(1), second to byteArrayOf(2),
            "browser-settings.json" to "{}".toByteArray())
        val zip = file.readBytes()
        for (index in 0..zip.size - second.length) {
            if (second.indices.all { zip[index + it] == second[it].code.toByte() }) {
                first.toByteArray().copyInto(zip, index)
            }
        }
        file.writeBytes(zip)
        val output = File(directory, "out").apply { mkdir() }
        assertThrows(Exception::class.java) { unpackControlBrowserArchive(file, output) {} }
        val valid = archive(directory, first to byteArrayOf(3), "browser-settings.json" to "{}".toByteArray())
        val cancelled = File(directory, "cancelled").apply { mkdir() }
        assertThrows(InterruptedException::class.java) {
            unpackControlBrowserArchive(valid, cancelled) { throw InterruptedException() }
        }
        assertFalse(File(cancelled, first).exists())
    }

    @Test fun resumesDirectorySwapAndRetainsOriginalAfterPreferenceWriteFailure() = withDirectory { directory ->
        val pending = File(directory, "pending").apply { mkdir() }
        val incoming = File(pending, "app_webview").apply { mkdir() }
        File(incoming, "value").writeText("new")
        val live = File(directory, "live").apply { mkdir() }
        File(live, "value").writeText("old")
        // Reproduce process death between the two atomic directory renames.
        Files.move(live.toPath(), File(pending, "previous").toPath())
        assertThrows(java.io.IOException::class.java) {
            installControlProfile(pending, live) { throw java.io.IOException("synthetic write failure") }
        }
        org.junit.Assert.assertEquals("old", File(pending, "previous/value").readText())
        var applied = false
        installControlProfile(pending, live) { applied = true }
        org.junit.Assert.assertTrue(applied)
        org.junit.Assert.assertEquals("new", File(live, "value").readText())
    }

    private fun withDirectory(test: (File) -> Unit) {
        val directory = Files.createTempDirectory("control-browser-test").toFile()
        try { test(directory) } finally { directory.deleteRecursively() }
    }

    private fun archive(directory: File, vararg entries: Pair<String, ByteArray>): File {
        val archive = File(directory, "fixture.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            for ((name, contents) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(contents)
                zip.closeEntry()
            }
        }
        return archive
    }
}
