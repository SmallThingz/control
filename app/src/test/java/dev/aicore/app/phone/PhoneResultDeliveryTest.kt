package dev.aicore.app.phone

import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneResultDeliveryTest {
    @Test fun onlyAuthorizedNonemptyReportsEnterPublicationBoundary() {
        var boundaries = 0
        val packets = mutableListOf<Boolean>()
        val boundary: (JSONObject, () -> Unit) -> Unit = { _, send -> boundaries++; send() }
        PhoneResultDelivery(JSONObject("{}"), { false }, { false }, boundary).send { allowed, packet ->
            assertFalse(allowed)
            assertNull(packet)
            packets += allowed
        }
        PhoneResultDelivery(null, { true }, { true }, boundary).send { allowed, packet ->
            assertTrue(allowed)
            assertNull(packet)
            packets += allowed
        }
        assertEquals(0, boundaries)
        PhoneResultDelivery(JSONObject("{}"), { true }, { true }, boundary).send { allowed, packet ->
            assertTrue(allowed)
            assertEquals("{}", packet.toString())
            packets += allowed
        }
        assertEquals(1, boundaries)
        assertEquals(listOf(false, true, true), packets)
    }

    @Test fun revokedRetryDoesNotReenterPublicationBoundary() {
        var authorized = true
        var boundaries = 0
        val delivery = PhoneResultDelivery(JSONObject("{}"), { authorized }, { authorized },
            { _, send -> boundaries++; send() })
        assertTrue(runCatching {
            delivery.send { _, _ -> throw IOException("lost result acknowledgement") }
        }.exceptionOrNull() is IOException)
        authorized = false
        assertTrue(runCatching {
            delivery.send { _, _ -> error("Revoked report must not be sent") }
        }.exceptionOrNull() is PhoneResultAuthorizationLost)
        assertEquals(1, boundaries)
    }

    @Test fun retriesTheFrozenPacketAfterALostAcknowledgement() {
        val report = JSONObject("""{"text":"original"}""")
        val delivery = PhoneResultDelivery(report, null, { true })
        report.put("text", "changed")
        val packets = mutableListOf<String>()
        assertTrue(runCatching {
            delivery.send { allowed, packet ->
                assertTrue(allowed)
                packets += packet.toString()
                throw IOException("synthetic lost acknowledgement")
            }
        }.exceptionOrNull() is IOException)
        assertTrue(delivery.send { allowed, packet ->
            assertTrue(allowed)
            packets += packet.toString()
        })
        assertEquals(listOf("""{"text":"original"}""", """{"text":"original"}"""), packets)
    }

    @Test fun withdrawnAuthorizationCannotSendTheOldReportOrASubstitute() {
        var authorized = true
        val delivery = PhoneResultDelivery(JSONObject("""{"text":"private"}"""), null, { authorized })
        assertTrue(runCatching {
            delivery.send { _, _ -> throw IOException() }
        }.exceptionOrNull() is IOException)
        authorized = false
        assertTrue(runCatching {
            delivery.send { _, _ -> error("A repeat may not send after authorization loss") }
        }.exceptionOrNull() is PhoneResultAuthorizationLost)
    }

    @Test fun deniedFirstSendCanOnlyRepeatTheSameContentFreeReceipt() {
        var authorized = false
        val delivery = PhoneResultDelivery(JSONObject("""{"text":"private"}"""), { authorized }, { authorized })
        assertTrue(runCatching {
            delivery.send { allowed, packet ->
                assertFalse(allowed)
                assertNull(packet)
                throw IOException()
            }
        }.exceptionOrNull() is IOException)
        authorized = true
        assertFalse(delivery.send { allowed, packet ->
            assertFalse(allowed)
            assertNull(packet)
        })
    }

    @Test fun sensitiveReportWithoutAnExplicitRetryGuardCannotBeSentAgain() {
        val delivery = PhoneResultDelivery(JSONObject("""{"text":"private"}"""), null, null)
        assertTrue(runCatching {
            delivery.send { _, _ -> throw IOException() }
        }.exceptionOrNull() is IOException)
        assertTrue(runCatching {
            delivery.send { _, _ -> error("An unguarded report may not be resent") }
        }.exceptionOrNull() is PhoneResultAuthorizationLost)
    }
}
