package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSettingsDraftTest {
    @Test fun populatedCredentialsStayCleanAndUndoRestoresSavedValues() {
        val saved = mapOf(
            TunnelProvider.CHATGPT to listOf("tunnel_synthetic", "syntheticRuntime"),
            TunnelProvider.CLOUDFLARE to listOf("syntheticConnector"),
        )
        val fields = saved.toMutableMap()
        val draft = TunnelSettingsDraft(
            { tunnelInputsChanged(saved.getValue(it), fields.getValue(it)) },
            { fields[it] = saved.getValue(it) },
        )

        assertFalse(draft.isDirty())
        assertFalse(draft.canApply(TunnelProvider.CHATGPT))
        assertTrue(draft.select(TunnelProvider.CLOUDFLARE, TunnelProvider.CHATGPT))
        draft.applied(TunnelProvider.CLOUDFLARE)
        assertEquals(saved, fields)
        assertFalse(draft.isDirty())

        fields[TunnelProvider.CHATGPT] = listOf("tunnel_synthetic", "")
        assertTrue(draft.isDirty())
        draft.discard()
        assertEquals(saved, fields)
        assertFalse(draft.isDirty())
    }

    @Test fun providerChangeStaysPendingUntilAppliedOrDiscarded() {
        val saved = TunnelProvider.CHATGPT
        val draft = TunnelSettingsDraft({ false }) {}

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

    @Test fun applyingOneProviderKeepsTheOtherProvidersDraftUntilUndo() {
        var saved = TunnelProvider.CLOUDFLARE
        val credentials = mutableMapOf(TunnelProvider.CLOUDFLARE to "connectorDraft")
        val draft = TunnelSettingsDraft(credentials::containsKey) { credentials.remove(it) }

        assertTrue(draft.select(TunnelProvider.CHATGPT, saved))
        credentials[TunnelProvider.CHATGPT] = "runtimeDraft"
        assertTrue(draft.select(TunnelProvider.CLOUDFLARE, saved))
        assertEquals("connectorDraft", credentials[draft.provider(saved)])
        assertTrue(draft.select(TunnelProvider.CHATGPT, saved))
        assertEquals("runtimeDraft", credentials[draft.provider(saved)])

        val provider = draft.provider(saved)
        val writes = mutableMapOf<TunnelProvider, String>()
        assertTrue(applyTunnelSettingsChange(
            provider, saved,
            persistCredentials = {
                writes[provider] = credentials.getValue(provider)
                true
            },
            persistProvider = { saved = it },
            refresh = { error("Provider selection did not change") },
        ))
        draft.applied(provider)

        assertEquals(TunnelProvider.CHATGPT, saved)
        assertEquals(mapOf(TunnelProvider.CHATGPT to "runtimeDraft"), writes)
        assertFalse(draft.hasProviderChange)
        assertTrue(draft.isDirty())
        assertFalse(draft.canApply(saved))
        assertTrue(draft.select(TunnelProvider.CLOUDFLARE, saved))
        assertTrue(draft.canApply(saved))
        assertEquals("connectorDraft", credentials[draft.provider(saved)])

        draft.discard()
        assertEquals(TunnelProvider.CHATGPT, draft.provider(saved))
        assertTrue(credentials.isEmpty())
        assertFalse(draft.isDirty())
    }

    @Test fun pickerHandoffKeepsPrivateDraftUntilAnOrdinaryPause() {
        val saved = TunnelProvider.CHATGPT
        val credentials = mutableMapOf(
            TunnelProvider.CHATGPT to "runtimeDraft",
            TunnelProvider.CLOUDFLARE to "connectorDraft",
        )
        val draft = TunnelSettingsDraft(credentials::containsKey) { credentials.remove(it) }
        assertTrue(draft.select(TunnelProvider.CLOUDFLARE, saved))

        draft.onPause(retainDraft = true)
        assertEquals(TunnelProvider.CLOUDFLARE, draft.provider(saved))
        assertEquals("connectorDraft", credentials[TunnelProvider.CLOUDFLARE])
        assertEquals("runtimeDraft", credentials[TunnelProvider.CHATGPT])

        draft.onPause(retainDraft = false)
        assertEquals(saved, draft.provider(saved))
        assertTrue(credentials.isEmpty())
        assertFalse(draft.isDirty())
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
