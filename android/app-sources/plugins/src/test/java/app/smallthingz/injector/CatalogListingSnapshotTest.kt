package app.smallthingz.injector

import java.io.IOException
import java.io.File
import java.io.DataOutputStream
import java.net.URI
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
