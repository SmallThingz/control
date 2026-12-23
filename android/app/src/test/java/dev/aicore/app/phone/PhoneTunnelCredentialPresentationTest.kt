package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import smallthingz.ui.common.CredentialFieldAction

class PhoneTunnelCredentialPresentationTest {
    @Test fun localFormPreviewsTheDraftUrlAndSharesClientTokenActions() {
        val fields = phoneTunnelCredentialPresentation(TunnelProvider.LOCAL)
        val host = PhoneTunnelCredentialField.LOCAL_HOST
        val port = PhoneTunnelCredentialField.LOCAL_PORT
        val origin = PhoneTunnelCredentialField.LOCAL_PUBLIC_ORIGIN
        val token = PhoneTunnelCredentialField.LOCAL_CLIENT_TOKEN
        val url = PhoneTunnelCredentialField.LOCAL_SERVER_URL
        assertEquals(listOf(host, port, origin, token, url), fields)
        assertEquals(listOf(host, port, origin), fields.filter { it.editable })
        assertEquals(listOf(CredentialFieldAction.COPY), url.actions)
        assertTrue(token.isClientToken)
        assertEquals(listOf(CredentialFieldAction.REVEAL, CredentialFieldAction.COPY, CredentialFieldAction.REROLL), token.actions)
        val values = PhoneTunnelCredentialValues()
        val saved = listOf("127.0.0.1", "8100", "")
        values.restore(TunnelProvider.LOCAL, saved)
        assertEquals("http://127.0.0.1:8100/mcp", values.localEndpoint()?.serverUrl)
        values.edit(origin, "https://mcp.example.com")
        assertEquals("https://mcp.example.com/mcp", values.localEndpoint()?.serverUrl)
        values.edit(port, "65536")
        assertEquals(null, values.localEndpoint())
        val invalid = requireNotNull(phoneTunnelValidationFailure(mapOf(TunnelProvider.LOCAL to values.snapshot(TunnelProvider.LOCAL))))
        assertEquals(invalid.message, invalid.errorFor(port))
        assertEquals(null, invalid.errorFor(host))
        values.restore(TunnelProvider.LOCAL, saved)
        assertEquals("http://127.0.0.1:8100/mcp", values.localEndpoint()?.serverUrl)
    }

    @Test fun cloudflareSeparatesManualGeneratedAndAppliedFields() {
        val fields = phoneTunnelCredentialPresentation(TunnelProvider.CLOUDFLARE)
        assertEquals(listOf(
            PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR,
            PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN,
            PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY,
            PhoneTunnelCredentialField.CLIENT_TOKEN,
            PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL,
            PhoneTunnelCredentialField.CLOUDFLARE_OAUTH_CLIENT_ID,
        ), fields)
        assertEquals(listOf(
            PhoneTunnelCredentialSection.MANUAL_INPUTS,
            PhoneTunnelCredentialSection.MANUAL_INPUTS,
            PhoneTunnelCredentialSection.GENERATE,
            PhoneTunnelCredentialSection.GENERATE,
            PhoneTunnelCredentialSection.READ_ONLY,
            PhoneTunnelCredentialSection.READ_ONLY,
        ), fields.map { it.section })
    }

    @Test fun chatGptHasOnlyItsTwoManualInputs() {
        val fields = phoneTunnelCredentialPresentation(TunnelProvider.CHATGPT)
        assertEquals(listOf(PhoneTunnelCredentialField.CHATGPT_ID, PhoneTunnelCredentialField.CHATGPT_KEY), fields)
        assertTrue(fields.all { it.section == PhoneTunnelCredentialSection.MANUAL_INPUTS && it.editable })
        assertTrue(fields.all { it.actions == listOf(CredentialFieldAction.REVEAL, CredentialFieldAction.COPY) })
    }

    @Test fun sharedSpecsPutLocalizedHeadingsOnlyOnCategoryBoundaries() {
        val label: (Int) -> String = { "localized-$it" }
        val cloudflare = phoneTunnelCredentialSpecs(TunnelProvider.CLOUDFLARE, label)
        assertEquals(listOf(true, false, true, false, true, false), cloudflare.map { it.startsGroup })
        assertEquals(listOf(label(PhoneTunnelCredentialSection.MANUAL_INPUTS.label), null,
            label(PhoneTunnelCredentialSection.GENERATE.label), null,
            label(PhoneTunnelCredentialSection.READ_ONLY.label), null), cloudflare.map { it.groupLabel })
        assertEquals(listOf(true, true, true, false, false, false), cloudflare.map { it.editable })
        assertEquals(listOf(8193, 2049, 257, null, null, null), cloudflare.map { it.maxInputLength })
        val chatGpt = phoneTunnelCredentialSpecs(TunnelProvider.CHATGPT, label)
        assertEquals(listOf(true, false), chatGpt.map { it.startsGroup })
        assertEquals(listOf(label(PhoneTunnelCredentialSection.MANUAL_INPUTS.label), null),
            chatGpt.map { it.groupLabel })
        assertEquals(listOf(248, 4097), chatGpt.map { it.maxInputLength })
        for (spec in cloudflare + chatGpt) {
            assertEquals(label(spec.id.label), spec.label)
            assertEquals(spec.id.keyboard, spec.keyboard)
        }
    }

