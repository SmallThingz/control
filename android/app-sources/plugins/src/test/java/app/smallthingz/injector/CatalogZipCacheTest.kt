package app.smallthingz.injector

import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CatalogZipCacheTest {
    @get:Rule val temporary = TemporaryFolder()
    private val repository = "https://github.com/example/plugins"
    private val zip = "fixture ZIP body"
    private val fresh = Long.MAX_VALUE
    private val received = 1_000_000L
    private fun pin(body: String) = GithubReleasePin(
        repository, "a".repeat(40), "v1", "package.zip", catalogDigest(body.toByteArray()), "plugin.json",
    )
    private fun uri(pin: GithubReleasePin) = URI("${pin.repository}/releases/download/${pin.tag}/${pin.asset}")
    private fun stored(directory: File) = directory.listFiles()!!.filter { it.extension == "zip" }
    private fun get(
        cache: CatalogZipCache,
        pin: GithubReleasePin = pin(zip),
        body: String = zip,
        deadline: Long? = fresh,
    ): String = cache.use(uri(pin), pin, { it(body.byteInputStream(), deadline) }) {
        it.readBytes().decodeToString()
    }

    @Test fun reusesExactBytesAcrossInstancesAndRefetchesCorruptHits() {
        val directory = temporary.newFolder()
        val cache = CatalogZipCache(directory, 128)
        assertEquals(zip, get(cache))
        assertEquals(zip, get(CatalogZipCache(directory, 128), body = "unexpected fetch"))
        stored(directory).single().writeText("corrupt cached bytes")

        assertEquals(zip, get(cache))
        assertEquals(zip, stored(directory).single().readText())
    }

    @Test fun distinguishesSourceAndExpectedDigest() {
        val directory = temporary.newFolder()
        val cache = CatalogZipCache(directory, 128)
        assertEquals(zip, get(cache))
        assertEquals(zip, get(cache, pin(zip).copy(asset = "other.zip")))
        val updated = "different ZIP"
        assertEquals(updated, get(cache, pin(updated), updated))
        assertEquals(3, stored(directory).size)
    }

    @Test fun noStoreLeavesOnlyTransientStagingAndEachCallFetches() {
        val directory = temporary.newFolder()
        val cache = CatalogZipCache(directory, 128)
        val loads = AtomicInteger()
        repeat(2) {
            assertEquals(zip, cache.use(uri(pin(zip)), pin(zip), { write ->
                loads.incrementAndGet()
                write(zip.byteInputStream(), null)
            }) { input ->
                assertTrue(stored(directory).isEmpty())
                assertFalse(File(directory, ".pending").exists())
                input.readBytes().decodeToString()
            })
            assertFalse(File(directory, ".pending").exists())
        }
        assertEquals(2, loads.get())
    }

    @Test fun wrongOrOversizedDownloadsNeverReachConsumerAndCleanUpStaging() {
        val directory = temporary.newFolder()
        val cache = CatalogZipCache(directory, 24)
        assertEquals("Package SHA-256 mismatch",
            assertThrows(IllegalArgumentException::class.java) { get(cache, body = "wrong") }.message)
        val big = "b".repeat(25)
        assertEquals("Size limit exceeded",
            assertThrows(IllegalArgumentException::class.java) { get(cache, pin(big), big) }.message)
        assertTrue(stored(directory).isEmpty())
        assertFalse(File(directory, ".pending").exists())
        assertEquals(zip, get(cache))
    }

    @Test fun recoversOrphanStagingAndCleansUpIfConsumerThrows() {
        val directory = temporary.newFolder()
        val pending = File(directory, ".pending").apply { writeText("interrupted download") }
        val cache = CatalogZipCache(directory, 128)
        val pin = pin(zip)
        assertThrows(IOException::class.java) {
            cache.use(uri(pin), pin, { it(zip.byteInputStream(), null) }) { throw IOException("install failed") }
        }
        assertFalse(pending.exists())
        assertTrue(stored(directory).isEmpty())
        assertEquals(zip, get(cache))
    }

    @Test fun evictsForByteAndEntryLimitsAndStreamsEntriesTooLargeToRetain() {
        val directory = temporary.newFolder()
        val cache = CatalogZipCache(directory, archiveLimit = 32, maxStoredBytes = 10, maxEntries = 2)
        listOf("aaa", "bbb", "ccc").forEach { body ->
            assertEquals(body, get(cache, pin(body), body))
        }
        assertEquals(2, stored(directory).size)
        assertEquals("xxxxxxxx", get(cache, pin("xxxxxxxx"), "xxxxxxxx"))
        assertEquals("xxxxxxxx", stored(directory).single().readText())
        assertEquals(zip, get(cache))
        assertEquals("xxxxxxxx", stored(directory).single().readText())
    }

    @Test fun concurrentUsersOfSameDirectoryDownloadOnceAndReadWholeVerifiedBody() {
        val directory = temporary.newFolder()
        val workers = Executors.newFixedThreadPool(2)
        val pin = pin(zip)
        val started = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val loads = AtomicInteger()
        val run = { onFetch: () -> Unit ->
            CatalogZipCache(directory, 128).use(uri(pin), pin, { write ->
                loads.incrementAndGet()
                onFetch()
                write(zip.byteInputStream(), fresh)
            }) { it.readBytes().decodeToString() }
        }
        try {
            val first = workers.submit(Callable { run { started.countDown(); assertTrue(finish.await(5, SECONDS)) } })
            assertTrue(started.await(5, SECONDS))
            val second = workers.submit(Callable {
                secondStarted.countDown()
                run { }
            })
            assertTrue(secondStarted.await(5, SECONDS))
            finish.countDown()
            assertEquals(zip, first.get(5, SECONDS))
            assertEquals(zip, second.get(5, SECONDS))
            assertEquals(1, loads.get())
        } finally {
            finish.countDown()
            workers.shutdownNow()
        }
    }

    @Test fun freshnessAndVaryControlsRetentionAcrossMultipleHeaders() {
        assertEquals(received + 120_000, catalogZipFreshUntil(response("Cache-Control" to "public, max-age=120",
            "Vary" to "Accept", "Vary" to "User-Agent")))
        assertNull(catalogZipFreshUntil(response("Cache-Control" to "max-age=120", "Cache-Control" to "No-StOrE")))
        assertNull(catalogZipFreshUntil(response("Cache-Control" to "max-age=120",
            "Vary" to "Accept", "Vary" to "X-Variant")))
        assertNull(catalogZipFreshUntil(response("Cache-Control" to "max-age=120", "Vary" to "*")))
        assertNull(catalogZipFreshUntil(response("Cache-Control" to "max-age=120, no-cache")))
        assertEquals(received + 120_000,
            catalogZipFreshUntil(response("Cache-Control" to "max-age=120, must-revalidate")))
        assertNull(catalogZipFreshUntil(response("Cache-Control" to "max-age=120, must-revalidate", "Age" to "120")))
        assertNull(catalogZipFreshUntil(response("Cache-Control" to "max-age=0")))
        assertNull(catalogZipFreshUntil(response()))
    }

    @Test fun stalledConsumerAllowsEvictionAndCanStillReadVerifiedArchive() {
        val directory = temporary.newFolder()
        val cache = CatalogZipCache(directory, archiveLimit = 128, maxEntries = 1)
        val workers = Executors.newFixedThreadPool(2)
        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val pin = pin(zip)
        assertEquals(zip, get(cache))
        try {
            val first = workers.submit(Callable {
                cache.use(uri(pin), pin, { fail("Expected a hit") }) {
                    entered.countDown()
                    assertTrue(finish.await(5, SECONDS))
                    it.readBytes().decodeToString()
                }
            })
            assertTrue(entered.await(5, SECONDS))
            val second = workers.submit(Callable {
                val body = "second archive"
                get(cache, pin(body), body)
            })
            assertEquals("second archive", second.get(5, SECONDS))
            assertEquals("second archive", stored(directory).single().readText())
            finish.countDown()
            assertEquals(zip, first.get(5, SECONDS))
        } finally {
            finish.countDown()
            workers.shutdownNow()
        }
    }

    @Test fun expiresAtDeadlineAndRefetchesUsingAgeAndDate() {
        var now = received
        val directory = temporary.newFolder()
        val cache = CatalogZipCache(directory, 128, clock = { now })
        val aged = catalogZipFreshUntil(response("Cache-Control" to "max-age=2", "Age" to "1"))
        assertEquals(received + 1000, aged)
        assertEquals(zip, get(cache, deadline = aged))
        now = received + 999
        assertEquals(zip, get(cache, body = "unexpected fetch"))
        now++
        assertEquals(zip, get(cache, deadline = null))
        assertTrue(stored(directory).isEmpty())

        val date = "Thu, 01 Jan 1970 00:16:39 GMT"
        val expires = "Thu, 01 Jan 1970 00:16:41 GMT"
        assertEquals(received + 1000, catalogZipFreshUntil(response("Date" to date, "Expires" to expires)))
        assertNull(catalogZipFreshUntil(response("Date" to date, "Expires" to expires, "Age" to "2")))
        assertNull(catalogZipFreshUntil(response("Cache-Control" to "max-age=1", "Date" to date)))
    }

    @Test fun retentionRequiresExplicitFreshnessOnEveryHopAndUsesEarliestDeadline() {
        val origin = uri(pin(zip))
        val terminal = URI("https://assets.example.org/signed.zip?token=hidden")
        val backoff = CatalogBackoff(temporary.newFolder())
        fun checkRedirect(expected: Long?, vararg headers: Pair<String, String>) {
            streamCatalogZip(origin, backoff, get = { target ->
                when (target) {
                    origin -> response("Location" to terminal.toString(), *headers, status = 302)
                    terminal -> response("Cache-Control" to "max-age=120")
                    else -> error("Unexpected request")
                }
            }) { input, deadline ->
                assertEquals(zip, input.readBytes().decodeToString())
                assertEquals(expected, deadline)
            }
        }
        checkRedirect(received + 5000, "Cache-Control" to "max-age=6", "Age" to "1", "Vary" to "Accept")
        checkRedirect(received + 120_000, "Cache-Control" to "max-age=200")
        checkRedirect(null, "Cache-Control" to "max-age=6, no-store")
        checkRedirect(null, "Cache-Control" to "max-age=6, no-cache")
        checkRedirect(null, "Cache-Control" to "max-age=0")
        checkRedirect(null, "Cache-Control" to "max-age=6", "Vary" to "X-Variant")
        checkRedirect(null, "Cache-Control" to "max-age=6", "Vary" to "*")
        checkRedirect(null)
    }

    @Test fun freshMustRevalidateChainReusesVerifiedArchiveUntilEarliestExpiry() {
        var now = received
        val directory = temporary.newFolder()
        val cache = CatalogZipCache(directory, 128, clock = { now })
        val release = pin(zip)
        val origin = uri(release)
        val terminal = URI("https://assets.example.org/signed.zip")
        val backoff = CatalogBackoff(temporary.newFolder())
        var downloads = 0
        var body = zip
        var uses = 0
        fun read(): String = cache.use(origin, release, fetch = { write ->
            streamCatalogZip(origin, backoff, clock = { now }, get = { target ->
                when (target) {
                    origin -> response("Location" to terminal.toString(),
                        "Cache-Control" to "max-age=6, must-revalidate", "Age" to "1", status = 302, receivedAt = now)
                    terminal -> {
                        downloads++
                        response("Cache-Control" to "max-age=120, must-revalidate", receivedAt = now)
                            .newBuilder().body(body.toResponseBody()).build()
                    }
                    else -> error("Unexpected request")
                }
            }, write = write)
        }) {
            uses++
            it.readBytes().decodeToString()
        }

        assertEquals(zip, read())
        now += 4999
        assertEquals(zip, read())
        assertEquals(1, downloads)

        now++
        body = "wrong ZIP"
        assertEquals("Package SHA-256 mismatch", assertThrows(IllegalArgumentException::class.java) { read() }.message)
        assertEquals(2, downloads)
        assertEquals(2, uses)
        assertTrue(stored(directory).isEmpty())

        body = zip
        assertEquals(zip, read())
        assertEquals(3, downloads)
        assertEquals(3, uses)
    }

    @Test fun terminalRetryAfterPausesOriginalZipBeforeItCanRotateSignedUrl() {
        val directory = temporary.newFolder()
        val origin = uri(pin(zip))
        val terminal = URI("https://assets.example.org/private-path/signed.zip?token=hidden")
        val rotated = URI("https://assets.example.org/private-path/signed.zip?token=rotated")
        val requests = mutableListOf<URI>()
        val failures = mutableListOf<CatalogHttpException>()
        var now = received
        fun attempt() = streamCatalogZip(origin, CatalogBackoff(directory), get = { target ->
            requests += target
            if (target == origin) {
                val next = if (now == received) terminal else rotated
                response("Location" to next.toString(), status = 302)
            } else {
                response("Retry-After" to "5", status = 429, receivedAt = now)
            }
        }, clock = { now }, onHttpFailure = { failures += it }) { _, _ -> fail("Unexpected body") }

        assertThrows(CatalogHttpException::class.java) { attempt() }
        now += 4999
        val paused = assertThrows(CatalogHttpException::class.java) { attempt() }
        assertEquals(listOf(origin, terminal), requests)
        assertEquals(received + 5000, paused.retryAtMillis)
        assertEquals(listOf("assets.example.org", "github.com"), failures.map { it.host })
        assertTrue(failures.none { it.diagnostic.contains("token=hidden") || it.diagnostic.contains("private-path") })
        now++
        assertThrows(CatalogHttpException::class.java) { attempt() }
        assertEquals(listOf(origin, terminal, origin, rotated), requests)
    }

    @Test fun consultsExistingSharedPauseBeforeFollowingRedirect() {
        val origin = uri(pin(zip))
        val terminal = URI("https://assets.example.org/signed.zip?token=hidden")
        val backoff = CatalogBackoff(temporary.newFolder())
        backoff.observe(terminal, catalogDigest(terminal.toASCIIString().toByteArray()), 503,
            mapOf("retry-after" to "10"), received, noStore = false)
        val failure = assertThrows(CatalogHttpException::class.java) {
            streamCatalogZip(origin, backoff, get = {
                assertEquals(origin, it)
                response("Location" to terminal.toString(), status = 302)
            }, clock = { received }, onHttpFailure = {}) { _, _ -> fail("Unexpected body") }
        }
        assertEquals(503, failure.status)
        assertEquals(received + 10_000, failure.retryAtMillis)
    }

    @Test fun honorsRetryAfterOnRedirectAndDoesNotPauseBare403() {
        val origin = uri(pin(zip))
        val terminal = URI("https://assets.example.org/signed.zip")
        val backoff = CatalogBackoff(temporary.newFolder())
        var calls = 0
        fun attempt(status: Int) = streamCatalogZip(origin, backoff, get = {
            calls++
            if (status == 302) response("Location" to terminal.toString(), "Retry-After" to "10", status = 302)
            else response(status = status)
        }, clock = { received }, onHttpFailure = {}) { _, _ -> fail("Unexpected body") }
        repeat(2) {
            val failure = assertThrows(CatalogHttpException::class.java) { attempt(403) }
            assertNull(failure.retryAtMillis)
        }
        repeat(2) {
            val failure = assertThrows(CatalogHttpException::class.java) { attempt(302) }
            assertEquals(received + 10000, failure.retryAtMillis)
        }
        assertEquals(3, calls)
    }

    private fun response(vararg headers: Pair<String, String>, status: Int = 200, receivedAt: Long = received) =
        Response.Builder().request(Request.Builder().url(uri(pin(zip)).toURL()).build())
            .protocol(Protocol.HTTP_1_1).code(status).message("Fixture").body(zip.toResponseBody())
            .sentRequestAtMillis(receivedAt).receivedResponseAtMillis(receivedAt)
            .apply { headers.forEach { (key, value) -> addHeader(key, value) } }.build()
}
