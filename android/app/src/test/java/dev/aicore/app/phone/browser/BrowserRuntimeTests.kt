package dev.aicore.app.phone.browser

import android.content.Intent
import android.webkit.WebChromeClient.FileChooserParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure request/result policy; no Activity, provider, camera, or permission grant is simulated as acceptance. */
class BrowserFilePickerRequestTest {
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val own = "content://owned/capture.jpg"
    private val external = "content://documents/file"

    private fun request(
        mode: Int = FileChooserParams.MODE_OPEN,
        accept: List<String> = listOf("image/*"),
        capture: Boolean = false,
        filename: String? = null,
        permission: Int = FileChooserParams.PERMISSION_MODE_READ,
        sdk: Int = 36,
    ) = browserFilePickerRequest(mode, accept, capture, filename, permission, sdk) {
        mapOf("jpg" to "image/jpeg", "png" to "image/png", "mp4" to "video/mp4", "pdf" to "application/pdf")[it]
    }

    private fun selected(
        request: BrowserFilePickerRequest,
        data: String? = null,
        clips: List<String?>? = null,
        flags: Int = read,
        output: String? = null,
        documents: (String, Int, Boolean) -> Boolean = { uri, _, _ -> uri == external },
        captureAllowed: (String) -> Boolean = { it == own },
    ) = browserSelectedFilePickerUris(request, data, clips, flags, output, documents, captureAllowed)

    @Test fun captureIsSingleOpenAndOnlyAnExplicitCompatibleImageOrVideoFamily() {
        assertEquals("image/jpeg", request(capture = true)!!.captureMimeType)
        assertEquals("image/jpeg", request(accept = listOf(".jpg"), capture = true)!!.captureMimeType)
        assertEquals("video/mp4", request(accept = listOf("video/*"), capture = true)!!.captureMimeType)
        for (accept in listOf(emptyList(), listOf("*/*"), listOf("image/png"),
            listOf("audio/*"), listOf("image/*", "video/*"))) {
            assertNull(request(accept = accept, capture = true)!!.captureMimeType)
        }
        assertNull(request(mode = FileChooserParams.MODE_OPEN_MULTIPLE, capture = true)!!.captureMimeType)
        assertNull(request(capture = false)!!.captureMimeType)
    }

    @Test fun saveUsesConcreteMimeAndRequiresWriteGrantWithoutChangingOpen() {
        val save = request(mode = FileChooserParams.MODE_SAVE, filename = "photo.png")!!
        assertEquals(BrowserFilePickerMode.SAVE, save.mode)
        assertEquals(listOf("image/png"), save.mimeTypes)
        assertEquals("photo.png", save.filenameHint)
        assertEquals(read or write, save.permissionFlags)
        assertNull(save.captureMimeType)
        assertEquals(listOf("application/pdf"), request(mode = FileChooserParams.MODE_SAVE,
            accept = listOf("application/pdf"), filename = "photo.png")!!.mimeTypes)
        assertEquals(listOf("application/octet-stream"), request(mode = FileChooserParams.MODE_SAVE,
            accept = emptyList())!!.mimeTypes)
        assertNull(request(mode = FileChooserParams.MODE_SAVE, accept = listOf("image/*")))
        assertEquals(read, request()!!.permissionFlags)
    }

    @Test fun folderAndPermissionModeAreTruthfullyVersionGated() {
        assertNull(request(mode = FileChooserParams.MODE_OPEN_FOLDER, sdk = 36))
        assertEquals(BrowserFilePickerMode.OPEN_FOLDER,
            request(mode = FileChooserParams.MODE_OPEN_FOLDER, sdk = 37)!!.mode)
        assertEquals(read, request(permission = FileChooserParams.PERMISSION_MODE_READ_WRITE, sdk = 36)!!.permissionFlags)
        assertEquals(read or write, request(permission = FileChooserParams.PERMISSION_MODE_READ_WRITE, sdk = 37)!!.permissionFlags)
        assertNull(request(permission = 99, sdk = 37))
        assertNull(request(mode = 99))
    }

    @Test fun captureNullDataUsesOnlyOwnedOutputAndRejectsSubstitution() {
        val capture = request(capture = true)!!
        assertEquals(listOf(own), selected(capture, output = own, flags = 0))
        assertEquals(listOf(own), selected(capture, data = own, clips = listOf(own), output = own, flags = 0))
        assertNull(selected(capture, data = external, output = own))
        assertNull(selected(capture, clips = listOf(external), output = own))
        assertNull(selected(capture, data = own, clips = listOf(null), output = own))
        assertNull(selected(capture, clips = listOf(own, own), output = own))
        assertNull(selected(capture, output = null))
        assertNull(selected(capture, output = own, captureAllowed = { false }))
    }

    @Test fun capturedUriCannotEnterOrdinarySelectionOrMalformedCaptureMode() {
        val open = request()!!
        assertNull(selected(open, data = external, output = own))
        assertNull(selected(open, data = own))
        assertNull(selected(request(capture = true)!!.copy(mode = BrowserFilePickerMode.SAVE), output = own))
        assertNull(selected(request(capture = true)!!.copy(captureMimeType = "audio/ogg"), output = own))
    }

