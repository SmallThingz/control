package dev.aicore.app.phone.browser

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class BrowserDeviceDownloadTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun resumeAndPublishPdfWithExactBytesAndName() {
        val job = UUID.randomUUID().toString()
        val name = "browser-test-$job.pdf"
        val bytes = "%PDF-1.4\n%%EOF\n".toByteArray()
        val total = bytes.size.toLong()
        val partial = BrowserMediaStorePartial.create(context, job, name, "application/pdf", total)
        val uri = ContentUris.withAppendedId(
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), partial.mediaId)
        val resolver = context.contentResolver
        try {
            val initial = BrowserPartialReceipt(job, partial.mediaId, "a".repeat(64), "b".repeat(64),
                "\"fixture\"", total, 0, name, "application/pdf")
            partial.openAt(initial).use {
                it.output.write(bytes, 0, 5)
                it.sync()
            }
            val checkpoint = initial.advanced(5)
            val resumed = BrowserMediaStorePartial.reopen(context, checkpoint)
            resumed.openAt(checkpoint).use {
                it.output.write(bytes, 5, bytes.size - 5)
                it.sync()
            }
            resumed.publish(checkpoint.advanced(total))
            assertArrayEquals(bytes, resolver.openInputStream(uri)!!.use { it.readBytes() })
            val columns = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.IS_PENDING)
            resolver.query(uri, columns, null, null, null)!!.use {
                assertTrue(it.moveToFirst())
                assertEquals(name, it.getString(0))
                assertEquals("application/pdf", it.getString(1))
                assertEquals(0, it.getInt(2))
            }
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test fun cameraUploadUsesPrivateOutputAndRetiresIt() {
        val capture = BrowserCaptureOutput.create(context, "image/jpeg")
        try {
            val request = BrowserFilePickerRequest(BrowserFilePickerMode.OPEN, listOf("image/jpeg"),
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION, null, "image/jpeg")
            val intent = requireNotNull(browserFilePickerIntent(request, capture.uri))
            assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, intent.action)
            assertEquals(capture.uri, intent.clipData!!.getItemAt(0).uri)
            assertFalse(capture.hasContent())
            context.contentResolver.openOutputStream(capture.uri)!!.use { it.write(byteArrayOf(1, 2, 3)) }
            assertTrue(capture.hasContent())
            assertEquals(capture.uri, browserSelectedDocuments(context, null, request, capture.uri)!!.single())
        } finally {
            capture.close()
        }
        assertFalse(capture.hasContent())
        assertThrows(java.io.FileNotFoundException::class.java) {
            context.contentResolver.openInputStream(capture.uri)?.close()
        }
    }

    @Test fun rememberInstalledHandlerAndClearChoice() {
        val name = "browser-handler-${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            val targets = BrowserExternalDownloadLink.installedTargets(context)
            val choice = BrowserDownloadPreference(prefs)
            org.junit.Assume.assumeTrue("No compatible apps installed", targets.isNotEmpty())
            run {
                choice.use(targets.first())
                val restored = BrowserDownloadPreference(prefs)
                assertEquals(targets.first(), restored.resolve(BrowserExternalDownloadLink.installedTargets(context)))
                assertNull(restored.resolve(emptyList()))
            }
            choice.useControl()
            assertTrue(BrowserDownloadPreference(prefs).builtIn)
            choice.ask()
            assertFalse(choice.builtIn)
            assertNull(choice.component)
        } finally {
            context.deleteSharedPreferences(name)
        }
    }
}
