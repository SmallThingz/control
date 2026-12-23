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
            write(storageName, profile, bearer)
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

    fun loadOrCreateNative(label: String, admitted: () -> Boolean, newBearer: () -> String): RememberedControllerRead<RememberedControllerCredentials> = synchronized(lock) {
        if (!admitted()) return@synchronized RememberedControllerRead.Cancelled
        try {
            val existing = read(nativeStorageName)
            if (existing != null) return@synchronized existing.loadForStart(existing.profile, admitted)
            val profile = RememberedControllerProfile(UUID.randomUUID().toString(), label, RememberedControllerKind.ON_DEVICE_MCP, null)
            val bearer = newBearer()
            if (!admitted()) return@synchronized RememberedControllerRead.Cancelled
            write(nativeStorageName, profile, bearer)
            if (!admitted()) RememberedControllerRead.Cancelled
            else RememberedControllerRead.Ready(RememberedControllerCredentials(profile, bearer))
        } catch (_: Exception) { RememberedControllerRead.Unavailable }
    }

    fun readLocalClientCredential(): RememberedControllerRead<RememberedControllerCredentials> = synchronized(lock) {
        try {
            val record = read()?.takeIf { it.profile.kind == RememberedControllerKind.ON_DEVICE_MCP }
                ?: read(nativeStorageName)
            if (record == null) RememberedControllerRead.Missing else record.loadForStart(record.profile) { true }
        } catch (_: Exception) { RememberedControllerRead.Unavailable }
    }

    /** Caller owns the recoverable settings transaction and has quiesced listener admission. */
    fun rotateLocalClientCredential(label: String, rotation: ClientTokenRotation) = synchronized(lock) {
        val legacy = read()?.takeIf { it.profile.kind == RememberedControllerKind.ON_DEVICE_MCP }
        val current = legacy ?: read(nativeStorageName)
        check(current?.profile?.id == rotation.previousProfileId)
        val profile = RememberedControllerProfile(UUID.randomUUID().toString(), label, RememberedControllerKind.ON_DEVICE_MCP, null)
        write(nativeStorageName, profile, rotation.bearer)
        if (legacy != null) files.remove(storageName)
    }

    fun loadForBackground(request: BackgroundControllerAdmission, admitted: () -> Boolean): RememberedControllerRead<RememberedControllerCredentials> = synchronized(lock) {
        if (!admitted()) return@synchronized RememberedControllerRead.Cancelled
        try {
            val record = read()?.takeIf { request.accepts(it.profile) }
                ?: read(nativeStorageName)?.takeIf { request.accepts(it.profile) }
                ?: return@synchronized RememberedControllerRead.Changed
            record.loadForStart(record.profile, admitted)
        } catch (_: Exception) { RememberedControllerRead.Unavailable }
    }

    fun <T> withTransferRecords(action: (Map<String, Int>) -> T): T = synchronized(lock) {
        action(mapOf(storageName to 1024, nativeStorageName to 1024))
    }

    fun credentialsForExport(native: Boolean): RememberedControllerCredentials? = synchronized(lock) {
        val record = read(if (native) nativeStorageName else storageName) ?: return@synchronized null
        val result = record.loadForStart(record.profile) { true }
        check(result is RememberedControllerRead.Ready)
        result.value
    }

    fun restoreForImport(credential: RememberedControllerCredentials, native: Boolean) = synchronized(lock) {
        require(!native || credential.profile.kind == RememberedControllerKind.ON_DEVICE_MCP)
        val profile = credential.profile.copy(id = UUID.randomUUID().toString())
        write(if (native) nativeStorageName else storageName, profile, credential.bearer)
    }

    fun forget(): Boolean = synchronized(lock) {
        runCatching { files.remove(storageName) }.isSuccess
    }

    private fun read(name: String = storageName) = files.read(name, 1024)?.let { bytes ->
        try { RememberedControllerRecord.read(ByteArrayInputStream(bytes)) } finally { bytes.fill(0) }
    }

    private fun write(name: String, profile: RememberedControllerProfile, bearer: String) {
        val bytes = RememberedControllerRecord.encode(profile, bearer)
        try { files.write(name, bytes) } finally { bytes.fill(0) }
    }

    private companion object {
        val lock = Any()
        const val storageName = "control-controller"
        const val nativeStorageName = "control-native-controller"
    }
}
