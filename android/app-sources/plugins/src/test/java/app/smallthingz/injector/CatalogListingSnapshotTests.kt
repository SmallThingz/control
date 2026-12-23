package app.smallthingz.injector

import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.Authenticator
import java.net.CookieHandler
import java.net.CookieManager
import java.net.HttpCookie
import java.net.InetAddress
import java.net.PasswordAuthentication
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.Executors
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CatalogListingSnapshotTest {
    @get:Rule val temporary = TemporaryFolder()
    private val repository = "https://github.com/example/plugins"
    private val api = "https://api.github.com/repos/example/plugins"
    private val a = "a".repeat(40)
    private val b = "b".repeat(40)
    private fun raw(commit: String) = "https://raw.githubusercontent.com/example/plugins/$commit/catalog.json"
    private val source = CatalogSource(repository, raw(a), "c".repeat(64))
    private val document = """{"name":"Examples","description":"Catalog A","plugins":[{"name":"Example","description":"Plugin A","release":{"repository":"$repository","commit":"$a","tag":"a","asset":"one.zip","sha256":"${"c".repeat(64)}","manifestPath":"plugin.json"}}]}"""

    @Test fun mixedHeadFailureKeepsValidatedListingAcrossReopen() {
        val directory = temporary.newFolder()
        var now = 1_900_000_000_000L
        var head = a
        val requests = mutableListOf<String>()
        val adapter = CatalogHttpAdapter { uri, _, _ ->
            requests += uri.toString()
            val body = when (uri.toString()) {
                api -> """{"default_branch":"main"}"""
                "$api/commits/main" -> """{"sha":"$head"}"""
                raw(a) -> document
                raw(b) -> throw IOException("offline during B")
                else -> error("Unexpected URI: $uri")
            }
            CatalogHttpResponse(200, mapOf("cache-control" to "max-age=1"), body.toByteArray())
        }
        fun reader() = CatalogListingReader(CatalogHttpCache(directory, adapter, { now }))
        val first = reader().load(source)
        head = b
        now += 1000
        val previous = reader().load(source)
        assertEquals(first.entries, previous.entries)
        assertTrue(previous.stale)
        assertNotNull(previous.refreshError)
        val count = requests.size
        assertEquals(previous.entries, reader().cached(source)?.entries)
        assertTrue(reader().cached(source)!!.stale)
        assertEquals(count, requests.size)
        assertEquals(listOf(api, "$api/commits/main", raw(a), api, "$api/commits/main", raw(b)), requests)
    }

    private inner class Harness {
        val directory = temporary.newFolder()
        var now = 1_900_000_000_000L
        var head = a
        var rawPolicy = "max-age=1"
        val requests = mutableListOf<String>()
        val overrides = mutableMapOf<String, () -> CatalogHttpResponse>()
        fun ok(body: String, policy: String = "max-age=1") =
            CatalogHttpResponse(200, mapOf("cache-control" to policy), body.toByteArray())
        val adapter = CatalogHttpAdapter { uri, _, _ ->
            val url = uri.toString()
            requests += url
            overrides[url]?.invoke() ?: when (url) {
                api -> ok("""{"default_branch":"main"}""")
                "$api/commits/main" -> ok("""{"sha":"$head"}""")
                raw(a) -> ok(document, rawPolicy)
                raw(b) -> throw IOException("offline during B")
                else -> error("Unexpected URI: $uri")
            }
        }
        fun cache(at: File = directory) = CatalogHttpCache(at, adapter, { now })
        fun reader(at: File = directory) = CatalogListingReader(cache(at))
        fun advance() { now += 1000; head = b }
    }

    @Test fun transientBFailureKeepsRetryAfterAcrossDiskRecoveryWithoutRetryingEarly() {
        val h = Harness()
        val first = h.reader().load(source)
        h.advance()
        h.overrides[raw(b)] = { CatalogHttpResponse(503, mapOf("retry-after" to "30")) }
        val stale = h.reader().load(source)
        assertEquals(first.entries, stale.entries)
        assertEquals("HTTP 503", stale.refreshError)
        assertEquals(h.now + 30_000, stale.retryAtMillis)
        assertEquals(stale, h.reader().load(source))
        assertEquals(1, h.requests.count { it == raw(b) })
        val recovered = temporary.newFolder()
        h.directory.copyRecursively(recovered, overwrite = true)
        val before = h.requests.size
        assertEquals(stale, h.reader(recovered).cached(source))
        assertEquals(before, h.requests.size)
        h.now += 30_000
        h.overrides[raw(b)] = { h.ok(document.replace("Plugin A", "Plugin B")) }
        val fresh = h.reader().load(source)
        assertFalse(fresh.stale)
        assertEquals("Plugin B", fresh.entries.single().description)
        assertEquals(2, h.requests.count { it == raw(b) })
    }

    @Test fun noStoreNoCacheAndExpiredMustRevalidateCannotSupplyPreviousListing() {
        for (policy in listOf("no-store", "no-cache", "max-age=1, must-revalidate")) {
            val h = Harness()
            h.rawPolicy = policy
            h.reader().load(source)
            h.advance()
            assertThrows(policy, IOException::class.java) { h.reader().load(source) }
            assertNull(h.reader().cached(source))
        }
    }

    @Test fun anExpiredMustRevalidateRedirectAlsoBlocksTheSnapshot() {
        val h = Harness()
        val terminal = raw(a).replace("catalog.json", "redirected.json")
        h.overrides[raw(a)] = { CatalogHttpResponse(302, mapOf("location" to terminal,
            "cache-control" to "max-age=1, must-revalidate")) }
        h.overrides[terminal] = { h.ok(document, "max-age=60") }
        h.reader().load(source)
        h.advance()
        assertThrows(IOException::class.java) { h.reader().load(source) }
        assertNull(h.reader().cached(source))
    }

    @Test fun aLaterNoStoreOrDenialRevokesReceiptsEvenAfterMetadataIsRecached() {
        for ((status, policy) in listOf(503 to "no-store", 403 to "max-age=0")) {
            val h = Harness()
            h.reader().load(source)
            h.advance()
            h.overrides[api] = { CatalogHttpResponse(status, mapOf("cache-control" to policy)) }
            assertEquals(status, assertThrows(CatalogHttpException::class.java) { h.reader().load(source) }.status)
            assertNull(h.reader().cached(source))
            h.overrides.remove(api)
            assertThrows(IOException::class.java) { h.reader().load(source) }
            assertNull(h.reader().cached(source))
        }
    }

    @Test fun malformed200AndInvalidPinsDoNotReplaceTheValidatedSnapshot() {
        for (invalid in listOf("{broken", document.replace(a, "main"))) {
            val h = Harness()
            val direct = source.copy(url = raw(a))
            val first = h.reader().load(direct)
            h.now += 1000
            h.overrides[raw(a)] = { h.ok(invalid) }
            val previous = h.reader().load(direct)
            assertEquals(first.entries, previous.entries)
            assertTrue(previous.stale)
            assertEquals("Invalid catalog document.", previous.refreshError)
            assertEquals(previous, h.reader().cached(direct))
        }
    }

    @Test fun malformedFirstResponsePublishesNothingAndNoStoreInvalidResponseCannotFallback() {
        val h = Harness()
        val direct = source.copy(url = raw(a))
        h.overrides[raw(a)] = { h.ok("{broken") }
        assertThrows(Exception::class.java) { h.reader().load(direct) }
        assertTrue(File(h.directory, "listings").listFiles().isNullOrEmpty())
        h.now += 1000
        h.overrides.remove(raw(a))
        h.reader().load(direct)
        h.now += 1000
        h.overrides[raw(a)] = { h.ok("{broken", "no-store") }
        assertThrows(Exception::class.java) { h.reader().load(direct) }
        assertNull(h.reader().cached(direct))
    }

    @Test fun corruptOrEvictedSnapshotDependenciesFailClosed() {
        for (corrupt in listOf(true, false)) {
            val h = Harness()
            h.reader().load(source)
            h.advance()
            if (corrupt) {
                File(h.directory, "listings").listFiles()!!.single().writeText("interrupted write")
            } else {
                File(h.directory, catalogDigest(raw(a).toByteArray())).delete()
            }
            assertThrows(IOException::class.java) { h.reader().load(source) }
            assertNull(h.reader().cached(source))
        }
    }

    @Test fun terminalDenialOfNewHeadCannotReappearAsACachedSuccess() {
        val h = Harness()
        h.reader().load(source)
        h.advance()
        h.overrides[raw(b)] = { CatalogHttpResponse(403, emptyMap()) }
        assertThrows(CatalogHttpException::class.java) { h.reader().load(source) }
        assertNull(h.reader().cached(source))
    }

    @Test fun diskOnlySnapshotCannotMaskAFreshTerminalErrorFromAnotherCacheUser() {
        val h = Harness()
        h.reader().load(source)
        h.advance()
        h.cache().get(URI("$api/commits/main"))
        h.overrides[raw(b)] = { CatalogHttpResponse(404, mapOf("cache-control" to "max-age=30")) }
        assertThrows(CatalogHttpException::class.java) { h.cache().get(URI(raw(b))) }
        assertNull(h.reader().cached(source))
    }

    @Test fun invalidRedirectIsNotTreatedAsAnInvalidCatalogDocument() {
        val h = Harness()
        h.reader().load(source)
        h.advance()
        h.overrides[raw(b)] = { CatalogHttpResponse(302, mapOf("location" to "http://example.org/catalog.json")) }
        assertThrows(IllegalArgumentException::class.java) { h.reader().load(source) }
        assertThrows(IllegalArgumentException::class.java) { h.reader().cached(source) }
    }

    @Test fun legacyHttpFilesRemainUsableAndRevalidateWithTheirOriginalValidator() {
        val h = Harness()
        val uri = raw(a)
        val body = document.toByteArray()
        DataOutputStream(File(h.directory, catalogDigest(uri.toByteArray())).outputStream()).use { output ->
            output.writeInt(1)
            output.writeInt(200)
            output.writeLong(h.now)
            output.writeLong(0)
            output.writeInt(2)
            output.writeUTF("cache-control"); output.writeUTF("max-age=0")
            output.writeUTF("etag"); output.writeUTF("original")
            output.writeUTF(catalogDigest(body))
            output.writeInt(body.size); output.write(body)
        }
        var calls = 0
        val cache = CatalogHttpCache(h.directory, CatalogHttpAdapter { _, headers, _ ->
            calls++
            assertEquals("original", headers["If-None-Match"])
            CatalogHttpResponse(304, mapOf("cache-control" to "max-age=60"))
        }, { h.now })
        val direct = source.copy(url = uri)
        val listing = CatalogListingReader(cache).load(direct)
        assertFalse(listing.stale)
        assertEquals(listing, h.reader().cached(direct))
        assertEquals(1, calls)
    }
}

