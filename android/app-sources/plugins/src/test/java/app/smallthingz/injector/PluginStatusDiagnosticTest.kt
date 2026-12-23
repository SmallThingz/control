package app.smallthingz.injector

import org.junit.Assert.assertEquals
import org.junit.Test

class PluginStatusDiagnosticTest {
    @Test fun missingEvidenceDoesNotBecomeAbsent() {
        val json = PluginStatusDiagnostic(null, SupervisedSessionEvidence(false, null, false)).toJson()
        val session = json.getJSONObject("supervised_session")
        assertEquals("absent", session.getString("live_owner"))
        assertEquals("unknown", session.getString("recorded_owner"))
        assertEquals("absent", session.getString("recovery_intent"))
        for (field in listOf("running_receipt", "waiting_receipt", "historical_unknown_receipt")) {
            assertEquals("unknown", json.getString(field))
        }
    }

    @Test fun historicalUnknownIsIndependentOfCurrentActivityForCpu() {
        val json = PluginStatusDiagnostic(PluginReceiptFlags(false, false, true), null).toJson()
        assertEquals(setOf("running_receipt", "waiting_receipt", "historical_unknown_receipt"),
            json.keys().asSequence().toSet())
        assertEquals("absent", json.getString("running_receipt"))
        assertEquals("absent", json.getString("waiting_receipt"))
        assertEquals("present", json.getString("historical_unknown_receipt"))
    }

    @Test fun supervisedSessionExposesPresenceOnly() {
        val json = PluginStatusDiagnostic(PluginReceiptFlags(true, true, false),
            SupervisedSessionEvidence(false, true, true)).toJson()
        assertEquals("present", json.getString("running_receipt"))
        assertEquals("present", json.getString("waiting_receipt"))
        val session = json.getJSONObject("supervised_session")
        assertEquals(setOf("live_owner", "recorded_owner", "recovery_intent"), session.keys().asSequence().toSet())
        assertEquals("absent", session.getString("live_owner"))
        assertEquals("present", session.getString("recorded_owner"))
        assertEquals("present", session.getString("recovery_intent"))
    }
}
