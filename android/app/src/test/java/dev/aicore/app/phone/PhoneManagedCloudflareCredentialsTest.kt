package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import smallthingz.ui.common.CredentialFieldAction

class PhoneManagedCloudflareCredentialsTest {
    @Test fun managedFieldsShareOneContiguousGroupWithoutRedundantHeadings() {
        val label: (Int) -> String = { "localized-$it" }
        val specs = phoneManagedCloudflareCredentialSpecs(label)
        assertEquals(listOf(
            PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY,
            PhoneTunnelCredentialField.CLIENT_TOKEN,
            PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR,
            PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN,
            PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL,
            PhoneTunnelCredentialField.CLOUDFLARE_OAUTH_CLIENT_ID,
        ), specs.map { it.id })
        assertEquals(listOf(true, false, false, false, false, false), specs.map { it.startsGroup })
        assertTrue(specs.all { it.groupLabel == null })
        assertTrue(specs.all { !it.editable && it.maxInputLength == null })
        for (spec in specs) {
            assertEquals(label(spec.id.label), spec.label)
            assertEquals(spec.id.keyboard, spec.keyboard)
        }
    }

    @Test fun managedRowsOfferCopyAndRevealWithoutIndividualRotation() {
        val actions = phoneManagedCloudflareCredentialSpecs { "label-$it" }.associate { it.id to it.id.actions }
        val generated = listOf(CredentialFieldAction.REVEAL, CredentialFieldAction.COPY)
        assertEquals(generated, actions[PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY])
        assertEquals(generated, actions[PhoneTunnelCredentialField.CLIENT_TOKEN])
        assertEquals(listOf(CredentialFieldAction.REVEAL, CredentialFieldAction.COPY),
            actions[PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR])
        assertEquals(listOf(CredentialFieldAction.COPY), actions[PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN])
        assertEquals(listOf(CredentialFieldAction.COPY), actions[PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL])
        assertEquals(listOf(CredentialFieldAction.COPY), actions[PhoneTunnelCredentialField.CLOUDFLARE_OAUTH_CLIENT_ID])
    }

    @Test fun clientIdIsAvailableOnlyForTheMatchingAppliedGeneration() {
        val values = PhoneTunnelCredentialValues()
        val config = requireNotNull(CloudflareOAuthConfig.fromFields("https://managed.example.com", "a".repeat(32)))
        val stored = StoredCloudflareOAuth.forCommit(config, null, imported = false)
        val saved = listOf("connector", config.publicOrigin, config.ownerKey)
        values.restore(TunnelProvider.CLOUDFLARE, saved)
        assertEquals(null, values.appliedCloudflareClientId(null))
        assertEquals(stored.fallbackClientId, values.appliedCloudflareClientId(stored))
        values.edit(PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY, "b".repeat(32))
        assertEquals(null, values.appliedCloudflareClientId(stored))
        values.restore(TunnelProvider.CLOUDFLARE, saved)
        values.edit(PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN, "https://second.example.com")
        assertEquals(null, values.appliedCloudflareClientId(stored))
        values.restore(TunnelProvider.CLOUDFLARE, saved)
        assertEquals(stored.fallbackClientId, values.appliedCloudflareClientId(stored))
    }

    @Test fun readOnlyPresentationPreservesInternalGeneratedUpdatesAndPositionalStorage() {
        val values = PhoneTunnelCredentialValues()
        val saved = listOf("c".repeat(9000), "https://managed.example.com", "o".repeat(300))
        values.restore(TunnelProvider.CLOUDFLARE, saved)
        assertEquals(saved, values.snapshot(TunnelProvider.CLOUDFLARE))
        val fields = listOf(PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR,
            PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN, PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY)
        val specs = phoneManagedCloudflareCredentialSpecs { "label-$it" }.associateBy { it.id }
        for (field in fields) {
            assertFalse(specs.getValue(field).editable)
            assertTrue(field.editable)
            values.edit(field, "generated-${field.name}")
        }
        assertEquals(fields.map { "generated-${it.name}" }, values.snapshot(TunnelProvider.CLOUDFLARE))
    }
}
