package app.smallthingz.injector

import java.io.File
import java.net.URI
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CatalogAddStateTest {
    @Test fun resizeAndRepeatedSubmitKeepOneRequestAndRestoreFailure() {
        val requests = mutableListOf<String>()
        val completions = mutableListOf<(String?) -> Unit>()
        val state = CatalogAddState { url, done ->
            requests += url
            completions += done
        }
        val url = " https://example.test/catalog.json "
        state.open()
        state.edit(url)
        state.retainSelection(url, 9, 21)
        state.submit()
        assertFalse(state.cancel())
        state.onChanged = { fail("Detached Settings received a request callback") }
        state.onChanged = null
        state.open()
        val restoredOutcomes = mutableListOf<Boolean>()
        state.onChanged = { saved -> restoredOutcomes += saved }
        assertTrue(state.pending)
        assertEquals(url, state.draft)
        assertEquals(9, state.selectionStart)
        assertEquals(21, state.selectionEnd)
        state.edit("different")
        state.retainSelection(url, 12, 12)
        state.submit()
        assertEquals(listOf(url.trim()), requests)

        completions.single().invoke("Invalid catalog JSON.")
        assertFalse(state.pending)
        assertEquals(url, state.draft)
        assertEquals("Invalid catalog JSON.", state.error)
        assertEquals(12, state.selectionStart)
        assertEquals(12, state.selectionEnd)
        assertEquals(listOf(false), restoredOutcomes)
        assertEquals(1, requests.size)

        state.submit()
        assertEquals(2, requests.size)
        completions.last().invoke(null)
        assertNull(state.draft)
        assertNull(state.error)
        assertFalse(state.pending)
        assertEquals(0, state.selectionStart)
        assertEquals(0, state.selectionEnd)
        state.retainSelection(url, 9, 21)
        assertEquals(0, state.selectionStart)
        assertEquals(0, state.selectionEnd)
    }

    @Test fun selectionOnlyChangeSurvivesRecreationWithoutPublishingChange() {
        val state = CatalogAddState { _, _ -> fail("Unexpected catalog request") }
        val url = "https://example.test/catalog.json"
        state.open()
        state.edit(url)
        state.onChanged = { fail("Selection retention must not notify a detached UI") }

        state.retainSelection(url, 8, 20)
        state.open()
        state.edit(url)

        assertEquals(url, state.draft)
        assertEquals(8, state.selectionStart)
        assertEquals(20, state.selectionEnd)
    }

    @Test fun caretAndBackwardRangeKeepTheirDirectionAndClampToDraft() {
        val state = CatalogAddState { _, _ -> fail("Unexpected catalog request") }
        state.open()
        state.edit("catalog")
        assertEquals(7, state.selectionStart)
        assertEquals(7, state.selectionEnd)

        state.retainSelection("catalog", 3, 3)
        state.open()
        assertEquals(3, state.selectionStart)
        assertEquals(3, state.selectionEnd)

        state.retainSelection("catalog", 99, 2)
        state.open()
        assertEquals(7, state.selectionStart)
        assertEquals(2, state.selectionEnd)
    }

    @Test fun staleOrUnavailableEditorSelectionDoesNotReplaceRetainedRange() {
        val state = CatalogAddState { _, _ -> fail("Unexpected catalog request") }
        state.open()
        state.edit("catalog")
        state.retainSelection("catalog", 2, 5)

        state.retainSelection("previous draft", 0, 1)
        state.retainSelection("catalog", -1, 3)
        state.retainSelection("catalog", 3, -1)

        assertEquals(2, state.selectionStart)
        assertEquals(5, state.selectionEnd)
    }

    @Test fun cancelAndReopenDoNotReuseThePreviousDraftSelection() {
        val state = CatalogAddState { _, _ -> fail("Unexpected catalog request") }
        state.open()
        state.edit("catalog")
        state.retainSelection("catalog", 2, 5)
        assertTrue(state.cancel())
        state.retainSelection("catalog", 1, 3)
        assertNull(state.draft)

        state.open()
        assertEquals("", state.draft)
        assertEquals(0, state.selectionStart)
        assertEquals(0, state.selectionEnd)
    }

    @Test fun emptyAndCancelledDraftNeverDispatch() {
        val state = CatalogAddState { _, _ -> fail("Unexpected catalog request") }
        state.open()
        state.submit()
        assertNotNull(state.error)
        state.edit("https://example.test/catalog.json")
        assertNull(state.error)
        assertTrue(state.cancel())
        assertNull(state.error)
        state.submit()
        assertNull(state.draft)
    }
}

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

