package app.smallthingz.injector

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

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