class CatalogPublicTransportTest {
    @Test fun detailReviewShowsOneErrorWithOnlyAnApplicableRetryTime() {
        val locale = java.util.Locale.US
        val future = CatalogHttpException(403, 5_000)
        val time = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM, locale)
        assertEquals("HTTP 403. Try again after ${time.format(java.util.Date(5_000))}.", future.reviewMessage(locale, 4_000))
        assertEquals("HTTP 403", future.reviewMessage(locale, 5_000))
        assertEquals("HTTP 403", CatalogHttpException(403).reviewMessage(locale))
    }

    @Test fun classifiesOnlyAnExplicitBoundedGithubSecondaryLimitResponse() {
        val api = URI("https://api.github.com/repos/example/catalog")
        val notice = """{"message":"You have exceeded a secondary rate limit. Please wait a few minutes."}"""
        fun classify(body: String, uri: URI = api, code: Int = 403, type: String = "application/json"): Boolean {
            val request = CatalogPublicTransport.request(uri, emptyMap())
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body(body.toResponseBody(type.toMediaType())).build().use {
                    CatalogPublicTransport.isSecondaryRateLimit(uri, it)
                }
        }
        assertTrue(classify(notice))
        assertTrue(classify(notice, code = 429))
        assertFalse(classify("""{"message":"Forbidden","note":"You have exceeded a secondary rate limit."}"""))
        assertFalse(classify("{"))
        assertFalse(classify(notice + " ".repeat(4100)))
        assertFalse(classify(notice, URI("https://example.org/repos/example/catalog")))
        assertFalse(classify(notice, code = 401))
        assertFalse(classify(notice, type = "text/plain"))
    }

    @Test fun loopbackPreservesAnonymousHeadersAndReturns503WithoutImplicitRetry() {
        val previousCookies = CookieHandler.getDefault()
        // The host JDK exposes this getter. Android's compile-time SDK omits it.
        val previousAuth = Authenticator::class.java.getMethod("getDefault").invoke(null) as Authenticator?
        val executor = Executors.newSingleThreadExecutor()
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
            val destination = URI("http://127.0.0.1:${server.localPort}/fixture")
            val seen = executor.submit<List<List<String>>> {
                listOf("200 OK", "503 Service Unavailable", "503 Service Unavailable", "401 Unauthorized").mapIndexed { index, status ->
                    server.accept().use { socket ->
                        val input = socket.getInputStream().bufferedReader()
                        val lines = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        val retry = when (index) {
                            1 -> "Retry-After: 0\r\n"
                            2 -> "Retry-After: 17\r\n"
                            else -> ""
                        }
                        socket.getOutputStream().write(("HTTP/1.1 $status\r\nContent-Length: 0\r\n" +
                            retry + "Connection: close\r\nSet-Cookie: returned=fixture\r\n" +
                            "WWW-Authenticate: Basic realm=\"fixture\"\r\n\r\n").toByteArray())
                        lines
                    }
                }
            }
            try {
                val cookies = CookieManager()
                cookies.cookieStore.add(destination, HttpCookie("ambient", "fixture").apply { path = "/" })
                CookieHandler.setDefault(cookies)
                Authenticator.setDefault(object : Authenticator() {
                    override fun getPasswordAuthentication() = PasswordAuthentication("fixture", charArrayOf('x'))
                })
                val request = CatalogPublicTransport.request(URI("https://catalog.invalid/fixture"), emptyMap())
                // Only the fixture rewrites the destination. Production validates HTTPS and handles each redirect.
                val local = request.newBuilder().url(destination.toURL()).build()
                for ((expected, retry) in listOf(200 to null, 503 to null, 503 to "17", 401 to null)) {
                    CatalogPublicTransport.client.newCall(local).execute().use {
                        assertEquals(expected, it.code)
                        assertEquals(retry, it.header("Retry-After"))
                    }
                }
                for (received in seen.get()) {
                    assertTrue(received.contains("Accept: */*"))
                    assertTrue(received.contains("Accept-Encoding: identity"))
                    assertTrue(received.contains("User-Agent: Injector-PluginCatalog"))
                    assertFalse(received.any { it.startsWith("Authorization:", true) || it.startsWith("Cookie:", true) })
                }
            } finally {
                CookieHandler.setDefault(previousCookies)
                Authenticator.setDefault(previousAuth)
                executor.shutdownNow()
            }
        }
    }
}