class CatalogDiscoveryTest {
    @get:Rule val temp = TemporaryFolder()
    private val old = GithubReleasePin("https://github.com/example/plugins", "a".repeat(40),
        "pre-alpha", "cpu.zip", "b".repeat(64), "plugins/cpu/plugin.json")
    private val installed = mapOf("cpu-control" to old)
    private fun entry(pin: GithubReleasePin, name: String = "CPU") = CatalogEntry(name, "", pin, CatalogIcon())

    private fun discoverWithSuccessor(
        entries: List<CatalogEntry>, installed: Map<String, GithubReleasePin>, manifestId: (CatalogEntry) -> String?,
    ) = discoverCatalog(entries, installed, { CatalogCommitRelation.AHEAD }, manifestId = manifestId)

    @Test fun passiveUpdateIndicatorImmediatelyFollowsVersionWithOrWithoutSummary() {
        assertEquals("v0.1 · Update available · 15 min", installedCardSubtitle("0.1", true, "15 min"))
        assertEquals("v0.1 · Update available", installedCardSubtitle("0.1", true, null))
        assertEquals("v0.1 · 15 min", installedCardSubtitle("0.1", false, "15 min"))
        assertEquals("v0.1", installedCardSubtitle("0.1", false, ""))
    }

    @Test fun installedIdWithoutAPinIsHiddenWhileNewPluginWithSameLabelIsAvailable() {
        val legacy = entry(old, "Same display name and version")
        val new = entry(old.copy(asset = "new.zip"), legacy.name)
        val unresolved = entry(old.copy(asset = "unresolved.zip"))
        val result = discoverCatalog(listOf(legacy, new, unresolved), emptyMap(),
            { error("No verified installed pin") }, installedIds = setOf("legacy")) {
            when (it) {
                legacy -> "legacy"
                new -> "new"
                else -> null
            }
        }
        assertTrue(result.updates.isEmpty())
        assertEquals(listOf(new), result.available)
    }

    @Test fun commitOrAssetChangeQualifiesAndLabelsNeverIdentifyAnUpdate() {
        val moved = entry(old.copy(commit = "c".repeat(40)))
        val changed = entry(old.copy(sha256 = "d".repeat(64)))
        for (candidate in listOf(moved, changed)) {
            assertEquals(candidate, discoverWithSuccessor(listOf(candidate), installed) { "cpu-control" }.updates["cpu-control"])
            for (id in listOf("unrelated", null)) {
                val result = discoverWithSuccessor(listOf(candidate), installed) { id }
                assertTrue(result.updates.isEmpty())
                assertEquals(if (id == null) emptyList() else listOf(candidate), result.available)
            }
        }
        val otherRepo = entry(moved.release.copy(repository = "https://github.com/another/plugins"))
        val foreign = discoverWithSuccessor(listOf(otherRepo), installed) { "cpu-control" }
        assertTrue(foreign.showEmpty(true))
        assertEquals(listOf(changed), discoverWithSuccessor(listOf(changed), emptyMap()) { "cpu-control" }.available)
        val same = old.copy(tag = "other-tag", commit = old.commit.uppercase(), sha256 = old.sha256.uppercase())
        assertTrue(discoverWithSuccessor(listOf(entry(same)), installed) { "cpu-control" }.showEmpty(true))
    }

    @Test fun sameCommitAndAssetCanCarryANewDigestInAnotherCatalog() {
        val candidate = entry(old.copy(tag = "new-immutable-tag", sha256 = "c".repeat(64)))
        assertEquals(entry(old).key, candidate.key)
        val entries = listOf(entry(old), candidate)
        val result = discoverWithSuccessor(entries, installed) { "cpu-control" }
        assertEquals(candidate, result.updates["cpu-control"])
        val refreshed = discoverWithSuccessor(listOf(candidate), mapOf("cpu-control" to candidate.release)) {
            error("Verified active pin is already installed")
        }
        assertTrue(refreshed.showEmpty(true))
    }

