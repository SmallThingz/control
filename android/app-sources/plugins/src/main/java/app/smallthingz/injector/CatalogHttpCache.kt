package app.smallthingz.injector

import java.io.*
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** Public catalog GETs only. No credentials, cookies, or arbitrary request headers enter this cache. */
internal fun interface CatalogHttpAdapter {
    fun get(uri: URI, headers: Map<String, String>, limit: Int): CatalogHttpResponse
}
internal data class CatalogHttpResponse(val status: Int, val headers: Map<String, String>, val body: ByteArray = byteArrayOf(),
                                    val secondaryRateLimit: Boolean = false)
internal data class CatalogHttpBytes(val bytes: ByteArray, val stale: Boolean = false, val retryAtMillis: Long? = null, val refreshError: String? = null,
    val receipts: List<CatalogHttpReceipt>? = null)
internal data class CatalogHttpReceipt(val uri: URI, val retentionId: String, val validUntil: Long?)
private class CatalogProtocolException(message: String) : IOException(message)

/**
 * A private, bounded GET cache. Caller-selected bare 404 misses may use a 60-second TTL.
 * allowStale is an explicit browsing policy, never used for installation metadata.
 * RFC 9111 no-cache/must-revalidate/no-store always override that policy.
 */
internal class CatalogHttpCache(
    private val directory: File,
    private val adapter: CatalogHttpAdapter,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxBytes: Long = 16L * 1024 * 1024,
    private val maxEntries: Int = 256,
    private val onHttpFailure: (CatalogHttpException) -> Unit = CatalogBackoff::log,
) {
    private data class Entry(val status: Int, val headers: Map<String, String>, val body: ByteArray,
                             val received: Long, val initialAge: Long, val retentionId: String) {
        val control get() = directives(headers["cache-control"])
        fun age(now: Long) = initialAge + (now - received).coerceAtLeast(0)
        fun lifetime(): Long {
            val cc = control
            if ("max-age" in cc) return seconds(cc["max-age"]) ?: 0
            return (date(headers["expires"])?.minus(date(headers["date"]) ?: received) ?: 0).coerceAtLeast(0)
        }
        fun fresh(now: Long) = "no-cache" !in control && age(now) < lifetime()
        fun mayStale() = (status == 200 || status in REDIRECTS) &&
            control.keys.none { it in setOf("no-cache", "no-store", "must-revalidate") }
        fun storable() = "no-store" !in control && CatalogPublicTransport.supportsVary(headers["vary"])
        fun retryAt(): Long? = CatalogBackoff.retryAfter(headers["retry-after"], received)
    }
    internal val backoff = CatalogBackoff(directory)
    internal val listingSnapshots by lazy { CatalogListingSnapshot(File(directory, "listings"), this, clock) }

    internal fun pendingFailure(uri: URI): CatalogHttpException? {
        val key = digest(uri.toASCIIString().toByteArray())
        return backoff.pending(uri, key, clock()) ?: read("$key.error")?.takeIf { it.fresh(clock()) }?.let {
            CatalogBackoff.failure(uri, it.status, it.retryAt())
        }
    }

    /** Replacement metadata may advance, but an eviction or explicit removal revokes its old receipts. */
    internal fun checkReceipts(receipts: List<CatalogHttpReceipt>): CatalogHttpBytes? {
        var retryAt: Long? = null
        var refreshError: String? = null
        for (receipt in receipts) {
            val now = clock()
            if (receipt.validUntil != null && now >= receipt.validUntil) return null
            val key = digest(receipt.uri.toASCIIString().toByteArray())
            val current = read(key) ?: return null
            if (current.retentionId != receipt.retentionId || (!current.fresh(now) && !current.mayStale())) return null
            val pause = backoff.pending(receipt.uri, key, now)
            val error = read("$key.error")?.takeIf { it.fresh(now) }
            if (pause != null || error != null) {
                val status = pause?.status ?: error!!.status
                if (pause?.rateLimited != true && status !in TRANSIENT_HTTP) return null
                retryAt = latestRetry(retryAt, pause?.retryAtMillis ?: error?.retryAt())
                if (refreshError == null) refreshError = "HTTP $status"
            }
        }
        return CatalogHttpBytes(byteArrayOf(), true, retryAt, refreshError)
    }

    internal fun mayUsePrevious(failure: Exception) = failure is IOException && failure !is CatalogProtocolException &&
        (failure !is CatalogHttpException || failure.rateLimited || failure.status in TRANSIENT_HTTP)

    internal fun refreshError(failure: Exception): String = when (failure) {
        is CatalogHttpException -> failure.message ?: "Catalog HTTP request failed."
        is java.net.SocketTimeoutException -> "Catalog request timed out."
        is java.net.UnknownHostException -> "Cannot resolve catalog host."
        is javax.net.ssl.SSLException -> "Catalog TLS connection failed."
        is IOException -> "Catalog network request failed."
        else -> "Invalid catalog document."
    }

    fun get(uri: URI, limit: Int = MAX_BODY, allowStale: Boolean = false,
        cacheBareNotFound: Boolean = false): CatalogHttpBytes =
        resolve(uri, limit, allowStale, false, cacheBareNotFound) ?: throw IOException("Catalog response unavailable")

    /** No network. Null means some required response is missing or requires validation. */
    fun cached(uri: URI, limit: Int = MAX_BODY, allowStale: Boolean = true): CatalogHttpBytes? =
        resolve(uri, limit, allowStale, true, false)

    private fun resolve(uri: URI, limit: Int, allowStale: Boolean, onlyCached: Boolean,
        cacheBareNotFound: Boolean): CatalogHttpBytes? {
        require(limit in 1..MAX_BODY)
        var target = safeUri(uri)
        var stale = false
        var retryAt: Long? = null
        var refreshError: String? = null
        val receipts = mutableListOf<CatalogHttpReceipt>()
        var retainable = true
        repeat(6) {
            val key = digest(target.toASCIIString().toByteArray())
            val stored = read(key)
            var entry: Entry
            if (stored != null && stored.fresh(clock())) entry = stored
            else if (onlyCached) {
                if (stored == null || !allowStale || !stored.mayStale()) return null
                entry = stored
                stale = true
                val pause = backoff.pending(target, key, clock())
                val error = read("$key.error")?.takeIf { it.fresh(clock()) }
                if (pause != null || error != null) {
                    val status = pause?.status ?: error!!.status
                    if (pause?.rateLimited != true && status !in TRANSIENT_HTTP) return null
                    retryAt = latestRetry(retryAt, pause?.retryAtMillis ?: error?.retryAt())
                    if (refreshError == null) refreshError = "HTTP $status"
                }
            } else {
                try {
                    entry = singleFlight(key) { request(target, key, cacheBareNotFound) }
                } catch (failure: IOException) {
                    val canFallback = mayUsePrevious(failure)
                    if (!allowStale || stored == null || !stored.mayStale() || !canFallback || read(key) == null) throw failure
                    entry = stored
                    stale = true
                    retryAt = latestRetry(retryAt, (failure as? CatalogHttpException)?.retryAtMillis)
                    if (refreshError == null) refreshError = refreshError(failure)
                }
            }
            val now = clock()
            if (entry.storable() && (entry.mayStale() || entry.fresh(now)) && read(key)?.retentionId == entry.retentionId) {
                val validUntil = if (entry.mayStale()) null else now + (entry.lifetime() - entry.age(now))
                receipts += CatalogHttpReceipt(target, entry.retentionId, validUntil)
            } else retainable = false
            if (entry.status in REDIRECTS) {
                entry.retryAt()?.takeIf { it > clock() }?.let {
                    if (onlyCached) return null
                    throw CatalogBackoff.failure(target, entry.status, it)
                }
                val location = entry.headers["location"] ?: throw CatalogProtocolException("Missing HTTPS redirect")
                val resolved = try {
                    target.resolve(location)
                } catch (_: IllegalArgumentException) {
                    throw CatalogProtocolException("Invalid HTTPS redirect")
                }
                target = safeUri(resolved)
            } else {
                if (entry.status != 200) throw CatalogBackoff.failure(target, entry.status, entry.retryAt())
                require(entry.body.size <= limit) { "Catalog response is too large" }
                return CatalogHttpBytes(entry.body.copyOf(), stale, retryAt, refreshError, receipts.takeIf { retainable })
            }
        }
        throw IOException("Too many HTTPS redirects")
    }

    private fun latestRetry(current: Long?, candidate: Long?): Long? =
        if (candidate == null) current else maxOf(current ?: candidate, candidate)

    private fun request(uri: URI, key: String, cacheBareNotFound: Boolean): Entry {
        // A waiter might arrive just after the previous request completed.
        val stored = read(key)
        if (stored != null && stored.fresh(clock())) return stored
        backoff.pending(uri, key, clock())?.let {
            onHttpFailure(it)
            throw it
        }
        val error = read("$key.error")
        if (error != null && error.fresh(clock())) throw CatalogBackoff.failure(uri, error.status, error.retryAt())
        val headers = linkedMapOf<String, String>()
        stored?.headers?.get("etag")?.let { headers["If-None-Match"] = it }
        stored?.headers?.get("last-modified")?.let { headers["If-Modified-Since"] = it }
        val sent = clock()
        val response = adapter.get(uri, headers, MAX_BODY)
        val received = clock()
        require(response.body.size <= MAX_BODY) { "Catalog response is too large" }
        val fields = response.headers.entries.associate { it.key.lowercase(Locale.ROOT) to it.value }
        require(fields.values.sumOf { it.length.toLong() } <= 64 * 1024) { "Catalog headers are too large" }
        val responseFields = fields.filterKeys { it in STORED_HEADERS }
        // A missing commit comparison remains unknown. Briefly avoid repeating bare misses.
        val retained = if (cacheBareNotFound && response.status == 404 &&
            "cache-control" !in responseFields && "expires" !in responseFields && "retry-after" !in responseFields
        ) responseFields + ("cache-control" to "max-age=60") else responseFields
        val result = if (response.status == 304) {
            if (stored == null || headers.keys.none { it.startsWith("If-") }) throw CatalogProtocolException("Unexpected HTTP 304")
            val tag = retained["etag"]
            if (tag != null && stored.headers["etag"] != null &&
                tag.removePrefix("W/") != stored.headers.getValue("etag").removePrefix("W/"))
                throw CatalogProtocolException("HTTP 304 validator differs")
            // Age/Date from the old response do not date the new validation.
            val merged = (stored.headers - setOf("age", "date")) + retained
            makeEntry(stored.status, merged, stored.body, sent, received, stored.retentionId)
        } else makeEntry(response.status, retained, response.body, sent, received, stored?.retentionId ?: UUID.randomUUID().toString())
        if ("no-store" in result.control || !result.storable()) {
            remove(key)
            remove("$key.error")
        }
        if (result.status == 200 || result.status in REDIRECTS) {
            remove("$key.error")
            if (result.storable()) save(key, result)
            if (result.status in REDIRECTS && result.retryAt() != null) {
                val pause = backoff.observe(uri, key, result.status, fields, received, "no-store" in result.control)
                onHttpFailure(pause)
                throw pause
            }
            return result
        }
        val failure = backoff.observe(
            uri, key, result.status, fields, received, "no-store" in result.control, response.secondaryRateLimit,
        )
        onHttpFailure(failure)
        if (!failure.rateLimited && result.status !in TRANSIENT_HTTP) remove(key)
        if (failure.rateLimited) remove("$key.error")
        else if (result.storable() && result.lifetime() > 0 && "no-cache" !in result.control)
            save("$key.error", result.copy(body = byteArrayOf()))
        throw failure
    }

    private fun makeEntry(status: Int, headers: Map<String, String>, body: ByteArray, sent: Long, received: Long, retentionId: String): Entry {
        val apparent = (received - (date(headers["date"]) ?: received)).coerceAtLeast(0)
        val corrected = (seconds(headers["age"]) ?: 0) + (received - sent).coerceAtLeast(0)
        return Entry(status, headers, body, received, maxOf(apparent, corrected), retentionId)
    }

    private fun singleFlight(key: String, block: () -> Entry): Entry {
        val id = directory.canonicalPath + "/" + key
        val future = CompletableFuture<Any>()
        val existing = synchronized(flights) { flights[id] ?: run { flights[id] = future; null } }
        if (existing != null) try { return existing.get() as Entry } catch (e: ExecutionException) { throw e.cause ?: e }
        try {
            return block().also { future.complete(it) }
        } catch (e: Throwable) {
            future.completeExceptionally(e)
            throw e
        } finally { synchronized(flights) { if (flights[id] === future) flights.remove(id) } }
    }

    private fun read(key: String): Entry? = synchronized(disk) {
        val file = File(directory, key)
        if (!file.isFile) return@synchronized null
        try {
            if (file.length() > MAX_BODY + 128 * 1024) throw IOException("Oversized cache file")
            DataInputStream(file.inputStream().buffered()).use { input ->
                val version = input.readInt()
                check(version in 1..2)
                val retentionId = if (version == 2) input.readUTF() else "legacy:$key"
                val status = input.readInt()
                val received = input.readLong()
                val age = input.readLong()
                check(received >= 0 && age >= 0)
                val count = input.readInt()
                check(count in 0..STORED_HEADERS.size)
                val headers = buildMap { repeat(count) { put(input.readUTF(), input.readUTF()) } }
                check(headers.keys.all { it in STORED_HEADERS })
                val hash = input.readUTF()
                val size = input.readInt()
                check(size in 0..MAX_BODY)
                val body = ByteArray(size).also(input::readFully)
                check(input.read() == -1 && digest(body) == hash)
                file.setLastModified(clock())
                Entry(status, headers, body, received, age, retentionId)
            }
        } catch (_: IOException) { file.delete(); null }
          catch (_: IllegalStateException) { file.delete(); null }
    }

    private fun save(key: String, entry: Entry) = synchronized(disk) {
        // Cache failures must not turn a valid network response into a catalog failure.
        var temporary: File? = null
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return@synchronized
            temporary = File.createTempFile("write-", ".tmp", directory)
            DataOutputStream(temporary.outputStream().buffered()).use { out ->
                out.writeInt(2); out.writeUTF(entry.retentionId)
                out.writeInt(entry.status); out.writeLong(entry.received); out.writeLong(entry.initialAge)
                out.writeInt(entry.headers.size)
                entry.headers.forEach { (name, value) -> out.writeUTF(name); out.writeUTF(value) }
                out.writeUTF(digest(entry.body)); out.writeInt(entry.body.size); out.write(entry.body)
            }
            Files.move(temporary.toPath(), File(directory, key).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            val files = directory.listFiles().orEmpty().filter { it.isFile }
                .sortedBy { it.lastModified() }
            var size = files.sumOf { it.length() }
            var count = files.size
            for (file in files) {
                if (size <= maxBytes && count <= maxEntries) break
                val length = file.length()
                if (file.delete()) { size -= length; count-- }
            }
        } catch (_: IOException) { /* Optional cache storage only. */ }
        finally { temporary?.delete() }
    }
    private fun remove(key: String) { synchronized(disk) { File(directory, key).delete() } }

    companion object {
        const val MAX_BODY = 1024 * 1024
        private val disk = Any()
        private val flights = mutableMapOf<String, CompletableFuture<Any>>()
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
        private val TRANSIENT_HTTP = setOf(500, 502, 503, 504)
        private val STORED_HEADERS = setOf("cache-control", "date", "age", "expires", "etag", "last-modified", "vary", "location", "retry-after")
        private fun safeUri(uri: URI): URI {
            require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null) {
                "Catalog URL must use HTTPS without credentials or a fragment"
            }
            return uri
        }
        private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        private fun date(value: String?): Long? = try {
            value?.let { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
        } catch (_: RuntimeException) { null }
        private fun seconds(value: String?): Long? = value?.takeIf { it.matches(Regex("[0-9]+")) }
            ?.toLongOrNull()?.coerceAtMost(Int.MAX_VALUE.toLong())?.times(1000)
        private fun directives(value: String?): Map<String, String?> {
            val result = mutableMapOf<String, String?>()
            // Commas inside quoted field-name lists are not directive separators.
            Regex("(?:[^,\"]|\"[^\"]*\")+").findAll(value.orEmpty()).forEach {
                val pair = it.value.trim().split('=', limit = 2)
                val name = pair[0].trim().lowercase(Locale.ROOT)
                val parameter = pair.getOrNull(1)?.trim()?.removeSurrounding("\"")
                result[name] = if (result.containsKey(name)) null else parameter
            }
            return result
        }
    }
}

/** The adapter makes exactly one request. Redirects are cache entries with independent validators. */
internal class CatalogHttpsAdapter : CatalogHttpAdapter {
    override fun get(uri: URI, headers: Map<String, String>, limit: Int): CatalogHttpResponse {
        return CatalogPublicTransport.get(uri, headers).use { response ->
            val fields = response.headers.names().associateWith { response.headers.values(it).joinToString(", ") }
            val bytes = if (response.code == 200) {
                requireNotNull(response.body).byteStream().use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(out.size().toLong() + count <= limit) { "Catalog is too large" }
                        out.write(buffer, 0, count)
                    }
                    out.toByteArray()
                }
            } else byteArrayOf()
            CatalogHttpResponse(response.code, fields, bytes, CatalogPublicTransport.isSecondaryRateLimit(uri, response))
        }
    }
}
