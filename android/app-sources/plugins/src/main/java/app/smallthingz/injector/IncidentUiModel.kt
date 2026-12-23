package app.smallthingz.injector

import smallthingz.ui.reverb.*
import java.text.DateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Collections
import java.util.Date

/** Group identity is for selection matching only; action payloads never resolve current groups. */
internal class IncidentTarget(group: PluginIncidentGroup) : ReverbIncidentTarget {
    private val snapshot = PluginIncidentGroup(Collections.unmodifiableList(ArrayList(group.occurrences)))
    val groupId = snapshot.ids.min()
    val ids: List<Long> = Collections.unmodifiableList(ArrayList(snapshot.ids))
    val acknowledged = snapshot.acknowledged
    // Format full logs only for Copy, from the same captured occurrences as the action IDs.
    val diagnostic: String get() = snapshot.diagnostic()
    override fun matches(reference: ReverbIncidentTarget) =
        reference is IncidentTarget && reference.groupId == groupId
}

internal data class IncidentEdit(val ids: List<Long>, val acknowledged: Boolean)

internal fun acceptedIncidentEdit(targets: List<ReverbIncidentTarget>): IncidentEdit {
    val accepted = targets.filterIsInstance<IncidentTarget>()
    return IncidentEdit(accepted.flatMap { it.ids }.distinct(), !accepted.all { it.acknowledged })
}

/**
 * Shared UI rebinds selection to each new row target. Keep the displayed rows fixed for the
 * selection session so that this rebind cannot enlarge accepted occurrence snapshots. Reads
 * continue, including errors/retries; the latest rows become visible when selection ends.
 */
internal class IncidentSelectionHistory {
    private var latest = ReverbIncidentHistory()
    private var selectedSnapshot: ReverbIncidentHistory? = null
    val history: ReverbIncidentHistory
        get() = selectedSnapshot?.copy(status = latest.status) ?: latest

    fun setSelecting(selecting: Boolean) {
        if (selecting) {
            if (selectedSnapshot == null) selectedSnapshot = latest
        } else selectedSnapshot = null
    }

    fun loaded(value: ReverbIncidentHistory) { latest = value }
    fun failed() { latest = latest.copy(status = ReverbIncidentLoadStatus.UNAVAILABLE) }
}

private data class IncidentOccurrence(
    val group: PluginIncidentGroup,
    override val timeLabel: String,
    override val processLabel: String,
) : ReverbIncidentOccurrence {
    val incident get() = group.latest
    override val key = group.ids.min().toString()
    override val target: ReverbIncidentTarget = IncidentTarget(group)
    override val acknowledged = group.acknowledged
    override val liveEnd: ReverbIncidentLiveEnd? = null
}

// Presentation only: keep the receipt's original message and proof projection unchanged.
private val ownerLossDisplayKey = Regex(
    "@session/[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}/lost/([a-zA-Z0-9][a-zA-Z0-9._-]{0,95})"
)

private fun isOwnerLossDisplay(incident: PluginIncident): Boolean =
    incident.event == "disable" && incident.status == "unknown" &&
        incident.message == "Session owner was lost. Restoration is unconfirmed." && incident.log.isEmpty() &&
        ownerLossDisplayKey.matchEntire(incident.receiptKey)?.groupValues?.get(1) == incident.pluginId

internal fun incidentHistory(rows: List<PluginIncident>, names: Map<String, String>): ReverbIncidentHistory {
    val zone = ZoneId.systemDefault()
    val time = DateFormat.getTimeInstance(DateFormat.SHORT)
    val date = DateFormat.getDateInstance(DateFormat.MEDIUM)
    val occurrences = groupPluginIncidents(rows).map { group ->
        val incident = group.latest
        val operation = when {
            incident.pluginId == MIUI_RETENTION_ID && incident.event in setOf("run", "interval", "boot") -> "Application refresh"
            incident.receiptKey.startsWith("@session/") -> "Session"
            incident.event == "configure" -> "Settings"
            else -> incident.event.replaceFirstChar { it.uppercase() }
        }
        val title = if (group.verified && group.occurrences.all(::isOwnerLossDisplay))
            "Session owner was lost." else incident.title
        val timestamp = incident.recordedAt?.let { time.format(Date(it)) }
        IncidentOccurrence(group, listOfNotNull(timestamp ?: operation,
            "Recovery verified".takeIf { group.verified },
            "×${group.occurrences.size}".takeIf { group.occurrences.size > 1 }).joinToString(" · "),
            if (timestamp == null) title else "$operation · $title")
    }
    val days = occurrences.groupBy { it.incident.recordedAt?.let { at ->
        Instant.ofEpochMilli(at).atZone(zone).toLocalDate().toEpochDay()
    } ?: Long.MIN_VALUE }.toSortedMap(compareByDescending { it }).map { (day, entries) ->
        ReverbIncidentDay(day, if (day == Long.MIN_VALUE) "Earlier · time unavailable"
            else date.format(Date(requireNotNull(entries.first().incident.recordedAt))),
            entries.groupBy { it.incident.pluginId }.entries.sortedByDescending { group -> group.value.maxOf { it.incident.id } }.map { (id, grouped) ->
                ReverbIncidentGroup(id, names[id] ?: id, grouped)
            })
    }
    return ReverbIncidentHistory(days, ReverbIncidentLoadStatus.READY, occurrences)
}
