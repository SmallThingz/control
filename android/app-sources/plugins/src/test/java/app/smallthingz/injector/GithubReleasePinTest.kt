package app.smallthingz.injector

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

class GithubReleasePinTest {
    private val commit = "0123456789abcdef0123456789abcdef01234567"
    private val hash = "0123456789abcdef".repeat(4)
    private val pin = GithubReleasePin("https://github.com/SmallThingz/plugins", commit, "v1.2.0",
        "plugin.zip", hash, "plugins/example/plugin.json")
    private val api = "https://api.github.com/repos/SmallThingz/plugins"
    private val refUri = URI("$api/git/ref/tags/v1.2.0")
    private val releaseUri = URI("$api/releases/tags/v1.2.0")
    private val packageUrl = "${pin.repository}/releases/download/${pin.tag}/${pin.asset}"

    private fun target(type: String, sha: String) = JSONObject().put("type", type).put("sha", sha)
    private fun ref(type: String = "commit", sha: String = commit, tag: String = pin.tag) =
        JSONObject().put("ref", "refs/tags/$tag").put("object", target(type, sha))
    private fun annotated(sha: String, type: String, next: String) =
        JSONObject().put("sha", sha).put("object", target(type, next))
    private fun asset() = JSONObject().put("name", pin.asset).put("state", "uploaded").put("size", 1024)
        .put("browser_download_url", packageUrl).put("digest", "sha256:$hash")
    private fun release(assets: JSONArray = JSONArray().put(asset())) = JSONObject()
        .put("tag_name", pin.tag).put("draft", false).put("target_commitish", "main").put("assets", assets)
    private fun json() = JSONObject().put("repository", pin.repository).put("commit", pin.commit)
        .put("tag", pin.tag).put("asset", pin.asset).put("sha256", pin.sha256).put("manifestPath", pin.manifestPath)

    private class Documents(vararg entries: Pair<URI, JSONObject>) {
        val responses = entries.toMap().toMutableMap()
        val requests = mutableListOf<URI>()
        val resolver = GithubReleaseResolver { uri ->
            requests.add(uri)
            checkNotNull(responses[uri]) { "Unexpected metadata or artifact request: $uri" }.toString()
        }
    }

    private fun rejectsRelease(release: JSONObject) {
        val docs = Documents(refUri to ref(), releaseUri to release)
        assertThrows(IllegalArgumentException::class.java) { docs.resolver.resolve(pin) }
        assertEquals(listOf(refUri, releaseUri), docs.requests)
    }

    @Test fun lightweightTagResolvesCommitPinnedManifestAndExactPackageWithoutDownloading() {
        assertEquals(pin, GithubReleasePin.parse(json()))
        val docs = Documents(refUri to ref(), releaseUri to release())
        val resolved = docs.resolver.resolve(pin)
        assertEquals(URI("https://raw.githubusercontent.com/SmallThingz/plugins/$commit/plugins/example/plugin.json"), resolved.manifestUri)
        assertEquals(URI(packageUrl), resolved.packageUri)
        assertEquals(listOf(refUri, releaseUri), docs.requests)
    }

    @Test fun nestedAnnotatedTagsFollowOnlySameRepositoryObjectIds() {
        val first = "a".repeat(40)
        val second = "b".repeat(40)
        val firstUri = URI("$api/git/tags/$first")
        val secondUri = URI("$api/git/tags/$second")
        val docs = Documents(refUri to ref("tag", first),
            firstUri to annotated(first, "tag", second).put("url", "https://untrusted.example/tag"),
            secondUri to annotated(second, "commit", commit), releaseUri to release())
        assertEquals(URI(packageUrl), docs.resolver.resolve(pin).packageUri)
        assertEquals(listOf(refUri, firstUri, secondUri, releaseUri), docs.requests)
    }

    @Test fun eachResolveRechecksOriginalTagAndRejectsRetaggingBeforeReadingRelease() {
        val docs = Documents(refUri to ref(), releaseUri to release().put("target_commitish", commit))
        docs.resolver.resolve(pin)
        docs.requests.clear()
        docs.responses[refUri] = ref(sha = "f".repeat(40))
        assertThrows(IllegalArgumentException::class.java) { docs.resolver.resolve(pin) }
        assertEquals(listOf(refUri), docs.requests)
    }

