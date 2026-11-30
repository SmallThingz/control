package dev.aicore.app.phone

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.CancellationSignal
import android.os.Process
import android.os.UserHandle
import dev.aicore.app.phone.mcp.AndroidMcpException
import org.json.JSONObject
import java.nio.file.FileAlreadyExistsException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** [allowed] is a fast route/lease/deadline check. [checkAccess] may contact the integration.
 * [publish] synchronously admits the final no-replace link under the captured route's state lock. */
internal class PhoneIntegrationFileAdmission(
    private val allowed: () -> Boolean,
    val checkAccess: () -> Unit,
    val publish: (() -> Unit) -> Unit,
) : () -> Boolean {
    override fun invoke() = allowed()
}

private const val maxFileBytes = 100L * 1024 * 1024
private val authorityPattern = Regex("[A-Za-z0-9._-]+")
private fun providerPool() = ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS, ArrayBlockingQueue(2)).apply {
    allowCoreThreadTimeOut(true)
}
private val copyWorkers = providerPool()
// A held open/read cannot occupy the threads which recheck the integration's independent MCP grant.
private val accessWorkers = providerPool()
private val cancelOpening = newIdleSerialWorker()
private val closeInput = newIdleSerialWorker()

private fun invalid(): Nothing = throw AndroidMcpException("invalid_request")
private fun denied(): Nothing = throw AndroidMcpException("provider_denied")
private fun unavailable(): Nothing = throw AndroidMcpException("provider_unavailable")

private fun contentUri(raw: String): Uri {
    if (!raw.startsWith("content://") || raw.any { it.isISOControl() || it.isWhitespace() || it == '\\' || it == '#' } ||
        !Charsets.UTF_8.newEncoder().canEncode(raw)) invalid()
    var index = raw.indexOf('%')
    while (index >= 0) {
        if (index + 2 >= raw.length || raw[index + 1] !in "0123456789abcdefABCDEF" ||
            raw[index + 2] !in "0123456789abcdefABCDEF") invalid()
        index = raw.indexOf('%', index + 3)
    }
    val uri = Uri.parse(raw)
    if (!authorityPattern.matches(uri.encodedAuthority.orEmpty())) invalid()
    return uri
}

private fun basename(name: String?): String = (name ?: "file").also {
    if (it.isEmpty() || it == "." || it == ".." || it.any { c -> c == '/' || c == '\\' || c.isISOControl() } ||
        !Charsets.UTF_8.newEncoder().canEncode(it) || it.toByteArray(Charsets.UTF_8).size > 255) invalid()
}

/** checkUriPermission (four arguments) tests explicit URI grants independently of manifest permissions. */
private fun checkAccess(context: Context, expectedPackage: String, uri: Uri): Int {
    val authority = uri.encodedAuthority ?: invalid()
    val provider = context.packageManager.resolveContentProvider(authority, 0) ?: denied()
    val uid = provider.applicationInfo?.uid ?: denied()
    if (provider.packageName != expectedPackage || provider.applicationInfo.packageName != expectedPackage ||
        authority !in provider.authority.orEmpty().split(';') || uid < 0 || uid == Process.myUid() ||
        UserHandle.getUserHandleForUid(uid) != Process.myUserHandle() ||
        context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) !=
        PackageManager.PERMISSION_GRANTED) denied()
    return uid
}

internal fun checkPhoneIntegrationFileAccess(context: Context, expectedPackage: String, uri: String) {
    integrationFileErrors { checkAccess(context, expectedPackage, contentUri(uri)) }
}

private inline fun <T> integrationFileErrors(action: () -> T): T = try {
    action()
} catch (failure: AndroidMcpException) {
    throw failure
} catch (_: SecurityException) {
    denied()
} catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
    throw AndroidMcpException("provider_forbidden")
} catch (_: Exception) {
    unavailable()
}

/** A provider which ignores signal/close cannot occupy the shared command worker past revocation.
 * Only this caller can publish; a late provider response has no destination-file capability. */
