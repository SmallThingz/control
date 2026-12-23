package app.smallthingz.injector

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import okhttp3.Response

/** Private cache of verified, pinned ZIP bytes. Callers must resolve the release before use. */
internal class CatalogZipCache(
    private val directory: File,
    private val archiveLimit: Long,
    private val maxStoredBytes: Long = 128L * 1024 * 1024,
    private val maxEntries: Int = 8,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * Fetch supplies the body and its HTTP freshness deadline, if retention is permitted.
     * The lock also protects the single staging file, which is bounded by archiveLimit.
     */
    fun <T> use(
        uri: URI,
        pin: GithubReleasePin,
        fetch: ((InputStream, Long?) -> Unit) -> Unit,
        consume: (InputStream) -> T,
    ): T {
        val verified = synchronized(monitor) {
            check(directory.isDirectory || directory.mkdirs() || directory.isDirectory) {
                "Cannot create catalog ZIP cache"
            }
            RandomAccessFile(File(directory, ".lock"), "rw").use { lock ->
                lock.channel.lock().use {
                    openVerified(uri, pin, fetch)
                }
            }
        }
        // The open descriptor is stable across eviction or unlink on Android.
        return verified.use(consume)
    }

    private fun openVerified(
        uri: URI,
        pin: GithubReleasePin,
        fetch: ((InputStream, Long?) -> Unit) -> Unit,
    ): FileInputStream {
        val pending = File(directory, ".pending")
        remove(pending)
        val key = catalogDigest("${uri.toASCIIString()}\n${pin.sha256.lowercase(Locale.ROOT)}".toByteArray())
        val saved = trim(maxStoredBytes, maxEntries).find { it.name.startsWith("$key-") }
        if (saved != null) {
            openHit(saved, pin)?.let { return it }
            remove(saved)
        }

        try {
            var deadline: Long? = null
            fetch { input, freshUntil ->
                check(!pending.exists()) { "Catalog ZIP response already received" }
                val actual = pending.outputStream().use { hash(input, it) }
                verifyCatalogPackageHash(actual, pin)
                deadline = freshUntil
            }
            val size = pending.length()
            check(size > 0) { "Empty catalog ZIP" }
            // Rename only after verification and make room before the rename.
            val expires = deadline?.takeIf { it > clock() }
            val ready = if (expires != null && size <= maxStoredBytes && maxEntries > 0) {
                trim(maxStoredBytes - size, maxEntries - 1)
                val destination = File(directory, "$key-$expires.zip")
                if (pending.renameTo(destination)) {
                    destination.setLastModified(clock())
                    destination
                } else {
                    pending
                }
            } else {
                pending
            }
            val input = FileInputStream(ready)
            try {
                remove(pending)
                return input
            } catch (failure: Throwable) {
                input.close()
                throw failure
            }
        } catch (failure: Throwable) {
            pending.delete()
            throw failure
        }
    }

    private fun openHit(saved: File, pin: GithubReleasePin): FileInputStream? {
        val input = try { saved.inputStream() } catch (_: IOException) { return null }
        var verified = false
        try {
            if (input.channel.size() !in 1..archiveLimit ||
                !hash(input).equals(pin.sha256, ignoreCase = true) ||
                expiresAt(saved) <= clock()
            ) return null
            input.channel.position(0)
            saved.setLastModified(clock())
            verified = true
            return input
        } catch (_: IOException) {
            return null
        } finally {
            if (!verified) input.close()
        }
    }

    private fun trim(bytes: Long, count: Int): List<File> {
        val now = clock()
        val entries = checkNotNull(directory.listFiles { file -> file.extension == "zip" })
            .filter { file ->
                if (expiresAt(file) > now) true else {
                    remove(file)
                    false
                }
            }
            .sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
        var total = entries.sumOf { it.length() }
        var remaining = entries.size
        for (entry in entries) {
            if (total <= bytes && remaining <= count) break
            val size = entry.length()
            remove(entry)
            total -= size
            remaining--
        }
        return entries.takeLast(remaining)
    }

    private fun expiresAt(file: File): Long =
        ZIP_NAME.matchEntire(file.name)?.groupValues?.get(1)?.toLongOrNull() ?: 0

    private fun hash(input: InputStream, output: OutputStream? = null): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        var size = 0L
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            size += read
            require(size <= archiveLimit) { "Size limit exceeded" }
            digest.update(buffer, 0, read)
            output?.write(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun remove(file: File) {
        check(file.delete() || !file.exists()) { "Cannot clear catalog ZIP cache entry" }
    }

    companion object {
        private val monitor = Any()
        private val ZIP_NAME = Regex("[0-9a-f]{64}-([0-9]{1,19})\\.zip")
    }
}

internal fun streamCatalogZip(
    uri: URI,
    backoff: CatalogBackoff,
    get: (URI) -> Response = { CatalogPublicTransport.get(it) },
    clock: () -> Long = System::currentTimeMillis,
    onHttpFailure: (CatalogHttpException) -> Unit = CatalogBackoff::log,
    write: (InputStream, Long?) -> Unit,
) {
    val origin = catalogHttps(uri)
    val originKey = catalogDigest(origin.toASCIIString().toByteArray())
    var target = origin
    var deadline: Long? = Long.MAX_VALUE
    repeat(6) {
        val request = catalogHttps(target)
        val key = catalogDigest(request.toASCIIString().toByteArray())
        backoff.pending(request, key, clock())?.let {
            onHttpFailure(it)
            throw it
        }
        get(request).use { response ->
            val status = response.code
            val hopNoStore = response.cacheControl.noStore
            val redirect = status in ZIP_REDIRECTS
            // A hit skips the whole redirect chain, so each hop needs explicit freshness.
            if (status == 200 || redirect) {
                deadline = deadline?.let { prior -> catalogZipFreshUntil(response)?.let { minOf(prior, it) } }
            }
            if (status == 200) {
                write(requireNotNull(response.body).byteStream(), deadline)
                return
            }
            if (!redirect || response.header("Retry-After") != null) {
                val fields = response.headers.names().associate {
                    it.lowercase(Locale.ROOT) to response.headers.values(it).joinToString(", ")
                }
                val received = response.receivedResponseAtMillis
                val failure = backoff.observe(request, key, status, fields, received, hopNoStore)
                if (failure.retryAtMillis != null && key != originKey) {
                    // The next request for the archive may get a different signed URL.
                    backoff.observe(origin, originKey, status, fields, received, hopNoStore)
                }
                if (!redirect || failure.retryAtMillis != null) {
                    onHttpFailure(failure)
                    throw failure
                }
            }
            val location = response.header("Location") ?: throw IOException("Missing HTTPS redirect")
            target = try {
                request.resolve(location)
            } catch (_: IllegalArgumentException) {
                throw IOException("Invalid HTTPS redirect")
            }
        }
    }
    error("Too many HTTPS redirects")
}

internal fun catalogZipFreshUntil(response: Response): Long? {
    val policy = response.cacheControl
    if (policy.noStore || policy.noCache ||
        !CatalogPublicTransport.supportsVary(response.headers.values("Vary").joinToString(","))
    ) return null

    val received = response.receivedResponseAtMillis
    val date = response.headers.getDate("Date")?.time ?: received
    val lifetime = if (policy.maxAgeSeconds >= 0) {
        policy.maxAgeSeconds * 1000L
    } else {
        val expires = response.headers.getDate("Expires")?.time ?: return null
        expires - date
    }
    if (lifetime <= 0) return null
    var ageSeconds = 0L
    for (age in response.headers.values("Age")) {
        val seconds = age.trim().toLongOrNull()?.takeIf { it >= 0 } ?: return null
        ageSeconds = maxOf(ageSeconds, seconds)
    }
    if (ageSeconds > lifetime / 1000) return null
    val delay = (received - response.sentRequestAtMillis).coerceAtLeast(0)
    val age = maxOf((received - date).coerceAtLeast(0), ageSeconds * 1000 + delay)
    if (age >= lifetime) return null
    return received + (lifetime - age)
}

private val ZIP_REDIRECTS = setOf(301, 302, 303, 307, 308)
