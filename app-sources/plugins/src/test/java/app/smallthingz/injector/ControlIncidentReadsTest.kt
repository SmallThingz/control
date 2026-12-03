package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ControlIncidentReadsTest {
    private val incident = PluginIncident(1, "request-one", 1, "battery", "generation",
        "enable", "unknown", "Outcome unconfirmed", "Pending evidence", null, false, false)

    private fun reader(load: () -> List<PluginIncident>) = ControlAppReads(
        contextProvider = { throw AssertionError("Incident reads must not initialize plugin store or runtime") },
        incidentReader = load,
    )

    @Test fun listingUsesOneStoredSnapshotWithoutInitializingRuntimeOrPluginStore() {
        var loads = 0
        val latest = incident.copy(id = 2, receiptKey = "request-two", revision = 2)
        val reads = reader { loads++; listOf(incident, latest, incident.copy(id = 3, pluginId = "other")) }
        assertEquals(0, loads)
        val result = reads.read(PluginTool.INCIDENTS,
            JSONObject().put("plugin_id", "battery").put("grouped", false))
        assertEquals(1, loads)
        assertEquals(2, result.getInt("total"))
        val rows = result.getJSONArray("items")
        assertEquals(2L, rows.getJSONObject(0).getLong("incident_id"))
        assertEquals(1L, rows.getJSONObject(1).getLong("incident_id"))
        assertEquals("unknown", rows.getJSONObject(0).getString("status"))
        assertFalse(rows.getJSONObject(0).getBoolean("recovery_verified"))
    }

    @Test fun groupedListingPreservesAllStoredOccurrencesWithoutRecovery() {
        val result = reader { listOf(incident, incident.copy(id = 2, receiptKey = "request-two")) }
            .read(PluginTool.INCIDENTS, JSONObject())
        assertEquals(1, result.getInt("total"))
        val group = result.getJSONArray("items").getJSONObject(0)
        assertEquals(2, group.getInt("occurrence_count"))
        assertEquals(1L, group.getLong("group_id"))
        assertFalse(group.getBoolean("recovery_verified"))
    }

    @Test fun groupOccurrencesExposeOnlyReviewedExactIdsWithBoundedContinuation() {
        var loads = 0
        val rows = (1L..25L).map { incident.copy(id = it, receiptKey = "request-$it") } +
            incident.copy(id = 26, pluginId = "other")
        val reads = reader { loads++; rows }
        val first = reads.read(PluginTool.INCIDENT_OCCURRENCES, JSONObject().put("group_id", 1).put("limit", 3))
        assertEquals(25, first.getInt("total"))
        assertEquals(3, first.getInt("next_offset"))
        assertEquals(listOf(1L, 2L, 3L), (0..2).map { first.getJSONArray("items").getJSONObject(it).getLong("incident_id") })
        val last = reads.read(PluginTool.INCIDENT_OCCURRENCES, JSONObject().put("group_id", 1).put("offset", 24))
        assertEquals(25L, last.getJSONArray("items").getJSONObject(0).getLong("incident_id"))
        assertTrue(last.isNull("next_offset"))
        assertEquals("not_found", reads.read(PluginTool.INCIDENT_OCCURRENCES,
            JSONObject().put("group_id", 2)).getString("status"))
        assertEquals(3, loads)
    }

    @Test fun detailReadsExactStoredEvidenceWithoutRecoveryAndMissingIdIsNotFound() {
        val reads = reader { listOf(incident) }
        val result = reads.read(PluginTool.INCIDENT, JSONObject().put("incident_id", 1))
        assertTrue(result.getString("text").contains("Pending evidence"))
        assertEquals("unknown", result.getJSONObject("incident").getString("status"))
        assertEquals("not_found",
            reads.read(PluginTool.INCIDENT, JSONObject().put("incident_id", 99)).getString("status"))
    }

    @Test fun unreadableHistoryPropagatesInsteadOfReturningEmptyOrStartingRecovery() {
        val failure = IllegalStateException("History unavailable")
        val reads = reader { throw failure }
        for (tool in listOf(PluginTool.INCIDENTS, PluginTool.INCIDENT)) {
            try {
                reads.read(tool, JSONObject().put("incident_id", 1))
                fail("Unreadable history must not become an empty result")
            } catch (actual: IllegalStateException) {
                assertSame(failure, actual)
            }
        }
    }

    @Test fun verifiedLossRemainsUnknownUnacknowledgedAndVisibleInStoredReads() {
        val restored = incident.copy(event = "disable", verified = true)
        val reads = reader { listOf(restored) }
        val detail = reads.read(PluginTool.INCIDENT, JSONObject().put("incident_id", 1))
        val row = detail.getJSONObject("incident")
        assertTrue(row.getBoolean("recovery_verified"))
        assertEquals("unknown", row.getString("status"))
        assertFalse(row.getBoolean("acknowledged"))
        assertTrue(detail.getString("text").contains("Recovery verified: true"))
        val grouped = reads.read(PluginTool.INCIDENTS, JSONObject()).getJSONArray("items").getJSONObject(0)
        assertTrue(grouped.getBoolean("recovery_verified"))
        assertFalse(grouped.getBoolean("acknowledged"))
        val mixed = reader { listOf(restored, restored.copy(id = 2, receiptKey = "another", verified = false)) }
            .read(PluginTool.INCIDENTS, JSONObject()).getJSONArray("items").getJSONObject(0)
        assertEquals(2, mixed.getInt("occurrence_count"))
        assertFalse(mixed.getBoolean("recovery_verified"))
        assertTrue(hasUnacknowledgedPluginIncidents(listOf(restored)))
    }
}
