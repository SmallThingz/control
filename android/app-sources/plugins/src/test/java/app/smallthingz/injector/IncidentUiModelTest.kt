package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test
import smallthingz.ui.reverb.ReverbIncidentHistory
import smallthingz.ui.reverb.ReverbIncidentLoadStatus
import smallthingz.ui.reverb.ReverbIncidentTarget

class IncidentUiModelTest {
    private fun incident(id: Long, acknowledged: Boolean = false) = PluginIncident(
        id, "request-$id", id, "plugin", "generation", "run", "fail", "Failure", "details",
        null, acknowledged, false)

    private fun history(vararg incidents: PluginIncident) = incidentHistory(incidents.toList(), emptyMap())
    private fun targets(history: ReverbIncidentHistory) = history.rows.map { it.target }

    @Test fun clearConfirmationNeverExpandsToConcurrentMatchingOccurrence() {
        val original = incident(10)
        val captured = targets(history(original)) // The shared Clear sheet captures this list.
        val current = history(original, incident(11))
        assertEquals(1, current.rows.size)
        assertTrue(current.rows.single().target.matches(captured.single()))

        val accepted = acceptedIncidentEdit(captured)
        assertEquals(listOf(10L), accepted.ids)
        // The former adapter resolved captured group ID 10 against the current group [11,10].
        val oldAdapterIds = groupPluginIncidents(listOf(original, incident(11)))
            .associateBy { it.ids.min() }.getValue(10L).ids
        assertEquals(setOf(10L, 11L), oldAdapterIds.toSet())
        val remaining = listOf(original, incident(11)).filterNot { it.id in accepted.ids }
        assertEquals(listOf(11L), remaining.map { it.id })
        assertTrue(hasUnacknowledgedPluginIncidents(remaining))
    }

    @Test fun acknowledgementKeepsAcceptedIdsAndDirectionAfterMatchingArrival() {
        val captured = targets(history(incident(10, acknowledged = true)))
        val current = history(incident(10, acknowledged = true), incident(11))
        assertFalse(current.rows.single().acknowledged)
        val accepted = acceptedIncidentEdit(captured)
        assertEquals(listOf(10L), accepted.ids)
        assertFalse(accepted.acknowledged)
        val checked = acceptedIncidentEdit(targets(history(incident(10))))
        assertTrue(checked.acknowledged)
        assertEquals(listOf(10L), checked.ids)
    }

    @Test fun groupIdentityMatchesWhileActionSnapshotsRemainDistinct() {
        val first = targets(history(incident(10))).single() as IncidentTarget
        val later = targets(history(incident(10), incident(11))).single() as IncidentTarget
        assertTrue(first.matches(later))
        assertTrue(later.matches(first))
        assertEquals(first.groupId, later.groupId)
        assertEquals(listOf(10L), first.ids)
        assertEquals(setOf(10L, 11L), later.ids.toSet())
        assertNotEquals(first, later)
        assertFalse(first.matches(targets(history(incident(20))).single()))
    }

    @Test fun targetOwnsAnImmutableCopyOfItsOccurrences() {
        val source = mutableListOf(incident(10))
        val target = IncidentTarget(PluginIncidentGroup(source))
        source += incident(11)
        assertEquals(listOf(10L), target.ids)
        assertFalse(target.diagnostic.contains("request-11"))
        try {
            (target.ids as MutableList<Long>).add(12L)
            fail("Accepted occurrence IDs must be immutable")
        } catch (_: UnsupportedOperationException) {
            assertEquals(listOf(10L), target.ids)
        }
    }

    @Test fun selectionRebindCannotReplaceAcceptedIdsWithNewerGroupMembership() {
        val model = IncidentSelectionHistory()
        model.loaded(history(incident(10)))
        var selection = targets(model.history)
        model.setSelecting(true)
        model.loaded(history(incident(10), incident(11), incident(20).copy(message = "Other failure")))
        // Reproduce the shared panel's actual bind algorithm: match old selection, take row.target.
        selection = selection.mapNotNull { selected ->
            model.history.rows.singleOrNull { it.target.matches(selected) }?.target
        }
        assertEquals(listOf(10L), acceptedIncidentEdit(selection).ids)
        assertEquals(1, model.history.rows.size)
        model.setSelecting(false)
        assertEquals(setOf(10L, 11L, 20L), acceptedIncidentEdit(targets(model.history)).ids.toSet())
        assertEquals(2, model.history.rows.size)
    }

    @Test fun selectionKeepsItsSnapshotThroughFailureAndRecoveryThenUsesLatestOnExit() {
        val model = IncidentSelectionHistory()
        model.loaded(history(incident(10)))
        model.setSelecting(true)
        model.failed()
        assertEquals(ReverbIncidentLoadStatus.UNAVAILABLE, model.history.status)
        assertFalse(model.history.canMutate)
        assertEquals(listOf(10L), acceptedIncidentEdit(targets(model.history)).ids)
        model.loaded(history(incident(10), incident(11)))
        assertTrue(model.history.canMutate)
        assertEquals(listOf(10L), acceptedIncidentEdit(targets(model.history)).ids)
        model.setSelecting(false)
        assertEquals(setOf(10L, 11L), acceptedIncidentEdit(targets(model.history)).ids.toSet())
    }

    @Test fun newSelectionSessionCanAcceptTheLatestOccurrences() {
        val model = IncidentSelectionHistory()
        model.loaded(history(incident(10)))
        model.setSelecting(true)
        model.loaded(history(incident(10), incident(11)))
        model.setSelecting(false)
        model.setSelecting(true)
        model.loaded(history(incident(10), incident(11), incident(12)))
        assertEquals(setOf(10L, 11L), acceptedIncidentEdit(targets(model.history)).ids.toSet())
    }

    @Test fun bulkActionsDeduplicateOnlyTheCapturedIds() {
        val captured = targets(history(incident(10)))
        val unrelated = object : ReverbIncidentTarget {
            override fun matches(reference: ReverbIncidentTarget) = false
        }
        assertEquals(listOf(10L), acceptedIncidentEdit(captured + captured + unrelated).ids)
        assertTrue(acceptedIncidentEdit(listOf(unrelated)).ids.isEmpty())
    }
}