private fun <T> awaitProvider(pool: ThreadPoolExecutor, check: () -> Unit, work: () -> T): T {
    val future = pool.submit<T> { work() }
    try {
        while (true) {
            try {
                return future.get(250, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                check()
            } catch (failure: ExecutionException) {
                throw failure.cause ?: failure
            }
        }
    } finally {
        if (!future.isDone) {
            future.cancel(true)
            pool.purge()
        }
    }
}

private data class FileEvidence(val bytes: Long, val sha256: String)

internal fun savePhoneIntegrationFile(
    context: Context,
    expectedPackage: String,
    uri: String,
    name: String? = null,
    allowed: PhoneIntegrationFileAdmission,
): JSONObject = integrationFileErrors {
    val source = contentUri(uri)
    val filename = basename(name)
    fun checkAllowed() {
        if (Thread.currentThread().isInterrupted || !allowed()) throw AndroidMcpException("provider_forbidden")
    }
    checkAllowed()
    val owner = checkAccess(context, expectedPackage, source)
    fun checkLocal() {
        checkAllowed()
        if (checkAccess(context, expectedPackage, source) != owner) denied()
    }
    fun checkFull() {
        checkLocal()
        allowed.checkAccess()
        checkLocal()
    }

    val files = context.filesDir.toPath().toRealPath()
    val stage = Files.createTempFile(files, ".integration-incoming-", ".tmp")
    val signal = CancellationSignal()
    val read = ControlImportRead(signal::cancel, cancelOpening, closeInput)
    var directory: Path? = null
    var linked: Path? = null
    var complete = false
    try {
        var nextRemoteCheck = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
        val evidence = awaitProvider(copyWorkers, {
            checkLocal()
            if (System.nanoTime() - nextRemoteCheck >= 0) {
                awaitProvider(accessWorkers, ::checkLocal, ::checkFull)
                nextRemoteCheck = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
            }
        }) {
            checkFull()
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            read.open { openControlImportDocument(context.contentResolver, source, signal) }.use { input ->
                checkFull()
                // No CREATE: cancellation can unlink staging while open/read is still returning.
                Files.newOutputStream(stage, WRITE, NOFOLLOW_LINKS).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        checkLocal()
                        if (count == -1) break
                        if (count !in 1..buffer.size) unavailable()
                        if (count > maxFileBytes - bytes) throw AndroidMcpException("provider_result_too_large")
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        bytes += count
                    }
                }
            }
            checkFull()
            FileEvidence(bytes, digest.digest().joinToString("") { "%02x".format(it) })
        }

        val root = files.resolve("integration-files")
        try {
            Files.createDirectory(root)
        } catch (_: FileAlreadyExistsException) {
            if (!Files.isDirectory(root, NOFOLLOW_LINKS)) unavailable()
        }
        directory = Files.createDirectory(root.resolve(UUID.randomUUID().toString()))
        val destination = directory.resolve(filename)
        checkLocal()
        val link = {
            Files.createLink(destination, stage)
            linked = destination
        }
        allowed.publish(link)
        if (linked == null) unavailable()
        awaitProvider(accessWorkers, ::checkLocal, ::checkFull)
        checkLocal()
        if (!Files.isRegularFile(destination, NOFOLLOW_LINKS) || !Files.isSameFile(stage, destination)) unavailable()
        Files.delete(stage)
        JSONObject().put("path", destination.toString()).put("bytes", evidence.bytes)
            .put("sha256", evidence.sha256).also { complete = true }
    } finally {
        if (!complete) {
            read.cancel()
            try {
                linked?.let { destination ->
                    if (Files.isRegularFile(destination, NOFOLLOW_LINKS) && Files.isSameFile(stage, destination)) {
                        Files.deleteIfExists(destination)
                    }
                }
            } finally {
                try {
                    // Other files may have been placed beside the imported name. Those belong to their owners.
                    directory?.let {
                        try { Files.deleteIfExists(it) } catch (_: DirectoryNotEmptyException) { }
                    }
                } finally {
                    Files.deleteIfExists(stage)
                }
            }
        }
    }
}
