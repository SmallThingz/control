package dev.aicore.app.phone

import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.nio.file.Files

/** Shared schema for the live store and portable archives; keep existing sqlite_master SQL intact. */
internal object PhoneTopicsDatabase {
    const val schema = """
CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value INTEGER NOT NULL);
INSERT OR IGNORE INTO settings VALUES('ttl_seconds',86400);
CREATE TABLE IF NOT EXISTS topics(
 id TEXT PRIMARY KEY, name TEXT UNIQUE NOT NULL, description TEXT NOT NULL,
 created REAL NOT NULL, last_activity REAL NOT NULL, ttl_seconds INTEGER);
CREATE TABLE IF NOT EXISTS messages(
 id INTEGER PRIMARY KEY AUTOINCREMENT, topic_id TEXT NOT NULL REFERENCES topics(id) ON DELETE CASCADE,
 actor TEXT NOT NULL, sender TEXT NOT NULL, request_id TEXT NOT NULL, text TEXT NOT NULL,
 created REAL NOT NULL, UNIQUE(actor,request_id));
CREATE INDEX IF NOT EXISTS messages_topic ON messages(topic_id,id);
CREATE TABLE IF NOT EXISTS subscriptions(
 actor TEXT NOT NULL, topic_id TEXT NOT NULL REFERENCES topics(id) ON DELETE CASCADE,
 cursor INTEGER NOT NULL, PRIMARY KEY(actor,topic_id));
CREATE TABLE IF NOT EXISTS batches(id TEXT PRIMARY KEY, actor TEXT UNIQUE NOT NULL);
CREATE TABLE IF NOT EXISTS delivery_items(
 batch_id TEXT NOT NULL REFERENCES batches(id) ON DELETE CASCADE,
 message_id INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
 PRIMARY KEY(batch_id,message_id));
CREATE TABLE IF NOT EXISTS leases(
 topic_id TEXT PRIMARY KEY REFERENCES topics(id) ON DELETE CASCADE,
 actor TEXT NOT NULL, token TEXT NOT NULL, started REAL NOT NULL, expires REAL NOT NULL);
CREATE TABLE IF NOT EXISTS receipts(
 actor TEXT NOT NULL, request_id TEXT NOT NULL, fingerprint TEXT NOT NULL,
 result TEXT NOT NULL, created REAL NOT NULL, PRIMARY KEY(actor,request_id));
"""

    val tables = listOf("settings", "topics", "messages", "subscriptions", "batches", "delivery_items", "leases", "receipts", "sqlite_sequence")

    fun initialize(db: SQLiteDatabase) {
        schema.split(';').map(String::trim).filter(String::isNotEmpty).forEach(db::execSQL)
    }

    fun open(file: File, readonly: Boolean = false, create: Boolean = false, wal: Boolean = false): SQLiteDatabase {
        require(!Files.isSymbolicLink(file.toPath())) { "Topic database must not be a symlink" }
        if (create) {
            require(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true) { "Topics directory is unavailable." }
        } else require(file.isFile) { "Topics database is unavailable." }
        return openPath(file.absolutePath, readonly, create, wal)
    }

    fun memory(): SQLiteDatabase = openPath(":memory:", false, true, false)

    private fun openPath(path: String, readonly: Boolean, create: Boolean, wal: Boolean): SQLiteDatabase {
        val flags = SQLiteDatabase.NO_LOCALIZED_COLLATORS or
            (if (readonly) SQLiteDatabase.OPEN_READONLY else SQLiteDatabase.OPEN_READWRITE) or
            (if (create) SQLiteDatabase.CREATE_IF_NECESSARY else 0) or
            (if (wal) SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING else 0)
        val params = SQLiteDatabase.OpenParams.Builder().setOpenFlags(flags)
            // Read-only archive handles have exactly one connection, never an idle eviction.
            // DELETE config does not change the journal mode of a read-only source.
            .setJournalMode(if (wal) "WAL" else "DELETE")
            .setIdleConnectionTimeout(Long.MAX_VALUE)
            // Android's default corruption handler deletes databases. Imported or live data
            // must survive a validation/open failure so the caller can recover it.
            .setErrorHandler(DatabaseErrorHandler { })
            .build()
        val db = SQLiteDatabase.openDatabase(File(path), params)
        try {
            db.rawQuery("PRAGMA busy_timeout=1000", null).use { it.moveToFirst() }
            db.execSQL("PRAGMA trusted_schema=OFF")
            return db
        } catch (failure: Throwable) {
            db.close()
            throw failure
        }
    }
}

internal fun SQLiteDatabase.topicRows(sql: String, vararg arguments: Any?): List<Map<String, Any?>> =
    rawQuery(sql, arguments.map { it?.toString() }.toTypedArray()).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(cursor.columnNames.indices.associate { cursor.columnNames[it] to cursor.topicValue(it) })
        }
    }

internal fun Cursor.topicValue(index: Int): Any? = when (getType(index)) {
    Cursor.FIELD_TYPE_NULL -> null
    Cursor.FIELD_TYPE_INTEGER -> getLong(index)
    Cursor.FIELD_TYPE_FLOAT -> getDouble(index)
    Cursor.FIELD_TYPE_BLOB -> getBlob(index)
    else -> getString(index)
}

internal fun SQLiteDatabase.topicWrite(sql: String, vararg arguments: Any?) = execSQL(sql, arguments)
