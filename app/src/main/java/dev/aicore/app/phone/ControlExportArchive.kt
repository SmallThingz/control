package dev.aicore.app.phone

import java.io.InputStream
import java.io.OutputStream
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
