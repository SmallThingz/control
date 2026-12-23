package app.smallthingz.injector

import org.json.JSONObject
import java.util.UUID

data class LocalPackageProvenance(
    val sha256: String,
    val sourceCommit: String,
    val predecessorGeneration: String,
    val predecessorSha256: String,
    val requestKey: String,
    val bootId: String,
    val journalSha256: String,
) {
    init {
        require(HASH.matches(sha256) && HASH.matches(predecessorSha256) && HASH.matches(journalSha256))
        require(COMMIT.matches(sourceCommit))
        require(UUID.fromString(predecessorGeneration).toString() == predecessorGeneration)
        require(UUID.fromString(bootId).toString() == bootId)
        require(requestKey.length in 1..256 && requestKey.none { it.isISOControl() })
    }

    internal fun toJson() = JSONObject()
        .put("sha256", sha256).put("sourceCommit", sourceCommit)
        .put("predecessorGeneration", predecessorGeneration).put("predecessorSha256", predecessorSha256)
        .put("requestKey", requestKey).put("bootId", bootId).put("journalSha256", journalSha256)

    internal companion object {
        private val HASH = Regex("[0-9a-f]{64}")
        private val COMMIT = Regex("[0-9a-f]{40}")

        fun parse(json: JSONObject): LocalPackageProvenance {
            require(json.keys().asSequence().toSet() == setOf("sha256", "sourceCommit", "predecessorGeneration",
                "predecessorSha256", "requestKey", "bootId", "journalSha256"))
            fun string(key: String) = json.get(key) as String
            return LocalPackageProvenance(string("sha256"), string("sourceCommit"), string("predecessorGeneration"),
                string("predecessorSha256"), string("requestKey"), string("bootId"), string("journalSha256"))
        }
    }
}
