package dev.aicore.app.phone.browser

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import org.json.JSONObject

// Private, no-backup, bounded job receipts. No raw request/effective URL,
// credentials, headers, cookies, arbitrary path, or external URI is stored.
// Caller re-admits the exact original link explicitly after process death.
internal class BrowserPartialReceiptStore(context: Context) : BrowserPartialJournal {
    private val directory = File(context.noBackupFilesDir.canonicalFile, "browser-download-receipts-v1")

    // Empty dashboard/receipt lookups must not create persistent storage.
    // A missing directory is not an uncertain journal; an occupied or
    // symlinked path is. Only the first validated checkpoint may create it.
    private fun directoryReady(create: Boolean): Boolean {
        val attributes = try {
            Files.readAttributes(directory.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            null
        } catch (_: Exception) {
            throw BrowserPartialStorageUncertain()
        }
        if (attributes == null) {
            if (!create) return false
            if (!directory.mkdir()) throw BrowserPartialStorageUncertain()
        } else if (!attributes.isDirectory) throw BrowserPartialStorageUncertain()
        if (!directory.isDirectory || directory.canonicalFile != directory.absoluteFile)
            throw BrowserPartialStorageUncertain()
        return true
    }

    private fun file(job: String, createDirectory: Boolean = false): File? {
        if (!runCatching { UUID.fromString(job).toString() == job }.getOrDefault(false))
            throw BrowserPartialStorageUncertain()
        if (!directoryReady(createDirectory)) return null
        return File(directory, "$job.json").also {
            if (it.canonicalFile != it.absoluteFile) throw BrowserPartialStorageUncertain()
        }
    }

    private fun decode(text: String): BrowserPartialReceipt {
        val item = JSONObject(text)
        fun text(key: String) = item.opt(key) as? String ?: throw BrowserPartialStorageUncertain()
        fun number(key: String): Long = when (val value = item.opt(key)) {
            is Int -> value.toLong()
            is Long -> value
            else -> throw BrowserPartialStorageUncertain()
        }
        if (number("version") != 1L) throw BrowserPartialStorageUncertain()
        return BrowserPartialReceipt(text("job"), number("mediaId"), text("originalHash"),
            text("effectiveHash"), text("validator"), number("total"), number("committed"), text("name"), text("mime"))
    }

    private fun read(job: String): BrowserPartialReceipt? {
        val f = file(job) ?: return null
        if (!f.exists() && !File(f.path + ".bak").exists()) return null
        return try {
            AtomicFile(f).openRead().use { stream ->
                val bytes = ByteArray(4097)
                var n = 0
                while (n < bytes.size) {
                    val read = stream.read(bytes, n, bytes.size - n)
                    if (read < 0) break
                    if (read == 0) throw BrowserPartialStorageUncertain()
                    n += read
                }
                if (n > 4096) throw BrowserPartialStorageUncertain()
                decode(String(bytes, 0, n, Charsets.UTF_8)).also {
                    if (it.job != job) throw BrowserPartialStorageUncertain()
                }
            }
        } catch (_: Exception) { throw BrowserPartialStorageUncertain() }
    }

    // One app-wide owner serializes all mutations, including service
    // recreation. Unknown files/invalid receipts fail closed, not evicted.
    private fun receipts(): List<BrowserPartialReceipt> {
        if (!directoryReady(create = false)) return emptyList()
        val entries = directory.listFiles() ?: throw BrowserPartialStorageUncertain()
        if (entries.size > BROWSER_PARTIAL_COUNT_LIMIT * 3) throw BrowserPartialStorageUncertain()
        val jobs = entries.map { f ->
            val name = f.name.removeSuffix(".bak").removeSuffix(".new")
            if (!name.endsWith(".json")) throw BrowserPartialStorageUncertain()
            name.removeSuffix(".json")
        }.distinct()
        if (jobs.size > BROWSER_PARTIAL_COUNT_LIMIT) throw BrowserPartialStorageUncertain()
        return jobs.map { read(it) ?: throw BrowserPartialStorageUncertain() }
    }

    fun all(): List<BrowserPartialReceipt> = synchronized(lock) { receipts() }

    override fun admits(total: Long): Boolean = synchronized(lock) {
        val entries = receipts()
        total in 1..BROWSER_PARTIAL_LIMIT && entries.size < BROWSER_PARTIAL_COUNT_LIMIT &&
            entries.sumOf { it.total } <= BROWSER_PARTIAL_TOTAL_LIMIT - total
    }

    override fun contains(receipt: BrowserPartialReceipt): Boolean = synchronized(lock) { read(receipt.job) == receipt }

    override fun checkpoint(receipt: BrowserPartialReceipt): Unit = synchronized(lock) {
        val old = read(receipt.job)
        if (old != null) {
            if (old.copy(committed = receipt.committed) != receipt || receipt.committed < old.committed)
                throw BrowserPartialStorageUncertain()
        } else {
            if (receipt.committed != 0L) throw BrowserPartialStorageUncertain()
            val entries = receipts()
            if (entries.size >= BROWSER_PARTIAL_COUNT_LIMIT ||
                entries.any { it.mediaId == receipt.mediaId } ||
                entries.sumOf { it.total } > BROWSER_PARTIAL_TOTAL_LIMIT - receipt.total)
                throw BrowserPartialStorageUncertain()
        }
        val text = JSONObject().put("version", 1).put("job", receipt.job).put("mediaId", receipt.mediaId)
            .put("originalHash", receipt.originalHash).put("effectiveHash", receipt.effectiveHash)
            .put("validator", receipt.validator).put("total", receipt.total).put("committed", receipt.committed)
            .put("name", receipt.name).put("mime", receipt.mime).toString().toByteArray(Charsets.UTF_8)
        if (text.size > 4096) throw BrowserPartialStorageUncertain()
        val f = AtomicFile(file(receipt.job, createDirectory = true) ?: throw BrowserPartialStorageUncertain())
        val output = f.startWrite()
        try {
            output.write(text)
            output.fd.sync()
            f.finishWrite(output)
        } catch (failure: Exception) {
            f.failWrite(output)
            throw failure
        }
        if (read(receipt.job) != receipt) throw BrowserPartialStorageUncertain()
    }

    override fun remove(receipt: BrowserPartialReceipt): Unit = synchronized(lock) {
        if (read(receipt.job) != receipt) throw BrowserPartialStorageUncertain()
        AtomicFile(file(receipt.job) ?: throw BrowserPartialStorageUncertain()).delete()
        if (read(receipt.job) != null) throw BrowserPartialStorageUncertain()
    }

    companion object { private val lock = Any() }
}

// Only a generated pending MediaStore row is resumable. No arbitrary external
// URI or SAF provider is admitted. Query and descriptor checks are repeated
// before modifying the row; ownership failure leaves the item untouched.
internal class BrowserMediaStorePartial private constructor(
    private val context: Context, override val job: String, override val mediaId: Long,
) : BrowserOwnedPartial {
    private val resolver get() = context.contentResolver
    private val uri: Uri get() = ContentUris.withAppendedId(collection(), mediaId)
    private val pendingName = "control-download-$job.part"
    private val hasTrash = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    private val columns = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.IS_PENDING,
        MediaStore.MediaColumns.OWNER_PACKAGE_NAME, MediaStore.MediaColumns.RELATIVE_PATH) +
        if (hasTrash) arrayOf(MediaStore.MediaColumns.IS_TRASHED) else emptyArray()
    private val selection = columns.joinToString(" AND ") { "$it=?" }
    private val selectionArgs: Array<String> get() = arrayOf(pendingName, "1", context.packageName,
        Environment.DIRECTORY_DOWNLOADS + "/") + if (hasTrash) arrayOf("0") else emptyArray()

