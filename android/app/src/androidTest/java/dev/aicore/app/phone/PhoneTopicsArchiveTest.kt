package dev.aicore.app.phone

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

open class PhoneTopicsArchiveTest {
    private lateinit var directory: File
    private lateinit var source: File
    private lateinit var output: File

    @Before fun setupArchive() {
        directory = Files.createTempDirectory("control-topics-archive-").toFile()
        source = File(directory, "topics #?%.sqlite3")
        output = File(directory, "snapshot.sqlite3")
        PhoneTopics(source).use { it.dispatch("a", PhoneTopics.json("action" to "create", "topic" to "phone", "description" to "before")) }
    }

    @After fun cleanupArchive() { directory.deleteRecursively() }

    private fun standalone() {
        PhoneTopicsArchive.validate(output)
        assertEquals(1, output.readBytes()[18].toInt())
        assertEquals(1, output.readBytes()[19].toInt())
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(output.toPath()))
        for (suffix in listOf("-wal", "-shm", "-journal")) assertFalse(File(output.path + suffix).exists())
    }

    private fun rejected(action: () -> Unit) {
        try { action(); fail("Expected archive rejection") } catch (_: Exception) { }
    }

    private fun absent() {
        for (suffix in listOf("", "-wal", "-shm", "-journal"))
            assertFalse(Files.exists(File(output.path + suffix).toPath(), NOFOLLOW_LINKS))
    }

    @Test fun walSnapshotIncludesCommittedButNotUncommittedRows() {
        PhoneTopicsDatabase.open(source, wal = true).use { writer ->
            writer.rawQuery("PRAGMA wal_autocheckpoint=0", null).use { it.moveToFirst() }
            writer.topicWrite("UPDATE topics SET description=?", "committed")
            writer.beginTransactionNonExclusive()
            try {
                writer.topicWrite("UPDATE topics SET description=?", "uncommitted")
                PhoneTopicsArchive.snapshot(source, output)
                standalone()
                PhoneTopicsDatabase.open(output, readonly = true).use {
                    assertEquals("committed", it.topicRows("SELECT description FROM topics").single()["description"])
                }
                assertEquals("uncommitted", writer.topicRows("SELECT description FROM topics").single()["description"])
                assertTrue(writer.inTransaction())
            } finally { writer.endTransaction() }
            assertEquals("committed", writer.topicRows("SELECT description FROM topics").single()["description"])
            assertEquals("wal", writer.topicRows("PRAGMA journal_mode").single()["journal_mode"])
        }
    }

    @Test fun concurrentWriterCannotTearSnapshotAcrossCursorWindows() {
        PhoneTopicsDatabase.open(source, wal = true).use { writer ->
            val id = writer.topicRows("SELECT id FROM topics").single()["id"]
            writer.beginTransactionNonExclusive()
            try {
                repeat(500) { index ->
                    writer.topicWrite("INSERT INTO messages(topic_id,actor,sender,request_id,text,created) VALUES(?,?,?,?,?,?)", id, "a", "a", "$index", "界".repeat(2000), 1.0)
                }
                writer.setTransactionSuccessful()
            } finally { writer.endTransaction() }
            var changed = false
            var count = 0
            PhoneTopicsArchive.snapshot(source, output, {
                count++
                // Commit after crossing a keyset page; later pages must retain
                // the same source snapshot despite updates and a new tail row.
                if (!changed && count > 140) {
                    writer.beginTransactionNonExclusive()
                    try {
                        writer.topicWrite("UPDATE topics SET description=?", "after")
                        writer.topicWrite("UPDATE messages SET text=?", "after")
                        writer.topicWrite("INSERT INTO messages(topic_id,actor,sender,request_id,text,created) VALUES(?,?,?,?,?,?)", id, "a", "a", "later", "after", 2.0)
                        writer.setTransactionSuccessful()
                    } finally { writer.endTransaction() }
                    changed = true
                }
            }, System::nanoTime)
            assertTrue(changed)
            standalone()
            PhoneTopicsDatabase.open(output, readonly = true).use {
                assertEquals("before", it.topicRows("SELECT description FROM topics").single()["description"])
                assertEquals(500L, it.topicRows("SELECT COUNT(*) AS n FROM messages WHERE text=?", "界".repeat(2000)).single()["n"])
                assertEquals(500L, it.topicRows("SELECT COUNT(*) AS n FROM messages").single()["n"])
            }
            assertEquals("after", writer.topicRows("SELECT description FROM topics").single()["description"])
            assertEquals(501L, writer.topicRows("SELECT COUNT(*) AS n FROM messages").single()["n"])
        }
    }

    @Test fun keysetPagesPreserveSignedKeysTypesAndSequenceWithoutOffsets() {
        val blob = ByteArray(256 * 1024) { (it % 251).toByte() }
        val keys = listOf(Long.MIN_VALUE) + (-260L..0L).toList() + listOf(Long.MAX_VALUE)
        val values = keys.mapIndexed { index, _ -> when {
            index < 9 -> blob // More than one CursorWindow within the first bounded page.
            index % 3 == 0 -> 1.25
            index % 3 == 1 -> "text-$index"
            else -> Long.MAX_VALUE - index
        } }
        PhoneTopicsDatabase.open(source, wal = true).use { writer ->
            for (table in PhoneTopicsDatabase.tables) {
                val columns = writer.topicRows("PRAGMA table_info($table)").map { it["name"] }
                assertFalse("$table shadows rowid", columns.contains("rowid"))
                val plan = writer.topicRows("EXPLAIN QUERY PLAN SELECT rowid,* FROM $table WHERE rowid > ? ORDER BY rowid LIMIT 128", "0")
                    .joinToString { it.getValue("detail").toString() }
                assertTrue("$table must seek by rowid: $plan", plan.contains("USING INTEGER PRIMARY KEY"))
                assertFalse("$table must not sort a full table: $plan", plan.contains("TEMP B-TREE"))
            }
            writer.beginTransactionNonExclusive()
            try {
                keys.forEachIndexed { index, key -> writer.topicWrite("INSERT INTO settings(rowid,key,value) VALUES(?,?,?)", key, "extra-$index", values[index]) }
                // sqlite_sequence has no declared primary key or unique name constraint.
                writer.topicWrite("INSERT INTO sqlite_sequence(rowid,name,seq) VALUES(?,?,?)", Long.MIN_VALUE, "messages", 777L)
                writer.topicWrite("INSERT INTO sqlite_sequence(rowid,name,seq) VALUES(?,?,?)", 0L, null, "opaque")
                writer.topicWrite("INSERT INTO sqlite_sequence(rowid,name,seq) VALUES(?,?,?)", Long.MAX_VALUE, null, 3.25)
                writer.setTransactionSuccessful()
            } finally { writer.endTransaction() }
        }
        PhoneTopicsArchive.snapshot(source, output)
        standalone()
        PhoneTopicsDatabase.open(output, readonly = true).use { copy ->
            assertEquals(keys.size + 1L, copy.topicRows("SELECT COUNT(*) AS n FROM settings").single()["n"])
            keys.forEachIndexed { index, _ ->
                val value = copy.topicRows("SELECT value FROM settings WHERE key=?", "extra-$index").single()["value"]
                if (values[index] is ByteArray) assertArrayEquals(blob, value as ByteArray)
                else assertEquals(values[index], value)
            }
            val sequence = copy.topicRows("SELECT name,seq,typeof(seq) AS kind FROM sqlite_sequence ORDER BY rowid")
            assertEquals(listOf("messages", null, null), sequence.map { it["name"] })
            assertEquals(listOf(777L, "opaque", 3.25), sequence.map { it["seq"] })
            assertEquals(listOf("integer", "text", "real"), sequence.map { it["kind"] })
            for (table in listOf("messages", "batches", "delivery_items", "leases", "receipts"))
                assertEquals(0L, copy.topicRows("SELECT COUNT(*) AS n FROM $table").single()["n"])
        }
        PhoneTopics(output).use {
            assertEquals(778L, it.dispatch("a", PhoneTopics.json("action" to "send", "topic" to "phone", "request_id" to "next", "text" to "next")).getLong("message_id"))
        }
    }

    @Test fun deleteJournalSourceAndLiteralUriCharactersRemainIndependent() {
        PhoneTopicsDatabase.open(source).use { it.rawQuery("PRAGMA journal_mode=DELETE", null).use { cursor -> assertTrue(cursor.moveToFirst()) } }
        PhoneTopicsArchive.snapshot(source, output)
        standalone()
        PhoneTopicsDatabase.open(source).use { it.topicWrite("UPDATE topics SET description=?", "later") }
        PhoneTopicsDatabase.open(output, readonly = true).use {
            assertEquals("before", it.topicRows("SELECT description FROM topics").single()["description"])
        }
    }

    @Test fun snapshotRetainsAutoincrementHighWaterMarkAndAllTables() {
        PhoneTopics(source).use { bus ->
            bus.dispatch("a", PhoneTopics.json("action" to "send", "topic" to "phone", "request_id" to "one", "text" to "hello"))
            bus.dispatch("b", PhoneTopics.json("action" to "subscribe", "topic" to "phone", "from_start" to true))
            bus.dispatch("b", PhoneTopics.json("action" to "inbox"))
            bus.dispatch("a", PhoneTopics.json("action" to "claim", "topic" to "phone", "request_id" to "lease"))
        }
        PhoneTopicsDatabase.open(source, wal = true).use {
            it.execSQL("UPDATE sqlite_sequence SET seq=777 WHERE name='messages'")
            it.execSQL("PRAGMA user_version=17")
            it.execSQL("PRAGMA application_id=12345")
        }
        PhoneTopicsArchive.snapshot(source, output)
        standalone()
        PhoneTopicsDatabase.open(source, readonly = true).use { original ->
            PhoneTopicsDatabase.open(output, readonly = true).use { copy ->
                for (table in PhoneTopicsDatabase.tables) assertEquals(table, original.topicRows("SELECT * FROM $table"), copy.topicRows("SELECT * FROM $table"))
                assertEquals(original.topicRows("SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY name"), copy.topicRows("SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY name"))
                for (pragma in listOf("user_version", "application_id"))
                    assertEquals(original.topicRows("PRAGMA $pragma"), copy.topicRows("PRAGMA $pragma"))
            }
        }
        PhoneTopics(output).use {
            val next = it.dispatch("a", PhoneTopics.json("action" to "send", "topic" to "phone", "request_id" to "two", "text" to "new"))
            assertEquals(778, next.getInt("message_id"))
        }
    }

    @Test fun walHeaderRejectedEvenWithoutSidecars() {
        PhoneTopicsArchive.snapshot(source, output)
        RandomAccessFile(output, "rw").use { it.seek(18); it.write(byteArrayOf(2, 2)) }
        rejected { PhoneTopicsArchive.validate(output) }
        assertTrue(output.isFile)
    }

    @Test fun everySidecarIncludingDanglingLinksIsRejectedAndPreserved() {
        PhoneTopicsArchive.snapshot(source, output)
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            val sidecar = File(output.path + suffix)
            sidecar.writeText("existing")
            rejected { PhoneTopicsArchive.validate(output) }
            assertEquals("existing", sidecar.readText())
            sidecar.delete()
            Files.createSymbolicLink(sidecar.toPath(), File(directory, "absent").toPath())
            rejected { PhoneTopicsArchive.validate(output) }
            assertTrue(Files.isSymbolicLink(sidecar.toPath()))
            Files.delete(sidecar.toPath())
        }
    }

    @Test fun existingDestinationAndSidecarsAreNeverOverwritten() {
        output.writeText("keep")
        rejected { PhoneTopicsArchive.snapshot(source, output) }
        assertEquals("keep", output.readText())
        output.delete()
        val sidecar = File(output.path + "-journal").apply { writeText("keep") }
        rejected { PhoneTopicsArchive.snapshot(source, output) }
        assertFalse(output.exists())
        assertEquals("keep", sidecar.readText())
    }

    @Test fun missingDirectoryAndSymlinkSourcesFailWithCleanup() {
        for (bad in listOf(File(directory, "absent"), directory)) {
            rejected { PhoneTopicsArchive.snapshot(bad, output) }; absent()
        }
        val link = File(directory, "link")
        Files.createSymbolicLink(link.toPath(), source.toPath())
        rejected { PhoneTopicsArchive.snapshot(link, output) }; absent()
        assertTrue(source.isFile)
    }

    @Test fun schemaMismatchAndForeignKeysAreRejected() {
        PhoneTopicsDatabase.open(source).use { it.execSQL("CREATE TABLE unexpected(value TEXT)") }
        rejected { PhoneTopicsArchive.snapshot(source, output) }; absent()
        PhoneTopicsDatabase.open(source).use {
            it.execSQL("DROP TABLE unexpected")
            it.execSQL("INSERT INTO subscriptions VALUES('a','missing-topic',0)")
        }
        rejected { PhoneTopicsArchive.snapshot(source, output) }; absent()
        assertTrue(source.isFile)
    }

    @Test fun corruptSourceAndSnapshotAreRejectedWithoutDeletingInput() {
        val broken = File(directory, "broken.sqlite3").apply { writeText("not a database") }
        val before = broken.readBytes()
        rejected { PhoneTopicsArchive.snapshot(broken, output) }; absent()
        assertArrayEquals(before, broken.readBytes())
        PhoneTopicsArchive.snapshot(source, output)
        val page = PhoneTopicsDatabase.open(output, readonly = true).use {
            it.topicRows("SELECT rootpage FROM sqlite_master WHERE name='topics'").single()["rootpage"] as Long
        }
        val pageSize = PhoneTopicsDatabase.open(output, readonly = true).use { (it.topicRows("PRAGMA page_size").single()["page_size"] as Long).toInt() }
        RandomAccessFile(output, "rw").use { it.seek((page - 1) * pageSize); it.writeByte(0) }
        rejected { PhoneTopicsArchive.validate(output) }
        assertTrue(output.exists())
    }

    @Test fun deadlineAndThrowableRemoveOwnedOutputAndAllowRetry() {
        var ticks = 0
        rejected { PhoneTopicsArchive.snapshot(source, output, {}, { if (++ticks == 1) 0L else TimeUnit.SECONDS.toNanos(31) }) }
        absent()
        try {
            PhoneTopicsArchive.snapshot(source, output, { throw AssertionError("synthetic cancellation") }, System::nanoTime)
            fail("Expected cancellation")
        } catch (expected: AssertionError) { assertEquals("synthetic cancellation", expected.message) }
        absent()
        PhoneTopicsArchive.snapshot(source, output)
        standalone()
    }

    @Test fun realLegacyFixtureKeepsSchemaDataFingerprintsAndPendingBatch() {
        // The focused host supplies this file generated by the original Python engine.
        // Device execution may supply the same fixture through instrumentation setup.
        val fixture = System.getProperty("control.topics.legacyFixture")
        org.junit.Assume.assumeNotNull(fixture)
        val legacy = File(requireNotNull(fixture))
        assertTrue("Legacy fixture must exist", legacy.isFile)
        legacy.copyTo(source, overwrite = true)
        PhoneTopicsArchive.snapshot(source, output)
        standalone()
        PhoneTopicsDatabase.open(source, readonly = true).use { original ->
            PhoneTopicsDatabase.open(output, readonly = true).use { copy ->
                for (table in PhoneTopicsDatabase.tables) assertEquals(table, original.topicRows("SELECT * FROM $table"), copy.topicRows("SELECT * FROM $table"))
            }
        }
        PhoneTopics(source) { 1200.0 }.use { bus ->
            val retry = bus.dispatch("legacy-a", PhoneTopics.json("action" to "claim", "topic" to "custom/ui", "request_id" to "legacy-claim"))
            assertTrue(retry.getBoolean("acquired"))
            assertTrue(retry.getBoolean("replayed_receipt"))
            assertEquals(1300.0, retry.getDouble("expires_at"), 0.0)
            val inbox = bus.dispatch("legacy-b", PhoneTopics.json("action" to "inbox"))
            assertEquals("😀 legacy 界", inbox.getJSONArray("messages").getJSONObject(0).getString("text"))
            val duplicate = bus.dispatch("legacy-a", PhoneTopics.json("action" to "send", "topic" to "custom/ui", "request_id" to "legacy-message", "text" to "😀 legacy 界"))
            assertTrue(duplicate.getBoolean("duplicate"))
        }
    }

    @Test fun realLegacyWalFixtureIsRecoveredWithoutCheckpointingSource() {
        val fixture = System.getProperty("control.topics.legacyWalFixture")
        org.junit.Assume.assumeNotNull(fixture)
        val legacy = File(requireNotNull(fixture))
        for (suffix in listOf("", "-wal", "-shm")) {
            val part = File(legacy.path + suffix)
            assertTrue("Missing preserved legacy WAL part", part.isFile)
            part.copyTo(File(source.path + suffix), overwrite = true)
        }
        val wal = File(source.path + "-wal")
        val before = wal.readBytes()
        PhoneTopicsArchive.snapshot(source, output)
        standalone()
        assertArrayEquals("Export must not checkpoint or modify the source WAL", before, wal.readBytes())
        PhoneTopicsDatabase.open(output, readonly = true).use {
            assertEquals("😀 legacy 界", it.topicRows("SELECT text FROM messages").single()["text"])
            assertEquals(1L, it.topicRows("SELECT COUNT(*) AS n FROM delivery_items").single()["n"])
            assertEquals(4600.0, it.topicRows("SELECT expires FROM leases").single()["expires"])
        }
    }
}
