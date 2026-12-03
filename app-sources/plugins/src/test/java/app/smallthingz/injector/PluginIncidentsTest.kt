package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

class PluginIncidentsTest {
    @Test fun homeAlertIncludesOnlyUnacknowledgedVisibleIncidents() {
        val hidden = PluginIncident(1, "request", 1, MIUI_RETENTION_ID, null, "interval", "fail",
            LEGACY_REFRESH_BLOCKED, "", null, false, false)
        val visible = hidden.copy(id = 2, message = "Execution failed", log = "Actual output")
        assertFalse(hasUnacknowledgedPluginIncidents(emptyList()))
        assertFalse(hasUnacknowledgedPluginIncidents(listOf(hidden)))
        assertFalse(hasUnacknowledgedPluginIncidents(listOf(hidden, visible.copy(acknowledged = true))))
        assertTrue(hasUnacknowledgedPluginIncidents(listOf(hidden, visible)))
    }

    private val receipts = """CREATE TABLE receipts (
        key TEXT UNIQUE, id TEXT, event TEXT, status TEXT, message TEXT, log TEXT DEFAULT '',
        generation TEXT, revision INTEGER DEFAULT 0);
        CREATE TABLE verified_session_receipts (key TEXT PRIMARY KEY, verification TEXT);
    """
    private val schema get() = PLUGIN_INCIDENT_SCHEMA.joinToString(";\n", postfix = ";\n")
    private fun query(sql: String): List<String> {
        val process = ProcessBuilder("sqlite3", "-batch", "-bail", ":memory:").redirectErrorStream(true).start()
        process.outputStream.bufferedWriter().use { it.write(sql) }
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
        return output.trim().lines()
    }

