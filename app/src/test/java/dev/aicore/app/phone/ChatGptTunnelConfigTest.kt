package dev.aicore.app.phone

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