    @Test fun annotatedRetaggingIsRejectedBeforeReadingRelease() {
        val tagObject = "a".repeat(40)
        val tagUri = URI("$api/git/tags/$tagObject")
        val docs = Documents(refUri to ref("tag", tagObject),
            tagUri to annotated(tagObject, "commit", "f".repeat(40)))
        assertThrows(IllegalArgumentException::class.java) { docs.resolver.resolve(pin) }
        assertEquals(listOf(refUri, tagUri), docs.requests)
    }

    @Test fun draftWrongTagMissingAndDuplicateAssetsAreRejected() {
        rejectsRelease(release().put("draft", true))
        rejectsRelease(release().put("draft", "false"))
        rejectsRelease(release().apply { remove("draft") })
        rejectsRelease(release().put("tag_name", "v1.2.1"))
        rejectsRelease(release(JSONArray()))
        rejectsRelease(release(JSONArray().put(asset().put("name", "other.zip"))))
        rejectsRelease(release(JSONArray().put(asset()).put(asset())))
    }

    @Test fun assetMustBeUploadedAndHavePositiveBoundedIntegralSize() {
        rejectsRelease(release(JSONArray().put(asset().put("state", "starter"))))
        for (badSize in listOf(-1, 0, 128L * 1024 * 1024 + 1, 1024.5, "1024", JSONObject.NULL)) {
            rejectsRelease(release(JSONArray().put(asset().put("size", badSize))))
        }
        val docs = Documents(refUri to ref(), releaseUri to release(JSONArray()
            .put(asset().put("size", 128L * 1024 * 1024))))
        assertEquals(URI(packageUrl), docs.resolver.resolve(pin).packageUri)
    }

    @Test fun providedDigestMustMatchButAbsentDigestStillReturnsOriginalArtifactUri() {
        for (digest in listOf("sha256:" + "f".repeat(64), "sha1:$hash", "", 123, "sha256:$hash ")) {
            rejectsRelease(release(JSONArray().put(asset().put("digest", digest))))
        }
        for (candidate in listOf(asset().apply { remove("digest") }, asset().put("digest", JSONObject.NULL),
            asset().put("digest", "sha256:${hash.uppercase()}"))) {
            val docs = Documents(refUri to ref(), releaseUri to release(JSONArray().put(candidate)))
            assertEquals(URI(packageUrl), docs.resolver.resolve(pin).packageUri)
            assertEquals(listOf(refUri, releaseUri), docs.requests)
        }
    }

    @Test fun assetUrlMustExactlyMatchRepositoryTagAndAssetWithoutDecorations() {
        for (url in listOf(
            packageUrl.replace("https:", "http:"),
            packageUrl.replace("github.com/", "github.com.evil.example/"),
            packageUrl.replace("github.com/", "github.com:443/"),
            packageUrl.replace("github.com/", "user@github.com/"),
            packageUrl.replace("SmallThingz", "OtherOwner"),
            packageUrl.replace("plugins/releases", "other/releases"),
            packageUrl.replace("v1.2.0", "v1.2.1"),
            packageUrl.replace("plugin.zip", "replacement.zip"),
            "$packageUrl?download=1", "$packageUrl#fragment",
            packageUrl.replace("plugin.zip", "%70lugin.zip"),
        )) rejectsRelease(release(JSONArray().put(asset().put("browser_download_url", url))))
    }

    @Test fun cyclesStopBeforeRepeatedFetchAndTraversalHasAnEightObjectLimit() {
        val first = "a".repeat(40)
        val second = "b".repeat(40)
        val firstUri = URI("$api/git/tags/$first")
        val secondUri = URI("$api/git/tags/$second")
        val cyclic = Documents(refUri to ref("tag", first),
            firstUri to annotated(first, "tag", second), secondUri to annotated(second, "tag", first))
        assertThrows(IllegalArgumentException::class.java) { cyclic.resolver.resolve(pin) }
        assertEquals(listOf(refUri, firstUri, secondUri), cyclic.requests)

        val shas = (1..9).map { it.toString(16).padStart(40, '0') }
        val bounded = Documents(refUri to ref("tag", shas.first()), releaseUri to release())
        for (index in 0..7) {
            bounded.responses[URI("$api/git/tags/${shas[index]}")] = annotated(shas[index], "tag", shas[index + 1])
        }
        assertThrows(IllegalArgumentException::class.java) { bounded.resolver.resolve(pin) }
        val expected = listOf(refUri) + shas.take(8).map { URI("$api/git/tags/$it") }
        assertEquals(expected, bounded.requests)
        bounded.requests.clear()
        bounded.responses[URI("$api/git/tags/${shas[7]}")] = annotated(shas[7], "commit", commit)
        bounded.resolver.resolve(pin)
        assertEquals(expected + releaseUri, bounded.requests)
    }

