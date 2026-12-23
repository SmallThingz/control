package app.smallthingz.injector

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.logging.Logger

class CatalogHttpException internal constructor(
    val status: Int,
    val retryAtMillis: Long?,
    val host: String?,
    val path: String?,
    val rateLimitRemaining: Long?,
    val rateLimitResetEpochSeconds: Long?,
    val backoffScope: String?,
    internal val rateLimited: Boolean,
) : IOException("HTTP $status") {
    constructor(status: Int, retryAtMillis: Long? = null) :
        this(status, retryAtMillis, null, null, null, null, null, false)

    fun reviewMessage(locale: java.util.Locale, now: Long = System.currentTimeMillis()): String {
        val deadline = retryAtMillis?.takeIf { it > now } ?: return "HTTP $status"
        val formatter = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM, locale)
        return "HTTP $status. Try again after ${formatter.format(java.util.Date(deadline))}."
    }

    val diagnostic: String get() = buildString {
        if (backoffScope == null) append("HTTP ")
        else append("Catalog backoff suppressed ").append(backoffScope).append(" request after HTTP ")
        append(status)
        if (host != null) append(' ').append(host).append(path.orEmpty())
        retryAtMillis?.let { append(" retryAtMillis=").append(it) }
        rateLimitRemaining?.let { append(" rateLimitRemaining=").append(it) }
        rateLimitResetEpochSeconds?.let { append(" rateLimitResetEpochSeconds=").append(it) }
    }
}

/** Backoff belongs to a request scope and never gives cached bytes freshness. */
internal class CatalogBackoff(directory: File) {
    private val storage = File(directory, DIRECTORY)
    private val cacheId get() = storage.canonicalPath

    private data class Pause(
        val status: Int,
        val until: Long,
        val remaining: Long?,
        val reset: Long?,
    )

    fun pending(uri: URI, key: String, now: Long): CatalogHttpException? = synchronized(lock) {
        val local = active(key, now)
        val github = if (isGitHubApi(uri)) active(GITHUB, now) else null
        if (github != null && (local == null || github.until >= local.until)) {
            return@synchronized failure(uri, github.status, github.until, github.remaining, github.reset, true, GITHUB)
        }
        local?.let { failure(uri, it.status, it.until, it.remaining, it.reset, it.status == 429, "url") }
    }

    fun observe(
        uri: URI,
        key: String,
        status: Int,
        headers: Map<String, String>,
        received: Long,
        noStore: Boolean,
        secondaryRateLimit: Boolean = false,
    ): CatalogHttpException {
        val apiLimit = isGitHubApi(uri) && (status == 403 || status == 429)
        val remaining = if (apiLimit) number(headers["x-ratelimit-remaining"]) else null
        val reset = if (apiLimit) number(headers["x-ratelimit-reset"])?.takeIf { it <= Long.MAX_VALUE / 1000 } else null
        val resetAt = reset?.times(1000)?.takeIf { remaining == 0L && it > received }
        val serverDeadline = listOfNotNull(retryAfter(headers["retry-after"], received), resetAt).maxOrNull()
        val until = serverDeadline ?: if (apiLimit && secondaryRateLimit &&
            received <= Long.MAX_VALUE - SECONDARY_PAUSE_MILLIS
        ) received + SECONDARY_PAUSE_MILLIS else null
        if (until != null) {
            val scope = if (apiLimit) GITHUB else key
            synchronized(lock) {
                val pause = Pause(status, until, remaining, reset)
                val previous = active(scope, received)
                if (previous == null || pause.until >= previous.until) {
                    memory[cacheId to scope] = pause
                    if (!noStore) save(scope, pause)
                    else if (scope == GITHUB) {
                        // Preserve the API-wide scheduling decision without retaining response fields.
                        save(scope, Pause(status, until, null, null))
                    }
                }
            }
        }
        return failure(uri, status, until, remaining, reset, until != null && (apiLimit || status == 429))
    }

    private fun active(scope: String, now: Long): Pause? {
        val id = cacheId to scope
        val local = memory[id]?.takeIf { it.until > now }
        if (local == null) memory.remove(id)
        val persisted = read(scope)?.takeIf { it.until > now }
        return if (local != null && (persisted == null || local.until >= persisted.until)) local else persisted
    }

