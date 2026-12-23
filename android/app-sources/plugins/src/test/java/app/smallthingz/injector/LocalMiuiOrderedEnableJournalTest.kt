package app.smallthingz.injector

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Identity/persistence only. No plugin handler, permissions, service, root or process execution. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class LocalMiuiOrderedEnableJournalTest {
    @get:Rule val temp = TemporaryFolder()
    private val generation = "db4569b7-af5a-43ac-8564-830b738f0601"
    private val boot = "f392625b-745c-46af-b48b-09779f0c8cb8"
    private val transaction = "ad0f1d26-eead-47f3-a4ec-8bff6f0f5d8e"
    private fun binding() = LocalMiuiOrderedEnableBinding(generation,
        "97c56c33-70cf-4d01-a6e7-ac31b94a6ce2", "674d5644-5f18-42ce-aadb-91bc9da4144c",
        "a".repeat(64), boot, "311f9bc3-f3cb-47a0-b5a5-b1d212bd2aef", "original-enable",
        "b".repeat(64), "c".repeat(64), "d".repeat(64))

    @Test fun exactPassiveLineOnlyAndCodeOnlyArtifactsStayDistinct() {
        val line = "PENDING_ENABLE_JOURNAL1 $transaction $boot $generation ${"c".repeat(64)} ${"d".repeat(64)} ENABLE hide_self\n"
        assertEquals(LocalMiuiPendingEnableJournal("c".repeat(64), "d".repeat(64), "hide_self"),
            LocalMiuiPendingEnableJournal.parse(line, transaction, boot, generation))
        listOf(line.trimEnd(), line + "\n", line.replace(" ENABLE ", " DISABLE "),
            line.replace("hide_self", "other"), line.replace(" ", "  "),
            line.replace("PENDING_ENABLE_JOURNAL1", "APPLIED"), line.replace("\n", "\r\n"),
            line.replace("c".repeat(64), "C".repeat(64))).forEach {
            assertThrows(Exception::class.java) { LocalMiuiPendingEnableJournal.parse(it, transaction, boot, generation) }
        }
        assertThrows(Exception::class.java) { LocalMiuiPendingEnableJournal.parse(line, generation, boot, generation) }
        assertThrows(Exception::class.java) { LocalMiuiPendingEnableJournal.parse(line, transaction, generation, generation) }
        assertThrows(Exception::class.java) { LocalMiuiPendingEnableJournal.parse(line, transaction, boot, boot) }
        val pin = REVIEWED_LOCAL_MIUI_CODE_ONLY_PACKAGES.single()
        assertEquals("14fec4f61e3a2d01131491e05cd695b1820635896c9a639196dcd389f7e8d5d6", pin.sha256)
        assertEquals("5a6321b9e3418e767f35e00cd0b3e2936a772de7", pin.sourceCommit)
        assertEquals(BUDGET_MIUI_ZIP_SHA256, pin.predecessorSha256)
        assertEquals(47_210, pin.size)
        assertFalse(REVIEWED_LOCAL_MIUI_PACKAGES.any { it.sha256 == pin.sha256 })
        val evidence = LocalMiuiCodeOnlyEvidence(generation, boot, "original-enable",
            "b".repeat(64), "d".repeat(64))
        for (historical in REVIEWED_LOCAL_MIUI_PACKAGES) {
            val args = JSONObject().put("plugin_id", MIUI_RETENTION_ID).put("installation_id", generation)
                .put("boot_id", boot).put("journal_sha256", "c".repeat(64))
                .put("sha256", historical.sha256).put("code_only_pending_enable", evidence.toJson())
            assertThrows(IllegalArgumentException::class.java) {
                LocalMiuiHandoff.parse(args) { error("Historical code-only request must refuse before reading") }
            }
        }
    }

    @Test fun strictReservationRoundTripAndMalformedIdentityRefusal() {
        val record = LocalMiuiOrderedEnableReservation(binding(), transaction)
        assertEquals(record, LocalMiuiOrderedEnableReservation.parse(JSONObject(record.toJson().toString())))
        val invalid = listOf<(JSONObject) -> Unit>(
            { it.put("extra", true) }, { it.put("transactionId", "1-1-1-1-1") },
            { it.getJSONObject("binding").put("journalSha256", "") },
            { it.getJSONObject("binding").put("generation", "../generation") },
            { it.getJSONObject("binding").put("predecessorKey", "old\nkey") },
            { it.getJSONObject("binding").put("packageSha256", JSONObject.NULL) },
            { it.getJSONObject("binding").put("extra", true) },
            { it.getJSONObject("binding").put("predecessorKey", transaction) },
        )
        invalid.forEach { change ->
            val json = record.toJson(); change(json)
            assertThrows(Exception::class.java) { LocalMiuiOrderedEnableReservation.parse(json) }
        }
    }

    @Test fun lostReplyAndFreshUiAttemptReuseSameCommittedIdentityWithoutChangingOldReceipt() {
        val file = temp.newFile()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE receipts(key TEXT PRIMARY KEY,status TEXT,log TEXT,revision INTEGER)")
            db.execSQL("INSERT INTO receipts VALUES('original-enable','unknown','original log',17)")
            val journal = LocalMiuiOrderedEnableJournal(db)
            assertEquals(transaction, journal.reserve(binding()) { transaction }.transactionId)
        }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val reopened = LocalMiuiOrderedEnableJournal(db)
            val stored = reopened.reserve(binding()) { error("A fresh UI attempt must not allocate a new transaction") }
            assertEquals(transaction, stored.transactionId)
            assertEquals(stored, reopened.read())
            db.rawQuery("SELECT status,log,revision FROM receipts WHERE key='original-enable'", null).use {
                assertTrue(it.moveToFirst()); assertEquals("unknown", it.getString(0))
                assertEquals("original log", it.getString(1)); assertEquals(17, it.getInt(2))
                assertFalse(it.moveToNext())
            }
        }
    }

    @Test fun changedBindingsRefuseWithoutReplacingTheLineage() {
        SQLiteDatabase.openOrCreateDatabase(temp.newFile(), null).use { db ->
            val journal = LocalMiuiOrderedEnableJournal(db)
            val original = journal.reserve(binding()) { transaction }
            listOf(binding().copy(generation = boot), binding().copy(state = boot), binding().copy(approval = boot),
                binding().copy(packageSha256 = "e".repeat(64)), binding().copy(boot = generation),
                binding().copy(predecessorGeneration = boot), binding().copy(predecessorKey = "fresh-key"),
                binding().copy(predecessorReceiptSha256 = "e".repeat(64)),
                binding().copy(journalSha256 = "e".repeat(64)), binding().copy(migrationSha256 = "e".repeat(64)))
                .forEach { changed ->
                    assertThrows(IllegalStateException::class.java) {
                        journal.reserve(changed) { error("Changed lineage must not allocate") }
                    }
                    assertEquals(original, journal.read())
                }
        }
    }

    @Test fun allocationFailureNestedTransactionAndCorruptIndexCannotReturnAnIdentity() {
        SQLiteDatabase.openOrCreateDatabase(temp.newFile(), null).use { db ->
            val journal = LocalMiuiOrderedEnableJournal(db)
            assertThrows(IllegalStateException::class.java) { journal.reserve(binding()) { error("allocation failed") } }
            assertNull(journal.read())
            db.beginTransaction()
            try {
                assertThrows(IllegalStateException::class.java) { journal.reserve(binding()) { transaction } }
            } finally { db.endTransaction() }
            assertNull(journal.read())
            journal.reserve(binding()) { transaction }
            db.execSQL("UPDATE local_miui_ordered_enable SET transaction_id=?", arrayOf(generation))
            assertThrows(IllegalStateException::class.java) { journal.read() }
            assertThrows(IllegalStateException::class.java) { journal.reserve(binding()) { transaction } }
        }
    }
}
