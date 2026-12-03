package app.smallthingz.injector

import org.json.JSONObject

data class PluginHooks(val enable: String?, val disable: String?, val run: String?, val configure: String? = null,
    val inspect: String? = null)
data class PluginLiveUpdate(val fromSha256: String, val inspect: String)
data class PluginSessionSpec(val protocol: String, val hook: String)
data class PluginSettingsSpec(val fallback: String)
data class PluginTriggers(val boot: Boolean, val intervalMinutes: Int?, val waitForRoot: Boolean,
    val packageChanges: Boolean = false)
data class PluginManifest(
    val id: String, val name: String, val version: String, val description: String,
    val backend: String, val runtime: String, val hooks: PluginHooks, val triggers: PluginTriggers,
    val ui: PluginInputs? = null,
    val presentation: PluginPresentationSpec? = null,
    val author: String? = null,
    val homepage: String? = null,
    val session: PluginSessionSpec? = null,
    val quickSettings: PluginTileSpec? = null,
    val liveUpdate: PluginLiveUpdate? = null,
    val settings: PluginSettingsSpec? = null,
) {
    internal val inspectsSessionlessSettings get() = session == null && hooks.inspect != null

    /** New packages must explain how edits reach an enabled worker; legacy descriptors remain readable. */
    internal fun validateSettingsContract(enabling: Boolean = false) {
        if (runtime != "native" && (enabling || hooks.enable != null) && (ui?.inputs?.isNotEmpty() == true || ui?.cpuPolicies == true)) {
            require(hooks.configure != null || settings?.fallback == "restart-session") {
                "Editable enabled plugins require a live settings handler or an explicit session restart fallback."
            }
        }
    }

    companion object {
        internal fun validId(id: String) = id.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,95}"))

        internal fun path(value: String): String {
            require(value.length in 1..512 && '\\' !in value && ':' !in value && value.none { it.isISOControl() })
            require(value.split('/').all { it.isNotEmpty() && it != "." && it != ".." })
            return value
        }

        fun parse(raw: String): PluginManifest {
            require(raw.length <= 65536)
            val json = JSONObject(raw)
            fun field(key: String) = (json.get(key) as? String)?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("Expected text for $key")
            fun optionalText(key: String, limit: Int): String? {
                if (json.isNull(key)) return null
                return (json.get(key) as? String)?.takeIf {
                    it.isNotBlank() && it.length <= limit && it.none(Char::isISOControl)
                } ?: throw IllegalArgumentException("Invalid $key")
            }
            val author = optionalText("author", 120)
            val homepage = optionalText("homepage", 2048)?.also {
                val uri = java.net.URI(it)
                require(uri.scheme == "https" && !uri.host.isNullOrEmpty() && uri.userInfo == null) {
                    "homepage must be an HTTPS URL"
                }
            }
            val h = json.getJSONObject("hooks")
            fun hook(key: String) = if (h.isNull(key)) null else path(h.get(key) as String)
            val hooks = PluginHooks(hook("enable"), hook("disable"), hook("run"), hook("configure"), hook("inspect"))
            require(hooks.enable != null || hooks.run != null) { "A run or enable hook is required" }
            val t = if (json.has("triggers")) json.getJSONObject("triggers") else JSONObject()
            fun flag(key: String) = if (t.has(key)) t.get(key) as Boolean else false
            val interval = if (t.isNull("intervalMinutes")) null else (t.get("intervalMinutes") as? Int)
                ?.takeIf { it >= 15 } ?: throw IllegalArgumentException("Expected an interval of at least 15 minutes")
            val uiJson = if (json.isNull("ui")) null else json.optJSONObject("ui")
                ?: throw IllegalArgumentException("ui must be an object")
            val ui = uiJson?.let { PluginInputs.parse(it) }
            val presentation = if (uiJson != null && ui != null && uiJson.has("presentation")) {
                parsePresentation(uiJson.optJSONObject("presentation")
                    ?: throw IllegalArgumentException("ui.presentation must be an object"), ui)
            } else null
            val backend = field("backend").also { require(it in setOf("app", "root", "shizuku")) }
            val runtime = field("runtime").also { require(it in setOf("shell", "binary", "native")) }
            require(ui?.cpuPolicies != true || backend == "root" && runtime == "binary") {
                "Dynamic CPU policies require the root binary backend"
            }
            val session = if (json.isNull("session")) null else {
                val descriptor = json.optJSONObject("session")
                    ?: throw IllegalArgumentException("session must be an object")
                require(descriptor.keys().asSequence().toSet() == setOf("protocol", "hook")) { "Unsupported session fields" }
                require(descriptor.opt("protocol") == "stdin-lease-v1") { "Unsupported session protocol" }
                val sessionHook = descriptor.opt("hook") as? String
                    ?: throw IllegalArgumentException("session.hook must be a relative path")
                require(backend == "root" && runtime in setOf("shell", "binary") && hooks.disable != null) {
                    "Foreground sessions require root and a restore hook"
                }
                require(!flag("boot") && interval == null && !flag("waitForRoot")) {
                    "Foreground sessions require an explicit app action without automatic triggers"
                }
                require(hooks.configure == null || hooks.configure == sessionHook) {
                    "Session settings must use the running session hook"
                }
                PluginSessionSpec("stdin-lease-v1", path(sessionHook))
            }
            val settings = if (!json.has("settings")) null else json.getJSONObject("settings").let { spec ->
                require(spec.keys().asSequence().toSet() == setOf("fallback") &&
                    spec.opt("fallback") == "restart-session") { "Unsupported settings fallback" }
                require(session != null && hooks.enable != null && hooks.disable != null) {
                    "Settings restart requires a supervised session with start and restore hooks"
                }
                PluginSettingsSpec("restart-session")
            }
            require(hooks.inspect == null || hooks.inspect == session?.hook ||
                session == null && backend == "root" && runtime == "binary" && hooks.disable != null && hooks.inspect == hooks.configure) {
                "Inspection requires the session hook or the same sessionless root binary as Configure"
            }
            if (runtime == "native") {
                require(backend == "app" && !flag("boot") && interval == null && !flag("waitForRoot")) {
                    "Native screen-awake actions require an app session without automatic triggers"
                }
                require(hooks.disable != null) { "Native actions require a release hook" }
            }
            val name = field("name")
            require(!flag("packageChanges") || session == null && runtime != "native" &&
                hooks.run != null && interval != null) {
                "Package changes require a sessionless run hook and an interval fallback"
            }
            val quickSettings = if (json.has("quickSettings")) {
                require(name.length <= 120 && name.none(Char::isISOControl)) { "Invalid Quick Settings label" }
                require(hooks.enable != null && hooks.disable != null && !flag("waitForRoot")) {
                    "Quick Settings requires enable and disable hooks without deferred root execution"
                }
                PluginTileSpec.parse(json.getJSONObject("quickSettings"), runtime, hooks, ui)
            } else null
            val liveUpdate = if (!json.has("liveUpdate")) null else json.getJSONObject("liveUpdate").let { update ->
                require(update.keys().asSequence().toSet() == setOf("fromSha256", "inspect"))
                val sha = update.get("fromSha256") as String
                require(sha.matches(Regex("[0-9a-f]{64}")))
                require(session == null && runtime == "shell" && backend == "root" && hooks.configure != null)
                PluginLiveUpdate(sha, path(update.get("inspect") as String))
            }
            return PluginManifest(field("id").also { require(validId(it)) }, name, field("version"), field("description"),
                backend, runtime, hooks,
                PluginTriggers(flag("boot"), interval, flag("waitForRoot"), flag("packageChanges")), ui, presentation, author, homepage, session, quickSettings, liveUpdate, settings)
        }
    }
}

