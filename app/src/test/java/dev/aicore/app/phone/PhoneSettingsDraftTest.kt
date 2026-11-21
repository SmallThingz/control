package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSettingsDraftTest {
    @Test fun providerChangeStaysPendingUntilAppliedOrDiscarded() {
        val saved = TunnelProvider.CHATGPT
        val draft = TunnelSettingsDraft()

        assertTrue(draft.select(TunnelProvider.CLOUDFLARE, saved))
        assertEquals(TunnelProvider.CLOUDFLARE, draft.provider(saved))
        assertTrue(draft.hasProviderChange)
        assertFalse(draft.select(TunnelProvider.CLOUDFLARE, saved))

        draft.discard()
        assertEquals(saved, draft.provider(saved))
        assertFalse(draft.hasProviderChange)
        assertTrue(draft.select(TunnelProvider.CLOUDFLARE, saved))
        assertTrue(draft.select(saved, saved))
        assertFalse(draft.hasProviderChange)
    }

    @Test fun switchingProviderWaitsForItsCredentialWrite() {
        val writes = mutableListOf<String>()
        val changed = applyTunnelSettingsChange(
            TunnelProvider.CLOUDFLARE, TunnelProvider.CHATGPT,
            persistCredentials = {
                writes += "credentials"
                true
            },
            persistProvider = { writes += it.name },
            refresh = { writes += "refresh" },
        )

        assertTrue(changed)
        assertEquals(listOf("credentials", "CLOUDFLARE"), writes)
    }

    @Test fun failedWriteKeepsTheCommittedProvider() {
        val changed = applyTunnelSettingsChange(
            TunnelProvider.CLOUDFLARE, TunnelProvider.CHATGPT,
            persistCredentials = { false },
            persistProvider = { error("Provider changed after a failed credential write") },
            refresh = { error("Tunnel refreshed after a failed credential write") },
        )

        assertFalse(changed)
    }

    @Test fun sameProviderCredentialChangeRefreshesTheTunnel() {
        var refreshed = false
        val changed = applyTunnelSettingsChange(
            TunnelProvider.CHATGPT, TunnelProvider.CHATGPT,
            persistCredentials = { true },
            persistProvider = { error("Already selected") },
            refresh = { refreshed = true },
        )

        assertTrue(changed)
        assertTrue(refreshed)
    }

    @Test fun notificationDenialDoesNotPromptAgainWhenTheActivityReturns() {
        var prompted = false
        val takeAttempt = { (!prompted).also { prompted = true } }

        assertFalse(takeInitialNotificationPrompt(ready = false, granted = false, takeAttempt = takeAttempt))
        assertFalse(prompted)
        assertTrue(takeInitialNotificationPrompt(ready = true, granted = false, takeAttempt = takeAttempt))
        assertFalse(takeInitialNotificationPrompt(ready = true, granted = false, takeAttempt = takeAttempt))
    }

    @Test fun grantedNotificationsDoNotConsumeTheFirstRunRequest() {
        assertFalse(takeInitialNotificationPrompt(ready = true, granted = true) {
            error("Already granted")
        })
    }

    @Test fun replacingAKeyKeepsTheOrganizationForTheSameTunnel() {
        val stored = requireNotNull(ChatGptTunnelConfig.fromFields("tunnel_previous", "oldKey", "organization"))
        val edited = requireNotNull(ChatGptTunnelConfig.fromFields("tunnel_previous", "newKey", null))

        val combined = edited.keepOrganizationFrom(stored)

        assertEquals("newKey", combined.apiKey)
        assertEquals("organization", combined.organizationId)
    }

    @Test fun choosingANewTunnelUsesItsOwnCredential() {
        val stored = requireNotNull(ChatGptTunnelConfig.fromFields("tunnel_previous", "oldKey", "organization"))
        val edited = requireNotNull(ChatGptTunnelConfig.fromFields("tunnel_current", "newKey", null))

        val combined = edited.keepOrganizationFrom(stored)

        assertEquals("tunnel_current", combined.tunnelId)
        assertEquals(null, combined.organizationId)
    }
}
