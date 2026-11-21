package dev.aicore.app.phone

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

internal fun syncTransferDirectory(directory: File) {
    FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
}

internal fun writeTransferRecord(file: File, bytes: ByteArray) {
    val temporary = File(file.parentFile, file.name + ".tmp")
    FileOutputStream(temporary).use {
        it.write(bytes)
        it.fd.sync()
    }
    Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
    syncTransferDirectory(requireNotNull(file.parentFile))
}

internal fun retireControlImport(pending: File, cache: File) {
    check(cache.isDirectory || cache.mkdir())
    val retired = File(cache, UUID.randomUUID().toString())
    Files.move(pending.toPath(), retired.toPath(), StandardCopyOption.ATOMIC_MOVE)
    runCatching {
        syncTransferDirectory(requireNotNull(pending.parentFile))
        syncTransferDirectory(cache)
        removeControlTree(retired)
    }
}

/** A pending directory contains one confirmed, immutable import. Removing it is the commit point. */
internal fun transactControlSettings(
    pending: File,
    cache: File,
    captureOriginal: () -> ByteArray,
    apply: () -> Unit,
    restoreOriginal: (ByteArray) -> Unit,
) {
    syncTransferDirectory(requireNotNull(pending.parentFile))
    val original = File(pending, "original.json")
    val rollback = File(pending, "rollback")
    if (!original.exists()) {
        try {
            val bytes = captureOriginal()
            try {
                require(bytes.size <= 64 * 1024)
                writeTransferRecord(original, bytes)
            } finally {
                bytes.fill(0)
            }
        } catch (failure: Exception) {
            retireControlImport(pending, cache)
            throw failure
        }
    }
    fun restore() {
        val bytes = original.inputStream().use { readControlBytes(it, 64 * 1024) }
        try {
            restoreOriginal(bytes)
        } finally {
            bytes.fill(0)
        }
        retireControlImport(pending, cache)
    }

    if (rollback.exists()) {
        restore()
        throw IOException("Interrupted import rolled back")
    }
    writeTransferRecord(rollback, byteArrayOf(1))
    try {
        apply()
        retireControlImport(pending, cache)
    } catch (failure: Exception) {
        val interrupted = Thread.interrupted()
        try {
            restore()
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
        throw failure
    }
}
