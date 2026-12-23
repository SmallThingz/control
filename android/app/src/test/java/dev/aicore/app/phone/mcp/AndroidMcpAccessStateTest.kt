package dev.aicore.app.phone.mcp

import org.junit.Assert.*
import org.junit.Test

class AndroidMcpAccessStateTest {
    @Test fun onlyExactIntegerV2ServiceMetadataAdmitsAProvider() {
        for (value in listOf(null, 0, 1, 3, "2", 2L, 2.0, true)) {
            assertFalse("Unexpected access-control metadata: $value", AndroidMcpProtocol.supportsAccessControl(value))
        }
        assertTrue(AndroidMcpProtocol.supportsAccessControl(2))
    }

    @Test fun preservesExactLongRevisionAndProviderGrantState() {
        val max = Long.MAX_VALUE
        val state = AndroidMcpProtocol.accessState("""{"revision":"$max","revoked_through":"0","granted":true}""")
        assertEquals(max, state.revision)
        assertEquals(0L, state.revokedThrough)
        assertTrue(state.granted)
        val revoked = AndroidMcpProtocol.accessState("""{"granted":false,"revision":"2","revoked_through":"2"}""")
        assertFalse(revoked.granted)
    }

    @Test fun rejectsNoncanonicalRevisionsInsteadOfRoundingOrCoercing() {
        for (revision in listOf("1", "null", "true", "\"01\"", "\"+1\"", "\"-1\"",
                "\"1.0\"", "\"9223372036854775808\"", "\" 1\"")) {
            assertThrows(AndroidMcpException::class.java) {
                AndroidMcpProtocol.accessState("""{"revision":$revision,"revoked_through":"0","granted":false}""")
            }
        }
    }

    @Test fun rejectsIncompleteAmbiguousOrInconsistentReplies() {
        val invalid = listOf(
            """{"revision":"1","granted":false}""",
            """{"revision":"1","revoked_through":"2","granted":false}""",
            """{"revision":"1","revoked_through":"1","granted":true}""",
            """{"revision":"1","revoked_through":"0","granted":"false"}""",
            """{"revision":"1","revision":"2","revoked_through":"0","granted":false}""",
            """{"revision":"1","revoked_through":"0","granted":false,"extra":0}""",
            """{"revision":"1","revoked_through":"0","granted":false} trailing""",
        )
        invalid.forEach { reply ->
            assertEquals("provider_protocol_error", assertThrows(AndroidMcpException::class.java) {
                AndroidMcpProtocol.accessState(reply)
            }.code)
        }
    }
}
