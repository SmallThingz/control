package dev.aicore.app.phone.browser

import android.Manifest
import android.content.SharedPreferences
import android.webkit.PermissionRequest
import dev.aicore.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class BrowserSitePermissionTest {
    @Test
    fun permissionPromptNamesTheRequestedCapabilities() {
        val titles = mapOf(
            BrowserSitePermission.CAMERA to R.string.browser_site_use_camera,
            BrowserSitePermission.MICROPHONE to R.string.browser_site_use_microphone,
            BrowserSitePermission.LOCATION to R.string.browser_site_use_location,
            BrowserSitePermission.PROTECTED_MEDIA to R.string.browser_site_play_protected_media,
            BrowserSitePermission.MIDI_SYSEX to R.string.browser_site_control_midi_devices,
        )
        for (permission in BrowserSitePermission.entries) {
            assertEquals(titles.getValue(permission), browserPermissionPromptTitle(setOf(permission)))
        }
        assertEquals(R.string.browser_site_use_camera_and_microphone,
            browserPermissionPromptTitle(setOf(BrowserSitePermission.MICROPHONE, BrowserSitePermission.CAMERA)))
    }

    @Test
    fun reportsDeviceLocationOffIndependentlyOfTheAndroidAppGrant() {
        assertEquals(BrowserPermissionRecovery.DEVICE_LOCATION, browserPermissionRecovery(true, false))
        assertEquals(BrowserPermissionRecovery.DEVICE_LOCATION, browserPermissionRecovery(false, false))
        assertEquals(BrowserPermissionRecovery.APP_PERMISSION, browserPermissionRecovery(false, true))
        assertEquals(BrowserPermissionRecovery.APP_PERMISSION, browserPermissionRecovery(false, null))
        assertNull(browserPermissionRecovery(true, true))
        assertNull(browserPermissionRecovery(true, null))
    }

    @Test
    fun mapsOnlyKnownWebViewResources() {
        val camera = PermissionRequest.RESOURCE_VIDEO_CAPTURE
        val microphone = PermissionRequest.RESOURCE_AUDIO_CAPTURE
        val protectedMedia = PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
        val midi = PermissionRequest.RESOURCE_MIDI_SYSEX

        assertEquals(setOf(BrowserSitePermission.CAMERA, BrowserSitePermission.MICROPHONE),
            BrowserSitePermission.fromWebResources(arrayOf(camera, microphone)))
        assertEquals(setOf(BrowserSitePermission.PROTECTED_MEDIA),
            BrowserSitePermission.fromWebResources(arrayOf(protectedMedia)))
        assertEquals(setOf(BrowserSitePermission.MIDI_SYSEX), BrowserSitePermission.fromWebResources(arrayOf(midi)))
        assertNull(BrowserSitePermission.fromWebResources(arrayOf(camera, microphone, "future.resource")))
        assertNull(BrowserSitePermission.fromWebResources(arrayOf(camera, protectedMedia)))
        assertNull(BrowserSitePermission.fromWebResources(arrayOf(camera, camera)))
        assertNull(BrowserSitePermission.fromWebResources(emptyArray()))
    }

    @Test
    fun keepsPartialAndCanceledAndroidGrantsScopedToTheRequestedResources() {
        val camera = Manifest.permission.CAMERA
        val microphone = Manifest.permission.RECORD_AUDIO
        val combined = arrayOf(camera, microphone)

        assertTrue(BrowserSitePermission.CAMERA.acceptsAndroidResult(combined, setOf(camera)))
        assertFalse(BrowserSitePermission.MICROPHONE.acceptsAndroidResult(combined, setOf(camera)))
        assertFalse(BrowserSitePermission.CAMERA.acceptsAndroidResult(combined, emptySet()))
        assertTrue(BrowserSitePermission.CAMERA.acceptsAndroidResult(arrayOf(microphone), emptySet()))
    }

    @Test
    fun acceptsAndroidApproximateLocation() {
        val fine = Manifest.permission.ACCESS_FINE_LOCATION
        val coarse = Manifest.permission.ACCESS_COARSE_LOCATION
        assertTrue(BrowserSitePermission.LOCATION.acceptsAndroidResult(arrayOf(fine, coarse), setOf(coarse)))
        assertFalse(BrowserSitePermission.LOCATION.acceptsAndroidResult(arrayOf(fine, coarse), emptySet()))
    }

    @Test
    fun matchesOnlyTheVisibleHttpsOrigin() {
        val document = "https://media.example/lesson"
        assertEquals("https://media.example", browserPermissionOrigin(document, "https://MEDIA.example:443"))
        assertNull(browserPermissionOrigin(document, "https://media.example:8443"))
        assertNull(browserPermissionOrigin(document, "https://sub.media.example"))
        assertNull(browserPermissionOrigin(document, "http://media.example"))
        assertNull(browserPermissionOrigin(null, "https://media.example"))
    }

    @Test
    fun reservesCapacityForBothResourcesBeforeSavingACombinedBlock() {
        val origin = "https://media.example"
        val permissions = setOf(BrowserSitePermission.CAMERA, BrowserSitePermission.MICROPHONE)
        val oneSlot = (1 until maxBrowserSitePermissions).mapTo(mutableSetOf()) {
            browserSitePermissionKey("https://site$it.example", BrowserSitePermission.CAMERA)
        }
        val twoSlots = oneSlot - oneSlot.last()
        assertNull(planBrowserSitePermissionChange(oneSlot, origin, permissions, BrowserPermissionChoice.BLOCK, false))
        assertEquals(
            permissions.associate { browserSitePermissionKey(origin, it) to BrowserPermissionChoice.BLOCK.name },
            planBrowserSitePermissionChange(twoSlots, origin, permissions, BrowserPermissionChoice.BLOCK, false)?.overrides,
        )
    }

    @Test
    fun unsavedCombinedBlockTakesPrecedenceOverQueuedCameraAllowInTheDocument() {
        val origin = "https://media.example"
        val camera = BrowserSitePermission.CAMERA
        val microphone = BrowserSitePermission.MICROPHONE
        val combined = setOf(camera, microphone)
        val savedCamera = browserSitePermissionKey(origin, camera)
        val fullStore = (1 until maxBrowserSitePermissions).mapTo(mutableSetOf(savedCamera)) {
            browserSitePermissionKey("https://site$it.example", camera)
        }
        val queued = listOf(combined, setOf(camera))
        val document = BrowserDocumentPermissionDenials()

        assertFalse(document.blocks(queued[1]))
        document.block(queued[0])
        assertNull(planBrowserSitePermissionChange(fullStore, origin, queued[0], BrowserPermissionChoice.BLOCK, false))
        assertTrue(queued.all(document::blocks))
        assertFalse(document.blocks(setOf(BrowserSitePermission.LOCATION)))

        document.applySiteChoice(setOf(camera), BrowserPermissionChoice.ALLOW)
        assertFalse(document.blocks(queued[1]))
        assertTrue(document.blocks(queued[0]))
        document.clear()
        assertFalse(document.blocks(queued[0]))
    }

    @Test
    fun savedAskClearsEarlierPromptBlockOnlyForTheSelectedPermission() {
        val camera = setOf(BrowserSitePermission.CAMERA)
        val microphone = setOf(BrowserSitePermission.MICROPHONE)
        val document = BrowserDocumentPermissionDenials()
        document.block(camera + microphone)

        document.applySiteChoice(camera, BrowserPermissionChoice.BLOCK)
        assertTrue(document.blocks(camera))
        document.applySiteChoice(camera, BrowserPermissionChoice.ASK)
        assertFalse(document.blocks(camera))
        assertTrue(document.blocks(microphone))
    }

    @Test
    fun asksForNewProtectedMediaOriginsAndRetainsLegacyAllows() {
        assertEquals(BrowserPermissionChoice.ASK,
            defaultBrowserPermissionChoice(BrowserSitePermission.PROTECTED_MEDIA, legacyProtectedMediaAllowed = false))
        assertEquals(BrowserPermissionChoice.ALLOW,
            defaultBrowserPermissionChoice(BrowserSitePermission.PROTECTED_MEDIA, legacyProtectedMediaAllowed = true))
        for (permission in BrowserSitePermission.entries.filter { it != BrowserSitePermission.PROTECTED_MEDIA }) {
            assertEquals(BrowserPermissionChoice.ASK,
                defaultBrowserPermissionChoice(permission, legacyProtectedMediaAllowed = true))
        }
    }

    @Test fun savedProtectedMediaBlockWinsOverNewAskDefaultAndLegacyAllow() {
        val origin = "https://media.example"
        val key = browserSitePermissionKey(origin, BrowserSitePermission.PROTECTED_MEDIA)
        val preferences = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getString" -> if (args!![0] == key) "BLOCK" else args[1]
                "getStringSet" -> setOf(origin)
                else -> error("Unexpected preferences call: ${method.name}")
            }
        } as SharedPreferences
        assertEquals(BrowserPermissionChoice.BLOCK,
            BrowserSitePermissionStore(preferences).choice(origin, BrowserSitePermission.PROTECTED_MEDIA))
        val change = requireNotNull(planBrowserSitePermissionChange(emptySet(), origin,
            setOf(BrowserSitePermission.PROTECTED_MEDIA), BrowserPermissionChoice.BLOCK, false))
        assertEquals(mapOf(key to "BLOCK"), change.overrides)
    }

    @Test fun fullStoreRevokesLegacyMediaAllowWithoutPretendingBlockWasSaved() {
        val origin = "https://legacy.example"
        val media = BrowserSitePermission.PROTECTED_MEDIA
        val full = (1..maxBrowserSitePermissions).mapTo(mutableSetOf()) {
            browserSitePermissionKey("https://site$it.example", BrowserSitePermission.CAMERA)
        }
        val change = requireNotNull(planBrowserSitePermissionChange(full, origin,
            setOf(media), BrowserPermissionChoice.BLOCK, true))
        assertTrue(change.revokeLegacyProtectedMedia)
        assertEquals(BrowserPermissionChoice.ASK, change.appliedChoice)
        assertEquals(mapOf(browserSitePermissionKey(origin, media) to null), change.overrides)
        assertNull(planBrowserSitePermissionChange(full, origin, setOf(media), BrowserPermissionChoice.BLOCK, false))
    }
}