    @Test fun replacementNeedsANewActiveGenerationWithTheReviewedPin() {
        val reviewed = old.copy(tag = "new-immutable-tag", sha256 = "c".repeat(64))
        assertFalse(catalogReplacementConfirmed("old", "old", "old", reviewed, reviewed))
        assertFalse(catalogReplacementConfirmed("old", "new", "old", reviewed, old))
        assertFalse(catalogReplacementConfirmed("old", "new", "new", reviewed, old))
        assertFalse(catalogReplacementConfirmed("old", "new", null, reviewed, null))
        assertTrue(catalogReplacementConfirmed("old", "new", "new", reviewed, reviewed))
    }

    @Test fun onlyOneUpdatePerInstalledModuleAndRemainingModulesAreSorted() {
        val update = entry(old.copy(commit = "c".repeat(40)))
        val alternative = entry(old.copy(commit = "d".repeat(40)))
        val a = entry(old.copy(asset = "a.zip"), "Alpha")
        val z = entry(old.copy(asset = "z.zip"), "Zulu")
        val result = discoverWithSuccessor(listOf(z, update, entry(old), a, alternative, update, z), installed) {
            if (it.release.asset == old.asset) "cpu-control" else it.name
        }
        assertEquals(listOf(update), result.updates.values.toList())
        assertEquals(listOf(a, z), result.available)
    }

    @Test fun onlyProvenSuccessorGetsAnUpdateAndThePairIsSharedAcrossPlugins() {
        val next = old.copy(commit = "c".repeat(40))
        val alias = next.copy(asset = "battery.zip")
        val battery = old.copy(asset = alias.asset)
        val entries = listOf(entry(next), entry(alias, "Battery"))
        var comparisons = 0
        val result = discoverCatalog(entries, installed + ("battery" to battery), {
            comparisons++
            assertEquals(CatalogCommitComparison.of(old, next), it)
            CatalogCommitRelation.AHEAD
        }) { if (it.release.asset == alias.asset) "battery" else "cpu-control" }
        assertEquals(1, comparisons)
        assertEquals(entries, result.updates.values.toList())

        val afterInstall = discoverCatalog(listOf(entry(old), entry(next)), mapOf("cpu-control" to next), {
            assertEquals(CatalogCommitComparison.of(old, next), it)
            CatalogCommitRelation.AHEAD
        }) { "cpu-control" }
        assertTrue(afterInstall.showEmpty(true))

        val withoutProof = discoverCatalog(listOf(entry(next)), installed, { CatalogCommitRelation.UNKNOWN }) {
            "cpu-control"
        }
        assertTrue(withoutProof.updates.isEmpty())
        assertTrue(withoutProof.available.isEmpty())
    }

    @Test fun compareReusesFreshAndEligibleStaleProofButDoesNotInventAnOfflineUpdate() {
        val next = old.copy(commit = "c".repeat(40))
        val pair = CatalogCommitComparison.of(old, next)
        var now = 1_800_000_000_000L
        var calls = 0
        var response = CatalogHttpResponse(200, mapOf("cache-control" to "max-age=1", "etag" to "compare"), compareBody(pair))
        val cache = CatalogHttpCache(temp.newFolder(), CatalogHttpAdapter { uri, headers, _ ->
            assertEquals(pair.uri, uri)
            if (calls++ > 0) assertEquals("compare", headers["If-None-Match"])
            response
        }, { now })
        fun classify(diskOnly: Boolean, onStale: (CatalogHttpBytes) -> Unit = {}) =
            discoverCatalog(listOf(entry(next)), installed, { it.read(cache, diskOnly, onStale) }) { "cpu-control" }

        assertTrue(classify(diskOnly = true).updates.isEmpty())
        assertEquals(0, calls)
        assertEquals(next, classify(diskOnly = false).updates["cpu-control"]?.release)
        assertEquals(next, classify(diskOnly = false).updates["cpu-control"]?.release)
        assertEquals(1, calls)

        now += 1000
        response = CatalogHttpResponse(503, mapOf("retry-after" to "30"))
        val stale = mutableListOf<CatalogHttpBytes>()
        assertEquals(next, classify(diskOnly = false, stale::add).updates["cpu-control"]?.release)
        assertEquals(next, classify(diskOnly = true, stale::add).updates["cpu-control"]?.release)
        assertEquals(listOf(now + 30_000L, now + 30_000L), stale.map { it.retryAtMillis })
        assertTrue(stale.all { it.stale })
        assertEquals(2, calls)
    }

