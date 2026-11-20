package dev.aicore.app.phone

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import androidx.annotation.WorkerThread
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Private storage for one controller. Session authority belongs to the caller and is never written here. */
@WorkerThread
internal class RememberedControllerStore(context: Context) {
    private val app = context.applicationContext
    private val file by lazy {
        check(!app.isDeviceProtectedStorage)
        AtomicFile(File(app.noBackupFilesDir, fileName))
    }

    fun peek(): RememberedControllerRead<RememberedControllerProfile> = synchronized(lock) {
        when (val record = readRecord()) {
            is RememberedControllerRead.Ready -> RememberedControllerRead.Ready(record.value.profile)
            RememberedControllerRead.Missing -> RememberedControllerRead.Missing
            else -> RememberedControllerRead.Unavailable
        }
    }

    fun peekWithReleaseController(label: String): RememberedControllerRead<RememberedControllerProfile> = synchronized(lock) {
        val stored = peek()
        if (stored == RememberedControllerRead.Unavailable) return@synchronized stored
        try {
            val marker = releaseMarker
            if (marker.exists()) {
                check(marker.isFile)
                return@synchronized stored
            }
            val assets = checkNotNull(app.assets.list(""))
            if (releaseAsset !in assets) return@synchronized stored
            val setup = app.getSharedPreferences("rc.release-setup", Context.MODE_PRIVATE)
            if (setup.getBoolean("rc32Consumed", false) || stored is RememberedControllerRead.Ready) {
                markReleaseConsumed()
                return@synchronized stored
            }
            val bearer = app.assets.open(releaseAsset).use { input ->
                val bytes = ByteArray(64)
                try {
                    DataInputStream(input).readFully(bytes)
                    check(input.read() == -1)
                    checkNotNull(McpBearer.supplied(bytes.toString(Charsets.US_ASCII)))
                } finally {
                    bytes.fill(0)
                }
            }
            val result = save(label, RememberedControllerKind.ON_DEVICE_MCP, null, bearer.value)
            if (result is RememberedControllerRead.Ready) markReleaseConsumed()
            result
        } catch (_: Exception) {
            RememberedControllerRead.Unavailable
        }
    }

    fun save(
        label: String, kind: RememberedControllerKind, origin: String?, bearer: String,
    ): RememberedControllerRead<RememberedControllerProfile> = synchronized(lock) {
        try {
            val profile = RememberedControllerProfile(UUID.randomUUID().toString(), label, kind, origin)
            require(RememberedControllerRecord.isBearer(bearer))
            val store = keyStore()
            val key = storedKey(store) ?: createKey()
            val encoded = RememberedControllerRecord.encrypt(profile, bearer, key)
            val output = file.startWrite()
            try {
                output.write(encoded)
                file.finishWrite(output)
            } catch (failure: Exception) {
                file.failWrite(output)
                throw failure
            }
            // AtomicFile can report a failed commit through platform logging instead of an exception.
            val committed = file.openRead().use { input ->
                val actual = ByteArray(encoded.size).also(DataInputStream(input)::readFully)
                actual.contentEquals(encoded) && input.read() == -1
            }
            if (committed) RememberedControllerRead.Ready(profile) else RememberedControllerRead.Unavailable
        } catch (_: Exception) {
            RememberedControllerRead.Unavailable
        }
    }

    /** The caller supplies a thread-safe check tied to its current visible Start action. */
    fun loadForStart(
        expected: RememberedControllerProfile, admitted: () -> Boolean,
    ): RememberedControllerRead<RememberedControllerCredentials> = synchronized(lock) {
        if (!admitted()) return@synchronized RememberedControllerRead.Cancelled
        val record = when (val read = readRecord()) {
            is RememberedControllerRead.Ready -> read.value
            RememberedControllerRead.Missing -> return@synchronized RememberedControllerRead.Changed
            else -> return@synchronized RememberedControllerRead.Unavailable
        }
        record.loadForStart(expected, admitted) { checkNotNull(storedKey(keyStore())) }
    }

    /** End the active session before calling this. Delete both the record and its key. */
    fun forget(): Boolean = synchronized(lock) {
        // Persist the opt-out before deleting anything a later launch might try to import again.
        try {
            markReleaseConsumed()
        } catch (_: Exception) {
            return@synchronized false
        }
        val fileRemoved = runCatching {
            file.delete()
            !hasFileVersion()
        }.getOrDefault(false)
        val keyRemoved = runCatching {
            val store = keyStore()
            store.deleteEntry(keyAlias)
            !store.containsAlias(keyAlias)
        }.getOrDefault(false)
        fileRemoved && keyRemoved
    }

    private val releaseMarker get() = File(checkNotNull(file.baseFile.parentFile), "rc32-controller-consumed")

    private fun markReleaseConsumed() {
        val marker = releaseMarker
        check(marker.createNewFile() || marker.isFile)
        val dir = Os.open(checkNotNull(marker.parent), OsConstants.O_RDONLY, 0)
        try {
            Os.fsync(dir)
        } finally {
            Os.close(dir)
        }
    }

    private fun readRecord(): RememberedControllerRead<RememberedControllerRecord> = try {
        val record = file.openRead().use(RememberedControllerRecord::read)
        RememberedControllerRead.Ready(record)
    } catch (_: FileNotFoundException) {
        val missing = runCatching { file.baseFile.parentFile?.canRead() == true && !hasFileVersion() }.getOrDefault(false)
        if (missing) RememberedControllerRead.Missing
        else RememberedControllerRead.Unavailable
    } catch (_: Exception) {
        RememberedControllerRead.Unavailable
    }

    private fun hasFileVersion(): Boolean {
        val base = file.baseFile
        return base.exists() || File(base.path + ".new").exists() || File(base.path + ".bak").exists()
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(provider).apply { load(null) }

    private fun storedKey(store: KeyStore): SecretKey? {
        if (!store.containsAlias(keyAlias)) return null
        return store.getKey(keyAlias, null) as SecretKey
    }

    private fun createKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, provider).apply {
        init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
    }.generateKey()

    private companion object {
        const val fileName = "rc-remembered-controller"
        const val releaseAsset = "rc32-controller"
        const val keyAlias = "rc.remembered-controller.v1"
        const val provider = "AndroidKeyStore"
        val lock = Any()
    }
}