typealias PluginPresentationIcon = PluginIconSpec.Builtin

data class PluginPresentationSpec(
    val icon: PluginPresentationIcon,
    val description: String?,
    /** Suffixes are appended verbatim, including a deliberate leading space. */
    val sliderUnits: Map<String, String>,
    val headline: PluginHeadline?
)

@ConsistentCopyVisibility
data class PluginHeadline private constructor(private val template: String, val inputIds: Set<String>) {
    fun render(values: Map<String, String>): String? {
        if (!values.keys.containsAll(inputIds)) return null
        return reference.replace(template) { values.getValue(it.groupValues[1]) }
    }

    companion object {
        private val reference = Regex("\\{([A-Za-z][A-Za-z0-9_]{0,63})\\}")

        internal fun parse(template: String, inputs: PluginInputs): PluginHeadline {
            require(reference.replace(template, "").none { it == '{' || it == '}' }) { "Invalid braces in headline" }
            val ids = reference.findAll(template).map { it.groupValues[1] }.toList()
            require(ids.size <= 8) { "headline allows at most 8 references" }
            for (id in ids.distinct()) {
                val input = inputs.inputs.find { it.id == id && it.type in headlineTypes }
                    ?: throw IllegalArgumentException("Invalid headline input: $id")
                for (option in input.options) {
                    presentationText(option.label, "headline choice $id option label", 64)
                }
            }
            return PluginHeadline(template, ids.toSet())
        }

        private val headlineTypes = setOf(PluginInputType.SLIDER, PluginInputType.NUMBER, PluginInputType.CHOICE, PluginInputType.TOGGLE)
    }
}

private fun presentationText(value: Any?, field: String, limit: Int): String {
    require(value is String && value.isNotBlank() && value.length <= limit &&
        value.none { it.isISOControl() || it == '\u2028' || it == '\u2029' }) {
        "$field must be nonblank single-line text of at most $limit characters"
    }
    return value
}

private fun parsePresentation(json: JSONObject, inputs: PluginInputs): PluginPresentationSpec {
    val name = if (json.has("icon")) json.opt("icon") else "plugin"
    val icon = requireNotNull(PluginPresentationIcon.entries.firstOrNull { it.name.lowercase() == name }) {
        "Invalid presentation icon"
    }
    fun text(key: String, limit: Int) = if (json.has(key)) presentationText(json.opt(key), key, limit) else null
    val headline = text("headline", 120)?.let { PluginHeadline.parse(it, inputs) }
    val units = mutableMapOf<String, String>()
    if (json.has("sliderUnits")) {
        val obj = json.optJSONObject("sliderUnits") ?: throw IllegalArgumentException("sliderUnits must be an object")
        require(obj.length() <= 16) { "sliderUnits allows at most 16 entries" }
        for (id in obj.keys()) {
            require(inputs.inputs.any { it.id == id && it.type == PluginInputType.SLIDER }) { "Invalid sliderUnits input: $id" }
            units[id] = presentationText(obj.opt(id), "sliderUnits.$id", 16)
        }
    }
    return PluginPresentationSpec(icon, text("description", 240), units, headline)
}
