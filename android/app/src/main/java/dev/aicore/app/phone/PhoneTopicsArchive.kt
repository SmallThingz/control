package dev.aicore.app.phone

import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Standalone, validated copies including committed WAL data, without checkpointing the live store. */
internal object PhoneTopicsArchive {
    private val sidecars = listOf("-wal", "-shm", "-journal")
    private const val copyPageRows = 128

    private fun rejectSidecars(file: File) {
        require(sidecars.none { Files.exists(File(file.path + it).toPath(), NOFOLLOW_LINKS) }) {
            "Topics snapshot has unexpected SQLite sidecars."
        }
    }

    fun validate(file: File) {
        rejectSidecars(file)
        require(!Files.isSymbolicLink(file.toPath()) && file.isFile) { "Topics database is unavailable." }
        val header = ByteArray(20)
        file.inputStream().use { input ->
            var count = 0
            while (count < header.size) {
                val next = input.read(header, count, header.size - count)
                if (next < 0) break
                count += next
            }
            require(count == 20 && header[18] == 1.toByte() && header[19] == 1.toByte()) {
                "Topics snapshot must be a standalone database."
            }
        }
        PhoneTopicsDatabase.open(file, readonly = true).use { validateConnection(it, standalone = true) }
        rejectSidecars(file)
    }

    private fun schema(db: SQLiteDatabase, signal: CancellationSignal?) =
        db.rawQuery("SELECT type, name, tbl_name, sql FROM sqlite_master ORDER BY name", null, signal).use { cursor ->
            buildList { while (cursor.moveToNext()) add((0..3).map { cursor.topicValue(it) }) }
        }

    private fun validateConnection(db: SQLiteDatabase, standalone: Boolean, signal: CancellationSignal? = null) {
        PhoneTopicsDatabase.memory().use { expected ->
            PhoneTopicsDatabase.initialize(expected)
            require(schema(db, signal) == schema(expected, signal)) { "Topics database schema does not match Control." }
        }
        db.rawQuery("PRAGMA integrity_check(1)", null, signal).use {
            require(it.moveToFirst() && it.getString(0) == "ok") { "Topics database failed integrity validation." }
        }
        db.rawQuery("PRAGMA foreign_key_check", null, signal).use {
            require(!it.moveToFirst()) { "Topics database contains invalid references." }
        }
        if (standalone) db.rawQuery("PRAGMA journal_mode", null, signal).use {
            require(it.moveToFirst() && it.getString(0) == "delete") { "Topics snapshot must be a standalone database." }
        }
    }

    fun snapshot(source: File, destination: File) = snapshot(source, destination, {}, System::nanoTime)

    // The observation hook and clock allow deterministic concurrent-writer/deadline tests.
    internal fun snapshot(source: File, destination: File, copiedRow: () -> Unit, clock: () -> Long) {
        rejectSidecars(destination)
        val deadline = clock() + TimeUnit.SECONDS.toNanos(30)
        val signal = CancellationSignal()
        val timer = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "topics-backup-deadline").apply { isDaemon = true }
        }
        val timeout = timer.schedule({ signal.cancel() }, 30, TimeUnit.SECONDS)
        fun checkDeadline() {
            check(clock() < deadline && !signal.isCanceled) { "Topics database backup timed out." }
        }
        var created = false
        try {
            Files.createFile(destination.toPath(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            created = true
            PhoneTopicsDatabase.open(source, readonly = true).use { original ->
                // API 28 has no public read-only transaction method. SAVEPOINT starts a
                // deferred read transaction on this private, non-WAL single-connection pool.
                // The source itself may be WAL: writers can commit while our snapshot stays fixed.
                original.execSQL("SAVEPOINT topics_snapshot")
                try {
                    validateConnection(original, standalone = false, signal)
                    checkDeadline()
                    PhoneTopicsDatabase.open(destination).use { copy ->
                        for (pragma in listOf("user_version", "application_id")) {
                            original.rawQuery("PRAGMA $pragma", null, signal).use {
                                check(it.moveToFirst())
                                copy.execSQL("PRAGMA $pragma=${it.getLong(0)}")
                            }
                        }
                        PhoneTopicsDatabase.initialize(copy)
                        copy.beginTransaction()
                        try {
                            for (table in PhoneTopicsDatabase.tables) {
                                checkDeadline()
                                copy.execSQL("DELETE FROM $table")
                                // The exact validated schema has ordinary rowid tables,
                                // including sqlite_sequence (whose name is not a unique key).
                                // Bound each CursorWindow refill to this page, not the table.
                                var after: Long? = null
                                var copied: Int
                                do {
                                    checkDeadline()
                                    copied = 0
                                    val where = if (after == null) "" else " WHERE rowid > ?"
                                    val arguments = after?.let { arrayOf(it.toString()) }
                                    original.rawQuery("SELECT rowid,* FROM $table$where ORDER BY rowid LIMIT $copyPageRows", arguments, signal).use { cursor ->
                                        val placeholders = List(cursor.columnCount - 1) { "?" }.joinToString(",")
                                        copy.compileStatement("INSERT INTO $table VALUES($placeholders)").use { insert ->
                                            while (cursor.moveToNext()) {
                                                checkDeadline()
                                                insert.clearBindings()
                                                for (index in 1 until cursor.columnCount) when (val value = cursor.topicValue(index)) {
                                                    null -> insert.bindNull(index)
                                                    is Long -> insert.bindLong(index, value)
                                                    is Double -> insert.bindDouble(index, value)
                                                    is ByteArray -> insert.bindBlob(index, value)
                                                    else -> insert.bindString(index, value as String)
                                                }
                                                insert.executeInsert()
                                                after = cursor.getLong(0) // No +1: MAX_VALUE must not wrap.
                                                copied++
                                                copiedRow()
                                            }
                                        }
                                    }
                                } while (copied == copyPageRows)
                            }
                            validateConnection(copy, standalone = true, signal)
                            checkDeadline()
                            copy.setTransactionSuccessful()
                        } finally {
                            copy.endTransaction()
                        }
                    }
                } finally {
                    original.execSQL("RELEASE topics_snapshot")
                }
            }
            rejectSidecars(destination)
            checkDeadline()
        } catch (failure: Throwable) {
            if (created) {
                // Only files owned by this attempt can be removed; an existing output is never touched.
                (listOf("") + sidecars).forEach { suffix ->
                    runCatching { Files.deleteIfExists(File(destination.path + suffix).toPath()) }
                        .exceptionOrNull()?.let(failure::addSuppressed)
                }
            }
            throw failure
        } finally {
            timeout.cancel(false)
            timer.shutdownNow()
        }
    }
}
