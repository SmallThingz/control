package dev.aicore.app.phone

import android.content.Context
import androidx.annotation.WorkerThread
import java.io.ByteArrayInputStream
import java.util.UUID

@WorkerThread
internal class RememberedControllerStore(context: Context) {
    private val app = context.applicationContext
    private val files = ControlStorage(app)

    fun peek(): RememberedControllerRead<RememberedControllerProfile> = synchronized(lock) {
        try {
            val record = read()
            if (record == null) RememberedControllerRead.Missing else RememberedControllerRead.Ready(record.profile)
        } catch (_: Exception) { RememberedControllerRead.Unavailable }
    }

    fun save(label: String, kind: RememberedControllerKind, origin: String?, bearer: String): RememberedControllerRead<RememberedControllerProfile> = synchronized(lock) {
        try {
            val profile = RememberedControllerProfile(UUID.randomUUID().toString(), label, kind, origin)
            files.write(storageName, RememberedControllerRecord.encode(profile, bearer))
            RememberedControllerRead.Ready(profile)
        } catch (_: Exception) { RememberedControllerRead.Unavailable }
    }

    fun loadForStart(expected: RememberedControllerProfile, admitted: () -> Boolean): RememberedControllerRead<RememberedControllerCredentials> = synchronized(lock) {
        if (!admitted()) return@synchronized RememberedControllerRead.Cancelled
        try {
            val record = read() ?: return@synchronized RememberedControllerRead.Changed
            record.loadForStart(expected, admitted)
        } catch (_: Exception) { RememberedControllerRead.Unavailable }
    }

    fun forget(): Boolean = synchronized(lock) {
        runCatching { files.remove(storageName) }.isSuccess
    }

    private fun read() = files.read(storageName, 1024)?.let { RememberedControllerRecord.read(ByteArrayInputStream(it)) }

    private companion object {
        val lock = Any()
        const val storageName = "control-controller"
    }
}
