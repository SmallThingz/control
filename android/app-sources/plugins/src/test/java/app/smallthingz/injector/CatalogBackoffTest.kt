package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URI
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class CatalogBackoffTest {
    @get:Rule val temporary = TemporaryFolder()

    private val first = URI("https://api.github.com/repos/owner/one")
    private val second = URI("https://api.github.com/repos/owner/two")
    private val unrelated = URI("https://raw.githubusercontent.com/owner/one/commit/catalog.json")
    private var now = 1_900_000_000_000L

    @Test fun githubResetBlocksOtherPathsAndReopenedCacheUntilDeadline() {
        for (status in listOf(403, 429)) {
            val cacheDir = temporary.newFolder()
            val reset = now + 12_000
            var calls = 0
            val adapter = CatalogHttpAdapter { uri, _, _ ->
                calls++
                if (uri == first && now < reset) CatalogHttpResponse(status, mapOf(
                    "X-RateLimit-Remaining" to "0",
                    "X-RateLimit-Reset" to "${reset / 1000}",
                    "Cache-Control" to "max-age=600",
                )) else ok()
            }
            val cache = CatalogHttpCache(cacheDir, adapter, { now })
            assertEquals(reset, failHttp { cache.get(first) }.retryAtMillis)
            val reopened = CatalogHttpCache(cacheDir, adapter, { now })
            assertEquals(status, failHttp { reopened.get(second) }.status)
            reopened.get(unrelated)
            assertEquals(2, calls)

            // A different canonical directory has no process-memory entry. Only the copied disk state can block it.
            val diskOnly = temporary.newFolder()
            File(cacheDir, CatalogBackoff.DIRECTORY).copyRecursively(File(diskOnly, CatalogBackoff.DIRECTORY))
            val recovered = CatalogHttpCache(diskOnly, adapter, { now })
            assertEquals(reset, failHttp { recovered.get(second) }.retryAtMillis)
            assertEquals(2, calls)
            now = reset
            reopened.get(first)
            recovered.get(second)
            assertEquals(4, calls)
        }
    }

    @Test fun freshAndPermittedStaleBodiesRemainReadableDuringGithubBackoff() {
        var blocked = false
        var calls = 0
        val cache = CatalogHttpCache(temporary.newFolder(), CatalogHttpAdapter { uri, _, _ ->
            calls++
            when {
                uri == first && blocked -> CatalogHttpResponse(403, mapOf("Retry-After" to "30"))
                uri == second -> ok()
                else -> CatalogHttpResponse(200, mapOf("Cache-Control" to "max-age=0"))
            }
        }, { now })
        cache.get(second)
        cache.get(first)
        blocked = true
        val fallback = cache.get(first, allowStale = true)
        assertTrue(fallback.stale)
        assertEquals(now + 30_000, fallback.retryAtMillis)
        assertTrue(cache.cached(first)!!.stale)
        assertFalse(cache.get(second).stale)
        assertFalse(cache.cached(second)!!.stale)
        assertEquals(3, calls)
    }

    @Test fun forbiddenWithoutExhaustionOrValidRetryAfterDoesNotGate() {
        val invalid = listOf(
            emptyMap(),
            mapOf("x-ratelimit-remaining" to "1", "x-ratelimit-reset" to "1900000010"),
            mapOf("x-ratelimit-remaining" to "0, 0", "x-ratelimit-reset" to "1900000010"),
            mapOf("x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "1900000000"),
            mapOf("x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "9223372036854775807"),
            mapOf("retry-after" to "-1"),
            mapOf("retry-after" to "0"),
            mapOf("retry-after" to "9223372036854775807"),
        )
        for (headers in invalid) {
            var calls = 0
            val cache = CatalogHttpCache(temporary.newFolder(), CatalogHttpAdapter { _, _, _ ->
                calls++
                CatalogHttpResponse(403, headers)
            }, { now })
            assertNull(failHttp { cache.get(first) }.retryAtMillis)
            assertNull(failHttp { cache.get(second) }.retryAtMillis)
            assertEquals(2, calls)
        }
    }

    @Test fun laterDeadlineWinsAndRetryAfterHttpDateIsAccepted() {
        val cache = CatalogHttpCache(temporary.newFolder(), CatalogHttpAdapter { _, _, _ ->
            CatalogHttpResponse(429, mapOf(
                "retry-after" to DateTimeFormatter.RFC_1123_DATE_TIME.format(
                    Instant.ofEpochMilli(now + 30_000).atZone(ZoneOffset.UTC),
                ),
                "x-ratelimit-remaining" to "0",
                "x-ratelimit-reset" to "${(now + 15_000) / 1000}",
            ))
        }, { now })
        assertEquals(now + 30_000, failHttp { cache.get(first) }.retryAtMillis)
        assertEquals(now + 30_000, failHttp { cache.get(second) }.retryAtMillis)
    }

    @Test fun githubNoStorePersistsOnlyTheApiPause() {
        val directory = temporary.newFolder()
        val adapter = CatalogHttpAdapter { _, _, _ ->
            CatalogHttpResponse(429, mapOf(
                "Cache-Control" to "no-store",
                "x-ratelimit-remaining" to "0",
                "x-ratelimit-reset" to "1900000010",
            ))
        }
        val firstFailure = failHttp { CatalogHttpCache(directory, adapter, { now }).get(first) }
        assertEquals(0L, firstFailure.rateLimitRemaining)
        assertEquals(listOf(CatalogBackoff.DIRECTORY), directory.list()!!.toList())
        val diskOnly = temporary.newFolder()
        File(directory, CatalogBackoff.DIRECTORY).copyRecursively(File(diskOnly, CatalogBackoff.DIRECTORY))
        val reopened = CatalogHttpCache(diskOnly, CatalogHttpAdapter { _, _, _ -> error("Unexpected request") }, { now })
        val suppressed = failHttp { reopened.get(second) }
        assertEquals(now + 10_000, suppressed.retryAtMillis)
        assertNull(suppressed.rateLimitRemaining)
        assertNull(suppressed.rateLimitResetEpochSeconds)
    }

    @Test fun genericRetryAfterIsUrlScopedAndNoStoreIsMemoryOnly() {
        val directory = temporary.newFolder()
        val uri = URI("https://example.org/catalog.json")
        val other = URI("https://example.org/other.json")
        var calls = 0
        val adapter = CatalogHttpAdapter { target, _, _ ->
            calls++
            if (target == uri) CatalogHttpResponse(503, mapOf("Retry-After" to "12", "Cache-Control" to "no-store"))
            else ok()
        }
        assertEquals(now + 12_000, failHttp { CatalogHttpCache(directory, adapter, { now }).get(uri) }.retryAtMillis)
        assertEquals(now + 12_000, failHttp { CatalogHttpCache(directory, adapter, { now }).get(uri) }.retryAtMillis)
        assertEquals(1, calls)
        assertFalse(File(directory, CatalogBackoff.DIRECTORY).exists())
        CatalogHttpCache(directory, adapter, { now }).get(other)
        assertEquals(2, calls)
    }

    @Test fun uncachedRedirectRetryAfterPausesTheRequestAcrossInstances() {
        val directory = temporary.newFolder()
        val uri = URI("https://example.org/catalog.json")
        val redirect = URI("https://cdn.example.org/catalog.json")
        var calls = 0
        val adapter = CatalogHttpAdapter { target, _, _ ->
            calls++
            if (target == uri) CatalogHttpResponse(302, mapOf(
                "Location" to redirect.toString(), "Retry-After" to "12", "Cache-Control" to "max-age=0",
            )) else ok()
        }
        val cache = CatalogHttpCache(directory, adapter, { now })
        assertEquals(now + 12_000, failHttp { cache.get(uri) }.retryAtMillis)
        assertEquals("url", failHttp { CatalogHttpCache(directory, adapter, { now }).get(uri) }.backoffScope)
        assertEquals(1, calls)
    }

    @Test fun diagnosticsExposeOnlySafeRequestAndParsedValues() {
        val uri = URI("https://api.github.com/repos/private-owner/private-repo/commits/secret-path?token=secret-query")
        val failures = mutableListOf<CatalogHttpException>()
        val cache = CatalogHttpCache(temporary.newFolder(), CatalogHttpAdapter { _, _, _ ->
            CatalogHttpResponse(403, mapOf(
                "Retry-After" to "10",
                "X-RateLimit-Remaining" to "0",
                "X-RateLimit-Reset" to "1900000020",
                "X-Private" to "secret-header",
            ), "secret-body".toByteArray())
        }, { now }, onHttpFailure = failures::add)
        val error = failHttp { cache.get(uri) }
        assertEquals("HTTP 403", error.message)
        assertEquals("api.github.com", error.host)
        assertEquals("/repos/…/…/commits/…", error.path)
        assertEquals(0L, error.rateLimitRemaining)
        assertEquals(1_900_000_020L, error.rateLimitResetEpochSeconds)
        assertEquals(now + 20_000, error.retryAtMillis)
        assertFalse(error.diagnostic.contains("secret"))
        assertFalse(error.diagnostic.contains("private"))
        val suppressed = failHttp { cache.get(second) }
        assertEquals("github-api", suppressed.backoffScope)
        assertEquals(error.retryAtMillis, suppressed.retryAtMillis)
        assertTrue(suppressed.diagnostic.startsWith("Catalog backoff suppressed github-api request after HTTP 403"))
        assertEquals(listOf(error, suppressed), failures)
    }

    @Test fun confirmedSecondaryUsesFallbackWhenNoTimingFieldGivesAFutureDeadline() {
        for (headers in listOf(
            mapOf("retry-after" to "nonsense"),
            mapOf("x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "bad"),
            mapOf("retry-after" to "0", "x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "1"),
        )) {
            var requests = 0
            val cache = CatalogHttpCache(temporary.newFolder(), CatalogHttpAdapter { _, _, _ ->
                requests++
                CatalogHttpResponse(403, headers, secondaryRateLimit = true)
            }, { now })
            val initial = failHttp { cache.get(first) }
            val other = failHttp { cache.get(second) }
            assertEquals(1, requests)
            assertEquals(now + 60_000, initial.retryAtMillis)
            assertEquals(initial.retryAtMillis, other.retryAtMillis)
        }
        val validReset = CatalogBackoff(temporary.newFolder()).observe(first, "first", 403, mapOf(
            "retry-after" to "nonsense", "x-ratelimit-remaining" to "0",
            "x-ratelimit-reset" to ((now + 15_000) / 1000).toString(),
        ), now, false, secondaryRateLimit = true)
        assertEquals(now + 15_000, validReset.retryAtMillis)
    }

    @Test fun confirmedSecondaryLimitAloneUsesOneMinuteFallback() {
        val headers = mapOf("x-ratelimit-remaining" to "20", "x-ratelimit-reset" to "1900000500")
        val directory = temporary.newFolder()
        val cache = CatalogHttpCache(directory, CatalogHttpAdapter { _, _, _ ->
            CatalogHttpResponse(403, headers, secondaryRateLimit = true)
        }, { now })
        assertEquals(now + 60_000, failHttp { cache.get(first) }.retryAtMillis)
        assertEquals(now + 60_000, failHttp { cache.get(second) }.retryAtMillis)

        val explicit = CatalogBackoff(temporary.newFolder()).observe(
            first, "first", 429, mapOf("retry-after" to "20"), now, false, secondaryRateLimit = true,
        )
        assertEquals(now + 20_000, explicit.retryAtMillis)
        val unrelatedFailure = CatalogBackoff(temporary.newFolder()).observe(
            unrelated, "unrelated", 403, emptyMap(), now, false, secondaryRateLimit = true,
        )
        assertNull(unrelatedFailure.retryAtMillis)
    }

    @Test fun maskedRoutesDistinguishGitReferencesAnnotatedTagsAndReleases() {
        val base = "https://api.github.com/repos/redact-owner/redact-repo"
        val paths = mapOf(
            "" to "/repos/…/…",
            "/git/ref/tags/redact-tag" to "/repos/…/…/git/ref/tags/…",
            "/git/tags/redact-sha" to "/repos/…/…/git/tags/…",
            "/releases/tags/redact-tag" to "/repos/…/…/releases/tags/…",
            "/releases/redact-id" to "/repos/…/…/releases/…",
        )
        for ((path, masked) in paths) {
            val diagnostic = CatalogBackoff.failure(URI("$base$path"), 403, null)
            assertEquals(masked, diagnostic.path)
            assertFalse(diagnostic.diagnostic.contains("redact"))
        }
        val other = CatalogBackoff.failure(URI("https://example.org/private-value/catalog.json?token=hidden"), 503, null)
        assertEquals("/…/catalog.json", other.path)
        assertFalse(other.diagnostic.contains("private-value"))
        assertFalse(other.diagnostic.contains("hidden"))
    }

    private fun ok() = CatalogHttpResponse(200, mapOf("Cache-Control" to "max-age=60"), "ok".toByteArray())

    private fun failHttp(block: () -> Unit): CatalogHttpException {
        try { block() } catch (e: CatalogHttpException) { return e }
        throw AssertionError("Expected HTTP failure")
    }
}