    @Test fun grantsAndUriValidationBothApplyBeforeReturningSaveOrFolder() {
        val save = request(mode = FileChooserParams.MODE_SAVE, accept = listOf("application/pdf"))!!
        var calls = 0
        assertNull(selected(save, data = external, flags = read, documents = { _, _, _ -> calls++; true }))
        assertEquals(0, calls)
        assertNull(selected(save, data = external, flags = read or write, documents = { _, flags, folder ->
            calls++
            assertEquals(read or write, flags)
            assertFalse(folder)
            false // Provider says no actual grant, even though result Intent claims it.
        }))
        assertEquals(1, calls)
        assertEquals(listOf(external), selected(save, data = external, flags = read or write))
        val folder = request(mode = FileChooserParams.MODE_OPEN_FOLDER, sdk = 37)!!
        assertNotNull(selected(folder, data = external, documents = { _, flags, isTree ->
            assertEquals(read, flags)
            assertTrue(isTree)
            true
        }))
        assertNull(selected(folder, clips = listOf(external, external)))
    }

    @Test fun multipleSelectionKeepsBoundsDeduplicationAndAllUriChecks() {
        val multiple = request(mode = FileChooserParams.MODE_OPEN_MULTIPLE)!!
        assertEquals(listOf(external), selected(multiple, clips = listOf(external, external)))
        assertNull(selected(multiple, clips = emptyList()))
        assertNull(selected(multiple, clips = listOf(external, null)))
        assertNull(selected(multiple, clips = List(101) { external }))
        assertNull(selected(multiple, clips = listOf(external, own)))
        assertNull(selected(request()!!, clips = listOf(external, external)))
    }

    private class Pending(val web: Any, val capture: String)

    @Test fun navigatingAwayCancelsOnceAndLateCaptureResultCannotRepublish() {
        val web = Any()
        val retired = mutableListOf<String>()
        val pending = PendingBrowserFilePicker(Pending::web) { retired += it.capture }
        val original = Pending(web, own)
        pending.current = original
        pending.onNavigationStarted(web, sameDocument = true)
        assertTrue(pending.isCurrent(original))
        pending.onNavigationStarted(web, sameDocument = false)
        assertFalse(pending.isCurrent(original))
        pending.cancel()
        if (pending.isCurrent(original)) retired += "late delivery"
        assertEquals(listOf(own), retired)
    }
}

class BrowserFullscreenSessionTest {
    @Test
    fun hostExitRestoresBrowserBeforeCallbackAndSurvivesAReentrantHide() {
        val events = mutableListOf<String>()
        val owner = Any()
        val session = BrowserFullscreenSession<Any> { events += "restore" }
        assertTrue(session.show(owner, admitted = true) {
            events += "exit"
            assertFalse(session.dismiss(owner, requestExit = false))
        })

        assertTrue(session.dismiss())
        assertFalse(session.dismiss())
        assertFalse(session.isShowing)
        assertEquals(listOf("restore", "exit"), events)
    }

    @Test
    fun websiteExitClearsItsOwnViewWithoutRequestingAnotherExit() {
        var restored = 0
        var exitRequests = 0
        val session = BrowserFullscreenSession<Any> { restored++ }
        val activeTab = Any()
        assertTrue(session.show(activeTab, admitted = true) { exitRequests++ })

        assertFalse(session.dismiss(Any(), requestExit = false))
        assertTrue(session.isShowing)
        assertTrue(session.dismiss(activeTab, requestExit = false))
        assertFalse(session.isShowing)
        assertEquals(1, restored)
        assertEquals(0, exitRequests)
    }

    @Test
    fun sameDocumentHistoryChangesKeepFullscreenUntilItsDocumentNavigates() {
        var restored = 0
        var closed = 0
        val session = BrowserFullscreenSession<Any> { restored++ }
        val page = Any()
        assertTrue(session.show(page, admitted = true) { closed++ })

        session.navigationStarted(page, sameDocument = true)
        session.navigationStarted(page, sameDocument = true)
        session.navigationStarted(Any(), sameDocument = false)
        assertTrue(session.isShowing)
        assertEquals(0, restored)
        assertEquals(0, closed)

        session.navigationStarted(page, sameDocument = false)
        assertFalse(session.isShowing)
        assertEquals(1, restored)
        assertEquals(1, closed)
    }

    @Test
    fun backgroundAndOverlappingRequestsAreRejectedWithoutReleasingTheActiveView() {
        val events = mutableListOf<String>()
        val session = BrowserFullscreenSession<Any> { events += "restore" }
        val activeTab = Any()
        val backgroundTab = Any()

        assertFalse(session.show(backgroundTab, admitted = false) { events += "background" })
        assertFalse(session.isShowing)
        assertTrue(session.show(activeTab, admitted = true) { events += "exit active" })
        assertFalse(session.show(backgroundTab, admitted = true) { events += "overlapping" })
        assertFalse(session.dismiss(backgroundTab))
        assertTrue(session.isShowing)

        assertTrue(session.dismiss(activeTab))
        assertEquals(listOf("background", "overlapping", "restore", "exit active"), events)
    }
}