    @Test fun divergentAndUnusableComparisonResponsesStayUnknown() {
        val next = old.copy(commit = "c".repeat(40))
        val pair = CatalogCommitComparison.of(old, next)
        val bodies = listOf(
            compareBody(pair, status = "diverged", mergeBase = "d".repeat(40), behind = 2),
            compareBody(pair, mergeBase = "d".repeat(40)),
            compareBody(pair, base = "d".repeat(40)),
        )
        for (body in bodies) {
            val cache = CatalogHttpCache(temp.newFolder(), CatalogHttpAdapter { _, _, _ ->
                CatalogHttpResponse(200, mapOf("cache-control" to "no-store"), body)
            })
            val result = discoverCatalog(listOf(entry(next)), installed, { it.read(cache, false) {} }) { "cpu-control" }
            assertTrue(result.updates.isEmpty())
            assertTrue(result.available.isEmpty())
        }
        val behind = CatalogHttpCache(temp.newFolder(), CatalogHttpAdapter { _, _, _ ->
            CatalogHttpResponse(200, emptyMap(), compareBody(pair, "behind", pair.head, ahead = 0, behind = 2))
        })
        val result = discoverCatalog(listOf(entry(next)), installed, { it.read(behind, false) {} }) { "cpu-control" }
        assertTrue(result.showEmpty(true))
    }

    @Test fun bareCompare404IsBrieflyReusedAndExplicitNegativePolicyWins() {
        val next = old.copy(commit = "c".repeat(40))
        val pair = CatalogCommitComparison.of(old, next)
        var now = 1_800_000_000_000L
        var calls = 0
        var headers = emptyMap<String, String>()
        val cache = CatalogHttpCache(temp.newFolder(), CatalogHttpAdapter { _, _, _ ->
            calls++
            CatalogHttpResponse(404, headers)
        }, { now })
        fun classify() = pair.read(cache, diskOnly = false) { error("A miss cannot be a stale comparison") }

        repeat(2) { assertEquals(CatalogCommitRelation.UNKNOWN, classify()) }
        assertEquals(1, calls)
        now += 60_000L
        headers = mapOf("cache-control" to "no-store")
        repeat(2) { assertEquals(CatalogCommitRelation.UNKNOWN, classify()) }
        assertEquals(3, calls)
    }

    @Test fun compareCanonicalizesRepositoryAndCommitCaseInEitherDirection() {
        val next = old.copy(repository = "https://github.com/Example/Plugins", commit = "C".repeat(40))
        val canonical = CatalogCommitComparison.of(old, next)
        assertEquals(canonical, CatalogCommitComparison.of(next, old))
        assertEquals("/repos/example/plugins/compare/${old.commit}...${next.commit.lowercase()}",
            canonical.uri.path)
    }

    private fun compareBody(
        pair: CatalogCommitComparison,
        status: String = "ahead",
        mergeBase: String = pair.base,
        base: String = pair.base,
        ahead: Int = 2,
        behind: Int = 0,
    ): ByteArray = JSONObject()
        .put("base_commit", JSONObject().put("sha", base))
        .put("merge_base_commit", JSONObject().put("sha", mergeBase))
        .put("status", status).put("ahead_by", ahead).put("behind_by", behind)
        .toString().toByteArray()

