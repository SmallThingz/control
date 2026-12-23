package app.smallthingz.injector

import org.json.JSONObject
import java.net.URI
import java.util.Locale

/** Immutable catalog identity. Validation also applies to direct construction and copy(). */
data class GithubReleasePin(
    val repository: String,
    val commit: String,
    val tag: String,
    val asset: String,
    val sha256: String,
    val manifestPath: String,
) {
    init {
        val repo = REPOSITORY.matchEntire(repository)
        require(repo != null && safeSegment(repo.groupValues[2]) && !repo.groupValues[2].endsWith(".git", ignoreCase = true)) {
            "Expected a canonical https://github.com/owner/repository URL"
        }
        require(COMMIT.matches(commit)) { "GitHub commit must contain 40 hexadecimal digits" }
        require(HASH.matches(sha256)) { "Package SHA-256 must contain 64 hexadecimal digits" }
        require(tag.length in 1..200 && tag.split('/').all {
            safeSegment(it) && !it.startsWith('.') && !it.endsWith('.') && !it.endsWith(".lock")
        } && !tag.contains("..")) { "Invalid GitHub release tag" }
        require(safeSegment(asset)) { "Invalid GitHub release asset name" }
        require(manifestPath.length in 1..1024 && manifestPath.split('/').all(::safeSegment)) {
            "Invalid repository manifest path"
        }
    }

    internal fun toJson() = JSONObject().put("repository", repository).put("commit", commit)
        .put("tag", tag).put("asset", asset).put("sha256", sha256).put("manifestPath", manifestPath)

    companion object {
        /** All six fields are required JSON strings, using the constructor's field names. */
        fun parse(json: JSONObject) = GithubReleasePin(
            repository = json.pinString("repository"),
            commit = json.pinString("commit"),
            tag = json.pinString("tag"),
            asset = json.pinString("asset"),
            sha256 = json.pinString("sha256"),
            manifestPath = json.pinString("manifestPath"),
        )

        private val REPOSITORY = Regex(
            "https://github\\.com/([A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?)/([A-Za-z0-9_.-]{1,100})",
        )
        private val HASH = Regex("[0-9a-fA-F]{64}")
        private val SEGMENT = Regex("[A-Za-z0-9_.-]{1,255}")
        private fun safeSegment(value: String) = value != "." && value != ".." && SEGMENT.matches(value)
    }
}

data class ResolvedGithubRelease(val manifestUri: URI, val packageUri: URI)

/**
 * Calls document with GitHub API HTTPS URIs, in tag-then-release order, on every resolution.
 * The caller must re-resolve the original pin at installation and verify downloaded bytes
 * against pin.sha256. A missing API digest does not waive that verification.
 */
class GithubReleaseResolver(private val document: (URI) -> String) {
    fun resolve(pin: GithubReleasePin): ResolvedGithubRelease {
        val repositoryPath = pin.repository.removePrefix("https://github.com/")
        val api = "https://api.github.com/repos/$repositoryPath"
        // Tags may have slash-separated components. Releases treat the tag as one URL parameter.
        val encodedTag = pin.tag.replace("/", "%2F")
        val ref = read("$api/git/ref/tags/${pin.tag}")
        require(ref.pinString("ref") == "refs/tags/${pin.tag}") { "GitHub returned a different tag ref" }
        var target = ref.pinObject("object")
        val visited = mutableSetOf<String>()
        while (target.pinString("type") == "tag") {
            val sha = target.commitId()
            require(visited.add(sha)) { "Cyclic annotated GitHub tag" }
            require(visited.size <= 8) { "GitHub tag exceeds eight annotated levels" }
            val annotated = read("$api/git/tags/$sha")
            require(annotated.commitId() == sha) { "GitHub returned a different tag object" }
            target = annotated.pinObject("object")
        }
        require(target.pinString("type") == "commit") { "GitHub tag must resolve to a commit" }
        require(target.commitId().equals(pin.commit, ignoreCase = true)) { "GitHub release tag moved from the pinned commit" }

        val release = read("$api/releases/tags/$encodedTag")
        require(release.pinString("tag_name") == pin.tag) { "GitHub returned a different release tag" }
        require(release.opt("draft") == false) { "GitHub release must be published" }
        val assets = requireNotNull(release.optJSONArray("assets")) { "GitHub release assets are missing" }
        var selected: JSONObject? = null
        for (index in 0 until assets.length()) {
            val candidate = requireNotNull(assets.optJSONObject(index)) { "Invalid GitHub release asset" }
            if (candidate.pinString("name") == pin.asset) {
                require(selected == null) { "Duplicate GitHub release asset name" }
                selected = candidate
            }
        }
        val asset = requireNotNull(selected) { "Pinned GitHub release asset is missing" }
        require(asset.pinString("state") == "uploaded") { "GitHub release asset is not uploaded" }
        val size = asset.opt("size")
        require((size is Int || size is Long) && (size as Number).toLong() in 1..128L * 1024 * 1024) {
            "GitHub release asset size must be from 1 byte through 128 MiB"
        }
        val packageUri = URI("${pin.repository}/releases/download/$encodedTag/${pin.asset}")
        require(asset.pinString("browser_download_url") == packageUri.toASCIIString()) {
            "GitHub release asset URL differs from the pinned repository, tag or name"
        }
        if (asset.has("digest") && !asset.isNull("digest")) {
            val digest = asset.pinString("digest")
            require(digest.startsWith("sha256:") && digest.substring(7).equals(pin.sha256, ignoreCase = true)) {
                "GitHub release asset SHA-256 differs from the pin"
            }
        }
        val manifestUri = URI("https://raw.githubusercontent.com/$repositoryPath/${pin.commit.lowercase(Locale.ROOT)}/${pin.manifestPath}")
        return ResolvedGithubRelease(manifestUri, packageUri)
    }

    private fun read(url: String) = JSONObject(document(URI(url)))
}

private val COMMIT = Regex("[0-9a-fA-F]{40}")

private fun JSONObject.commitId(): String {
    val sha = pinString("sha")
    require(COMMIT.matches(sha)) { "GitHub object SHA must contain 40 hexadecimal digits" }
    return sha.lowercase(Locale.ROOT)
}

private fun JSONObject.pinString(key: String): String =
    requireNotNull(opt(key) as? String) { "$key must be a string" }

private fun JSONObject.pinObject(key: String): JSONObject =
    requireNotNull(optJSONObject(key)) { "$key must be an object" }
