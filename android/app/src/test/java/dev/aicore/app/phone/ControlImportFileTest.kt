package dev.aicore.app.phone

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ControlImportFileTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun successfulReadTransfersStagedArchiveOnlyAfterStreamCloses() {
        val staging = File(temporary.root, "staging")
        var closed = false
        val source = object : ByteArrayInputStream(archive()) {
            override fun close() { closed = true }
        }
        val result = readControlImportFile(
            open = { source },
            discard = { _: File -> throw AssertionError("Successful draft discarded") },
        ) {
            assertFalse(closed)
            extract(it.readBytes(), staging)
        }
        assertTrue(closed)
        assertSame(staging, result)
        assertEquals("synthetic backup", File(result, "settings.txt").readText())
    }

    @Test fun closeFailureRemovesSuccessfullyExtractedArchiveWithoutDeliveringDraft() {
        val staging = File(temporary.root, "staging")
        val closeFailure = IOException("provider close failed")
        var removals = 0
        var delivered = false
        val source = object : ByteArrayInputStream(archive()) {
            override fun close() {
                assertTrue(File(staging, "settings.txt").isFile)
                throw closeFailure
            }
        }
        val actual = assertThrows(IOException::class.java) {
            readControlImportFile(
                open = { source },
                discard = { directory: File -> removals++; check(directory.deleteRecursively()) },
            ) { extract(it.readBytes(), staging) }
            delivered = true
        }
        assertSame(closeFailure, actual)
        assertEquals(1, removals)
        assertFalse(staging.exists())
        assertFalse(delivered)
    }

    @Test fun failedReadKeepsOriginalFailureAndDoesNotDiscardUnreturnedDraft() {
        val readFailure = IOException("invalid archive")
        val closeFailure = IOException("provider close failed")
        val source = object : ByteArrayInputStream(byteArrayOf()) {
            override fun close() { throw closeFailure }
        }
        val actual = assertThrows(IOException::class.java) {
            readControlImportFile<File>(
                open = { source },
                discard = { throw AssertionError("No draft was returned") },
            ) { throw readFailure }
        }
        assertSame(readFailure, actual)
        assertEquals(listOf(closeFailure), actual.suppressed.toList())
    }

    @Test fun failedOpenDoesNotReadOrDiscard() {
        val openFailure = IOException("provider unavailable")
        val actual = assertThrows(IOException::class.java) {
            readControlImportFile<File>(
                open = { throw openFailure },
                discard = { throw AssertionError("No draft was returned") },
            ) { throw AssertionError("No stream was opened") }
        }
        assertSame(openFailure, actual)
    }

    @Test fun cleanupFailureDoesNotReplaceProviderCloseFailure() {
        val closeFailure = IOException("provider close failed")
        val cleanupFailure = IOException("cleanup failed")
        var removals = 0
        val source = object : ByteArrayInputStream(byteArrayOf()) {
            override fun close() { throw closeFailure }
        }
        val actual = assertThrows(IOException::class.java) {
            readControlImportFile(
                open = { source },
                discard = { _: String -> removals++; throw cleanupFailure },
            ) { "staged draft" }
        }
        assertSame(closeFailure, actual)
        assertEquals(1, removals)
        assertEquals(listOf(cleanupFailure), actual.suppressed.toList())
    }

    private fun archive(): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("settings.txt"))
            zip.write("synthetic backup".toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()

    private fun extract(bytes: ByteArray, directory: File): File {
        check(directory.mkdir())
        ZipInputStream(bytes.inputStream()).use { zip ->
            check(zip.nextEntry.name == "settings.txt")
            File(directory, "settings.txt").writeBytes(zip.readBytes())
        }
        return directory
    }
}