class CatalogRefreshTest {
    private val oldCommit = "a".repeat(40)
    private val newCommit = "b".repeat(40)
    private val hash = "c".repeat(64)
    private val repository = "https://github.com/example/plugins"
    private val api = "https://api.github.com/repos/example/plugins"
    private val source = CatalogSource(repository, raw(oldCommit), "d".repeat(64))

    private fun raw(commit: String) = "https://raw.githubusercontent.com/example/plugins/$commit/catalog.json"
    private fun entry(asset: String = "one.zip") = JSONObject().put("name", asset).put("description", "Example plugin")
        .put("release", JSONObject().put("repository", repository).put("commit", oldCommit)
            .put("tag", "v1").put("asset", asset).put("sha256", hash).put("manifestPath", "plugin.json"))
    private fun index(vararg entries: JSONObject) = JSONObject().put("name", "Examples")
        .put("description", "Example catalog").put("plugins", JSONArray(entries.toList())).toString().toByteArray()

    @Test fun eachRefreshResolvesCurrentDefaultBranchAndReadsOneImmutableIndex() {
        var head = oldCommit
        var branch = "main"
        val requests = mutableListOf<String>()
        val reader = CatalogIndexReader { uri ->
            requests += uri.toString()
            when (uri.toString()) {
                api -> """{"default_branch":"$branch"}""".toByteArray()
                "$api/commits/$branch" -> """{"sha":"$head"}""".toByteArray()
                raw(oldCommit) -> index(entry())
                raw(newCommit) -> index(entry(), entry("new.zip"))
                else -> error("Unexpected request: $uri")
            }
        }
        val first = reader.load(source)
        head = newCommit
        branch = "published"
        val refreshed = reader.load(source)
        assertEquals(listOf("one.zip"), first.map { it.release.asset })
        assertEquals(listOf("one.zip", "new.zip"), refreshed.map { it.release.asset })
        assertEquals(listOf(api, "$api/commits/main", raw(oldCommit), api, "$api/commits/published", raw(newCommit)), requests)
        assertEquals(first.single().release, refreshed.first().release)
        assertEquals(hash, refreshed.last().release.sha256)
        assertEquals(raw(oldCommit), source.documentUrl)
    }

