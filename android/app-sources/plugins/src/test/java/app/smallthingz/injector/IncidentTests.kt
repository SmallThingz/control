package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test
import smallthingz.ui.reverb.ReverbIncidentHistory
import smallthingz.ui.reverb.ReverbIncidentLoadStatus
import smallthingz.ui.reverb.ReverbIncidentTarget

class IncidentReadControllerTest {
    private class Scheduled(val delay: Long, val action: () -> Unit) {
        var cancelled = false
    }

    /** No clocks, threads, runtime events or Android loopers; each boundary is independently held. */
    private class Harness<T>(read: () -> T, publish: (Result<T>) -> Unit = {}) {
        val timers = mutableListOf<Scheduled>()
        val workers = mutableListOf<() -> Unit>()
        val deliveries = mutableListOf<() -> Unit>()
        val results = mutableListOf<Result<T>>()
        val controller = IncidentReadController(read,
            execute = { workers.add(it) },
            dispatch = { deliveries.add(it) },
            schedule = { delay, action ->
                val timer = Scheduled(delay, action)
                timers += timer
                AutoCloseable { timer.cancelled = true }
            },
            onResult = { results += it; publish(it) })
        val pendingDelays get() = timers.filterNot { it.cancelled }.map { it.delay }
        fun fire(): Long {
            val timer = timers.first { !it.cancelled }
            timers.remove(timer)
            timer.action()
            return timer.delay
        }
        fun read(index: Int = 0) { workers.removeAt(index).invoke() }
        fun deliver(index: Int = 0) { deliveries.removeAt(index).invoke() }
        fun attempt(): Long {
            val delay = fire()
            read()
            deliver()
            return delay
        }
    }

    private fun incident() = PluginIncident(10, "request", 7, "plugin", "generation", "run",
        "fail", "Failure", "details", null, false, false)

    @Test fun historyRetriesFailOnceWithoutARevisionChangeOrAnotherEvent() {
        val unchanged = incidentHistory(listOf(incident()), emptyMap())
        val presentation = IncidentSelectionHistory()
        var reads = 0
        val h = Harness(read = {
            if (reads++ == 0) error("transient name/history lookup failure")
            unchanged
        }, publish = { result ->
            result.onSuccess(presentation::loaded).onFailure { presentation.failed() }
        })
        h.controller.start()
        assertEquals(0L, h.attempt())
        assertEquals(ReverbIncidentLoadStatus.UNAVAILABLE, presentation.history.status)
        assertFalse(presentation.history.empty)
        assertEquals(500L, h.attempt())
        assertEquals(unchanged, presentation.history)
        assertTrue(presentation.history.canMutate)
        assertEquals(2, reads)
        assertTrue(h.pendingDelays.isEmpty())
    }

    @Test fun failedRefreshPreservesRowsAndRecoversTheSameHistoryRevision() {
        val unchanged = incidentHistory(listOf(incident()), emptyMap())
        val presentation = IncidentSelectionHistory()
        var fail = false
        val h = Harness(read = { if (fail) error("temporary read failure") else unchanged }, publish = { result ->
            result.onSuccess(presentation::loaded).onFailure { presentation.failed() }
        })
        h.controller.start()
        h.attempt()
        fail = true
        h.controller.refresh()
        h.attempt()
        assertEquals(unchanged.rows, presentation.history.rows)
        assertEquals(ReverbIncidentLoadStatus.UNAVAILABLE, presentation.history.status)
        assertFalse(presentation.history.canMutate)
        fail = false
        assertEquals(500L, h.attempt())
        assertEquals(unchanged, presentation.history)
    }

    @Test fun firstHomeReadRecoversAfterOneFailureWithUnchangedIncidents() {
        val unchanged = listOf(incident())
        var alert = false
        var reads = 0
        val h = Harness(read = {
            if (reads++ == 0) error("temporary read failure")
            hasUnacknowledgedPluginIncidents(unchanged)
        }, publish = { it.onSuccess { value -> alert = value } })
        h.controller.start()
        h.attempt()
        assertFalse(alert)
        assertEquals(500L, h.attempt())
        assertTrue(alert)
        assertEquals(2, reads)
    }

