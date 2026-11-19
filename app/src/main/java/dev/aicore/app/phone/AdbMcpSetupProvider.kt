package dev.aicore.app.phone

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import dev.aicore.app.BuildConfig
import java.io.FileNotFoundException
import java.io.IOException

/** A write-only destination for an explicitly armed, foreground RC setup. */
class AdbMcpSetupProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (Binder.getCallingUid() != SHELL_UID) throw SecurityException("Android shell required")
        if (mode != "w" || uri.scheme != "content" || uri.encodedAuthority != AUTHORITY ||
            uri.encodedQuery != null || uri.encodedFragment != null) throw unavailable()
        val offer = offers.claim(uri.encodedPath, SystemClock.elapsedRealtime()) ?: throw unavailable()

        val pipe = try { ParcelFileDescriptor.createReliablePipe() } catch (_: IOException) {
            finish(offer, null)
            throw unavailable()
        }
        val (reader, writer) = pipe
        var started = false
        try {
            Thread({
                var bearer: McpBearer? = null
                try { reader.use { bearer = readBearer(it, offer) } }
                catch (_: IOException) { bearer = null }
                catch (_: ErrnoException) { bearer = null }
                finally { finish(offer, bearer) }
            }, "RC ADB setup").start()
            started = true
            return writer
        } finally {
            if (!started) {
                runCatching { reader.close() }
                runCatching { writer.close() }
                finish(offer, null)
            }
        }
    }

    private fun readBearer(pipe: ParcelFileDescriptor, offer: AdbSetupOffers.Offer): McpBearer? {
        val fd = pipe.fileDescriptor
        val ready = OsConstants.POLLIN or OsConstants.POLLHUP
        val request = StructPollfd().apply { this.fd = fd; events = ready.toShort() }
        val poll = arrayOf(request)
        val bytes = ByteArray(65)
        var size = 0
        try {
            while (size < bytes.size) {
                val now = SystemClock.elapsedRealtime()
                if (!offers.isActive(offer, now)) return null
                val timeout = minOf(200L, offer.expiresAt - now).toInt()
                if (Os.poll(poll, timeout) == 0) continue
                if ((request.revents.toInt() and ready) == 0) return null
                val count = Os.read(fd, bytes, size, bytes.size - size)
                if (count == 0) {
                    pipe.checkError()
                    return if (size == 64) McpBearer.supplied(String(bytes, 0, size, Charsets.US_ASCII)) else null
                }
                size += count
            }
            return null
        } finally {
            bytes.fill(0)
        }
    }

    private fun finish(offer: AdbSetupOffers.Offer, bearer: McpBearer?) {
        offers.finishRead(offer)
        main.post { offer.complete(offer, bearer) }
    }

    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = throw UnsupportedOperationException()
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    internal companion object {
        private const val SHELL_UID = 2000
        private const val AUTHORITY = BuildConfig.APPLICATION_ID + ".adb-setup"
        const val OFFER_MILLIS = 30_000L
        val offers = AdbSetupOffers()
        private val main = Handler(Looper.getMainLooper())
        private fun unavailable() = FileNotFoundException("No matching foreground RC setup is available")
    }
}
