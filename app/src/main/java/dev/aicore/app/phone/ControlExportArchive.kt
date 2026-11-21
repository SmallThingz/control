package dev.aicore.app.phone

import java.io.OutputStream
import java.util.zip.ZipOutputStream

internal sealed interface ControlExportArchiveResult<out T> {
    data class Saved<T>(val value: T) : ControlExportArchiveResult<T>
    data class Failed(val removed: Boolean, val interrupted: Boolean) : ControlExportArchiveResult<Nothing>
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