    @Test fun builtinUsesConfiguredRepositoryInsteadOfBundledSnapshot() {
        val builtin = PluginCatalog.DEFAULT_CATALOG
        val repoPath = URI(builtin.url).path
        val requests = mutableListOf<String>()
        val reader = CatalogIndexReader { uri ->
            requests += uri.toString()
            when (uri.toString()) {
                "https://api.github.com/repos$repoPath" -> """{"default_branch":"main"}""".toByteArray()
                "https://api.github.com/repos$repoPath/commits/main" -> """{"sha":"$newCommit"}""".toByteArray()
                "https://raw.githubusercontent.com$repoPath/$newCommit/catalog.json" -> index(entry("new.zip"))
                else -> error("Unexpected request: $uri")
            }
        }
        assertEquals("new.zip", reader.load(builtin).single().release.asset)
        assertFalse(requests.contains(builtin.documentUrl))
        assertThrows(IllegalArgumentException::class.java) { removeCatalogSource(builtin, listOf(builtin), builtin.url) }
    }

    @Test fun rawHttpsIndexMayChangeWithoutRemovingAndAddingSource() {
        val configured = source.copy(url = "https://example.org/catalog.json")
        var data = index(entry())
        val reader = CatalogIndexReader { uri ->
            assertEquals(configured.url, uri.toString())
            data
        }
        assertEquals(1, reader.load(configured).size)
        data = index(entry(), entry("new.zip"))
        assertNotEquals(configured.sha256, catalogDigest(data))
        assertEquals(2, reader.load(configured).size)
    }