    @Test fun homeFailurePreservesExistingAlertUntilSuccessfulRead() {
        var alert = false
        var failure = false
        var rows = listOf(incident())
        val h = Harness(read = {
            if (failure) error("temporary read failure")
            hasUnacknowledgedPluginIncidents(rows)
        }, publish = { it.onSuccess { value -> alert = value } })
        h.controller.start()
        h.attempt()
        assertTrue(alert)
        failure = true
        h.controller.refresh()
        h.attempt()
        assertTrue(alert)
        failure = false
        rows = listOf(incident().copy(acknowledged = true))
        h.attempt()
        assertFalse(alert)
    }

    @Test fun retriesUseReverbBackoffCapAndRefreshResetsTheDelay() {
        val h = Harness<Boolean>(read = { error("unavailable") })
        h.controller.start()
        val delays = (0..8).map { h.attempt() }
        assertEquals(listOf(0L, 500L, 1000L, 2000L, 4000L, 8000L, 16000L, 30000L, 30000L), delays)
        h.controller.refresh()
        assertEquals(listOf(0L), h.pendingDelays)
        h.attempt()
        assertEquals(listOf(500L), h.pendingDelays)
    }

    @Test fun refreshInvalidatesOldCompletionBeforeNewReadStarts() {
        val h = Harness(read = { true })
        h.controller.start()
        h.fire()
        h.read()
        h.controller.refresh()
        h.deliver()
        assertTrue(h.results.isEmpty())
        h.attempt()
        assertEquals(listOf(true), h.results.map { it.getOrThrow() })
    }

    @Test fun olderSuccessCannotOverwriteNewerCompletion() {
        var value = true
        val h = Harness(read = { value })
        h.controller.start()
        h.fire()
        h.read() // Hold the old true result.
        value = false
        h.controller.refresh()
        h.fire()
        h.read()
        h.deliver(1)
        h.deliver()
        assertEquals(listOf(false), h.results.map { it.getOrThrow() })
    }

    @Test fun olderFailureCannotPublishUnavailableOrScheduleRetryAfterNewerSuccess() {
        var fail = true
        val h = Harness(read = { if (fail) error("old failure") else true })
        h.controller.start()
        h.fire()
        h.read()
        fail = false
        h.controller.refresh()
        h.fire()
        h.read()
        h.deliver(1)
        h.deliver()
        assertEquals(listOf(true), h.results.map { it.getOrThrow() })
        assertTrue(h.pendingDelays.isEmpty())
    }

    @Test fun stoppedOwnerRejectsSuccessAndFailureCompletions() {
        for (fail in listOf(false, true)) {
            val h = Harness(read = { if (fail) error("late failure") else true })
            h.controller.start()
            h.fire()
            h.read()
            h.controller.stop()
            h.deliver()
            assertTrue(h.results.isEmpty())
            assertTrue(h.pendingDelays.isEmpty())
        }
    }

    @Test fun destroyedOwnerRejectsCompletionsAndCannotRestart() {
        for (fail in listOf(false, true)) {
            val h = Harness(read = { if (fail) error("late failure") else true })
            h.controller.start()
            h.fire()
            h.read()
            h.controller.destroy()
            h.deliver()
            h.controller.start()
            h.controller.refresh()
            assertTrue(h.results.isEmpty())
            assertTrue(h.pendingDelays.isEmpty())
        }
    }

    @Test fun stopCancelsRetryAndResumeLoadsWithoutWaitingForAnEvent() {
        var fail = true
        val h = Harness(read = { if (fail) error("temporary failure") else true })
        h.controller.start()
        h.attempt()
        val oldTimer = h.timers.last()
        h.controller.stop()
        assertTrue(oldTimer.cancelled)
        oldTimer.action() // Even a callback already taken out of the platform queue is harmless.
        assertTrue(h.workers.isEmpty())
        fail = false
        h.controller.start()
        assertEquals(0L, h.attempt())
        assertEquals(true, h.results.last().getOrThrow())
    }