    @Test fun cachedUpdateIsReplacedWhenRefreshReturnsInstalledPinAndErrorsDoNotShowEmpty() {
        val source = CatalogSource("https://example.org/plugins.json", "", "")
        var current = old.copy(commit = "c".repeat(40))
        var requests = 0
        val cache = CatalogHttpCache(temp.newFolder(), CatalogHttpAdapter { _, _, _ ->
            requests++
            val plugin = JSONObject().put("name", "CPU").put("description", "CPU controls")
                .put("release", current.toJson())
            val doc = JSONObject().put("name", "Catalog").put("description", "Plugins")
                .put("plugins", JSONArray().put(plugin))
            CatalogHttpResponse(200, mapOf("cache-control" to "max-age=0"), doc.toString().toByteArray())
        })
        val reader = CatalogListingReader(cache)
        reader.load(source)
        val cached = discoverWithSuccessor(requireNotNull(reader.cached(source)).entries, installed) { "cpu-control" }
        assertEquals(current, cached.updates["cpu-control"]?.release)
        assertEquals(1, requests)
        current = old
        val refreshed = discoverWithSuccessor(reader.load(source).entries, installed) { error("Already installed pin") }
        assertTrue(refreshed.showEmpty(true))
        assertFalse(refreshed.showEmpty(false))
        assertEquals(2, requests)
    }
}

class CatalogFormatTest {
    private val pin = JSONObject().put("repository", "https://github.com/example/plugins")
        .put("commit", "a".repeat(40)).put("tag", "initial").put("asset", "plugin.zip")
        .put("sha256", "b".repeat(64)).put("manifestPath", "plugin.json")
    private fun entry() = JSONObject().put("name", "Example").put("description", "A plugin.")
        .put("icon", "battery").put("release", JSONObject(pin.toString()))
    private fun document(vararg entries: JSONObject) = JSONObject().put("name", "Examples")
        .put("description", "Example catalog.").put("plugins", JSONArray(entries.toList())).toString()
    private val default = CatalogSource("https://github.com/example/default", "https://example.org/default.json", "a".repeat(64), true)

    @Test fun parsesReleaseIdentityAndBothIconKinds() {
        val parsed = CatalogDocument.parse(document(entry()))
        assertEquals("battery", parsed.entries.single().icon.builtin)
        assertEquals("initial", parsed.entries.single().release.tag)
        val custom = entry().put("icon", JSONObject().put("path", "art/icon.png").put("sha256", "C".repeat(64)))
        assertEquals("c".repeat(64), CatalogDocument.parse(document(custom)).entries.single().icon.sha256)
    }

    @Test fun missingArtifactPinAndUnpinnedImagesAreRejected() {
        val missing = entry().apply { getJSONObject("release").remove("sha256") }
        assertThrows(IllegalArgumentException::class.java) { CatalogDocument.parse(document(missing)) }
        for (icon in listOf<Any>("https://example.org/icon.png", JSONObject().put("path", "icon.png"))) {
            assertThrows(Exception::class.java) { CatalogDocument.parse(document(entry().put("icon", icon))) }
        }
    }

    @Test fun duplicateReleaseWithChangedNameDoesNotBecomeAnotherPlugin() {
        assertThrows(IllegalArgumentException::class.java) {
            CatalogDocument.parse(document(entry(), entry().put("name", "Another name")))
        }
    }

    @Test fun modifiedCatalogCannotChangeAStoredArtifactPin() {
        val original = document(entry()).toByteArray()
        val pinned = catalogDigest(original)
        verifyCatalogBytes(original, pinned)
        val changed = entry().apply { getJSONObject("release").put("sha256", "f".repeat(64)) }
        assertThrows(IllegalArgumentException::class.java) { verifyCatalogBytes(document(changed).toByteArray(), pinned) }
    }

    @Test fun defaultAlwaysExistsAndCannotBeReplacedOrDeleted() {
        assertEquals(listOf(default), decodeCatalogSources(default, "[]"))
        val forged = JSONObject().put("url", default.url).put("documentUrl", "https://other.example/catalog.json")
            .put("sha256", "f".repeat(64)).put("builtin", false)
        assertEquals(listOf(default), decodeCatalogSources(default, JSONArray().put(forged).toString()))
        assertThrows(IllegalArgumentException::class.java) { removeCatalogSource(default, listOf(default), default.url) }
    }

    @Test fun deletingCustomSourceKeepsDefaultAndRemainingPins() {
        val a = CatalogSource("https://example.org/a.json", "https://example.org/a.json", "b".repeat(64))
        val b = CatalogSource("https://example.org/b.json", "https://example.org/b.json", "c".repeat(64))
        assertEquals(listOf(default, b), removeCatalogSource(default, listOf(default, a, b), a.url))
    }
}
