package dev.aicore.app.phone.browser

import org.robolectric.RuntimeEnvironment
import java.io.File
import java.net.URI
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, manifest = Config.NONE, sdk = [35])
class BrowserDownloadPartialReceiptStoreTest {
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
}
