package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import smallthingz.ui.common.CredentialFieldAction

class PhoneManagedCloudflareCredentialsTest {
    @Test fun managedFieldsHaveNoManualEditorsAndUseTwoLocalizedGroups() {
        val label: (Int) -> String = { "localized-$it" }
        val specs = phoneManagedCloudflareCredentialSpecs(label)
        assertEquals(listOf(
            PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY,
            PhoneTunnelCredentialField.CLIENT_TOKEN,
            PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR,
            PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN,
            PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL,
        ), specs.map { it.id })
        assertEquals(listOf(true, false, true, false, false), specs.map { it.startsGroup })
        assertEquals(listOf(label(PhoneTunnelCredentialSection.GENERATE.label), null,
            label(PhoneTunnelCredentialSection.READ_ONLY.label), null, null), specs.map { it.groupLabel })
        assertTrue(specs.all { !it.editable && it.maxInputLength == null })
        for (spec in specs) {
            assertEquals(label(spec.id.label), spec.label)
            assertEquals(spec.id.keyboard, spec.keyboard)
        }
    }

    @Test fun managedActionsKeepGenerationSeparateFromConnectionCopyAndReveal() {
        val actions = phoneManagedCloudflareCredentialSpecs { "label-$it" }.associate { it.id to it.id.actions }
        val generated = listOf(CredentialFieldAction.REVEAL, CredentialFieldAction.COPY, CredentialFieldAction.REROLL)
        assertEquals(generated, actions[PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY])
        assertEquals(generated, actions[PhoneTunnelCredentialField.CLIENT_TOKEN])
        assertEquals(listOf(CredentialFieldAction.REVEAL, CredentialFieldAction.COPY),
            actions[PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR])
        assertEquals(listOf(CredentialFieldAction.COPY), actions[PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN])
        assertEquals(listOf(CredentialFieldAction.COPY), actions[PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL])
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
