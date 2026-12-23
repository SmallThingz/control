package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class CatalogHttpCacheTest {
    private val url = URI("https://example.org/catalog.json")
    private class Harness {
        val dir: File = Files.createTempDirectory("catalog-http-test").toFile()
        var now = 1_800_000_000_000L
        val requests = mutableListOf<Pair<URI, Map<String, String>>>()
        var respond: (URI, Map<String, String>) -> CatalogHttpResponse = { _, _ -> error("Unexpected request") }
        val adapter = CatalogHttpAdapter { uri, headers, _ -> requests.add(uri to headers); respond(uri, headers) }
        fun cache(bytes: Long = 16L * 1024 * 1024, entries: Int = 256) =
            CatalogHttpCache(dir, adapter, { now }, bytes, entries)
        fun reply(control: String = "max-age=60", body: String = "index", extra: Map<String, String> = emptyMap()) {
            respond = { _, _ -> CatalogHttpResponse(200, mapOf("Cache-Control" to control) + extra, body.toByteArray()) }
        }
    }
    private fun withCache(block: (Harness) -> Unit) {
        val h = Harness()
        try { block(h) } finally { h.dir.deleteRecursively() }
    }
    private fun date(millis: Long) = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC))
    private fun httpFailure(block: () -> Unit): CatalogHttpException {
        try { block(); fail("Expected HTTP failure") } catch (e: CatalogHttpException) { return e }
        error("unreachable")
    }

    @Test fun freshPrivateBytesSurviveReopeningWithoutNetwork() = withCache { h ->
        h.reply("private, max-age=60")
        assertEquals("index", h.cache().get(url).bytes.toString(Charsets.UTF_8))
        h.respond = { _, _ -> error("Fresh bytes must not download") }
        val bytes = h.cache().get(url).bytes
        bytes[0] = 0
        assertEquals("index", h.cache().get(url).bytes.toString(Charsets.UTF_8))
        assertEquals(1, h.requests.size)
    }

    @Test fun expiredEtagUses304AndUpdatesFreshness() = withCache { h ->
        h.reply("max-age=1", extra = mapOf("ETag" to "\"v1\""))
        val cache = h.cache()
        cache.get(url)
        h.now += 2000
        h.respond = { _, headers ->
            assertEquals("\"v1\"", headers["If-None-Match"])
            CatalogHttpResponse(304, mapOf("cache-control" to "max-age=90", "ETag" to "\"v1\""))
        }
        assertEquals("index", cache.get(url).bytes.toString(Charsets.UTF_8))
        h.now += 50_000
        assertEquals("index", cache.get(url).bytes.toString(Charsets.UTF_8))
        assertEquals(2, h.requests.size)
    }

    @Test fun lastModifiedAndNoCacheAlwaysValidate() = withCache { h ->
        val modified = date(h.now - 10000)
        h.reply("no-cache, max-age=1000", extra = mapOf("Last-Modified" to modified))
        val cache = h.cache()
        cache.get(url)
        assertNull(cache.cached(url))
        h.respond = { _, headers ->
            assertEquals(modified, headers["If-Modified-Since"])
            CatalogHttpResponse(304, emptyMap())
        }
        cache.get(url); cache.get(url)
        assertEquals(3, h.requests.size)
    }

    @Test fun noStoreDeletesOlderRepresentationAndNeverPersists() = withCache { h ->
        h.reply("max-age=0", extra = mapOf("etag" to "a"))
        val cache = h.cache()
        cache.get(url)
        h.reply("no-store", "new")
        assertEquals("new", cache.get(url).bytes.toString(Charsets.UTF_8))
        assertNull(cache.cached(url))
        assertEquals(0, h.dir.listFiles()!!.size)
        cache.get(url)
        assertEquals(3, h.requests.size)
    }

    @Test fun ageDateAndResponseDelayReduceFreshness() = withCache { h ->
        h.respond = { _, _ ->
            val date = date(h.now - 30_000)
            h.now += 10_000
            CatalogHttpResponse(200, mapOf("cache-control" to "max-age=60", "date" to date, "age" to "45"), "x".toByteArray())
        }
        val cache = h.cache()
        cache.get(url) // corrected age 55 sec, greater than apparent age 40 sec
        h.now += 4000
        cache.get(url)
        assertEquals(1, h.requests.size)
        h.now += 1000
        cache.get(url)
        assertEquals(2, h.requests.size)
    }

    @Test fun expiresIsUsedWithoutMaxAgeAndMaxAgeTakesPrecedence() = withCache { h ->
        h.reply("", extra = mapOf("Date" to date(h.now), "Expires" to date(h.now + 60000)))
        val cache = h.cache()
        cache.get(url); h.now += 30000; cache.get(url)
        assertEquals(1, h.requests.size)
        h.now += 30000
        h.reply("max-age=0", extra = mapOf("Expires" to date(h.now + 600000)))
        cache.get(url); cache.get(url)
        assertEquals(3, h.requests.size)
    }

    @Test fun noCacheAndMustRevalidateRejectOfflineStale() = withCache { h ->
        for (control in listOf("no-cache", "max-age=0, must-revalidate")) {
            h.dir.listFiles()!!.forEach { it.delete() }
            val cache = h.cache()
            h.reply(control)
            cache.get(url)
            h.respond = { _, _ -> throw IOException("offline") }
            assertNull(cache.cached(url))
            try { cache.get(url, allowStale = true); fail("Must validate") } catch (_: IOException) {}
        }
    }

    @Test fun permittedStaleIsExplicitAndStrictReadsStillFail() = withCache { h ->
        h.reply("max-age=0")
        val cache = h.cache()
        cache.get(url)
        h.respond = { _, _ -> throw IOException("offline") }
        assertTrue(cache.cached(url)!!.stale)
        assertTrue(cache.get(url, allowStale = true).stale)
        try { cache.get(url); fail("Strict read must fail") } catch (_: IOException) {}
    }

    @Test fun retryAfter503DoesNotRetryAndPreservesStaleSuccess() = withCache { h ->
        h.reply("max-age=0")
        val cache = h.cache()
        cache.get(url)
        h.respond = { _, _ -> CatalogHttpResponse(503, mapOf("Retry-After" to "30")) }
        val first = cache.get(url, allowStale = true)
        assertTrue(first.stale)
        assertEquals(h.now + 30000, first.retryAtMillis)
        assertTrue(cache.get(url, allowStale = true).stale)
        assertEquals(2, h.requests.size)
        assertEquals(503, httpFailure { cache.get(url) }.status)
        assertEquals(2, h.requests.size)
        h.now += 30000
        h.reply()
        assertFalse(cache.get(url).stale)
        assertEquals(3, h.requests.size)
    }

    @Test fun retryAfterHttpDateAndNoStoreAreMemoryOnly() = withCache { h ->
        val cache = h.cache()
        h.respond = { _, _ -> CatalogHttpResponse(503, mapOf("retry-after" to date(h.now + 20000), "cache-control" to "no-store")) }
        assertEquals(h.now + 20000, httpFailure { cache.get(url) }.retryAtMillis)
        httpFailure { cache.get(url) }
        assertEquals(1, h.requests.size)
        assertEquals(0, h.dir.listFiles()!!.size)
    }

    @Test fun forbiddenAndUnavailableHaveNoInventedErrorTtlOrRetryLoop() = withCache { h ->
        val cache = h.cache()
        for (status in listOf(403, 503)) {
            h.respond = { _, _ -> CatalogHttpResponse(status, emptyMap()) }
            val before = h.requests.size
            assertEquals(status, httpFailure { cache.get(url) }.status)
            assertEquals(before + 1, h.requests.size)
            httpFailure { cache.get(url) }
            assertEquals(before + 2, h.requests.size) // separate caller action, not an internal retry
        }
    }

    @Test fun explicitErrorFreshnessPersistsAndThenExpires() = withCache { h ->
        h.respond = { _, _ -> CatalogHttpResponse(403, mapOf("Cache-Control" to "max-age=20"), "private diagnostic".toByteArray()) }
        httpFailure { h.cache().get(url) }
        httpFailure { h.cache().get(url) }
        assertEquals(1, h.requests.size)
        assertFalse(h.dir.listFiles()!!.single().readBytes().toString(Charsets.ISO_8859_1).contains("private diagnostic"))
        h.now += 20000
        h.reply()
        h.cache().get(url)
        assertEquals(2, h.requests.size)
    }

    @Test fun redirectsHaveIndependentKeysAndNeverForwardValidators() = withCache { h ->
        val destination = URI("https://cdn.example.org/index")
        h.respond = { uri, headers ->
            if (uri == url) CatalogHttpResponse(302, mapOf("location" to destination.toString(), "cache-control" to "max-age=1", "etag" to "redirect-tag"))
            else {
                assertFalse(headers.containsKey("If-None-Match"))
                CatalogHttpResponse(200, mapOf("cache-control" to "max-age=60"), "data".toByteArray())
            }
        }
        val cache = h.cache()
        cache.get(url); cache.get(url)
        assertEquals(2, h.requests.size)
        h.now += 2000
        cache.get(url)
        assertEquals("redirect-tag", h.requests.last().second["If-None-Match"])
        assertEquals(url, h.requests.last().first)
        assertEquals(3, h.requests.size)
    }

    @Test fun staleRedirectKeepsFreshDestinationAvailableDuringBackoff() = withCache { h ->
        val destination = URI("https://cdn.example.org/index")
        h.respond = { uri, _ ->
            if (uri == url) CatalogHttpResponse(302, mapOf("location" to destination.toString(), "cache-control" to "max-age=1"))
            else CatalogHttpResponse(200, mapOf("cache-control" to "max-age=60"), "index".toByteArray())
        }
        val cache = h.cache()
        cache.get(url)
        h.now += 2000
        assertTrue(cache.cached(url)!!.stale)
        assertEquals(2, h.requests.size)
        h.respond = { uri, _ ->
            assertEquals(url, uri)
            CatalogHttpResponse(503, mapOf("retry-after" to "20"))
        }
        val listing = cache.get(url, allowStale = true)
        assertEquals("index", listing.bytes.toString(Charsets.UTF_8))
        assertTrue(listing.stale)
        assertEquals(h.now + 20_000, listing.retryAtMillis)
        assertEquals("HTTP 503", listing.refreshError)
        assertEquals(503, httpFailure { cache.get(url) }.status)
        assertEquals(3, h.requests.size)
    }

    @Test fun staleRedirectAndDestinationKeepLatestRetryAfterInEitherOrder() {
        for ((redirectRetry, destinationRetry) in listOf(30 to 10, 10 to 30)) withCache { h ->
            val destination = URI("https://cdn.example.org/index")
            h.respond = { uri, _ ->
                if (uri == url) CatalogHttpResponse(302, mapOf("location" to destination.toString(), "cache-control" to "max-age=1"))
                else CatalogHttpResponse(200, mapOf("cache-control" to "max-age=1"), "index".toByteArray())
            }
            val cache = h.cache()
            cache.get(url)
            h.now += 1000
            h.respond = { uri, _ ->
                val retry = if (uri == url) redirectRetry else destinationRetry
                CatalogHttpResponse(503, mapOf("retry-after" to retry.toString()))
            }

            val refreshed = cache.get(url, allowStale = true)
            assertEquals("index", refreshed.bytes.toString(Charsets.UTF_8))
            assertTrue(refreshed.stale)
            assertEquals(h.now + 30_000L, refreshed.retryAtMillis)
            assertEquals(listOf(url, destination, url, destination), h.requests.map { it.first })

            val cached = requireNotNull(h.cache().cached(url))
            assertArrayEquals(refreshed.bytes, cached.bytes)
            assertTrue(cached.stale)
            assertEquals(refreshed.retryAtMillis, cached.retryAtMillis)
            assertEquals(4, h.requests.size)
        }
    }

    @Test fun expiredRedirectCannotBypassRevalidationOrTerminalDenial() = withCache { h ->
        val destination = URI("https://cdn.example.org/index")
        val cache = h.cache()
        for (control in listOf("max-age=1, must-revalidate", "max-age=1")) {
            h.respond = { uri, _ ->
                if (uri == url) CatalogHttpResponse(302, mapOf("location" to destination.toString(), "cache-control" to control))
                else CatalogHttpResponse(200, mapOf("cache-control" to "max-age=60"), "index".toByteArray())
            }
            cache.get(url)
            h.now += 2000
            if (control.contains("must-revalidate")) {
                assertNull(cache.cached(url))
                h.respond = { _, _ -> CatalogHttpResponse(503, emptyMap()) }
                assertEquals(503, httpFailure { cache.get(url, allowStale = true) }.status)
            } else {
                h.respond = { _, _ -> CatalogHttpResponse(403, mapOf("cache-control" to "max-age=30")) }
                assertEquals(403, httpFailure { cache.get(url, allowStale = true) }.status)
                assertNull(cache.cached(url))
            }
        }
    }

    @Test fun malformedRedirectNeverExposesItsLocationOnFetchOrCacheRead() = withCache { h ->
        val cache = h.cache()
        h.respond = { _, _ -> CatalogHttpResponse(302, mapOf(
            "location" to "https://assets.example/signed?signature=private-fixture%zz",
            "cache-control" to "max-age=60",
        )) }
        fun checkError(read: () -> Unit) {
            val failure = runCatching(read).exceptionOrNull()
            assertEquals("Invalid HTTPS redirect", failure?.message)
            assertNull(failure?.cause)
        }
        checkError { cache.get(url) }
        checkError { cache.cached(url) }
        assertEquals(1, h.requests.size)
    }

    @Test fun unsafeRedirectAndCredentialUrlAreRejected() = withCache { h ->
        val cache = h.cache()
        for (unsafe in listOf("http://example.org/a", "https://user:password@example.org/a", "https://example.org/a#fragment")) {
            try { cache.get(URI(unsafe)); fail("Unsafe URI") } catch (_: IllegalArgumentException) {}
            h.respond = { _, _ -> CatalogHttpResponse(302, mapOf("location" to unsafe)) }
            try { cache.get(url); fail("Unsafe redirect") } catch (_: IllegalArgumentException) {}
        }
        assertEquals(3, h.requests.size)
    }

    @Test fun varyStarAndUnsupportedVariantsAreNotReused() = withCache { h ->
        val cache = h.cache()
        for (vary in listOf("*", "Cookie, *", "Accept-Language", "If-None-Match")) {
            h.reply(extra = mapOf("Vary" to vary, "Set-Cookie" to "secret"))
            cache.get(url); cache.get(url)
            assertNull(cache.cached(url))
        }
        assertEquals(8, h.requests.size)
    }

    @Test fun diskBoundsAndCorruptionCauseSafeCacheMiss() = withCache { h ->
        val cache = h.cache(bytes = 900, entries = 2)
        h.reply(body = "x".repeat(300))
        repeat(6) { cache.get(URI("https://example.org/$it")) }
        assertTrue(h.dir.listFiles()!!.size <= 2)
        assertTrue(h.dir.listFiles()!!.sumOf { it.length() } <= 900)
        val last = URI("https://example.org/5")
        h.dir.listFiles()!!.forEach { it.writeText("broken") }
        assertNull(cache.cached(last))
        cache.get(last)
        assertEquals(7, h.requests.size)
    }

    @Test fun cachedBytesStillRespectEachCallersLimit() = withCache { h ->
        h.reply(body = "123456789")
        val cache = h.cache()
        cache.get(url)
        try { cache.get(url, limit = 4); fail("Caller bound ignored") } catch (_: IllegalArgumentException) {}
        assertEquals(1, h.requests.size)
    }

    @Test fun invalid304AndChangedValidatorAreRejected() = withCache { h ->
        val cache = h.cache()
        h.respond = { _, _ -> CatalogHttpResponse(304, emptyMap()) }
        try { cache.get(url); fail("Unsolicited 304") } catch (_: IOException) {}
        h.reply("max-age=0", extra = mapOf("ETag" to "\"one\""))
        cache.get(url)
        h.respond = { _, _ -> CatalogHttpResponse(304, mapOf("ETag" to "\"two\"")) }
        try { cache.get(url); fail("Changed validator") } catch (_: IOException) {}
    }

    @Test fun concurrentNoCacheRequestsShareOneExchange() = withCache { h ->
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val cache = CatalogHttpCache(h.dir, CatalogHttpAdapter { _, _, _ ->
            calls.incrementAndGet()
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            CatalogHttpResponse(200, mapOf("cache-control" to "no-cache"), "x".toByteArray())
        }, { h.now })
        val pool = Executors.newFixedThreadPool(8)
        try {
            val results = (1..8).map { pool.submit<CatalogHttpBytes> { cache.get(url) } }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            Thread.sleep(150) // Allow all workers to join the in-flight response, which is not fresh.
            release.countDown()
            results.forEach { assertEquals("x", it.get(5, TimeUnit.SECONDS).bytes.toString(Charsets.UTF_8)) }
            assertEquals(1, calls.get())
        } finally { release.countDown(); pool.shutdownNow() }
    }
    @Test fun changed200ReplacesBodyAndValidator() = withCache { h ->
        val cache = h.cache()
        h.reply("max-age=0", "old", mapOf("ETag" to "old-tag"))
        cache.get(url)
        h.respond = { _, headers ->
            assertEquals("old-tag", headers["If-None-Match"])
            CatalogHttpResponse(200, mapOf("cache-control" to "max-age=60", "etag" to "new-tag"), "new".toByteArray())
        }
        assertEquals("new", cache.get(url).bytes.toString(Charsets.UTF_8))
        assertEquals("new", h.cache().get(url).bytes.toString(Charsets.UTF_8))
        assertEquals(2, h.requests.size)
    }

    @Test fun noStoreErrorCannotResurrectDeletedSuccess() = withCache { h ->
        h.reply("max-age=0")
        val cache = h.cache()
        cache.get(url)
        h.respond = { _, _ -> CatalogHttpResponse(503, mapOf("cache-control" to "no-store")) }
        assertEquals(503, httpFailure { cache.get(url, allowStale = true) }.status)
        assertNull(cache.cached(url))
        assertEquals(2, h.requests.size)
    }

    @Test fun denialDoesNotMasqueradeAsSuccessfulOfflineRefresh() = withCache { h ->
        h.reply("max-age=0")
        val cache = h.cache()
        cache.get(url)
        h.respond = { _, _ -> CatalogHttpResponse(403, mapOf("cache-control" to "max-age=30")) }
        assertEquals(403, httpFailure { cache.get(url, allowStale = true) }.status)
        assertNull(cache.cached(url))
        httpFailure { cache.get(url, allowStale = true) }
        assertEquals(2, h.requests.size)
    }

    @Test fun uncachedDenialAlsoStopsOldSuccessFromReappearing() = withCache { h ->
        h.reply("max-age=0", extra = mapOf("etag" to "former"))
        val cache = h.cache()
        cache.get(url)
        h.respond = { _, _ -> CatalogHttpResponse(403, emptyMap()) }
        assertEquals(403, httpFailure { cache.get(url, allowStale = true) }.status)
        assertNull(h.cache().cached(url))
        h.reply()
        cache.get(url)
        assertFalse(h.requests.last().second.containsKey("If-None-Match"))
    }

    @Test fun diskBodyChecksumIsVerifiedBeforeReuse() = withCache { h ->
        h.reply(body = "unchanged")
        val cache = h.cache()
        cache.get(url)
        val file = h.dir.listFiles()!!.single()
        val damaged = file.readBytes()
        damaged[damaged.lastIndex] = (damaged.last().toInt() xor 1).toByte()
        file.writeBytes(damaged)
        assertNull(cache.cached(url))
        assertEquals("unchanged", cache.get(url).bytes.toString(Charsets.UTF_8))
        assertEquals(2, h.requests.size)
    }

    @Test fun secondBrowseCachesEntireIndexReleaseManifestAndIconChain() = withCache { h ->
        val repository = "https://github.com/example/plugins"
        val api = "https://api.github.com/repos/example/plugins"
        val commit = "a".repeat(40)
        val hash = "b".repeat(64)
        val raw = "https://raw.githubusercontent.com/example/plugins/$commit"
        val pin = org.json.JSONObject().put("repository", repository).put("commit", commit)
            .put("tag", "v1").put("asset", "one.zip").put("sha256", hash).put("manifestPath", "plugin.json")
        val index = org.json.JSONObject().put("name", "Examples").put("description", "Catalog")
            .put("plugins", org.json.JSONArray().put(org.json.JSONObject().put("name", "Example")
                .put("description", "Plugin").put("release", pin))).toString()
        val documents = mapOf(
            api to """{"default_branch":"main"}""",
            "$api/commits/main" to """{"sha":"$commit"}""",
            "$raw/catalog.json" to index,
            "$api/git/ref/tags/v1" to """{"ref":"refs/tags/v1","object":{"type":"commit","sha":"$commit"}}""",
            "$api/releases/tags/v1" to """{"tag_name":"v1","draft":false,"assets":[{"name":"one.zip","state":"uploaded","size":42,"browser_download_url":"$repository/releases/download/v1/one.zip","digest":"sha256:$hash"}]}""",
            "$raw/plugin.json" to """{"id":"example"}""",
            "$raw/icon.png" to "image-bytes"
        )
        var payloads = 0
        h.respond = { uri, headers ->
            val body = documents.getValue(uri.toString())
            if (headers["If-None-Match"] == "version1") CatalogHttpResponse(304, mapOf("cache-control" to "max-age=60"))
            else {
                payloads++
                val vary = if (uri.host == "api.github.com")
                    "Accept, Authorization, Cookie, X-Requested-With, Accept-Encoding"
                else "Origin, Accept-Encoding"
                CatalogHttpResponse(200, mapOf("cache-control" to "max-age=60", "etag" to "version1",
                    "age" to "10", "vary" to vary), body.toByteArray())
            }
        }
        val cache = h.cache()
        val reader = CatalogListingReader(cache)
        val source = CatalogSource(repository, "$raw/catalog.json", hash)
        fun browse() {
            val listing = reader.load(source)
            assertFalse(listing.stale)
            val release = GithubReleaseResolver { cache.get(it).bytes.toString(Charsets.UTF_8) }
                .resolve(listing.entries.single().release)
            assertEquals(documents["$raw/plugin.json"], cache.get(release.manifestUri, 65536).bytes.toString(Charsets.UTF_8))
            assertEquals("image-bytes", cache.get(URI("$raw/icon.png"), 256 * 1024).bytes.toString(Charsets.UTF_8))
            assertEquals(hash, listing.entries.single().release.sha256)
        }
        browse()
        assertEquals(7, h.requests.size)
        assertFalse(reader.cached(source)!!.stale)
        browse()
        assertEquals(7, h.requests.size) // second browse: zero additional requests
        val repeatReview = GithubReleaseResolver { cache.get(it).bytes.toString(Charsets.UTF_8) }
        val reviewed = repeatReview.resolve(reader.cached(source)!!.entries.single().release)
        cache.get(reviewed.manifestUri, 65536)
        assertEquals(7, h.requests.size)
        h.now += 50000 // 10 seconds of upstream Age plus 50 seconds on disk.
        browse()
        assertEquals(14, h.requests.size) // seven conditional GETs; zero additional payloads
        assertEquals(7, payloads)
        println("Catalog chain counts: first=7 requests/7 bodies, fresh repeat=0/0, expired=7 conditional/0 bodies")
    }

    @Test fun listingFallbackCarriesSingleSpecificErrorAndRetryTime() = withCache { h ->
        val json = """{"name":"Empty catalog","description":"Empty","plugins":[]}"""
        val source = CatalogSource(url.toString(), url.toString(), "a".repeat(64))
        h.reply("max-age=1, must-revalidate", json)
        var cache = h.cache()
        var reader = CatalogListingReader(cache)
        reader.load(source)
        assertFalse(reader.cached(source)!!.stale)
        h.now += 1000
        assertNull(reader.cached(source))
        h.reply("no-cache, max-age=100", json)
        reader.load(source)
        assertNull(reader.cached(source))
        h.reply("max-age=0", json)
        reader.load(source)
        h.respond = { _, _ -> CatalogHttpResponse(503, mapOf("Retry-After" to "20")) }
        val before = h.requests.size
        val listing = reader.load(source)
        assertTrue(listing.stale)
        assertEquals("HTTP 503", listing.refreshError)
        assertEquals(h.now + 20000, listing.retryAtMillis)
        assertEquals(listing, reader.cached(source))
        assertEquals(listing, reader.load(source))
        assertEquals(before + 1, h.requests.size)
    }

}
