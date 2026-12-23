package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LocalMiuiRecoveryTest {
    private val generation = "196994f6-1773-4dce-891e-3c363b7cd361"
    private val request = LocalMiuiPendingRecovery(1600, 1651)
    private val failed = LocalMiuiRecoveryReceipt("@job/$generation/packages/1", 1600, "interval", "fail", "failed")
    private val unknown = LocalMiuiRecoveryReceipt("caller-key", 1651, "enable", "unknown",
        "MIUI Enable exited with code 1. Recovery remains unconfirmed.")

    @Test fun exactReviewedPairIsRequired() {
        assertEquals(listOf(failed.key, unknown.key), request.reviewedKeys(listOf(unknown, failed), generation))
        for (rows in listOf(emptyList(), listOf(failed), listOf(failed, unknown, unknown.copy(revision = 1652)),
            listOf(failed, failed), listOf(failed.copy(revision = 1599), unknown),
            listOf(failed.copy(event = "enable"), unknown), listOf(failed.copy(status = "success"), unknown),
            listOf(failed.copy(key = "@job/other/packages/1"), unknown),
            listOf(failed.copy(key = "@job/$generation/interval/1"), unknown),
            listOf(failed, unknown.copy(status = "fail")), listOf(failed, unknown.copy(event = "interval")),
            listOf(failed, unknown.copy(message = "MIUI Enable timed out. Recovery remains unconfirmed.")),
            listOf(failed, unknown.copy(message = unknown.message + "\n")),
            listOf(failed, unknown.copy(message = unknown.message.replace("code 1", "code 137"))))) {
            assertNull(request.reviewedKeys(rows, generation))
        }
        assertNull(request.reviewedKeys(listOf(failed, unknown), "invalid"))
    }

    @Test fun recoveryChangesFingerprintWhileOmittedRecoveryKeepsExistingFingerprint() {
        val plain = LocalMiuiHandoff(generation, MIUI_INVENTORY_PACKAGE, LOCAL_MIUI_ZIP_SHA256,
            LOCAL_MIUI_SOURCE_COMMIT, generation, "a".repeat(64), byteArrayOf())
        val recovery = LocalMiuiHandoff(generation, MIUI_INVENTORY_PACKAGE, LOCAL_MIUI_ZIP_SHA256,
            LOCAL_MIUI_SOURCE_COMMIT, generation, "a".repeat(64), byteArrayOf(), request)
        assertEquals(listOf(generation, MIUI_INVENTORY_PACKAGE, LOCAL_MIUI_ZIP_SHA256,
            LOCAL_MIUI_SOURCE_COMMIT, generation, "a".repeat(64)).joinToString("\u0000"), plain.fingerprint())
        assertNotEquals(plain.fingerprint(), recovery.fingerprint())
    }

    @Test fun strictJsonPinsAndRoundTrip() {
        assertEquals(request, LocalMiuiPendingRecovery.parse(request.toJson()))
        for (bad in listOf(
            JSONObject().put("failed_receipt_revision", 1600),
            request.toJson().put("extra", true),
            request.toJson().put("failed_receipt_revision", "1600"),
            request.toJson().put("failed_receipt_revision", 1601),
            request.toJson().put("unknown_enable_receipt_revision", 1652),
            request.toJson().put("unknown_enable_receipt_revision", 1651.5),
            request.toJson().put("unknown_enable_receipt_revision", JSONObject.NULL))) {
            assertTrue(runCatching { LocalMiuiPendingRecovery.parse(bad) }.isFailure)
        }
    }
}