    @Test fun generatingDoesNotImplyEditableAndAppliedUrlOnlyCopies() {
        val owner = PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY
        val client = PhoneTunnelCredentialField.CLIENT_TOKEN
        val url = PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL
        assertTrue(owner.editable)
        assertFalse(client.editable)
        assertFalse(url.editable)
        val generatedActions = listOf(CredentialFieldAction.REVEAL, CredentialFieldAction.COPY)
        assertEquals(generatedActions, owner.actions)
        assertEquals(generatedActions, client.actions)
        assertEquals(listOf(CredentialFieldAction.COPY), url.actions)
        val values = PhoneTunnelCredentialValues()
        assertThrows(IllegalArgumentException::class.java) { values.edit(client, "synthetic-client") }
        assertThrows(IllegalArgumentException::class.java) { values.edit(url, "https://example.com/mcp") }
        assertEquals(listOf("", "", ""), values.snapshot(TunnelProvider.CLOUDFLARE))
    }

    @Test fun snapshotsPreserveChatGptTwoAndCloudflareThreeFieldContracts() {
        val values = PhoneTunnelCredentialValues()
        // Deliberately edit out of both serialization and presentation order.
        values.edit(PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY, " owner draft ")
        values.edit(PhoneTunnelCredentialField.CHATGPT_KEY, " runtime draft ")
        values.edit(PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN, "https://draft.example.com")
        values.edit(PhoneTunnelCredentialField.CHATGPT_ID, "tunnel_draft")
        values.edit(PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR, " connector draft ")
        assertEquals(listOf("tunnel_draft", " runtime draft "), values.snapshot(TunnelProvider.CHATGPT))
        assertEquals(listOf(" connector draft ", "https://draft.example.com", " owner draft "),
            values.snapshot(TunnelProvider.CLOUDFLARE))
        assertEquals(listOf(PhoneTunnelCredentialField.CHATGPT_ID, PhoneTunnelCredentialField.CHATGPT_KEY),
            PhoneTunnelCredentialField.entries.filter { it.provider == TunnelProvider.CHATGPT && it.editable })
        assertEquals(listOf(PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR,
            PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN, PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY),
            PhoneTunnelCredentialField.entries.filter { it.provider == TunnelProvider.CLOUDFLARE && it.editable })
    }

    @Test fun retainedDraftRestoresLosslesslyIncludingValuesLongerThanEditorLimits() {
        val savedChatGpt = listOf(" id ", "k".repeat(5000))
        val savedCloudflare = listOf("c".repeat(9000), "https://saved.example.com", "o".repeat(300))
        val values = PhoneTunnelCredentialValues()
        values.restore(TunnelProvider.CHATGPT, savedChatGpt)
        values.restore(TunnelProvider.CLOUDFLARE, savedCloudflare)
        assertEquals(savedChatGpt, values.snapshot(TunnelProvider.CHATGPT))
        assertEquals(savedCloudflare, values.snapshot(TunnelProvider.CLOUDFLARE))
        assertEquals(savedCloudflare[0], values[PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR])
        assertEquals(savedCloudflare[1], values[PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN])
        assertEquals(savedCloudflare[2], values[PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY])
        values.restore(TunnelProvider.CLOUDFLARE, null)
        assertEquals(listOf("", "", ""), values.snapshot(TunnelProvider.CLOUDFLARE))
        assertEquals(savedChatGpt, values.snapshot(TunnelProvider.CHATGPT))
    }

    @Test fun rejectedDraftShapeCannotPartiallyOverwriteEitherProvider() {
        val values = PhoneTunnelCredentialValues()
        values.restore(TunnelProvider.CHATGPT, listOf("saved-id", "saved-key"))
        values.restore(TunnelProvider.CLOUDFLARE, listOf("saved-connector", "saved-origin", "saved-owner"))
        for (invalid in listOf(emptyList(), listOf("one"), listOf("one", "two", "three"))) {
            assertThrows(IllegalArgumentException::class.java) { values.restore(TunnelProvider.CHATGPT, invalid) }
        }
        for (invalid in listOf(emptyList(), listOf("one", "two"), listOf("one", "two", "three", "four"))) {
            assertThrows(IllegalArgumentException::class.java) { values.restore(TunnelProvider.CLOUDFLARE, invalid) }
        }
        assertEquals(listOf("saved-id", "saved-key"), values.snapshot(TunnelProvider.CHATGPT))
        assertEquals(listOf("saved-connector", "saved-origin", "saved-owner"), values.snapshot(TunnelProvider.CLOUDFLARE))
        values.clear()
        assertEquals(listOf("", ""), values.snapshot(TunnelProvider.CHATGPT))
        assertEquals(listOf("", "", ""), values.snapshot(TunnelProvider.CLOUDFLARE))
    }
}