    private fun read(scope: String): Pause? {
        val file = File(storage, scope)
        if (file.length() != 28L) return null
        return try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                val status = input.readInt()
                val until = input.readLong()
                val remaining = input.readLong()
                val reset = input.readLong()
                if (status !in 300..599 || until <= 0 || remaining < -1 || reset < -1) return null
                if (scope == GITHUB && status != 403 && status != 429) return null
                Pause(status, until, remaining.takeIf { it >= 0 }, reset.takeIf { it >= 0 })
            }
        } catch (_: IOException) { null }
    }

    private fun save(scope: String, pause: Pause) {
        var temporary: File? = null
        try {
            if (!storage.isDirectory && !storage.mkdirs()) return
            temporary = File.createTempFile("retry-", ".tmp", storage)
            DataOutputStream(temporary.outputStream().buffered()).use { out ->
                out.writeInt(pause.status)
                out.writeLong(pause.until)
                out.writeLong(pause.remaining ?: -1)
                out.writeLong(pause.reset ?: -1)
            }
            Files.move(temporary.toPath(), File(storage, scope).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            storage.listFiles().orEmpty().filter { it.name != GITHUB && it.isFile }
                .sortedByDescending { it.lastModified() }.drop(MAX_RECORDS).forEach { it.delete() }
        } catch (_: IOException) { /* An in-process pause still applies. */ }
        finally { temporary?.delete() }
    }

    companion object {
        const val DIRECTORY = "backoff"
        private const val GITHUB = "github-api"
        private const val MAX_RECORDS = 256
        private const val SECONDARY_PAUSE_MILLIS = 60_000L
        private val lock = Any()
        private val logger = Logger.getLogger("app.smallthingz.injector.Catalog")
        private val memory = object : LinkedHashMap<Pair<String, String>, Pause>(16, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, Pause>?) =
                size > MAX_RECORDS
        }

        fun log(failure: CatalogHttpException) = logger.warning(failure.diagnostic)

        private fun isGitHubApi(uri: URI) = uri.scheme.equals("https", true) &&
            uri.host.equals("api.github.com", true) && (uri.port == -1 || uri.port == 443)

        private fun number(value: String?): Long? = value?.trim(' ', '\t')?.takeIf {
            it.isNotEmpty() && it.all { digit -> digit in '0'..'9' }
        }?.toLongOrNull()

        fun retryAfter(value: String?, received: Long): Long? {
            val date = value?.trim(' ', '\t') ?: return null
            val until = try {
                val delay = number(date)
                if (delay != null) Math.addExact(received, Math.multiplyExact(delay, 1000))
                else ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            } catch (_: RuntimeException) { return null }
            return until.takeIf { it > received }
        }

        fun failure(
            uri: URI, status: Int, until: Long?, remaining: Long? = null,
            reset: Long? = null, rateLimited: Boolean = false, backoffScope: String? = null,
        ) = CatalogHttpException(
            status, until, uri.host, diagnosticPath(uri), remaining, reset, backoffScope, rateLimited,
        )

        // Arbitrary catalog paths can carry credentials in path segments, as well as in the query.
        private fun diagnosticPath(uri: URI): String {
            val path = uri.rawPath.orEmpty()
            if (path.isEmpty() || path == "/") return "/"
            if (isGitHubApi(uri) && path.startsWith("/repos/")) {
                val suffix = path.split('/', limit = 8).drop(4)
                val route = when (suffix.firstOrNull()) {
                    "commits" -> "/commits/…"
                    "releases" -> when (suffix.getOrNull(1)) {
                        null -> "/releases"
                        "tags" -> "/releases/tags/…"
                        else -> "/releases/…"
                    }
                    "git" -> when {
                        suffix.getOrNull(1) == "ref" && suffix.getOrNull(2) == "tags" -> "/git/ref/tags/…"
                        suffix.getOrNull(1) == "tags" -> "/git/tags/…"
                        else -> "/git/…"
                    }
                    null -> ""
                    else -> "/…"
                }
                return "/repos/…/…$route"
            }
            val name = path.substringAfterLast('/')
            val safeName = name.takeIf { it in setOf("catalog.json", "manifest.json", "plugin.json") }
            return if (safeName == null) "/…" else if (path == "/$safeName") path else "/…/$safeName"
        }
    }
}
