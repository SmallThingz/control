package app.smallthingz.injector

import java.io.IOException
import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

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
