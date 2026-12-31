package dev.aicore.app.phone

import android.content.Context
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection

/** A blocking receive can finish after its last authorization/deadline
 * observation. Check the original owner before returning those bytes to
 * the caller's first storage effect. Inline: no per-chunk allocation. */
internal inline fun <T> readPhoneTransferChecked(read: () -> T, checkCurrent: () -> Unit): T {
    val value = read()
    checkCurrent()
    return value
}

/** Binary payload stays outside shell stdout and the queued result envelope. */
internal class PhoneBinaryTransfer private constructor(
    private val files: File,
    request: JSONObject,
    val deadline: Long,
    private val target: String,
    private val uid: Int,
    private val allowed: () -> Boolean,
) {
    private val kind = request.getString("kind")
    private val id = request.getString("id").also { require(hex.matches(it)) }
    private val limit = when (kind) {
        "cat_image" -> 5L * 1024 * 1024
        "upload", "download" -> 100L * 1024 * 1024
        else -> error("Invalid file transfer")
    }
    private val source = if (kind == "upload") checkedUrl(request.getJSONObject("attachment").getString("download_url")) else null
    private val key = ByteArray(32).also(random::nextBytes).hex()
    private val listener = ServerSocket().apply {
        try { bind(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0), 1) }
        catch (failure: Exception) { close(); throw failure }
    }
    private val active = AtomicReference<Socket?>()
    private val completion = CompletableFuture<Evidence>()
    private val http = PhoneTransferHttp(::closeHttp)
    private val closed = AtomicBoolean()
    val helperRequest = JSONObject(request.toString()).apply {
        remove("attachment")
        put("channel", JSONObject().put("port", listener.localPort).put("key", key))
    }

    private data class Evidence(val bytes: Long, val sha256: String, val snapshot: Snapshot? = null)
    private data class Snapshot(
        val file: File, val target: String, val uid: Int,
        val reservation: PhoneSnapshotReservation, val allowed: () -> Boolean,
        val expiry: AtomicReference<Future<*>?> = AtomicReference(),
    )


    private fun timeout(maximum: Long = dataIdleMillis): Int {
        val remaining = deadline - SystemClock.elapsedRealtime()
        if (closed.get() || remaining <= 0 || !allowed()) throw IOException("File transfer ended")
        return minOf(remaining, maximum).toInt()
    }

    private fun work() {
        try {
            val evidence = serve()
            if (closed.get()) discard(evidence)
            else evidence.snapshot?.let { scheduleExpiry(id, it) }
            completion.complete(evidence)
        } catch (failure: Exception) {
            completion.completeExceptionally(failure)
        } finally {
            runCatching { listener.close() }
        }
    }

    private fun serve(): Evidence {
        while (true) {
            timeout()
            listener.soTimeout = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L).toInt()
            listener.accept().use { socket ->
                active.set(socket)
                try {
                    socket.soTimeout = timeout(handshakeMillis)
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                    val supplied = ByteArray(64)
                    val authenticated = runCatching { input.readFully(supplied) }.isSuccess &&
                        MessageDigest.isEqual(supplied, key.toByteArray(Charsets.US_ASCII))
                    if (!authenticated) return@use
                    socket.soTimeout = timeout()
                    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                    output.writeByte(1)
                    output.flush()
                    return if (source == null) receive(input) else send(source, input, output)
                } finally {
                    active.compareAndSet(socket, null)
                }
            }
        }
    }

    private fun send(original: URL, peer: DataInputStream, output: DataOutputStream): Evidence {
        var url = original
        for (attempt in 0..3) {
            timeout()
            val connection = url.openConnection() as HttpsURLConnection
            val result = http.withConnection(connection) {
                connection.connectTimeout = timeout()
                connection.readTimeout = connection.connectTimeout
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.connect()
                connection.readTimeout = timeout()
                when (connection.responseCode) {
                    301, 302, 303, 307, 308 -> {
                        timeout()
                        require(attempt < 3)
                        url = checkedUrl(URL(url, requireNotNull(connection.getHeaderField("Location"))).toString())
                        null
                    }
                    200 -> sendBody(connection, output)
                    else -> throw IOException("Attachment unavailable")
                }
            }
            if (result != null) {
                val (total, hash) = result
                timeout()
                output.writeInt(0)
                output.write(hash)
                output.flush()
                require(peer.readUnsignedByte() == 2)
                timeout()
                output.writeByte(1)
                output.flush()
                return Evidence(total, hash.hex())
            }
        }
        throw IOException("Attachment unavailable")
    }

    private fun sendBody(connection: HttpsURLConnection, output: DataOutputStream): Pair<Long, ByteArray> {
        require(connection.contentEncoding?.equals("identity", ignoreCase = true) != false)
        val expected = connection.contentLengthLong
        require(expected <= limit)
        val sha = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(chunkSize)
        var total = 0L
        connection.readTimeout = timeout()
        http.withInput(connection.inputStream) { input ->
            while (true) {
                connection.readTimeout = timeout()
                val count = input.read(buffer)
                timeout()
                if (count == -1) break
                require(count in 1..minOf(chunkSize.toLong(), limit - total).toInt())
                output.writeInt(count)
                output.write(buffer, 0, count)
                sha.update(buffer, 0, count)
                total += count
            }
        }
        require(expected < 0 || expected == total)
        return total to sha.digest()
    }

    private fun receive(input: DataInputStream): Evidence {
        val directory = snapshotDirectory(files)
        reserveCacheBytes(snapshotMetadataBytes)
        val staged = try {
            Files.createTempFile(directory.toPath(), ".incoming-", ".tmp").toFile()
        } catch (failure: Exception) {
            releaseCacheBytes(snapshotMetadataBytes)
            throw failure
        }
        var reserved = snapshotMetadataBytes
        var published = false
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(chunkSize)
            var total = 0L
            FileOutputStream(staged).use { output ->
                while (true) {
                    timeout()
                    val count = readPhoneTransferChecked({ input.readInt() }) { timeout() }
                    if (count == 0) break
                    require(count in 1..minOf(chunkSize.toLong(), limit - total).toInt())
                    reserveCacheBytes(count.toLong())
                    reserved += count
                    readPhoneTransferChecked({ input.readFully(buffer, 0, count) }) { timeout() }
                    output.write(buffer, 0, count)
                    sha.update(buffer, 0, count)
                    total += count
                }
                val claimed = readPhoneTransferChecked({ ByteArray(32).also { input.readFully(it) } }) { timeout() }
                val hash = sha.digest()
                require(MessageDigest.isEqual(claimed, hash))
                // Final digest arrival does not authorize flushing a
                // revoked/deadlined transfer to durable storage.
                timeout()
                output.fd.sync()
                val snapshot = File(directory, id)
                val admission = synchronized(publishLock) {
                    timeout()
                    // A retired entry still owns its name until unlink and
                    // exact map removal finish. Never reuse it during cleanup,
                    // even if its pathname has just disappeared.
                    if (snapshots.containsKey(id)) throw FileAlreadyExistsException(snapshot.toString())
                    val entry = Snapshot(snapshot, target, uid, reservation(reserved), allowed)
                    publishSnapshot(staged.toPath(), snapshot.toPath())
                    snapshots[id] = entry
                    published = true
                    try { reconcileAuthorizationWatchLocked() } catch (failure: RejectedExecutionException) {
                        // Do not lose a published reservation or expose it
                        // without the active authorization-monitor owner.
                        retire(id, entry)
                        throw failure
                    }
                    entry
                }
                return Evidence(total, hash.hex(), admission)
            }
        } finally {
            if (!published) clean(reservation(reserved), listOf(staged)) {}
        }
    }

    fun finish(receipt: ShellResult, deliver: (ShellResult) -> Unit) {
        val report = receipt.report
        if (receipt.outcome != "completed" || report?.optString("status") != "ok") {
            cancel()
            deliver(receipt)
            return
        }
        val verifiedReport = requireNotNull(report)
        completion.whenComplete { evidence, _ ->
            val matches = evidence != null && verifiedReport.optString("transfer_id") == id &&
                verifiedReport.optString("sha256") == evidence.sha256 && verifiedReport.optLong("bytes", -1L) == evidence.bytes
            // A platform permission/identity observation can fail while a
            // helper completes. Fail closed and deliver a terminal unknown
            // receipt; an exception must not disappear in whenComplete.
            val verified = matches && !closed.get() && evidence?.snapshot?.reservation?.retired != true &&
                runCatching(allowed).getOrDefault(false)
            if (!verified && evidence != null) discard(evidence)
            deliver(if (verified) receipt else ShellResult("unknown"))
        }
    }

    fun cancel() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { listener.close() }
        runCatching { active.get()?.close() }
        http.cancel()
        completion.thenAccept(::discard)
    }

    private fun discard(evidence: Evidence) {
        evidence.snapshot?.let { retire(id, it) }
    }

    companion object {
        private const val chunkSize = 32 * 1024
        private const val handshakeMillis = 5_000L
        private const val dataIdleMillis = 30_000L
        private const val ttlMillis = 5 * 60 * 1000L
        private const val cleanupRetries = 3
        private const val cleanupDelayMillis = 5_000L
        private const val cacheLimit = 256L * 1024 * 1024
        private const val snapshotMetadataBytes = 4 * 1024L
        private val hex = Regex("[0-9a-f]{64}")
        private val random = SecureRandom()
        private val httpClosers = ThreadPoolExecutor(0, 4, 30L, TimeUnit.SECONDS, SynchronousQueue())
        private val schedulers = PhoneTransferSchedulers()
        private val deadlines = schedulers.deadlines
        private val maintenance = schedulers.maintenance
        private val workers = ScheduledThreadPoolExecutor(2).apply { removeOnCancelPolicy = true }
        private val pending = PhoneTransferQueue(workers, deadlines)
        private val discardMain by lazy { Handler(Looper.getMainLooper()) }
        private val publishLock = Any()
        private val snapshots = ConcurrentHashMap<String, Snapshot>()
        private val retirementScheduled = AtomicBoolean(false)
        private var authorizationWatch: Future<*>? = null
        private var cacheInitialized = false

        // Existing full poll used 4s revocation checks. Retain only while
        // actual authorization-bearing snapshots exist, on the existing worker.
        private fun reconcileAuthorizationWatchLocked() {
            if (snapshots.values.none { !it.reservation.retired }) {
                authorizationWatch?.cancel(false)
                authorizationWatch = null
                return
            }
            if (authorizationWatch == null) {
                authorizationWatch = maintenance.scheduleWithFixedDelay(
                    { retireUnauthorized() }, 4_000L, 4_000L, TimeUnit.MILLISECONDS)
            }
        }
        private var cacheBytes = 0L

        fun enqueue(context: Context, request: JSONObject, deadline: Long, target: String, uid: Int,
                    allowed: () -> Boolean, ready: (PhoneBinaryTransfer?) -> Unit): () -> Unit =
            pending.enqueue((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L), {
                // Deadline expiry retires the pending work first; never run
                // the caller's completion callback on the deadline thread.
                discardMain.post { ready(null) }
            }) launch@{
                val now = SystemClock.elapsedRealtime()
                val transfer = if (now < deadline && runCatching(allowed).getOrDefault(false)) runCatching {
                    PhoneBinaryTransfer(context.filesDir.canonicalFile, request, deadline, target, uid, allowed)
                }.getOrNull() else null
                if (transfer == null) {
                    ready(null)
                    return@launch
                }
                val expiry = deadlines.schedule({ if (!transfer.completion.isDone) transfer.cancel() },
                    (transfer.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                transfer.completion.whenComplete { _, _ -> expiry.cancel(false) }
                ready(transfer)
                transfer.work()
            }

        private fun closeHttp(close: () -> Unit) {
            // Closing a URLConnection may wait for its provider. Keep that off the deadline and UI threads.
            try {
                httpClosers.execute { runCatching(close) }
            } catch (_: RejectedExecutionException) {
                // All cleanup threads are blocked. The operation still has its connection and read timeouts.
            }
        }

        fun isSnapshotAuthorized(id: String, target: String, uid: Int): Boolean {
            val snapshot = snapshots[id] ?: return false
            if (snapshot.target != target || snapshot.uid != uid || snapshot.reservation.retired) return false
            if (!runCatching(snapshot.allowed).getOrDefault(false)) {
                retire(id, snapshot)
                return false
            }
            return !snapshot.reservation.retired
        }

        fun retireSnapshot(id: String) {
            snapshots[id]?.let { retire(id, it) }
        }

        fun retireUnauthorized() {
            if (snapshots.isEmpty() || !retirementScheduled.compareAndSet(false, true)) return
            maintenance.execute {
                try {
                    for ((id, snapshot) in snapshots) {
                        if (!snapshot.reservation.retired && !runCatching(snapshot.allowed).getOrDefault(false)) {
                            retire(id, snapshot)
                        }
                    }
                } finally {
                    retirementScheduled.set(false)
                }
            }
        }

        private fun scheduleExpiry(id: String, snapshot: Snapshot) {
            if (snapshot.reservation.retired) return
            // Expiry revokes the reservation on the fast scheduler even
            // when the maintenance queue is blocked. retire only marks and
            // enqueues, never unlinks or queries platform permissions here.
            val future = try {
                deadlines.schedule({ retire(id, snapshot) }, ttlMillis, TimeUnit.MILLISECONDS)
            } catch (failure: RejectedExecutionException) {
                retire(id, snapshot)
                throw failure
            }
            snapshot.expiry.set(future)
            // Early retirement may have won before the expiry was published.
            if (snapshot.reservation.retired) snapshot.expiry.getAndSet(null)?.cancel(false)
        }

        private fun retire(id: String, snapshot: Snapshot) {
            if (snapshots[id] !== snapshot || !snapshot.reservation.beginRetirement()) return
            synchronized(publishLock) { reconcileAuthorizationWatchLocked() }
            snapshot.expiry.getAndSet(null)?.cancel(false)
            // Deny this exact reservation before scheduling potentially
            // blocking storage cleanup. Only the winning retirement enqueues
            // work; the charged cache bounds the number of such reservations.
            try {
                maintenance.execute {
                    // The exact map entry reserves the name until cleanup
                    // succeeds. Do not hold the publication lock across
                    // potentially blocking physical storage operations.
                    if (snapshots[id] === snapshot)
                        clean(snapshot.reservation, listOf(snapshot.file)) { snapshots.remove(id, snapshot) }
                }
            } catch (_: RejectedExecutionException) {
                // Still revoked and charged. Never pretend unlink happened.
            }
        }

        // Publish by a same-directory move with no replacement of an existing snapshot.
        internal fun publishSnapshot(staged: Path, snapshot: Path) = synchronized(publishLock) {
            require(staged.parent == snapshot.parent)
            if (Files.exists(snapshot, NOFOLLOW_LINKS)) throw FileAlreadyExistsException(snapshot.toString())
            Files.move(staged, snapshot)
        }

        private fun reservation(bytes: Long) = PhoneSnapshotReservation(bytes, ::releaseCacheBytes)

        private fun clean(reservation: PhoneSnapshotReservation, files: List<File>, retries: Int = cleanupRetries,
            onClean: () -> Unit) {
            if (reservation.retire { files.forEach { Files.deleteIfExists(it.toPath()) } }) {
                onClean()
            } else if (retries > 0) {
                // An undeleted file stays charged until cleanup succeeds.
                maintenance.schedule({ clean(reservation, files, retries - 1, onClean) },
                    cleanupDelayMillis, TimeUnit.MILLISECONDS)
            }
        }

        private fun checkedUrl(raw: String): URL {
            require(raw.length in 1..8192 && raw.none(Char::isISOControl))
            return URL(raw).also { url ->
                val host = url.host.lowercase(java.util.Locale.ROOT)
                require(url.protocol == "https" && url.userInfo == null && url.ref == null &&
                    url.port in setOf(-1, 443) && (host == "oaiusercontent.com" || host.endsWith(".oaiusercontent.com")))
            }
        }

        private fun snapshotDirectory(files: File): File = synchronized(publishLock) {
            File(files, ".control-file-transfers").also { directory ->
                if (!Files.exists(directory.toPath(), NOFOLLOW_LINKS)) Files.createDirectory(directory.toPath())
                check(Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS) && directory.canonicalFile == directory)
                if (!cacheInitialized) {
                    // A previous app process cannot authorize these staging files or snapshots.
                    for (file in requireNotNull(directory.listFiles())) {
                        if (hex.matches(file.name) || file.name.startsWith(".incoming-") && file.name.endsWith(".tmp")) {
                            Files.deleteIfExists(file.toPath())
                        }
                    }
                    cacheInitialized = true
                }
            }
        }

        private fun reserveCacheBytes(bytes: Long) = synchronized(publishLock) {
            if (bytes > cacheLimit - cacheBytes) throw IOException("File snapshot storage is full")
            cacheBytes += bytes
        }

        private fun releaseCacheBytes(bytes: Long) = synchronized(publishLock) {
            cacheBytes -= bytes
        }

        private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
    }
}

/** Deny access immediately and retain the charge until every file link is gone. */
internal class PhoneSnapshotReservation(private val bytes: Long, private val release: (Long) -> Unit) {
    private val retirement = AtomicBoolean()
    val retired: Boolean get() = retirement.get()
    private var released = false

    /** Revocation is independent of the potentially blocking physical unlink. */
    fun beginRetirement(): Boolean = retirement.compareAndSet(false, true)

    @Synchronized fun retire(unlink: () -> Unit): Boolean {
        retirement.set(true)
        if (released) return true
        if (runCatching(unlink).isFailure) return false
        release(bytes)
        released = true
        return true
    }
}
