package app.smallthingz.injector

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal enum class EnabledCatalogReplacement { PRESENTATION, PACKAGE_CHANGES, LIVE }

internal fun enabledCatalogReplacement(before: PluginManifest, after: PluginManifest): EnabledCatalogReplacement = when {
    before.triggers.packageChanges != after.triggers.packageChanges -> EnabledCatalogReplacement.PACKAGE_CHANGES
    after.liveUpdate != null -> EnabledCatalogReplacement.LIVE
    else -> EnabledCatalogReplacement.PRESENTATION
}

/** Call under the installation claim, with immutable Store objects and the original state directory. */
internal fun requirePresentationOnlyUpdate(current: InstalledPlugin, staged: InstalledPlugin, packageChangesOnly: Boolean = false) {
    require(current.enabled && current.stateDirectory == staged.stateDirectory) { "Enabled installation changed" }
    val values = requirePresentationOnlyManifest(current, staged.manifest, File(staged.directory, "plugin.json").readText(),
        packageChangesOnly)
    require(values == PluginInputs.loadValues(staged)) { "Effective plugin inputs changed" }
    require(payload(current.directory) == payload(staged.directory)) { "Plugin payload changed" }
}

/** An early check on the reviewed manifest. Publication also has to verify the staged payload. */
internal fun requirePresentationOnlyManifest(current: InstalledPlugin, after: PluginManifest, raw: String,
                                             packageChangesOnly: Boolean = false): Map<String, Any> {
    val before = current.manifest
    require(before.runtime == "shell" && after.runtime == "shell" && before.session == null && after.session == null) {
        "Only sessionless shell plugins support an enabled presentation update"
    }
    val currentRaw = JSONObject(File(current.directory, "plugin.json").readText())
    val currentHooks = currentRaw.getJSONObject("hooks")
    require(currentHooks.keys().asSequence().none { currentHooks.get(it) == "plugin.json" }) {
        "An execution hook references the manifest"
    }
    val proposedRaw = JSONObject(raw)
    val packageChangesDiffer = before.triggers.packageChanges != after.triggers.packageChanges
    require(packageChangesOnly == packageChangesDiffer) { "Package-change metadata requires its own replacement review" }
    if (packageChangesOnly) {
        require(before.triggers.copy(packageChanges = after.triggers.packageChanges) == after.triggers) {
            "Other trigger settings changed"
        }
        currentRaw.getJSONObject("triggers").remove("packageChanges")
        proposedRaw.getJSONObject("triggers").remove("packageChanges")
        require(jsonValue(currentRaw) == jsonValue(proposedRaw)) { "Manifest changes exceed the package-change trigger" }
        return PluginInputs.loadValues(current)
    }
    val oldSchema = before.ui?.inputs.orEmpty().associateBy { it.id }
    val newSchema = after.ui?.inputs.orEmpty().associateBy { it.id }
    require(oldSchema.keys == newSchema.keys) { "Input IDs changed" }
    val converted = oldSchema.keys.filter { id ->
        oldSchema.getValue(id).type == PluginInputType.TEXT && newSchema.getValue(id).type == PluginInputType.ACTIVITIES
    }.toSet()
    val toggle = after.quickSettings != null && before.quickSettings != after.quickSettings
    if (toggle) {
        require(before.hooks == after.hooks && before.hooks.enable != null && before.hooks.disable != null &&
            before.triggers == PluginTriggers(false, null, false)) { "Tile requires existing manual toggle hooks" }
    }
    require(manifestContract(currentRaw, emptySet(), toggle) == manifestContract(proposedRaw, converted, toggle)) {
        "Manifest changes exceed presentation fields"
    }
    val values = PluginInputs.loadValues(current)
    newSchema.forEach { (id, input) -> input.validate(values.getValue(id)) }
    after.ui?.validateRanges(values)
    return values
}

// Keep unrecognized manifest fields in the comparison, including nested fields ignored by today's parser.
private fun manifestContract(json: JSONObject, converted: Set<String>, toggle: Boolean): Any {
    if (toggle && json.has("quickSettings")) {
        val tile = json.getJSONObject("quickSettings")
        require(tile.keys().asSequence().toSet() == setOf("icon", "behavior") && tile.getString("behavior") == "toggle")
        PluginIconSpec.parse(tile.get("icon"))
        json.remove("quickSettings")
    }
    json.remove("name")
    json.remove("description")
    json.optJSONObject("ui")?.apply {
        remove("layout")
        optJSONObject("presentation")?.let { presentation ->
            listOf("icon", "headline", "description", "sliderUnits").forEach(presentation::remove)
            if (presentation.length() == 0) remove("presentation")
        }
        for (key in listOf("groups", "ranges", "inputs")) {
            val rows = optJSONArray(key) ?: continue
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                row.remove("label")
                if (key == "inputs") {
                    row.remove("choiceLayout")
                    if (row.getString("id") in converted) row.put("type", "text")
                    row.optJSONArray("options")?.let { options ->
                        for (j in 0 until options.length()) options.getJSONObject(j).remove("label")
                    }
                }
            }
        }
    }
    return jsonValue(json)
}

private fun jsonValue(value: Any): Any = when (value) {
    is JSONObject -> value.keys().asSequence().associateWith { jsonValue(value.get(it)) }
    is JSONArray -> List(value.length()) { jsonValue(value.get(it)) }
    else -> value
}

private fun payload(directory: File): Map<String, String> {
    val root = directory.toPath()
    val entries = mutableMapOf<String, String>()
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(8192)
    Files.walk(root).use { paths ->
        paths.forEach { path ->
            val name = root.relativize(path).toString()
            if (Files.isDirectory(path, NOFOLLOW_LINKS)) entries[name] = "directory"
            else {
                require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Unexpected plugin payload entry" }
                if (name != "plugin.json") {
                    Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            digest.update(buffer, 0, count)
                        }
                    }
                    entries[name] = java.util.Base64.getEncoder().encodeToString(digest.digest())
                }
            }
        }
    }
    return entries
}
