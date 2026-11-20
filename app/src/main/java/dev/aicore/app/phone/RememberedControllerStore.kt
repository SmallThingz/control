package dev.aicore.app.phone

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.annotation.WorkerThread
import dev.aicore.app.BuildConfig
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
        if (BuildConfig.VERSION_CODE != 32) return@synchronized stored
        val setup = app.getSharedPreferences("rc.release-setup", Context.MODE_PRIVATE)
        if (setup.getBoolean("rc32Consumed", false)) return@synchronized stored
        val bearer = runCatching {
            app.assets.open("rc32-controller").use { input ->
                val bytes = ByteArray(64)
                try {
                    DataInputStream(input).readFully(bytes)
                    check(input.read() == -1)
                    McpBearer.supplied(bytes.toString(Charsets.US_ASCII))
                } finally {
                    bytes.fill(0)
                }
            }
        }.getOrNull() ?: return@synchronized stored
        // A later explicit Forget must never resurrect the bundled controller.
        if (!setup.edit().putBoolean("rc32Consumed", true).commit()) return@synchronized stored
        if (stored != RememberedControllerRead.Missing) return@synchronized stored
        save(label, RememberedControllerKind.ON_DEVICE_MCP, null, bearer.value)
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
        const val keyAlias = "rc.remembered-controller.v1"
        const val provider = "AndroidKeyStore"
        val lock = Any()
    }
}
