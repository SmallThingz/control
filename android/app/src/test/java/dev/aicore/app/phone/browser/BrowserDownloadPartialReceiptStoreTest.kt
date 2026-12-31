package dev.aicore.app.phone.browser

import android.provider.MediaStore.MediaColumns
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, manifest = Config.NONE, sdk = [35])
class BrowserDownloadPartialReceiptStoreTest {
    @Test fun pendingPdfKeepsExactReceiptNameUntilPublication() {
        val receipt = BrowserPartialReceipt(UUID.randomUUID().toString(), 42L, "a".repeat(64),
            "b".repeat(64), "\"etag\"", 6, 0, "fixture.pdf", "application/pdf")
        val row = BrowserMediaStorePartial.pendingValues(receipt.job)
        assertEquals(receipt.pendingName, row.getAsString(MediaColumns.DISPLAY_NAME))
        assertEquals("application/octet-stream", row.getAsString(MediaColumns.MIME_TYPE))
        assertEquals(1, row.getAsInteger(MediaColumns.IS_PENDING).toInt())
    }

    @Test fun privateReceiptRoundTripHasNoRawLinkAndRejectsStaleMutation() {
        val context = RuntimeEnvironment.getApplication()
        val store = BrowserPartialReceiptStore(context)
        val url = URI("https://fixture.invalid/download?synthetic-token=never-persist")
        val hash = browserDownloadFingerprint(url)
        val job = UUID.randomUUID().toString()
        val receipt = BrowserPartialReceipt(job, 42L, hash, hash, "\"opaque-validator\"", 6, 0,
            "fixture.bin", "application/octet-stream")
        assertTrue(store.admits(6))
        store.checkpoint(receipt)
        val reopened = BrowserPartialReceiptStore(context)
        assertTrue(reopened.contains(receipt))
        val text = File(File(context.noBackupFilesDir, "browser-download-receipts-v1"), "$job.json").readText()
        assertTrue(text.contains(hash))
        assertFalse(text.contains(url.toASCIIString()))
        assertFalse(text.contains("synthetic-token"))
        val advanced = receipt.advanced(3)
        reopened.checkpoint(advanced)
        assertFalse(store.contains(receipt))
        assertThrows(BrowserPartialStorageUncertain::class.java) { store.checkpoint(receipt) }
        assertThrows(BrowserPartialStorageUncertain::class.java) { store.remove(receipt) }
        assertTrue(store.contains(advanced))
        reopened.remove(advanced)
        assertTrue(store.all().none { it.job == job })
    }

    @Test fun emptyReceiptReadsDoNotCreateJournalUntilFirstValidCheckpoint() {
        val context = RuntimeEnvironment.getApplication()
        val directory = File(context.noBackupFilesDir, "browser-download-receipts-v1")
        val store = BrowserPartialReceiptStore(context)
        val hash = browserDownloadFingerprint(URI("https://fixture.invalid/download"))
        val receipt = BrowserPartialReceipt(UUID.randomUUID().toString(), 42L, hash, hash, "\"opaque-validator\"", 6, 0,
            "fixture.bin", "application/octet-stream")
        fun absent() = assertFalse(Files.exists(directory.toPath(), LinkOption.NOFOLLOW_LINKS))
        absent()
        assertTrue(store.all().isEmpty())
        assertTrue(store.admits(6))
        assertFalse(store.admits(0))
        assertFalse(store.contains(receipt))
        assertThrows(BrowserPartialStorageUncertain::class.java) { store.remove(receipt) }
        assertThrows(BrowserPartialStorageUncertain::class.java) { store.checkpoint(receipt.advanced(3)) }
        absent()
        store.checkpoint(receipt)
        assertTrue(directory.isDirectory)
        assertTrue(BrowserPartialReceiptStore(context).contains(receipt))
        assertEquals(listOf(receipt), store.all())
        store.remove(receipt)
        assertTrue(store.all().isEmpty())
    }

    @Test fun nonDirectoryOrDanglingSymlinkAtJournalPathIsUncertainNotEmpty() {
        val context = RuntimeEnvironment.getApplication()
        val directory = File(context.noBackupFilesDir, "browser-download-receipts-v1")
        val store = BrowserPartialReceiptStore(context)
        val hash = browserDownloadFingerprint(URI("https://fixture.invalid/download"))
        val receipt = BrowserPartialReceipt(UUID.randomUUID().toString(), 42L, hash, hash, "\"opaque-validator\"", 6, 0,
            "fixture.bin", "application/octet-stream")
        assertFalse(Files.exists(directory.toPath(), LinkOption.NOFOLLOW_LINKS))
        fun refused() {
            assertThrows(BrowserPartialStorageUncertain::class.java) { store.all() }
            assertThrows(BrowserPartialStorageUncertain::class.java) { store.admits(6) }
            assertThrows(BrowserPartialStorageUncertain::class.java) { store.contains(receipt) }
            assertThrows(BrowserPartialStorageUncertain::class.java) { store.checkpoint(receipt) }
        }
        directory.writeText("synthetic non-directory")
        refused()
        assertEquals("synthetic non-directory", directory.readText())
        assertTrue(directory.delete())
        val absentTarget = File(context.noBackupFilesDir, "fixture-missing-journal-target")
        assertFalse(Files.exists(absentTarget.toPath(), LinkOption.NOFOLLOW_LINKS))
        Files.createSymbolicLink(directory.toPath(), absentTarget.toPath())
        try {
            refused()
            assertTrue(Files.isSymbolicLink(directory.toPath()))
            assertFalse(Files.exists(absentTarget.toPath(), LinkOption.NOFOLLOW_LINKS))
        } finally {
            Files.delete(directory.toPath())
        }
    }
}