    @Test fun failedFetchOrParseKeepsSourcesAndCanBeRetried() {
        val builtin = source.copy(builtin = true)
        val custom = source.copy(url = "https://example.org/catalog.json")
        val saved = JSONArray().put(JSONObject().put("url", custom.url).put("documentUrl", custom.documentUrl)
            .put("sha256", custom.sha256)).toString()
        val sources = decodeCatalogSources(builtin, saved)
        var response: () -> ByteArray = { throw IOException("Offline") }
        val reader = CatalogIndexReader { response() }
        assertThrows(IOException::class.java) { reader.load(sources.last()) }
        response = { "{broken".toByteArray() }
        assertThrows(Exception::class.java) { reader.load(sources.last()) }
        assertEquals(listOf(builtin, custom), sources)
        assertEquals(sources, decodeCatalogSources(builtin, saved))
        response = { index(entry("new.zip")) }
        assertEquals("new.zip", reader.load(sources.last()).single().release.asset)
    }

    @Test fun refreshRejectsIncompleteAndInvalidReleasePinsInAnyEntry() {
        for (field in listOf("repository", "commit", "tag", "asset", "sha256", "manifestPath")) {
            val invalid = entry("new.zip").apply { getJSONObject("release").remove(field) }
            assertThrows(field, IllegalArgumentException::class.java) {
                CatalogIndexReader { index(entry(), invalid) }.load(source.copy(url = "https://example.org/catalog.json"))
            }
        }
        for ((field, value) in listOf("commit" to "main", "sha256" to "", "tag" to "")) {
            val invalid = entry().apply { getJSONObject("release").put(field, value) }
            assertThrows(field, IllegalArgumentException::class.java) {
                CatalogIndexReader { index(invalid) }.load(source.copy(url = "https://example.org/catalog.json"))
            }
        }
    }