    private fun cleanupIncident(owner: String = "owner", revision: Long = 7, message: String = "Cleanup unconfirmed"): String {
        val values = listOf("@native/$owner/cleanup-unconfirmed", revision.toString(), "caffeine",
            "installation", message, "Phase: pause", "1234")
        return values.indices.reversed().fold(INSERT_NATIVE_CLEANUP_INCIDENT) { sql, index ->
            sql.replace("?${index + 1}", "'${values[index].replace("'", "''")}'")
        } + ";\n"
    }

    @Test fun cleanupFaultDoesNotChangeOperationalReceiptsOrSchema() {
        val result = query(receipts + schema + """
            INSERT INTO receipts VALUES('start','caffeine','enable','success','Completed enable','','installation',7);
            CREATE TEMP TABLE prior_receipts AS SELECT rowid AS rid,* FROM receipts;
            CREATE TEMP TABLE prior_schema AS SELECT * FROM sqlite_master;
        """ + cleanupIncident() + """
            SELECT count(*) FROM (SELECT rowid AS rid,* FROM receipts EXCEPT SELECT * FROM prior_receipts);
            SELECT count(*) FROM (SELECT * FROM prior_receipts EXCEPT SELECT rowid AS rid,* FROM receipts);
            SELECT count(*) FROM (SELECT * FROM sqlite_master EXCEPT SELECT * FROM prior_schema);
            SELECT count(*) FROM (SELECT * FROM prior_schema EXCEPT SELECT * FROM sqlite_master);
            SELECT event,status,message,revision FROM plugin_incidents;
        """)
        assertEquals(listOf("0", "0", "0", "0", "session|unknown|Cleanup unconfirmed|7"), result)
    }

    @Test fun cleanupFaultDedupesOwnerEvenWhenLateStartRevisionChanges() {
        val result = query(receipts + schema + cleanupIncident(revision = 0) +
            cleanupIncident(revision = 7, message = "Late replay") + """
            SELECT revision,message FROM plugin_incidents;
        """ + cleanupIncident(owner = "another-owner") + """
            SELECT count(*) FROM plugin_incidents;
        """)
        assertEquals(listOf("0|Cleanup unconfirmed", "2"), result)
    }

    @Test fun cleanupFaultReplayPreservesAcknowledgmentAndDeletionWithoutReceiptWrites() {
        val result = query(receipts + schema + """
            INSERT INTO receipts VALUES('start','caffeine','enable','success','Completed enable','','installation',7);
        """ + cleanupIncident() + """
            UPDATE plugin_incidents SET acknowledged=1,deleted=1;
        """ + cleanupIncident() + """
            SELECT acknowledged,deleted FROM plugin_incidents;
            SELECT key,status,revision FROM receipts;
        """)
        assertEquals(listOf("1|1", "start|success|7"), result)
    }

    @Test fun historicalMigrationIsIdempotentAndClearingNeverChangesReceiptEvidence() {
        val result = query(receipts + """
            INSERT INTO receipts VALUES('old','battery','disable','unknown','Owner lost','old log','gen',7);
        """ + schema + """
            SELECT plugin_id,status,recorded_at IS NULL FROM plugin_incidents;
            UPDATE plugin_incidents SET acknowledged=1,deleted=1;
        """ + schema + """
            SELECT count(*),sum(acknowledged),sum(deleted) FROM plugin_incidents;
            SELECT status,message,log,revision FROM receipts;
        """)
        assertEquals(listOf("battery|unknown|1", "1|1|1", "unknown|Owner lost|old log|7"), result)
    }

    @Test fun processLossAndTerminalFailuresAreCapturedAtomicallyAndSurviveRecovery() {
        val result = query(receipts + schema + """
            INSERT INTO receipts VALUES('live','battery','enable','running','','','gen',1);
            UPDATE receipts SET status='unknown',message='Process ended before completion was recorded',
                log='partial output',revision=2 WHERE key='live';
            INSERT INTO receipts VALUES('restore','battery','disable','success','Restored','proof','gen',3);
            INSERT INTO verified_session_receipts VALUES('live','restore');
            INSERT INTO receipts VALUES('bad','miui','interval','fail','Hook failed','Binder failure','other',4);
            INSERT INTO receipts VALUES('skipped','miui','interval','cancelled','Refresh paused','','other',5);
            SELECT plugin_id,status,recorded_at IS NOT NULL,log FROM plugin_incidents ORDER BY incident_id;
            SELECT count(*) FROM plugin_incidents i JOIN verified_session_receipts v ON v.key=i.receipt_key;
            BEGIN;
            UPDATE receipts SET status='unknown',revision=6 WHERE key='skipped';
            ROLLBACK;
            SELECT count(*) FROM plugin_incidents;
        """)
        assertEquals(listOf("battery|unknown|1|partial output", "miui|fail|1|Binder failure", "1", "2"), result)
    }

    @Test fun replayedFailureKeepsItsTombstoneWhileNewRevisionRemainsVisible() {
        val result = query(receipts + schema + """
            INSERT INTO receipts VALUES('failed','battery','run','unknown','Owner lost','evidence','gen',1);
            UPDATE plugin_incidents SET deleted=1 WHERE receipt_key='failed';
            UPDATE receipts SET status='unknown',message='Owner lost',log='evidence',revision=1 WHERE key='failed';
        """ + schema + """
            SELECT count(*),sum(deleted) FROM plugin_incidents;
            UPDATE receipts SET message='Additional evidence',revision=2 WHERE key='failed';
            SELECT revision,deleted,acknowledged FROM plugin_incidents ORDER BY incident_id;
            SELECT status,message,log,revision FROM receipts WHERE key='failed';
        """)
        assertEquals(listOf("1|1", "1|1|0", "2|0|0", "unknown|Additional evidence|evidence|2"), result)
    }

    @Test fun acknowledgmentDoesNotHideLaterFailureOrAnotherPlugin() {
        val result = query(receipts + schema + """
            INSERT INTO receipts VALUES('first','a','run','fail','Failure','details','gen',1);
            UPDATE plugin_incidents SET acknowledged=1;
            INSERT INTO receipts VALUES('second','b','run','unknown','Unknown','evidence','gen2',2);
            UPDATE receipts SET message='Additional evidence',revision=3 WHERE key='first';
            SELECT plugin_id,revision,acknowledged FROM plugin_incidents ORDER BY incident_id;
        """)
        assertEquals(listOf("a|1|1", "b|2|0", "a|3|0"), result)
    }

    @Test fun binderIncidentExplainsRefreshWithoutClaimingDisabledOrRestored() {
        val message = pluginIncidentTitle(MIUI_RETENTION_ID, "Hook exited with code 1.",
            "MIUI worker cause android.os.TransactionTooLargeException")
        assertTrue(message.contains("activity-list transaction"))
        assertTrue(message.contains("unverified"))
        assertFalse(message.contains("disabled"))
        assertEquals("Other failure", pluginIncidentTitle("other", "Other failure", "TransactionTooLargeException"))
    }

    @Test fun divergentMiuiWriteNamesTheCauseWithoutSettlingOrDiscardingEvidence() {
        val message = "Hook exited with code 1. Side effects may have occurred."
        for (field in listOf("hide_self", "show_hidden")) {
            val log = "MIUI stage: starting worker (enable)\n" +
                "MIUI worker failure java.io.IOException: Pending write differs from both saved images for $field\n" +
                "  at Txn.reconcileWrite(Txn.java:540)\n"
            val incident = PluginIncident(239, "request", 2852, MIUI_RETENTION_ID, "generation",
                "enable", "fail", message, log, null, false, false)
            assertEquals("MIUI's activity list changed during an unfinished write. Recovery is still required.", incident.title)
            assertEquals(message, incident.message)
            assertFalse(incident.verified)
            assertTrue(incident.diagnostic().contains(log))
            assertEquals(message, incident.copy(pluginId = "other").title)
            assertEquals(message, incident.copy(log = log.replace("for $field", "for unknown")).title)
            assertEquals(message, incident.copy(log = "quoted: " + log.lines()[1]).title)
        }
    }

    @Test fun unknownFailureRetainsDiagnosticIdentityAndEvidence() {
        val incident = PluginIncident(1, "request", 2, "battery", "generation", "disable", "unknown",
            "Session owner was lost.", "partial worker output", null, false, false)
        assertTrue(incident.diagnostic().contains("historical; timestamp unavailable"))
        assertTrue(incident.diagnostic().contains("partial worker output"))
        assertTrue(incident.diagnostic().contains("Recovery verified: false"))
    }

    @Test fun historyPrioritizesLatestAffectedPluginAndKeepsTheOriginalBinderFailure() {
        fun row(id: Long, plugin: String, message: String, log: String = "") =
            PluginIncident(id, "request-$id", id, plugin, null, "interval", "fail", message, log, null, false, false)
        val battery = row(10, "battery", "Owner lost")
        val binder = row(11, MIUI_RETENTION_ID, "Hook failed", "android.os.TransactionTooLargeException")
        val skipped = row(12, MIUI_RETENTION_ID, LEGACY_REFRESH_BLOCKED)
        val history = incidentHistory(listOf(skipped, binder, battery), mapOf("battery" to "Battery", MIUI_RETENTION_ID to "MIUI"))
        assertEquals(listOf(MIUI_RETENTION_ID, "battery"), history.days.single().groups.map { it.key })
        assertEquals(2, history.rows.size)
        assertEquals("Application refresh", history.rows.first().timeLabel)
        assertTrue(history.rows.first().processLabel.contains("activity-list transaction"))
        assertTrue(pluginIncidentVisible(skipped.copy(status = "unknown")))
        assertTrue(pluginIncidentVisible(skipped.copy(log = "Actual execution output")))
        assertTrue(pluginIncidentVisible(skipped.copy(pluginId = "another")))
    }
    @Test fun identicalErrorsCollapseAcrossGenerationsWithoutLosingEvidence() {
        val a = PluginIncident(1, "one", 1, "battery", "old", "disable", "unknown",
            "Owner lost", "evidence", null, true, true)
        val b = a.copy(id=2, receiptKey="two", revision=2, generation="new", acknowledged=false, verified=false)
        val groups = groupPluginIncidents(listOf(a, b))
        assertEquals(1, groups.size)
        assertEquals(listOf(2L,1L), groups.single().ids)
        assertFalse(groups.single().acknowledged)
        assertFalse(groups.single().verified)
        assertTrue(groups.single().diagnostic().contains("Request: one"))
        assertTrue(groups.single().diagnostic().contains("Request: two"))
        assertEquals(2, groupPluginIncidents(listOf(a,b.copy(log="different cause"))).size)
        assertEquals(2, groupPluginIncidents(listOf(a,b.copy(pluginId="other"))).size)
        assertEquals(2, groupPluginIncidents(listOf(a,b.copy(status="fail"))).size)
        assertEquals(2, groupPluginIncidents(listOf(a,b.copy(event="enable"))).size)
        assertEquals(2, groupPluginIncidents(listOf(a,b.copy(message="Different failure"))).size)
    }

    @Test fun newNativeTerminationUsesOccurrenceOrderInsteadOfItsOldStartRevision() {
        val earlier = PluginIncident(1, "@native/first/termination", 40, "screen-awake", "old",
            "session", "fail", "Session ended", "Session owner: first\nReason: hold_lost",
            1_000, true, true)
        val other = earlier.copy(id = 2, receiptKey = "other", revision = 50, event = "enable",
            message = "Other failure", recordedAt = 2_000)
        val latest = earlier.copy(id = 3, receiptKey = "@native/second/termination", revision = 10,
            generation = "new", log = "Session owner: second\nReason: hold_lost",
            recordedAt = 3_000, acknowledged = false, verified = false)

        val groups = groupPluginIncidents(listOf(earlier, other, latest))
        assertEquals(listOf(3L, 2L), groups.map { it.latest.id })
        assertEquals(listOf(3L, 1L), groups.first().ids)
        assertEquals(latest, PluginIncidentGroup(listOf(earlier, latest)).latest)
        assertFalse(groups.first().acknowledged)
        assertFalse(groups.first().verified)
        assertTrue(groups.first().diagnostic().contains(earlier.log))
        assertTrue(groups.first().diagnostic().contains(latest.log))
    }

    @Test fun equalReceiptRevisionsAndMissingTimesStillHaveStableNewestOccurrenceOrder() {
        val earlier = PluginIncident(1, "@native/first/termination", 0, "screen-awake", null,
            "session", "fail", "Session ended", "Reason: hold_lost", null, false, false)
        val latest = earlier.copy(id = 2, receiptKey = "@native/second/termination")
        for (rows in listOf(listOf(earlier, latest), listOf(latest, earlier))) {
            val group = groupPluginIncidents(rows).single()
            assertEquals(listOf(2L, 1L), group.ids)
            assertEquals(latest, group.latest)
        }
    }

    @Test fun volatileWorkerIdentityDoesNotSpamButExecutionDetailsRemainDistinct() {
        val a = PluginIncident(1,"one",1,MIUI_RETENTION_ID,"old","interval","fail","Killed",
            "MIUI stage: worker interval pid=123 boot_ms=456 elapsed_ms=1\nKilled",null,false,false)
        val b = a.copy(id=2,receiptKey="two",revision=2,
            log="MIUI stage: worker interval pid=789 boot_ms=900 elapsed_ms=2\nKilled")
        assertEquals(1,groupPluginIncidents(listOf(a,b)).size)
        assertEquals(2,groupPluginIncidents(listOf(a,b.copy(log=b.log+"\nAnother error"))).size)
        assertEquals("cancelled",pluginClaimFailureStatus(PluginBusy()))
        assertEquals("fail",pluginClaimFailureStatus(java.io.IOException("disk error")))
    }

    @Test fun nativeGroupingNormalizesOnlyKnownIdentityLinesAndKeepsOtherEvidenceDistinct() {
        val first = PluginIncident(1, "@native/first/termination", 1, "screen-awake", "old",
            "session", "fail", "Session ended",
            "Session owner: first\nStart request: start-one\nReason: hold_lost", null, false, false)
        val repeated = first.copy(id = 2, receiptKey = "@native/second/termination", revision = 2,
            generation = "new", log = "Session owner: second\nStart request: start-two\nReason: hold_lost")
        val group = groupPluginIncidents(listOf(first, repeated)).single()
        assertEquals(listOf(2L, 1L), group.ids)
        assertTrue(group.diagnostic().contains(first.log))
        assertTrue(group.diagnostic().contains(repeated.log))
        assertEquals(2, groupPluginIncidents(listOf(first,
            repeated.copy(log = repeated.log.replace("hold_lost", "service_stopped")))).size)
        assertEquals(2, groupPluginIncidents(listOf(first, repeated.copy(log = repeated.log + "\nCleanup failed"))).size)
        val missingReason = first.copy(log = "Failure A")
        assertEquals(2, groupPluginIncidents(listOf(missingReason, repeated.copy(log = "Failure B"))).size)
    }

    @Test fun miuiLogNormalizationDoesNotMergeAnotherPluginsDistinctEvidence() {
        val first = PluginIncident(1, "one", 1, "another-plugin", null, "run", "fail", "Failed",
            "MIUI stage: worker pid=123\nINJECTOR_REFRESH_BOOT one", null, false, false)
        val repeated = first.copy(id = 2, receiptKey = "two", revision = 2)
        assertEquals(1, groupPluginIncidents(listOf(first, repeated)).size)
        assertEquals(2, groupPluginIncidents(listOf(first,
            repeated.copy(log = first.log.replace("123", "456")))).size)
        assertEquals(2, groupPluginIncidents(listOf(first,
            repeated.copy(log = first.log.replace("BOOT one", "BOOT two")))).size)
    }

    @Test fun expectedNativeLifecycleIsQuietButExceptionalTerminationIsRecorded() {
        for (reason in listOf("expired","disabled","notification_stop","screen_off","locked",
                "resume_cancelled","start_rollback"))
            assertTrue(reason,expectedNativeSessionEnd(reason))
        for (reason in listOf("hold_lost","service_stopped","resume_failed","pause_failed","task_removed",
                "notifications_unavailable","new_unknown_failure","expired_with_error","start_rollback_failed",""))
            assertFalse(reason,expectedNativeSessionEnd(reason))
        assertNull(nativeProcessLossReason(listOf(RecoveryExit(16,200)),100))
        assertNull(nativeProcessLossReason(listOf(RecoveryExit(4,99)),100))
        assertEquals("process_exit_4",nativeProcessLossReason(listOf(RecoveryExit(4,200)),100))
    }

    @Test fun explicitForegroundAdmissionRefusalIsNotAnExecutionFailure() {
        requirePluginAdmission(true,"already allowed")
        val failure=runCatching { requirePluginAdmission(false,"Open injector to start this session.") }.exceptionOrNull()
        assertTrue(failure is PluginAdmissionBlocked)
        assertEquals("cancelled",pluginClaimFailureStatus(failure as Exception))
        assertEquals("fail",pluginClaimFailureStatus(IllegalStateException("Unexpected worker death")))
    }
}
