package dev.aicore.app.phone

import android.content.Context
import androidx.annotation.Keep
import java.io.File

internal object PhoneAppTools {
    @Volatile private var app: Context? = null
    private val actorKey = Regex("[0-9a-f]{64}")
    private const val unavailable = "{\"error\":\"Messaging is unavailable.\"}"

    fun initialize(context: Context) {
        app = context.applicationContext
    }

    fun filesDir(): String? {
        val context = app ?: return null
        return runCatching { context.filesDir.canonicalPath }.getOrNull()
            ?: runCatching { context.dataDir.resolve("files").absolutePath }.getOrNull()
    }

    fun startBridge(bearer: String, pairingToken: String): Boolean {
        val context = app ?: return false
        val files = filesDir() ?: return false
        return PhoneBridgeAuthentication.start(context, bearer, pairingToken, files)
    }

    // This callback must finish synchronously and must not start or stop the bridge.
    fun <T> withExclusiveData(action: () -> T): T {
        var result: Result<T>? = null
        val ran = PhoneBridgeNative.withToolDataLock { result = runCatching(action) }
        check(ran) { "Tool data is unavailable." }
        return checkNotNull(result).getOrThrow()
    }

    fun snapshotTopics(source: File, destination: File) {
        PhoneTopicsArchive.snapshot(source, destination)
    }

    fun validateTopics(snapshot: File) {
        PhoneTopicsArchive.validate(snapshot)
    }

    @Keep
    @JvmStatic
    fun authorizeFileSnapshot(id: String, target: String, uid: Int): Boolean =
        PhoneBinaryTransfer.isSnapshotAuthorized(id, target, uid)

    @Keep
    @JvmStatic
    fun retireFileSnapshot(id: String) = PhoneBinaryTransfer.retireSnapshot(id)

    @Keep
    @JvmStatic
    fun dispatchTopics(actor: String, arguments: String): String {
        val context = app ?: return unavailable
        if (!actorKey.matches(actor)) return unavailable
        return try {
            val database = context.filesDir.canonicalFile.resolve("topics.sqlite3")
            PhoneTopics.dispatch(database, actor, arguments)
        } catch (_: Exception) {
            unavailable
        } catch (_: LinkageError) {
            unavailable
        }
    }
}