    @Test fun completionFromBeforeStopCannotEnterResumedOwner() {
        val h = Harness(read = { true })
        h.controller.start()
        h.fire()
        h.read()
        h.controller.stop()
        h.controller.start()
        h.deliver()
        assertTrue(h.results.isEmpty())
        h.attempt()
        assertEquals(1, h.results.size)
    }

    @Test fun destroyedOwnerCancelsPendingRetry() {
        val h = Harness<Boolean>(read = { error("unavailable") })
        h.controller.start()
        h.attempt()
        val retry = h.timers.last()
        h.controller.destroy()
        retry.action()
        assertTrue(retry.cancelled)
        assertTrue(h.workers.isEmpty())
        assertTrue(h.pendingDelays.isEmpty())
    }
}

class IncidentRestorationProjectionTest {
    private val owner = "5ab99819-5de7-4722-83c7-a2bb03741585"
    private val generation = "4e1181cf-587c-4cf3-8411-eb82f9586052"
    private val loss = PluginIncident(1, "@session/$owner/lost/battery-charge-limit", 3260,
        "battery-charge-limit", null, "disable", "unknown",
        "Session owner was lost. Restoration is unconfirmed.", "", null, false, false)
    private val restoration = IncidentRestorationProof("@recovery/$owner/restore", loss.pluginId,
        generation, "disable", "success", 3264, "Session restored.", "RESTORED $owner\n")
    private val schema = """
        CREATE TABLE receipts (key TEXT UNIQUE, id TEXT, event TEXT, status TEXT, message TEXT,
            log TEXT DEFAULT '', generation TEXT, revision INTEGER DEFAULT 0);
        CREATE TABLE verified_session_receipts (key TEXT PRIMARY KEY, verification TEXT);
    """ + PLUGIN_INCIDENT_SCHEMA.joinToString(";\n", postfix = ";\n")

