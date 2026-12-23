package dev.aicore.app.phone

import android.content.Context
import android.system.Os
import android.util.AtomicFile
import java.io.File
import java.io.InputStream

internal fun deviceStorage(context: Context): Context = context.applicationContext.createDeviceProtectedStorageContext()

/** App-private settings and authorization metadata used by the Direct Boot listener. */
internal class ControlStorage(context: Context) {
    private val device = deviceStorage(context)

    private fun file(name: String) = AtomicFile(File(device.noBackupFilesDir, name))

    private fun exists(record: AtomicFile) = record.baseFile.exists() || File(record.baseFile.path + ".bak").exists()

    fun exists(name: String): Boolean = exists(file(name))

    fun read(name: String, limit: Int): ByteArray? {
        val record = file(name)
        if (!exists(record)) return null
        return record.openRead().use { readControlBytes(it, limit) }
    }

    fun write(name: String, bytes: ByteArray) {
        val record = file(name)
        val output = record.startWrite()
        try {
            output.write(bytes)
            record.finishWrite(output)
        } catch (failure: Exception) {
            record.failWrite(output)
            throw failure
        }
        Os.chmod(record.baseFile.path, 384) // 0600
        check(read(name, bytes.size)?.contentEquals(bytes) == true)
    }

    fun remove(name: String) {
        val record = file(name)
        record.delete()
        check(!exists(record))
    }
}

internal fun readControlBytes(input: InputStream, limit: Int): ByteArray {
    val buffer = ByteArray(limit + 1)
    var size = 0
    while (size < buffer.size) {
        val count = input.read(buffer, size, buffer.size - size)
        if (count == -1) return buffer.copyOf(size)
        check(count > 0)
        size += count
    }
    throw IllegalArgumentException("control settings exceed size limit")
}