    @Test fun mismatchedRefsObjectsAndNoncommitTargetsFailClosed() {
        for (badRef in listOf(ref(tag = "other"), ref("tree"), ref(sha = "abc"),
            ref("tag", "../other"), ref().put("object", JSONObject.NULL))) {
            val docs = Documents(refUri to badRef)
            assertThrows(IllegalArgumentException::class.java) { docs.resolver.resolve(pin) }
            assertEquals(listOf(refUri), docs.requests)
        }
        val sha = "a".repeat(40)
        val uri = URI("$api/git/tags/$sha")
        val docs = Documents(refUri to ref("tag", sha), uri to annotated("b".repeat(40), "commit", commit))
        assertThrows(IllegalArgumentException::class.java) { docs.resolver.resolve(pin) }
        assertEquals(listOf(refUri, uri), docs.requests)
    }

    @Test fun slashTagsUseEncodedReleaseParameterAndUppercaseHashesCompareByValue() {
        val scoped = pin.copy(tag = "plugin/v1.2.0", commit = commit.uppercase(), sha256 = hash.uppercase())
        val scopedRef = URI("$api/git/ref/tags/plugin/v1.2.0")
        val scopedRelease = URI("$api/releases/tags/plugin%2Fv1.2.0")
        val url = "${pin.repository}/releases/download/plugin%2Fv1.2.0/plugin.zip"
        val docs = Documents(scopedRef to ref(tag = scoped.tag),
            scopedRelease to release(JSONArray().put(asset().put("browser_download_url", url))).put("tag_name", scoped.tag))
        val result = docs.resolver.resolve(scoped)
        assertEquals(URI(url), result.packageUri)
        assertTrue(result.manifestUri.path.contains("/$commit/"))
        assertEquals(listOf(scopedRef, scopedRelease), docs.requests)
    }

    @Test fun pinRejectsMalformedCanonicalIdentityTraversalAndOversizedFields() {
        val invalid = mapOf(
            "repository" to listOf("http://github.com/owner/repo", "https://github.com/owner/repo/",
                "https://github.com/owner/repo.git", "https://github.com/owner/repo.GIT", "https://github.com:443/owner/repo",
                "https://user@github.com/owner/repo", "https://github.com/owner/repo?x=1",
                "https://github.com/owner/repo#x", "https://github.com/owner/..",
                "https://github.com/owner/%72epo", "https://github.com.evil.example/owner/repo"),
            "commit" to listOf("main", "a".repeat(39), "g".repeat(40), "a".repeat(41)),
            "sha256" to listOf("", "a".repeat(63), "g".repeat(64), "a".repeat(65)),
            "tag" to listOf("", "../v1", "v1//child", "/v1", "v1/", "v1..2", ".v1", "v1.lock", "v1.",
                "v1?x", "v1#x", "v1%2Fchild", "v1\\child", "v1\n", "a".repeat(201)),
            "asset" to listOf("", ".", "..", "../p.zip", "x/y.zip", "a%2F.zip", "a?x.zip", "a".repeat(256)),
            "manifestPath" to listOf("", "/plugin.json", "../plugin.json", "x/./plugin.json", "x//plugin.json",
                "x/../plugin.json", "x%2Fy.json", "x\\y.json", "a".repeat(256), "a/".repeat(512) + "b"),
        )
        for ((field, values) in invalid) for (value in values) {
            assertThrows("$field=$value", IllegalArgumentException::class.java) {
                GithubReleasePin.parse(json().put(field, value))
            }
        }
        for (field in json().keys()) {
            assertThrows(IllegalArgumentException::class.java) { GithubReleasePin.parse(json().put(field, 1)) }
            assertThrows(IllegalArgumentException::class.java) { GithubReleasePin.parse(json().apply { remove(field) }) }
        }
        assertThrows(IllegalArgumentException::class.java) { pin.copy(commit = "main") }
        assertThrows(IllegalArgumentException::class.java) { pin.copy(manifestPath = "../plugin.json") }
    }
}
