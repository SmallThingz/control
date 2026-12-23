package dev.aicore.app.phone

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import java.io.InputStream
import java.io.OutputStream
import java.io.FilterInputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipOutputStream

internal sealed interface ControlExportArchiveResult<out T> {
    data class Saved<T>(val value: T) : ControlExportArchiveResult<T>
    data class Failed(val removed: Boolean, val interrupted: Boolean) : ControlExportArchiveResult<Nothing>
}

/** A staged import transfers to its caller only after the provider stream closes. */
internal fun <T : Any> readControlImportFile(
    open: () -> InputStream,
    discard: (T) -> Unit,
    read: (InputStream) -> T,
): T {
    var staged: T? = null
    try {
        return open().use { input -> read(input).also { staged = it } }
    } catch (failure: Exception) {
        staged?.let { draft ->
            try {
                discard(draft)
            } catch (cleanup: Exception) {
                if (cleanup !== failure) failure.addSuppressed(cleanup)
            }
        }
        throw failure
    }
}

/** The caller has already admitted a content DocumentsProvider URI. Run only on
 * the transfer worker. Direct asset opening forwards cancellation to openDocument;
 * the resolver's read-mode wildcard typed opening can discard that signal.
 * Keep an unstable client until the returned stream has finished closing, so
 * provider death does not create a stable dependency on its process. No retry. The
 * enclosing ControlImportRead supplies exactly-once stream-close ownership.
 */
internal fun openControlImportDocument(
    resolver: ContentResolver,
    uri: Uri,
    signal: CancellationSignal,
): InputStream {
    signal.throwIfCanceled()
    val client = requireNotNull(resolver.acquireUnstableContentProviderClient(uri))
    try {
        signal.throwIfCanceled()
        val descriptor = requireNotNull(client.openAssetFile(uri, "r", signal))
        val stream = try { descriptor.createInputStream() }
        catch (failure: Throwable) {
            try { descriptor.close() }
            catch (cleanup: Throwable) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
            throw failure
        }
        return object : FilterInputStream(stream) {
            override fun close() {
                // use preserves a stream-close failure and suppresses any client-close failure.
                client.use { stream.close() }
            }
        }
    } catch (failure: Throwable) {
        try { client.close() }
        catch (cleanup: Throwable) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
        throw failure
    }
}

/** One import's read ownership, created before its transfer task is queued.
 * Provider calls never run under the state lock or synchronously from cancel().
 * The two supplied serial lanes bound thread count, not provider execution time:
 * a blocked signal does not prevent late-input close, but stalls later signals;
 * a blocked close stalls later asynchronous closes. No unblock guarantee is made.
 * The transfer worker can start B only after A's actual open/read returns or aborts.
 */
internal class ControlImportRead(
    private val cancelOpening: () -> Unit,
    private val cancellation: Executor,
    private val closing: Executor,
) {
    private val lock = Any()
    private var started = false
    private var opening = false
    private var cancelled = false
    private var input: OwnedInput? = null

    fun open(acquire: () -> InputStream): InputStream {
        synchronized(lock) {
            if (cancelled) throw CancellationException("Import cancelled")
            check(!started)
            started = true
            opening = true
        }
        val acquired = try { OwnedInput(acquire()) }
        finally { synchronized(lock) { opening = false } }
        val accepted = synchronized(lock) {
            if (cancelled) false else {
                input = acquired
                true
            }
        }
        if (!accepted) {
            closeLater(acquired)
            throw CancellationException("Import cancelled")
        }
        return acquired
    }

    fun cancel() {
        val release: OwnedInput?
        val cancelOpen: Boolean
        synchronized(lock) {
            if (cancelled) return
            cancelled = true
            release = input
            input = null
            cancelOpen = opening
        }
        release?.let(::closeLater)
        if (cancelOpen) cancellation.execute { runCatching(cancelOpening) }
    }

    private fun closeLater(input: OwnedInput) {
        closing.execute { runCatching(input::close) }
    }

    private inner class OwnedInput(private val source: InputStream) : FilterInputStream(source) {
        private val closeClaimed = AtomicBoolean(false)

        override fun close() {
            if (!closeClaimed.compareAndSet(false, true)) return
            synchronized(lock) { if (input === this) input = null }
            // Preserve normal use{} close failures for readControlImportFile's staged cleanup.
            // Cancellation may race use{}; only one path invokes the underlying stream close.
            source.close()
        }
    }
}

internal fun <T> writeControlExportArchive(
    open: () -> OutputStream,
    removeIncomplete: () -> Boolean,
    write: (ZipOutputStream) -> T,
): ControlExportArchiveResult<T> = writeControlExportFile(open, removeIncomplete) { output ->
    ZipOutputStream(output).use(write)
}

internal fun <T> writeControlExportFile(
    open: () -> OutputStream,
    removeIncomplete: () -> Boolean,
    write: (OutputStream) -> T,
): ControlExportArchiveResult<T> = try {
    checkControlExportInterrupted()
    val result = open().buffered().use { output ->
        write(output).also { checkControlExportInterrupted() }
    }
    checkControlExportInterrupted()
    ControlExportArchiveResult.Saved(result)
} catch (failure: Exception) {
    val threadInterrupted = Thread.interrupted()
    val interrupted = threadInterrupted || failure is InterruptedException
    val removed = try {
        runCatching(removeIncomplete).getOrDefault(false)
    } finally {
        if (interrupted) Thread.currentThread().interrupt()
    }
    ControlExportArchiveResult.Failed(removed, interrupted)
}

internal fun checkControlExportInterrupted() {
    if (Thread.currentThread().isInterrupted) throw InterruptedException()
}