    @Test fun refreshedReleaseStillRejectsMovedTagAndChangedAssetDigest() {
        val pin = CatalogIndexReader { index(entry()) }.load(source.copy(url = "https://example.org/catalog.json")).single().release
        var tagCommit = newCommit
        var assetHash = hash
        val resolver = GithubReleaseResolver { uri ->
            when (uri.toString()) {
                "$api/git/ref/tags/v1" -> """{"ref":"refs/tags/v1","object":{"type":"commit","sha":"$tagCommit"}}"""
                "$api/releases/tags/v1" -> JSONObject().put("tag_name", "v1").put("draft", false)
                    .put("assets", JSONArray().put(JSONObject().put("name", "one.zip").put("state", "uploaded")
                        .put("size", 42).put("browser_download_url", "$repository/releases/download/v1/one.zip")
                        .put("digest", "sha256:$assetHash"))).toString()
                else -> error("Unexpected request: $uri")
            }
        }
        assertTrue(assertThrows(IllegalArgumentException::class.java) { resolver.resolve(pin) }.message!!.contains("tag moved"))
        tagCommit = oldCommit
        assetHash = "f".repeat(64)
        assertTrue(assertThrows(IllegalArgumentException::class.java) { resolver.resolve(pin) }.message!!.contains("SHA-256 differs"))
        assetHash = hash
        assertEquals(URI("https://raw.githubusercontent.com/example/plugins/$oldCommit/plugin.json"), resolver.resolve(pin).manifestUri)
    }

    @Test fun downloadedPackageBytesMustStillMatchRefreshedPin() {
        val payload = "published package".toByteArray()
        val expectedHash = catalogDigest(payload)
        val published = entry().apply { getJSONObject("release").put("sha256", expectedHash.uppercase()) }
        val pin = CatalogIndexReader { index(published) }
            .load(source.copy(url = "https://example.org/catalog.json")).single().release
        verifyCatalogPackageHash(catalogDigest(payload), pin)
        assertThrows(IllegalArgumentException::class.java) {
            verifyCatalogPackageHash(catalogDigest("replaced package".toByteArray()), pin)
        }
    }

    @Test fun rejectsNonHttpsAndOversizedIndexOrMetadata() {
        var requested = false
        val reader = CatalogIndexReader { requested = true; ByteArray(1024 * 1024 + 1) }
        assertThrows(IllegalArgumentException::class.java) { reader.load(source.copy(url = "http://example.org/catalog.json")) }
        assertFalse(requested)
        assertThrows(IllegalArgumentException::class.java) { reader.load(source.copy(url = "https://example.org/catalog.json")) }
        assertThrows(IllegalArgumentException::class.java) { reader.load(source) }
    }

    @Test fun rejectsBranchResolutionWithoutFullCommitBeforeFetchingIndex() {
        val requests = mutableListOf<URI>()
        val reader = CatalogIndexReader { uri ->
            requests += uri
            if (uri.toString() == api) """{"default_branch":"main"}""".toByteArray()
            else """{"sha":"main"}""".toByteArray()
        }
        assertThrows(IllegalArgumentException::class.java) { reader.load(source) }
        assertEquals(listOf(URI(api), URI("$api/commits/main")), requests)
    }
}

