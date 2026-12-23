package app.smallthingz.injector

import org.json.JSONObject

internal data class ControlReplacement(val id: String, val generation: String,
    val release: GithubReleasePin, val manifest: PluginManifest) {
    companion object {
        fun parse(args: JSONObject): ControlReplacement {
            val pin = args.getJSONObject("release")
            require(pin.keys().asSequence().toSet() == setOf("repository", "commit", "tag", "asset", "sha256", "manifestPath"))
            val manifest = PluginManifest.parse(args.getJSONObject("manifest").toString())
            val id = args.getString("plugin_id")
            require(manifest.id == id) { "Reviewed manifest identifies a different plugin." }
            manifest.ui?.validateDefaultSize()
            manifest.validateSettingsContract()
            return ControlReplacement(id, args.getString("installation_id"), GithubReleasePin.parse(pin), manifest)
        }
    }
}

internal class CatalogReplacementNotApplied(message: String) : IllegalStateException(message)

/** Network and process collection stay outside the grant monitor. */
internal class CatalogReplacementControl(private val authorize: (() -> Unit) -> Boolean) {
    var started = false
        private set
    fun <T> authorized(action: () -> T): T {
        var result: Result<T>? = null
        if (!authorize { result = runCatching(action) }) throw PluginInstallCancelled()
        return checkNotNull(result).getOrThrow()
    }

    fun inspect(builder: ProcessBuilder): PluginOutput =
        PluginProcess.collect(authorized { PluginProcess.start(builder) })

    fun <T> committing(action: () -> T): T {
        started = true
        return action()
    }
}

internal fun replaceControlPackage(requestId: String, id: String, control: CatalogReplacementControl,
    unknown: () -> JSONObject, replace: () -> InstalledPlugin): JSONObject {
    fun reply(status: String) = JSONObject().put("request_id", requestId).put("plugin_id", id).put("status", status)
    return try {
        val next = replace()
        reply("succeeded").put("installation_id", next.installationId)
    } catch (_: CatalogReplacementNotApplied) {
        reply("failed")
    } catch (_: PluginInstallCancelled) {
        if (control.started) unknown() else reply("cancelled")
    } catch (_: Exception) {
        if (control.started) unknown() else reply("failed")
    }
}

/** Includes raw reviewed fields, independent of object-key order; never equates different packages. */
internal fun replacementFingerprint(args: JSONObject): String {
    fun canonical(value: Any): String = when (value) {
        is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") {
            JSONObject.quote(it) + ":" + canonical(value.get(it))
        }
        is org.json.JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.get(it)) }
        is String -> JSONObject.quote(value)
        else -> value.toString()
    }
    return canonical(JSONObject(args.toString()).apply { remove("request_id") })
}

internal fun requireControlReplacementSource(current: InstalledPlugin, request: ControlReplacement,
    relation: (CatalogCommitComparison) -> CatalogCommitRelation) {
    check(current.installationId == request.generation && current.manifest.id == request.id) { "Installation changed since review." }
    checkReplacementPublisher(current, request.release)
    current.sourcePin?.let { previous ->
        require(!previous.sameCatalogArtifact(request.release)) { "The reviewed package is already installed." }
        if (!previous.commit.equals(request.release.commit, true)) {
            val comparison = CatalogCommitComparison.of(previous, request.release)
            require(comparison.relativeTo(previous, relation(comparison)) == CatalogCommitRelation.AHEAD) {
                "The reviewed source is not a verified descendant of the installed source."
            }
        }
    }
}
