package dev.aicore.app.phone

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlExportArchiveTest {
    @Test fun successfulArchiveHasReadableEntryAndDoesNotRemoveDocument() {
        val document = ByteArrayOutputStream()
        val result = writeControlExportArchive({ document }, { throw AssertionError("Unexpected removal") }) {
            writeFixture(it)
            "complete"
        }
        assertEquals(ControlExportArchiveResult.Saved("complete"), result)
        ZipInputStream(document.toByteArray().inputStream()).use { zip ->
            assertEquals("fixture.txt", zip.nextEntry.name)
            assertEquals("synthetic contents", zip.readBytes().toString(Charsets.UTF_8))
            assertNull(zip.nextEntry)
        }
    }

    @Test fun failedArchiveOpenAttemptsToRemoveEmptyDocument() {
        var removals = 0
        val result = writeControlExportArchive(
            open = { throw IOException("open failed") },
            removeIncomplete = { removals++; true },
            write = { throw AssertionError("Unexpected write") },
        )
        assertEquals(ControlExportArchiveResult.Failed(removed = true, interrupted = false), result)
        assertEquals(1, removals)
    }

    @Test fun failedWriteReportsWhetherRemovalSucceeded() {
        var removals = 0
        var closed = false
        val destination = object : OutputStream() {
            override fun write(value: Int) { throw IOException("write failed") }
            override fun close() { closed = true }
        }
        val result = writeControlExportArchive({ destination }, {
            assertTrue(closed)
            removals++
            false
        }, ::writeFixture)
        assertEquals(ControlExportArchiveResult.Failed(removed = false, interrupted = false), result)
        assertEquals(1, removals)
    }

    @Test fun closeFailureStillRemovesIncompleteDocument() {
        var removals = 0
        val destination = object : ByteArrayOutputStream() {
            override fun close() { throw IOException("close failed") }
        }
        val result = writeControlExportArchive({ destination }, { removals++; true }, ::writeFixture)
        assertEquals(ControlExportArchiveResult.Failed(removed = true, interrupted = false), result)
        assertEquals(1, removals)
    }

    @Test fun interruptedWriteGivesCleanupAChanceAndRestoresInterrupt() {
        try {
            val document = ByteArrayOutputStream()
            val result = writeControlExportArchive({ document }, {
                assertFalse(Thread.currentThread().isInterrupted)
                document.reset()
                true
            }) {
                writeFixture(it)
                Thread.currentThread().interrupt()
            }
            assertEquals(ControlExportArchiveResult.Failed(removed = true, interrupted = true), result)
            assertTrue(Thread.currentThread().isInterrupted)
            assertEquals(0, document.size())
        } finally {
            Thread.interrupted()
        }
    }

    private fun writeFixture(zip: ZipOutputStream) {
        zip.putNextEntry(ZipEntry("fixture.txt"))
        zip.write("synthetic contents".toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }
}
