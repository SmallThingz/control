package app.smallthingz.injector

import android.app.Application
import android.app.ApplicationExitInfo
import android.database.sqlite.SQLiteDatabase
import android.view.View
import androidx.lifecycle.Lifecycle.State
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SessionLossDiagnosticsTest {
    private val token = "d12d8b28-431c-46a6-8b8a-780d5501d879"
    private val current = "47cc34bf-35fa-4570-a22c-6aa9b6b3b13d"
    private val owner = "2219c60d-a490-494d-b1e0-65fd8a2a6e02"
    private val generation = "8d57292d-8e25-4e1e-a6ef-5e8094817801"
    private val plugin = "battery-charge-limit"
    private val process = "app.smallthingz.injector"
    private val uid = 10383
    private val key = "@session/$owner/lost/$plugin"
    private val message = "Session owner was lost. Restoration is unconfirmed."
    private val exit = OwnerProcessExit(process, uid, uid, 21073,
        ApplicationExitInfo.REASON_PACKAGE_UPDATED, 1_700_000_000_000, ownerProcessSummary(token))
    private val receipt = PluginReceipt(key, plugin, "disable", "unknown", message, 10)

    private fun ownerRecord(processToken: String? = token): JSONObject = JSONObject()
        .put("nonce", owner).put("generation", generation).put("request", "original-start")
        .also { if (processToken != null) it.put("diagnosticProcessToken", processToken) }

    private fun classify(exits: List<OwnerProcessExit> = listOf(exit), sdk: Int = 35,
                         record: JSONObject = ownerRecord(), activeToken: String = current) =
        ownerPackageUpdateExit(sdk, record, generation, activeToken, process, uid, exits)

    @Test fun oneSummaryWriterUsesExistingOpaqueTokenAndStampsOnlyNewRecords() {
        val registration = OwnerProcessSummaryRegistration()
        val old = ownerRecord(null)
        val oldBytes = old.toString()
        val published = mutableListOf<ByteArray>()
        registration.register(35, token) { published += it }
        registration.register(35, current) { error("Second publication") }
        val fresh = ownerRecord(null)
        registration.stampNewOwner(fresh)
        assertEquals(1, published.size)
        assertEquals("injector-owner-v1:$token", published.single().toString(Charsets.US_ASCII))
        assertTrue(published.single().size <= 128)
        assertEquals(token, fresh.getString("diagnosticProcessToken"))
        assertEquals(oldBytes, old.toString())
        assertEquals(old.getString("nonce"), fresh.getString("nonce"))
        assertEquals(old.getString("generation"), fresh.getString("generation"))
        assertEquals(old.getString("request"), fresh.getString("request"))
    }

    @Test fun unsupportedOrFailedPublisherDoesNotRetryOrPreventOwnerPublication() {
        for (sdk in listOf(29, 30, 35)) {
            val registration = OwnerProcessSummaryRegistration()
            var calls = 0
            registration.register(sdk, token) { calls++; throw RuntimeException("throttled") }
            registration.register(35, token) { error("Must not retry") }
            val record = ownerRecord(null)
            registration.stampNewOwner(record)
            assertFalse(record.has("diagnosticProcessToken"))
            var written: String? = null
            PluginRuntime.SessionOwnerRecord.publish(null, null, generation, record.toString()) {
                written = it; true
            }
            assertEquals(record.toString(), written)
            assertEquals(if (sdk < 30) 0 else 1, calls)
        }
    }

    @Test fun diagnosticStampDoesNotSwallowOriginalOwnerCommitFailure() {
        val registration = OwnerProcessSummaryRegistration()
        registration.register(35, token) { }
        val record = ownerRecord(null)
        registration.stampNewOwner(record)
        val original = IllegalStateException("original ownership persistence failure")
        try {
            PluginRuntime.SessionOwnerRecord.publish(null, null, generation, record.toString()) { throw original }
            fail("Owner failure must still propagate")
        } catch (actual: IllegalStateException) {
            assertSame(original, actual)
        }
    }

    @Test fun exactTokenProcessUidAndUniqueApi34PackageUpdateAreRequired() {
        assertEquals(owner, classify()?.owner)
        assertEquals(generation, classify()?.generation)
        assertNotNull(classify(sdk = 34))
        assertNull(classify(sdk = 33))
        assertNull(classify(exits = emptyList()))
        assertNull(classify(exits = listOf(exit, exit)))
        assertNull(classify(record = ownerRecord(null)))
        assertNull(classify(record = ownerRecord("not-a-uuid")))
        assertNull(classify(activeToken = token))
        assertNull(classify(record = ownerRecord().put("generation", current)))
        assertNull(classify(record = ownerRecord().put("nonce", "bad")))
        for (bad in listOf(
            exit.copy(summary = null), exit.copy(summary = ownerProcessSummary(current)),
            exit.copy(summary = ("injector-owner-v2:$token").toByteArray()),
            exit.copy(summary = ownerProcessSummary(token)!! + byteArrayOf(0)),
            exit.copy(processName = "$process:external"), exit.copy(realUid = uid + 1),
            exit.copy(packageUid = uid + 1), exit.copy(pid = 0), exit.copy(timestamp = 0),
            exit.copy(reason = ApplicationExitInfo.REASON_CRASH),
            exit.copy(reason = ApplicationExitInfo.REASON_USER_REQUESTED),
            exit.copy(reason = ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE),
        )) assertNull(bad.toString(), classify(listOf(bad)))
    }

    @Test fun oldCrashThenLaterDifferentProcessUpdateCannotClassifyOldOwner() {
        val crash = exit.copy(reason = ApplicationExitInfo.REASON_CRASH)
        val laterUpdate = exit.copy(timestamp = exit.timestamp + 1000, summary = ownerProcessSummary(current))
        assertNull(classify(listOf(laterUpdate, crash)))
        // Any duplicate token record, including a conflicting reason or UID, is ambiguous.
        assertNull(classify(listOf(exit, crash)))
        assertNull(classify(listOf(exit, exit.copy(realUid = uid + 1))))
    }

    private fun database(metadata: Boolean = true): SQLiteDatabase = SQLiteDatabase.create(null).also { db ->
        db.execSQL("CREATE TABLE receipts (key TEXT UNIQUE,id TEXT,event TEXT,status TEXT,message TEXT,log TEXT,generation TEXT,revision INTEGER)")
        db.execSQL("CREATE TABLE verified_session_receipts (key TEXT PRIMARY KEY,verification TEXT)")
        PLUGIN_INCIDENT_SCHEMA.forEach(db::execSQL)
        if (metadata) SessionLossDiagnostics.createStore(db)
    }

    private fun loss(db: SQLiteDatabase, lossKey: String = key, revision: Long = 10) {
        db.execSQL("INSERT INTO receipts VALUES(?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(lossKey, plugin, "disable", "unknown", message, "", null, revision))
    }

    private fun restore(db: SQLiteDatabase, restoredGeneration: String = generation, status: String = "success",
                        log: String = "RESTORED $owner\n", restoredOwner: String = owner) {
        db.execSQL("INSERT INTO receipts VALUES(?,?,?,?,?,?,?,?)",
            arrayOf<Any?>("@recovery/$restoredOwner/restore", plugin, "disable", status,
                "Session restored.", log, restoredGeneration, 12))
    }

    private fun rawHistory(db: SQLiteDatabase): List<List<String?>> =
        listOf("receipts", "plugin_incidents", "verified_session_receipts").flatMap { table ->
            db.rawQuery("SELECT * FROM $table ORDER BY rowid", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(listOf(table) + (0 until cursor.columnCount).map {
                        if (cursor.isNull(it)) null else cursor.getString(it)
                    })
                }
            }
        }

    @Test fun matchingNewLossStaysVisibleUntilExactRestoreThenOnlyProjectionChanges() {
        database().use { db ->
            loss(db)
            val raw = rawHistory(db)
            SessionLossDiagnostics.recordNewLoss(db, receipt, classify())
            assertEquals(raw, rawHistory(db))
            val unconfirmed = readPluginIncidents(db).single()
            assertFalse(unconfirmed.expectedUpdateRestored)
            assertTrue(pluginIncidentVisible(unconfirmed))
            restore(db)
            val restoredRaw = rawHistory(db)
            val restored = readPluginIncidents(db).single()
            assertTrue(restored.verified)
            assertTrue(restored.expectedUpdateRestored)
            assertFalse(pluginIncidentVisible(restored))
            assertFalse(hasUnacknowledgedPluginIncidents(listOf(restored)))
            assertFalse(restored.acknowledged)
            assertEquals("unknown", restored.status)
            assertEquals(message, restored.message)
            assertEquals("", restored.log)
            assertEquals(restoredRaw, rawHistory(db))
        }
    }

    @Test fun originalGenerationAndExactRestorationStillRequiredWithLegacyNullLossGeneration() {
        for (mode in 0..4) database().use { db ->
            loss(db)
            SessionLossDiagnostics.recordNewLoss(db, receipt, classify())
            when (mode) {
                0 -> restore(db, restoredGeneration = current)
                1 -> restore(db, status = "unknown")
                2 -> restore(db, log = "RESTORED $current\n")
                3 -> restore(db, restoredOwner = current)
                4 -> {
                    // A generic verified link alone does not satisfy the exact restore predicate.
                    db.execSQL("INSERT INTO receipts VALUES('generic',?,'disable','success','Verified','',?,12)",
                        arrayOf(plugin, generation))
                    db.execSQL("INSERT INTO verified_session_receipts VALUES(?,'generic')", arrayOf(key))
                }
            }
            assertFalse(readPluginIncidents(db).first { it.receiptKey == key }.expectedUpdateRestored)
            assertTrue(pluginIncidentVisible(readPluginIncidents(db).first { it.receiptKey == key }))
        }
    }

    @Test fun attributionIsFrozenPerOccurrenceAndNeverReadFromReplacementOwner() {
        database().use { db ->
            loss(db)
            val cause = requireNotNull(classify())
            SessionLossDiagnostics.recordNewLoss(db, receipt, cause)
            // Replaced/new owner state is irrelevant; an existing attribution cannot be overwritten.
            SessionLossDiagnostics.recordNewLoss(db, receipt, cause.copy(generation = current))
            restore(db)
            assertTrue(readPluginIncidents(db).single().expectedUpdateRestored)
            loss(db, "@session/$current/lost/$plugin", 14)
            val ordinary = readPluginIncidents(db).first { it.revision == 14L }
            assertTrue(pluginIncidentVisible(ordinary))
            assertFalse(ordinary.expectedUpdateRestored)
            // Same key but another incident occurrence does not inherit the first attribution.
            db.execSQL("UPDATE receipts SET revision=15 WHERE key=?", arrayOf(key))
            assertFalse(readPluginIncidents(db).first { it.revision == 15L }.expectedUpdateRestored)
        }
    }

    @Test fun mixedUnexpectedLossAndSeparateStartFailureRemainVisible() {
        database().use { db ->
            loss(db); SessionLossDiagnostics.recordNewLoss(db, receipt, classify()); restore(db)
            loss(db, "@session/$current/lost/$plugin", 14)
            db.execSQL("INSERT INTO receipts VALUES('failed-start',?,'enable','fail','Start failed','detail',?,16)",
                arrayOf(plugin, generation))
            val rows = readPluginIncidents(db)
            val visible = groupPluginIncidents(rows).flatMap { it.occurrences }
            assertEquals(setOf(14L, 16L), visible.map { it.revision }.toSet())
            assertTrue(hasUnacknowledgedPluginIncidents(rows))
            assertEquals(3, rows.size) // The raw read retains the expected incident too.
        }
    }

    @Test fun missingStoreOrFailedDiagnosticWriteLeavesHistoryVisibleWithoutBackfill() {
        database(metadata = false).use { db ->
            loss(db); restore(db)
            val raw = rawHistory(db)
            SessionLossDiagnostics.recordNewLoss(db, receipt, classify()) // Missing table: optional failure.
            assertTrue(pluginIncidentVisible(readPluginIncidents(db).single()))
            SessionLossDiagnostics.createStore(db)
            // A later process/update read never classifies the existing legacy occurrence.
            assertTrue(readPluginIncidents(db).single().verified)
            assertFalse(readPluginIncidents(db).single().expectedUpdateRestored)
            assertEquals(raw, rawHistory(db))
        }
        val app = RuntimeEnvironment.getApplication()
        assertNull(SessionLossDiagnostics.capture(app, ownerRecord()) { throw IllegalStateException("store read failed") })
    }

    @Test fun readonlyLegacyIncidentReadDoesNotCreateDiagnosticTableOrChangeEvidence() {
        val app = RuntimeEnvironment.getApplication()
        val file = app.getDatabasePath("plugin-receipts.db")
        file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE receipts (key TEXT UNIQUE,id TEXT,event TEXT,status TEXT,message TEXT,log TEXT,generation TEXT,revision INTEGER)")
            db.execSQL("CREATE TABLE verified_session_receipts (key TEXT PRIMARY KEY,verification TEXT)")
            PLUGIN_INCIDENT_SCHEMA.forEach(db::execSQL)
            loss(db); restore(db)
        }
        val rows = readStoredPluginIncidents(app)
        assertEquals(1, rows.size)
        assertTrue(rows.single().verified)
        assertFalse(rows.single().expectedUpdateRestored)
        assertTrue(pluginIncidentVisible(rows.single()))
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT count(*) FROM sqlite_master WHERE name='session_owner_loss_diagnostics'", null).use {
                assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
            }
            db.rawQuery("SELECT status,message FROM receipts WHERE key=?", arrayOf(key)).use {
                assertTrue(it.moveToFirst()); assertEquals("unknown", it.getString(0)); assertEquals(message, it.getString(1))
            }
        }
    }
}

