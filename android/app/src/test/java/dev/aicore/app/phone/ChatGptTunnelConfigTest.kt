package dev.aicore.app.phone

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatGptTunnelConfigTest {
    @Test fun savedConfigurationUsesTheExistingTunnelRecordFormat() {
        for (organization in listOf(null, "org_example")) {
            val expected = listOfNotNull("tunnel_example", "fixture-key_123", organization).joinToString("\n").toByteArray()
            val entered = requireNotNull(ChatGptTunnelConfig.fromFields("tunnel_example", "fixture-key_123", organization))
            assertArrayEquals(expected, entered.encode())
            val reopened = requireNotNull(ChatGptTunnelConfig.decode(expected + '\n'.code.toByte()))
            assertEquals(entered.tunnelId, reopened.tunnelId)
            assertEquals(entered.apiKey, reopened.apiKey)
            assertEquals(entered.organizationId, reopened.organizationId)
        }
    }

    @Test fun inputValidationCatchesMalformedAndOversizedFieldsBeforeSaving() {
        assertNull(ChatGptTunnelConfig.fromFields("example", "fixture-key", null))
        assertNull(ChatGptTunnelConfig.fromFields("tunnel_", "fixture-key", null))
        assertNull(ChatGptTunnelConfig.fromFields("tunnel_" + "x".repeat(241), "fixture-key", null))
        assertNull(ChatGptTunnelConfig.fromFields("tunnel_example", "", null))
        assertNull(ChatGptTunnelConfig.fromFields("tunnel_example", "x".repeat(4097), null))
        assertNull(ChatGptTunnelConfig.fromFields("tunnel_example", "fixture\nkey", null))
        assertNull(ChatGptTunnelConfig.fromFields("tunnel_example", "fixture-key", "org with spaces"))
        assertNull(ChatGptTunnelConfig.fromFields("tunnel_example", "fixture-key", "x".repeat(257)))
    }

    @Test fun existingRecordParserRejectsTruncationAndControlCharacters() {
        for (record in listOf("tunnel_example", "tunnel_example\r\nfixture-key", "tunnel_example\nfixture-key\norg\nextra")) {
            assertNull(ChatGptTunnelConfig.decode(record.toByteArray()))
        }
    }

    @Test fun existingConfigConsumesPrivateBootstrapWithoutOpeningIt() {
        var marked = false
        seedPrivateChatGptTunnel(alreadySeeded = false, hasConfig = true,
            readBootstrap = { error("Must not open the bundled record") },
            save = { error("Must not replace stored settings") },
            markSeeded = { marked = true })
        assertTrue(marked)

        seedPrivateChatGptTunnel(alreadySeeded = marked, hasConfig = false,
            readBootstrap = { error("Must not reopen the bundled record") },
            save = { error("Must not restore removed settings") },
            markSeeded = { error("Must not rewrite the completed marker") })
    }

    @Test fun validPrivateBootstrapSavesTheRecordAndClearsTheReadBuffer() {
        val expected = "tunnel_example\nfixture-key\norg_example\n".toByteArray()
        val bootstrap = expected.copyOf()
        var saved: ByteArray? = null
        var marked = false
        seedPrivateChatGptTunnel(false, false, { bootstrap }, { saved = it.copyOf() }, { marked = true })
        assertArrayEquals(expected, saved)
        assertArrayEquals(ByteArray(bootstrap.size), bootstrap)
        assertTrue(marked)
    }

    @Test fun invalidOrFailedPrivateBootstrapDoesNotWriteCompletionMarker() {
        val invalid = "tunnel_example\n".toByteArray()
        seedPrivateChatGptTunnel(false, false, { invalid },
            save = { error("Must not save an invalid record") },
            markSeeded = { error("Must not write completion after invalid input") })
        assertArrayEquals(ByteArray(invalid.size), invalid)

        val valid = "tunnel_example\nfixture-key\n".toByteArray()
        assertThrows(IllegalStateException::class.java) {
            seedPrivateChatGptTunnel(false, false, { valid },
                save = { error("Synthetic write failure") },
                markSeeded = { throw AssertionError("Must not write completion after a save failure") })
        }
        assertArrayEquals(ByteArray(valid.size), valid)
    }

    @Test fun interruptedMarkerWriteCanRecoverWithoutReopeningBootstrap() {
        val bootstrap = "tunnel_example\nfixture-key\n".toByteArray()
        var hasConfig = false
        assertThrows(IllegalStateException::class.java) {
            seedPrivateChatGptTunnel(false, hasConfig, { bootstrap }, { hasConfig = true },
                markSeeded = { error("Synthetic marker write failure") })
        }
        assertTrue(hasConfig)

        var marked = false
        seedPrivateChatGptTunnel(false, hasConfig,
            readBootstrap = { error("Must not reopen the bundled record") },
            save = { error("Must not rewrite stored settings") },
            markSeeded = { marked = true })
        assertTrue(marked)
    }
}