    private fun collection(): Uri {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw BrowserPartialStorageUncertain()
        return MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }

    private fun verify(receipt: BrowserPartialReceipt) {
        if (receipt.job != job || receipt.mediaId != mediaId) throw BrowserPartialStorageUncertain()
        verifyRow()
    }

    private fun rowPresence(): BrowserPartialPresence {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return BrowserPartialPresence.UNCERTAIN
        return runCatching {
            // Query the exact item URI, never filter by expected name: a
            // published/replaced/trashed visible row is uncertainty, not absent.
            // Include pending and trashed rows so default provider visibility
            // cannot by itself make them look missing.
            val cursor = if (hasTrash) {
                val args = Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                }
                resolver.query(uri, columns, args, null)
            } else {
                // API 29 has the older pending-inclusion URI API, and no
                // IS_TRASHED column. Do not query an unsupported column.
                @Suppress("DEPRECATION")
                resolver.query(MediaStore.setIncludePending(uri), columns, null, null, null)
            }
            cursor?.use { cursor ->
                when {
                    cursor.count == 0 -> BrowserPartialPresence.NOT_VISIBLE
                    cursor.count != 1 || !cursor.moveToFirst() -> BrowserPartialPresence.UNCERTAIN
                    columns.indices.all { cursor.getString(it) == selectionArgs[it] } &&
                        !cursor.moveToNext() -> BrowserPartialPresence.OWNED
                    else -> BrowserPartialPresence.UNCERTAIN
                }
            } ?: BrowserPartialPresence.UNCERTAIN
        }.getOrDefault(BrowserPartialPresence.UNCERTAIN)
    }

    override fun presence(receipt: BrowserPartialReceipt): BrowserPartialPresence =
        if (receipt.job == job && receipt.mediaId == mediaId) rowPresence()
        else BrowserPartialPresence.UNCERTAIN

    private fun verifyRow() {
        if (rowPresence() != BrowserPartialPresence.OWNED) throw BrowserPartialStorageUncertain()
    }

    private fun checkedDescriptor(receipt: BrowserPartialReceipt): ParcelFileDescriptor {
        verify(receipt)
        val fd = resolver.openFileDescriptor(uri, "rw") ?: throw BrowserPartialStorageUncertain()
        try {
            val stat = Os.fstat(fd.fileDescriptor)
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size !in receipt.committed..receipt.total)
                throw BrowserPartialStorageUncertain()
            verify(receipt)
            return fd
        } catch (failure: Exception) {
            fd.close()
            throw failure
        }
    }

    override fun openAt(receipt: BrowserPartialReceipt): BrowserPartialWriter {
        val fd = checkedDescriptor(receipt)
        val stream = ParcelFileDescriptor.AutoCloseOutputStream(fd)
        try {
            // The current item is an exact app-owned pending UUID row.
            // Truncate only an uncommitted crash tail, never another file.
            stream.channel.truncate(receipt.committed)
            stream.channel.position(receipt.committed)
            if (stream.channel.size() != receipt.committed) throw BrowserPartialStorageUncertain()
        } catch (failure: Exception) {
            stream.close()
            throw failure
        }
        return object : BrowserPartialWriter {
            override val output = stream
            override fun sync() { stream.flush(); stream.fd.sync() }
            override fun close() { stream.close() }
        }
    }

    override fun publish(receipt: BrowserPartialReceipt) {
        if (receipt.committed != receipt.total) throw BrowserPartialStorageUncertain()
        checkedDescriptor(receipt).use { fd ->
            if (Os.fstat(fd.fileDescriptor).st_size != receipt.total) throw BrowserPartialStorageUncertain()
        }
        verify(receipt)
        val count = resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, receipt.name)
            put(MediaStore.MediaColumns.MIME_TYPE, receipt.mime)
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, selection, selectionArgs)
        if (count != 1) throw BrowserPartialStorageUncertain()
    }

    override fun discard(receipt: BrowserPartialReceipt): Boolean = runCatching {
        verify(receipt)
        resolver.delete(uri, selection, selectionArgs) == 1
    }.getOrDefault(false)

    companion object {
        fun pendingValues(job: String) = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "control-download-$job.part")
            // MediaStore appends extensions such as .pdf for specific types, breaking
            // exact ownership checks. Publish the real type and name together on completion.
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        fun reopen(context: Context, receipt: BrowserPartialReceipt): BrowserMediaStorePartial =
            BrowserMediaStorePartial(context.applicationContext, receipt.job, receipt.mediaId)

        fun create(context: Context, job: String, name: String, mime: String, total: Long): BrowserMediaStorePartial {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || total !in 1..BROWSER_PARTIAL_LIMIT ||
                !runCatching { UUID.fromString(job).toString() == job }.getOrDefault(false) ||
                browserDownloadName(null, name) != name || mime.isBlank() || mime.length > 128)
                throw BrowserPartialStorageUncertain()
            // Reserve a conservative margin and fail closed on unavailable space
            // information. The provider may still reject a later write.
            val external = Environment.getExternalStorageDirectory()
            val free = android.os.StatFs(external.absolutePath).availableBytes
            if (free < total || free - total < 64L * 1024 * 1024) throw BrowserPartialStorageUncertain()
            val resolver = context.contentResolver
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val inserted = resolver.insert(collection, pendingValues(job)) ?: throw BrowserPartialStorageUncertain()
            val id = runCatching { ContentUris.parseId(inserted) }.getOrNull()
                ?: throw BrowserPartialStorageUncertain()
            if (id < 0 || inserted != ContentUris.withAppendedId(collection, id)) throw BrowserPartialStorageUncertain()
            return BrowserMediaStorePartial(context.applicationContext, job, id).also { it.verifyRow() }
        }
    }
}