    private fun sql(value: String?): String = value?.let { "'${it.replace("'", "''")}'" } ?: "NULL"
    private fun insert(incident: PluginIncident) = """
        INSERT INTO receipts VALUES(${sql(incident.receiptKey)},${sql(incident.pluginId)},
            ${sql(incident.event)},${sql(incident.status)},${sql(incident.message)},${sql(incident.log)},
            ${sql(incident.generation)},${incident.revision});
    """
    private fun insert(proof: IncidentRestorationProof) = """
        INSERT INTO receipts VALUES(${sql(proof.key)},${sql(proof.pluginId)},${sql(proof.event)},
            ${sql(proof.status)},${sql(proof.message)},${sql(proof.log)},${sql(proof.generation)},${proof.revision});
    """
    private fun query(script: String): List<String> {
        val process = ProcessBuilder("sqlite3", "-batch", "-bail", ":memory:").redirectErrorStream(true).start()
        process.outputStream.bufferedWriter().use { it.write(script) }
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
        return output.trimEnd().let { if (it.isEmpty()) emptyList() else it.lines() }
    }
    private fun unhex(value: String): String = value.chunked(2).map { it.toInt(16).toByte() }
        .toByteArray().toString(Charsets.UTF_8)

    // Exercise the production SELECT and proof predicate together, including LEFT JOIN misses.
    // Hex fields preserve newlines, quotes and delimiters in actual stored receipt logs.
    private fun projected(incident: PluginIncident = loss, proof: IncidentRestorationProof? = restoration,
                          extra: String = ""): PluginIncident {
        val row = query(schema + insert(incident) + (proof?.let(::insert) ?: "") + extra + """
            PRAGMA query_only=ON;
            SELECT verified,hex(restoration_key),hex(restoration_id),hex(restoration_generation),
                hex(restoration_event),hex(restoration_status),coalesce(restoration_revision,0),
                hex(restoration_message),hex(restoration_log)
            FROM ($READ_PLUGIN_INCIDENTS) WHERE receipt_key=${sql(incident.receiptKey)};
        """).single().split('|')
        val candidate = if (row[1].isEmpty()) null else IncidentRestorationProof(
            unhex(row[1]), unhex(row[2]), unhex(row[3]).ifEmpty { null }, unhex(row[4]), unhex(row[5]),
            row[6].toLong(), unhex(row[7]), unhex(row[8]))
        return incident.copy(verified = row[0] == "1" ||
            candidate?.let { ownerLossRestorationVerified(incident, it) } == true)
    }

    @Test fun exactRestoreVerifiesHistoricalNullGenerationWithoutStartOrNewLinks() {
        val actual = projected()
        assertEquals(loss.copy(verified = true), actual)
        assertTrue(pluginIncidentVisible(actual))
        assertTrue(hasUnacknowledgedPluginIncidents(listOf(actual)))
        assertTrue(actual.diagnostic().contains("Recovery verified: true"))
        val row = incidentHistory(listOf(actual), emptyMap()).rows.single()
        assertEquals("Session owner was lost.", row.processLabel)
        assertTrue(row.timeLabel.contains("Recovery verified"))
        val target = row.target as IncidentTarget
        assertEquals(listOf(loss.id), target.ids)
        assertFalse(target.acknowledged)
        assertTrue(target.diagnostic.contains(loss.message))
        assertTrue(target.diagnostic.contains("Outcome: unknown"))
        val timestamped = projected(loss.copy(recordedAt = 1_700_000_000_000L))
        assertEquals("Session · Session owner was lost.",
            incidentHistory(listOf(timestamped), emptyMap()).rows.single().processLabel)
    }

    @Test fun absentUnrelatedAndMalformedKeyProofCannotVerify() {
        assertFalse(projected(proof = null).verified)
        for (proof in listOf(
            restoration.copy(key = "@recovery/00000000-0000-0000-0000-000000000000/restore"),
            restoration.copy(key = "${restoration.key}/extra"),
            restoration.copy(key = "@recovery/$owner/start", event = "enable"),
            restoration.copy(key = "@session/$owner/service-stop"),
            restoration.copy(pluginId = "another-plugin"),
        )) assertFalse(proof.toString(), projected(proof = proof).verified)
        for (key in listOf(loss.receiptKey.replace("@session/", "@invalid/"),
            loss.receiptKey + "/extra", loss.receiptKey + "\n", loss.receiptKey.replace("/lost/", "/done/"),
            "@session/$owner/lost/another-plugin")) {
            assertFalse(key, projected(loss.copy(receiptKey = key)).verified)
        }
        for (nonce in listOf(owner.uppercase(), owner.replace('5', 'z'), "", "short")) {
            assertFalse(nonce, projected(loss.copy(receiptKey = "@session/$nonce/lost/${loss.pluginId}"),
                restoration.copy(key = "@recovery/$nonce/restore", log = "RESTORED $nonce\n")).verified)
        }
    }

    @Test fun generationStatusEventMessageAndRevisionMustMatchProofContract() {
        assertTrue(projected(loss.copy(generation = generation)).verified)
        assertFalse(projected(loss.copy(generation = "other")).verified)
        assertFalse(projected(loss.copy(generation = "")).verified)
        for (stamp in listOf(null, "", " "))
            assertFalse(projected(proof = restoration.copy(generation = stamp)).verified)
        for (status in listOf("running", "waiting", "unknown", "fail", "cancelled"))
            assertFalse(status, projected(proof = restoration.copy(status = status)).verified)
        for (event in listOf("enable", "configure", "session"))
            assertFalse(event, projected(proof = restoration.copy(event = event)).verified)
        for (revision in listOf(3259L, 3260L))
            assertFalse(projected(proof = restoration.copy(revision = revision)).verified)
        assertFalse(projected(proof = restoration.copy(message = "Controller restoration verified.")).verified)
        for (incident in listOf(loss.copy(event = "configure"), loss.copy(status = "fail"),
            loss.copy(message = "Different failure"), loss.copy(log = "partial execution"), loss.copy(revision = 3265)))
            assertFalse(incident.toString(), projected(incident).verified)
    }

    @Test fun onlyOneFullRestoredLineIsProofAndLineHandlingMatchesProducer() {
        for (log in listOf("RESTORED $owner", "RESTORED $owner\n", "RESTORED $owner\r\n",
            "diagnostic | 'quoted'\nRESTORED $owner\nfinished"))
            assertTrue(log, projected(proof = restoration.copy(log = log)).verified)
        for (log in listOf("", "RESTORED wrong-owner\n", "quoted: RESTORED $owner\n",
            "RESTORED $owner extra\n", " RESTORED $owner\n", "RESTORED $owner \n",
            "RESTORED $owner\nRESTORED $owner\n", "RESTORED $owner\r\nRESTORED $owner\n"))
            assertFalse(log, projected(proof = restoration.copy(log = log)).verified)
    }

    @Test fun successfulStartCannotProveRestorationAndFailedStartDoesNotUndoIt() {
        val start = restoration.copy(key = "@recovery/$owner/start", event = "enable", revision = 3266,
            message = "Session started.", log = "")
        assertFalse(projected(proof = start).verified)
        val failedStart = start.copy(status = "unknown", message = "Startup unconfirmed")
        val restored = projected(extra = insert(failedStart))
        assertTrue(restored.verified)
        assertEquals("Session owner was lost.",
            incidentHistory(listOf(restored), emptyMap()).rows.single().processLabel)
        assertEquals(listOf("2", "1"), query(schema + insert(loss) + insert(restoration) + insert(failedStart) + """
            PRAGMA query_only=ON;
            SELECT incident_id FROM ($READ_PLUGIN_INCIDENTS);
        """))
    }

    @Test fun legacyVerificationAndMixedGroupVisibilityAreUnchanged() {
        val legacy = restoration.copy(key = "explicit-inspection", message = "Controller restoration verified.", log = "")
        val verified = projected(proof = legacy, extra = """
            INSERT INTO verified_session_receipts VALUES(${sql(loss.receiptKey)},${sql(legacy.key)});
        """)
        assertTrue(verified.verified)
        val unresolved = loss.copy(id = 2, receiptKey = "@session/00000000-0000-0000-0000-000000000000/lost/${loss.pluginId}")
        val group = groupPluginIncidents(listOf(verified, unresolved)).single()
        assertFalse(group.verified)
        assertFalse(group.acknowledged)
        assertEquals(2, group.occurrences.size)
        assertTrue(hasUnacknowledgedPluginIncidents(group.occurrences))
        val row = incidentHistory(group.occurrences, emptyMap()).rows.single()
        assertFalse(row.timeLabel.contains("Recovery verified"))
        assertEquals(loss.message, row.processLabel)
        val target = row.target as IncidentTarget
        assertEquals(group.ids, target.ids)
        assertEquals(group.diagnostic(), target.diagnostic)
    }

    @Test fun fullyVerifiedOccurrencesShareHistoricalSummaryWithoutChangingTargets() {
        val secondOwner = "00000000-0000-0000-0000-000000000000"
        val second = projected(loss.copy(id = 2, receiptKey = "@session/$secondOwner/lost/${loss.pluginId}"),
            restoration.copy(key = "@recovery/$secondOwner/restore", log = "RESTORED $secondOwner\n"))
        val incidents = listOf(projected(), second)
        val group = groupPluginIncidents(incidents).single()
        val row = incidentHistory(incidents, emptyMap()).rows.single()
        assertEquals("Session owner was lost.", row.processLabel)
        assertTrue(row.timeLabel.contains("Recovery verified"))
        assertTrue(row.timeLabel.contains("×2"))
        val target = row.target as IncidentTarget
        assertEquals(group.ids, target.ids)
        assertEquals(group.diagnostic(), target.diagnostic)
    }

    @Test fun unresolvedProofKeepsOriginalOwnerLossSummary() {
        for (proof in listOf(null, restoration.copy(status = "fail"),
            restoration.copy(log = "RESTORED wrong-owner\n"))) {
            val actual = projected(proof = proof)
            val row = incidentHistory(listOf(actual), emptyMap()).rows.single()
            assertFalse(actual.verified)
            assertEquals(loss.message, row.processLabel)
            assertFalse(row.timeLabel.contains("Recovery verified"))
            assertTrue((row.target as IncidentTarget).diagnostic.contains(loss.message))
        }
    }

    @Test fun verificationAloneCannotRelabelANoncanonicalOrMixedDiagnosticShape() {
        val legacy = restoration.copy(key = "explicit-inspection", message = "Controller restoration verified.", log = "")
        for (incident in listOf(
            loss.copy(receiptKey = "@session/$owner/lost/another-plugin"),
            loss.copy(receiptKey = loss.receiptKey + "/extra"),
            loss.copy(event = "configure"), loss.copy(status = "fail"),
            loss.copy(message = loss.message + "\nAdditional diagnostic"), loss.copy(log = "More context"),
        )) {
            val actual = projected(incident, legacy, """
                INSERT INTO verified_session_receipts VALUES(${sql(incident.receiptKey)},${sql(legacy.key)});
            """)
            assertTrue(actual.verified)
            assertEquals(actual.title, incidentHistory(listOf(actual), emptyMap()).rows.single().processLabel)
            if (incident.event == loss.event && incident.status == loss.status &&
                incident.message == loss.message && incident.log == loss.log) {
                val mixed = listOf(projected(), actual.copy(id = 2))
                val group = groupPluginIncidents(mixed).single()
                assertTrue(group.verified)
                assertEquals(loss.message, incidentHistory(mixed, emptyMap()).rows.single().processLabel)
            }
        }
    }

    @Test fun miuiAndNativeIncidentsRetainOnlyTheirExistingVerificationPaths() {
        val unrelated = listOf(
            loss.copy(pluginId = MIUI_RETENTION_ID, receiptKey = "@job/$generation/packages/request",
                event = "interval", status = "fail", message = "Hook failed"),
            loss.copy(pluginId = "caffeine", receiptKey = "@native/$owner/termination", event = "session",
                status = "fail", message = "Session ended unexpectedly"),
        )
        for (incident in unrelated) {
            val proof = restoration.copy(pluginId = incident.pluginId)
            assertFalse(projected(incident, proof).verified)
            assertTrue(projected(incident, proof, """
                INSERT INTO verified_session_receipts VALUES(${sql(incident.receiptKey)},${sql(proof.key)});
            """).verified)
        }
    }

    @Test fun queryOnlyProjectionPreservesAllTablesAndExistingTombstones() {
        val other = loss.copy(receiptKey = "other-request", revision = 3267, message = "Other failure")
        val snapshots = """
            SELECT 'receipt',hex(key),hex(id),hex(event),hex(status),hex(message),hex(log),
                generation IS NULL,hex(generation),revision FROM receipts ORDER BY key;
            SELECT 'incident',incident_id,hex(receipt_key),revision,hex(plugin_id),generation IS NULL,
                hex(generation),hex(event),hex(status),hex(message),hex(log),recorded_at,
                acknowledged,deleted FROM plugin_incidents ORDER BY incident_id;
            SELECT 'links',count(*) FROM verified_session_receipts;
        """
        val result = query(schema + insert(loss) + insert(restoration) + insert(other) + """
            UPDATE plugin_incidents SET deleted=1 WHERE receipt_key='other-request';
            PRAGMA query_only=ON;
        """ + snapshots + """
            SELECT 'projection',incident_id,verified,hex(restoration_key) FROM ($READ_PLUGIN_INCIDENTS);
        """ + snapshots)
        val boundary = result.indexOfFirst { it.startsWith("projection|") }
        assertTrue(boundary > 0)
        assertEquals(result.take(boundary), result.drop(boundary + 1))
        assertTrue(result[boundary].startsWith("projection|1|0|"))
        assertEquals(1, result.count { it.startsWith("projection|") })
        assertEquals("links|0", result[boundary - 1])
    }
}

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