class CatalogScrollAnchorTest {
    @Test fun growingAndRemovingErrorHeaderPreservesPointInUnchangedResults() {
        val rows = Any()
        val beforeError = requireNotNull(CatalogScrollAnchor.capture(rows, 720, 40, 2040))
        val withError = requireNotNull(beforeError.restore(rows, 280))
        assertEquals(960, withError)
        assertEquals(720 - 40, withError - 280)

        val beforeRecovery = requireNotNull(CatalogScrollAnchor.capture(rows, withError, 280, 2280))
        assertEquals(720, requireNotNull(beforeRecovery.restore(rows, 40)))
    }

    @Test fun replacedResultsDoNotReuseOldAnchorEvenWhenEqual() {
        data class Rows(val count: Int)
        val rows = Rows(20)
        val anchor = requireNotNull(CatalogScrollAnchor.capture(rows, 720, 40, 2040))
        assertNull(anchor.restore(Rows(20), 280))
        assertNull(anchor.restore(null, 280))
    }

    @Test fun readingHeaderOrRetryDoesNotForceViewportIntoResults() {
        val rows = Any()
        assertNull(CatalogScrollAnchor.capture(rows, 100, 280, 2280))
        assertNull(CatalogScrollAnchor.capture(rows, 2300, 280, 2280))
        assertNull(CatalogScrollAnchor.capture(rows, 280, 280, 280))
    }
}

class CatalogUpdateOfferTest {
    private val pluginId = "sample"
    private val a = GithubReleasePin("https://github.com/example/plugins", "a".repeat(40),
        "release-a", "sample.zip", "1".repeat(64), "plugin.json")
    private val b = CatalogEntry("Sample", "", a.copy(commit = "b".repeat(40), tag = "release-b"), CatalogIcon())

    private fun updates(generation: String) =
        discoverCatalog(listOf(b), mapOf(pluginId to a), { CatalogCommitRelation.AHEAD }) { pluginId }
            .bindUpdateOffers(mapOf(pluginId to generation))

    @Test fun tappingTheRenderedOfferAfterAnotherInstallationCommitsRejectsBeforeReview() {
        var activeGeneration = "A"
        val rendered = updates(activeGeneration)
        assertEquals(b, rendered.updates.getValue(pluginId))
        val staleClick = rendered.updateOffers.getValue(pluginId)
        var reviews = 0
        fun openRenderedOffer() {
            staleClick.requireCurrent(activeGeneration)
            reviews++
        }

        activeGeneration = "C" // The pointer moved while Plus still held the rendered A → B row.
        val failure = assertThrows(StaleCatalogUpdateOffer::class.java) { openRenderedOffer() }
        assertEquals("Installation changed. Go back and reopen the update from the catalog.", failure.message)
        assertEquals(0, reviews)
    }

    @Test fun alreadyOpenReviewRejectsBeforeDispatchAndFreshRowsRebindToTheirGeneration() {
        val rendered = updates("A")
        val offer = rendered.updateOffers.getValue(pluginId)
        offer.requireCurrent("A") // Detail opened before C committed.
        assertThrows(StaleCatalogUpdateOffer::class.java) { offer.requireCurrent("C") }
        assertThrows(StaleCatalogUpdateOffer::class.java) { offer.requireCurrent(null) }

        val fresh = updates("C")
        assertEquals(rendered.updates, fresh.updates)
        assertNotEquals(rendered, fresh) // Equal rows still need to replace the old click closure.
        fresh.updateOffers.getValue(pluginId).requireCurrent("C")
    }

    @Test fun unprovenReplacementIsNotShownInTheCatalog() {
        val manual = discoverCatalog(listOf(b), mapOf(pluginId to a), { CatalogCommitRelation.UNKNOWN }) { pluginId }
            .bindUpdateOffers(mapOf(pluginId to "C"))
        assertTrue(manual.showEmpty(true))
        assertTrue(manual.updateOffers.isEmpty())
    }
}
