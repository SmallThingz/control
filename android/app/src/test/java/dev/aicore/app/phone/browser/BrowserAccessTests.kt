package dev.aicore.app.phone.browser

import android.Manifest
import android.content.SharedPreferences
import android.webkit.PermissionRequest
import androidx.webkit.WebSettingsCompat
import dev.aicore.app.R
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserCredentialSupportTest {
    @Test fun unsupportedProviderDoesNotConfigureOrReadUnsupportedApi() {
        val result = configureBrowserWebAuthentication({ false },
            { error("must not configure") }, { error("must not read") })
        assertEquals(BrowserWebAuthenticationState.UNSUPPORTED, result.state)
        assertNull(result.effectiveSupport)
        assertNull(result.failure)
    }

    @Test fun browserModeRequiresSuccessfulReadbackAfterConfiguration() {
        val calls = mutableListOf<String>()
        val result = configureBrowserWebAuthentication(
            { calls += "feature"; true }, { calls += "configure" },
            { calls += "readback"; WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER })
        assertEquals(listOf("feature", "configure", "readback"), calls)
        assertEquals(BrowserWebAuthenticationState.BROWSER_MODE_ENABLED, result.state)
        assertEquals(WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER, result.effectiveSupport)
        assertNull(result.failure)
    }

    @Test fun disabledAppAndUnknownModesAreNotReportedAsBrowserEnabled() {
        for (mode in listOf(WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_NONE,
            WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_APP, 999)) {
            val result = configureBrowserWebAuthentication({ true }, {}, { mode })
            assertEquals(BrowserWebAuthenticationState.BROWSER_MODE_NOT_ENABLED, result.state)
            assertEquals(mode, result.effectiveSupport)
        }
    }

    @Test fun featureFailureIsReportedWithoutConfiguration() {
        val result = configureBrowserWebAuthentication({ throw IllegalStateException() },
            { error("must not configure") }, { error("must not read") })
        assertEquals(BrowserWebAuthenticationState.ERROR, result.state)
        assertEquals(BrowserWebAuthenticationFailure.FEATURE_CHECK, result.failure)
        assertNull(result.effectiveSupport)
    }

    @Test fun configurationFailureDoesNotPretendReadbackSucceeded() {
        val result = configureBrowserWebAuthentication({ true }, { throw SecurityException() },
            { error("must not read") })
        assertEquals(BrowserWebAuthenticationState.ERROR, result.state)
        assertEquals(BrowserWebAuthenticationFailure.CONFIGURATION, result.failure)
        assertNull(result.effectiveSupport)
    }

    @Test fun missingReadbackImplementationIsReportedWithoutCrashingBrowser() {
        val result = configureBrowserWebAuthentication({ true }, {}, { throw NoSuchMethodError() })
        assertEquals(BrowserWebAuthenticationState.ERROR, result.state)
        assertEquals(BrowserWebAuthenticationFailure.READBACK, result.failure)
        assertNull(result.effectiveSupport)
    }
}

class BrowserPermissionPromptSessionTest {
    @Test fun acceptedDecisionIsDeliveredOnceEvenWhenCallbacksReenter() {
        for (allow in listOf(true, false)) {
            val decisions = mutableListOf<Boolean>()
            var cancellations = 0
            lateinit var prompt: BrowserPermissionPromptSession
            prompt = BrowserPermissionPromptSession(
                ownsRequest = { true }, canAnswer = { true },
                onDecision = {
                    decisions += it
                    prompt.allow()
                    prompt.block()
                    prompt.cancel()
                },
                onCancel = { cancellations++ },
            )
            if (allow) prompt.allow() else prompt.block()
            prompt.allow()
            prompt.block()
            prompt.cancel()
            assertEquals(listOf(allow), decisions)
            assertEquals(0, cancellations)
        }
    }

    @Test fun stalePromptCannotConsumeOrAuthorizeTheNextQueuedRequest() {
        val oldRequest = Any()
        val nextRequest = Any()
        var current = oldRequest
        val decisions = mutableListOf<Pair<Any, Boolean>>()
        val cancellations = mutableListOf<Any>()
        fun prompt(owner: Any) = BrowserPermissionPromptSession(
            ownsRequest = { current === owner }, canAnswer = { true },
            onDecision = { decisions += owner to it }, onCancel = { cancellations += owner },
        )
        val old = prompt(oldRequest)
        current = nextRequest
        val next = prompt(nextRequest)
        old.cancel()
        old.allow()
        old.block()
        assertTrue(decisions.isEmpty())
        assertTrue(cancellations.isEmpty())
        next.allow()
        assertEquals(listOf(nextRequest to true), decisions)
        assertTrue(cancellations.isEmpty())
    }

    @Test fun documentReplacementDeniesTheRequestWithoutPersistingAChoiceForTheOldOrigin() {
        for (replaceOrigin in listOf(false, true)) for (allow in listOf(true, false)) {
            val promptOrigin = "https://original.example"
            val promptDocument = Any()
            var currentOrigin = promptOrigin
            var currentDocument = promptDocument
            val savedChoices = mutableListOf<Pair<String, Boolean>>()
            val replies = mutableListOf<Boolean>()
            val prompt = BrowserPermissionPromptSession(
                ownsRequest = { true },
                canAnswer = { currentOrigin == promptOrigin && currentDocument === promptDocument },
                onDecision = { savedChoices += promptOrigin to it; replies += it },
                onCancel = { replies += false },
            )
            // Both cross-origin replacement and a same-origin reload invalidate consent.
            if (replaceOrigin) currentOrigin = "https://replacement.example" else currentDocument = Any()
            if (allow) prompt.allow() else prompt.block()
            currentDocument = promptDocument
            currentOrigin = promptOrigin
            prompt.allow()
            prompt.cancel()
            assertEquals(listOf(false), replies)
            assertTrue(savedChoices.isEmpty())
        }
    }

    @Test fun requestReplacementDuringAdmissionCannotDeliverAnOldDecisionOrCancellation() {
        var current = true
        var decisions = 0
        var cancellations = 0
        val prompt = BrowserPermissionPromptSession(
            ownsRequest = { current }, canAnswer = { current = false; true },
            onDecision = { decisions++ }, onCancel = { cancellations++ },
        )
        prompt.allow()
        current = true
        prompt.allow()
        prompt.cancel()
        assertEquals(0, decisions)
        assertEquals(0, cancellations)
    }

    @Test fun retirementDuringAdmissionPreventsDeliveryEvenIfAdmissionReturnsTrue() {
        var callbacks = 0
        lateinit var prompt: BrowserPermissionPromptSession
        prompt = BrowserPermissionPromptSession(
            ownsRequest = { true }, canAnswer = { prompt.close(); true },
            onDecision = { callbacks++ }, onCancel = { callbacks++ },
        )
        prompt.allow()
        prompt.cancel()
        assertEquals(0, callbacks)
    }

    @Test fun userCancellationDeniesOnceButProgrammaticDismissalIsSilent() {
        for (programmatic in listOf(true, false)) {
            var cancellations = 0
            val prompt = BrowserPermissionPromptSession(
                ownsRequest = { true }, canAnswer = { error("Cancellation does not authorize a choice") },
                onDecision = { error("No Allow or Block was chosen") }, onCancel = { cancellations++ },
            )
            if (programmatic) prompt.close() else prompt.cancel()
            prompt.cancel()
            prompt.allow()
            prompt.block()
            prompt.close()
            assertEquals(if (programmatic) 0 else 1, cancellations)
        }
    }
}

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
