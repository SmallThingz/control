package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectRootDozeProtocolTest {
    @Test fun deniedOrUnverifiedRootCannotSendRequests() {
        val requests = mutableListOf<String>()
        val protocol = DirectRootDozeProtocol { request, _ -> requests += request; "applied" }
        assertFalse(protocol.verify(null))
        assertFalse(protocol.verify("control-idle-uid=2000"))
        assertNull(protocol.limit { true })
        assertFalse(protocol.apply(300_000) { true })
        assertTrue(requests.isEmpty())
    }

    @Test fun onlyRequestsABoundedLeaseAfterUidZeroProof() {
        val requests = mutableListOf<String>()
        val protocol = DirectRootDozeProtocol { request, _ ->
            requests += request
            if (request == "limit") "limit: max_temp_app_allowlist_duration_ms=+5m0s0ms|control-doze-read-complete" else "applied"
        }
        assertTrue(protocol.verify(ROOT_DOZE_VERIFIED))
        assertEquals(300_000L, protocol.limit { true })
        assertFalse(protocol.apply(300_001) { true })
        assertTrue(protocol.apply(300_000) { true })
        assertEquals(listOf("limit", "renew:300000"), requests)
    }

    @Test fun eofInvalidatesTheExistingRootChannel() {
        var calls = 0
        val protocol = DirectRootDozeProtocol { _, _ -> calls++; null }
        assertTrue(protocol.verify(ROOT_DOZE_VERIFIED))
        assertNull(protocol.limit { true })
        assertFalse(protocol.verified)
        assertFalse(protocol.apply(300_000) { true })
        assertEquals(1, calls)
    }

    @Test fun stopBeforeOrDuringExchangeRejectsTheRequestOrItsReceipt() {
        var running = true
        var calls = 0
        val protocol = DirectRootDozeProtocol { _, allowed ->
            assertTrue(allowed())
            calls++
            running = false
            "applied"
        }
        assertTrue(protocol.verify(ROOT_DOZE_VERIFIED))
        assertFalse(protocol.apply(300_000) { false })
        assertEquals(0, calls)
        assertFalse(protocol.apply(300_000) { running })
        assertEquals(1, calls)
    }
}