class SessionWindowTest {
    private fun allows(state: State? = State.STARTED, closing: Boolean = false, attached: Boolean = true,
                       shown: Boolean = true, windowVisibility: Int = View.VISIBLE,
                       recovery: Boolean = false, focused: Boolean = false, multiWindow: Boolean = false) =
        sessionWindowAllowsStart(state, closing, attached, shown, windowVisibility, recovery, focused, multiWindow)

    @Test fun explicitStartAcceptsPausedAndResumedVisibleWindowsWithoutFocus() {
        assertTrue(allows(State.STARTED))
        assertTrue(allows(State.RESUMED))
    }

    @Test fun invisibleOrClosingWindowCannotStartEvenWithFocus() {
        assertFalse(allows(state = null, focused = true))
        assertFalse(allows(State.CREATED, focused = true))
        assertFalse(allows(State.DESTROYED, focused = true))
        assertFalse(allows(closing = true, focused = true))
        assertFalse(allows(attached = false, focused = true))
        assertFalse(allows(shown = false, focused = true))
        assertFalse(allows(windowVisibility = View.INVISIBLE, focused = true))
        assertFalse(allows(windowVisibility = View.GONE, focused = true))
    }

    @Test fun recoveryRequiresVisibleResumedActivityWithFocusOrMultiWindow() {
        assertFalse(allows(State.STARTED, recovery = true, focused = true))
        assertFalse(allows(State.RESUMED, recovery = true))
        assertTrue(allows(State.RESUMED, recovery = true, multiWindow = true))
        assertFalse(allows(State.STARTED, recovery = true, multiWindow = true))
        assertFalse(allows(State.RESUMED, shown = false, recovery = true, focused = true))
        assertTrue(allows(State.RESUMED, recovery = true, focused = true))
    }
}
