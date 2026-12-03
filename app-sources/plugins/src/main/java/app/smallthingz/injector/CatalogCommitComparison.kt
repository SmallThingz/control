package app.smallthingz.injector

import java.net.URI
import java.util.Locale
import org.json.JSONObject

internal enum class CatalogCommitRelation { AHEAD, BEHIND, UNKNOWN }

/** Canonical order lets a comparison be reused after the selected installation changes. */
internal data class CatalogCommitComparison private constructor(
    val repository: String,
    val base: String,
    val head: String,
) {
    // GitHub includes the file diff only on page one. We only need comparison metadata.
    val uri: URI get() = URI("https://api.github.com/repos/$repository/compare/$base...$head?page=2&per_page=1")

    fun read(cache: CatalogHttpCache, diskOnly: Boolean, onStale: (CatalogHttpBytes) -> Unit): CatalogCommitRelation {
        val response = try {
            if (diskOnly) cache.cached(uri) else cache.get(uri, allowStale = true, cacheBareNotFound = true)
        } catch (error: CatalogHttpException) {
            if (error.status == 404) return CatalogCommitRelation.UNKNOWN
            throw error
        } ?: return CatalogCommitRelation.UNKNOWN
        if (response.stale) onStale(response)
        val payload = JSONObject(response.bytes.toString(Charsets.UTF_8))
        if (payload.optJSONObject("base_commit")?.optString("sha")?.equals(base, true) != true)
            return CatalogCommitRelation.UNKNOWN
        val mergeBase = payload.optJSONObject("merge_base_commit")?.optString("sha") ?: return CatalogCommitRelation.UNKNOWN
        val ahead = payload.optInt("ahead_by", -1)
        val behind = payload.optInt("behind_by", -1)
        return when {
            payload.optString("status") == "ahead" && mergeBase.equals(base, true) && ahead > 0 && behind == 0 ->
                CatalogCommitRelation.AHEAD
            payload.optString("status") == "behind" && mergeBase.equals(head, true) && behind > 0 && ahead == 0 ->
                CatalogCommitRelation.BEHIND
            else -> CatalogCommitRelation.UNKNOWN
        }
    }

    fun relativeTo(installed: GithubReleasePin, relation: CatalogCommitRelation): CatalogCommitRelation =
        if (base.equals(installed.commit, true)) relation else when (relation) {
            CatalogCommitRelation.AHEAD -> CatalogCommitRelation.BEHIND
            CatalogCommitRelation.BEHIND -> CatalogCommitRelation.AHEAD
            CatalogCommitRelation.UNKNOWN -> CatalogCommitRelation.UNKNOWN
        }

    companion object {
        fun of(installed: GithubReleasePin, candidate: GithubReleasePin): CatalogCommitComparison {
            require(installed.repository.equals(candidate.repository, true) && !installed.commit.equals(candidate.commit, true))
            val commits = listOf(installed.commit.lowercase(Locale.ROOT), candidate.commit.lowercase(Locale.ROOT)).sorted()
            val repository = installed.repository.removePrefix("https://github.com/").lowercase(Locale.ROOT)
            return CatalogCommitComparison(repository, commits[0], commits[1])
        }
    }
}
