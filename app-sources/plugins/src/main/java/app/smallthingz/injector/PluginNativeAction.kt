package app.smallthingz.injector

import java.io.File
import org.json.JSONObject

/** Declarative app capabilities, never a path to arbitrary Java or shell execution. */
internal data class PluginNativeAction(
    val operation: String,
    val durationInput: String?,
    val screenOffBehaviorInput: String? = null,
) {
    fun screenOffBehavior(values: Map<String, Any>): String =
        screenOffBehaviorInput?.let { values.getValue(it) as String } ?: "turn_off"

    companion object {
        private val durations = setOf("300", "900", "1800", "3600", "18000", "indefinite")

        fun read(directory: File, manifest: PluginManifest, hook: String, event: String): PluginNativeAction {
            val file = File(directory, hook)
            require(file.isFile && file.length() in 1..4096) { "Missing or oversized native action" }
            return parse(file.readText(), manifest, event)
        }

        internal fun parse(raw: String, manifest: PluginManifest, event: String): PluginNativeAction {
            require(raw.length <= 4096)
            require(manifest.runtime == "native" && manifest.backend == "app")
            val json = JSONObject(raw)
            require(json.getString("action") == "keep-screen-on") { "Unsupported native action" }
            val operation = json.getString("operation")
            require(operation == if (event == "disable") "release" else "acquire") { "Native action does not match its hook" }
            val keys = json.keys().asSequence().toSet()
            if (operation == "release") {
                require(keys == setOf("action", "operation")) { "Unexpected release options" }
                return PluginNativeAction(operation, null)
            }
            require(keys == setOf("action", "operation", "durationInput") ||
                keys == setOf("action", "operation", "durationInput", "screenOffBehaviorInput")) {
                "Unexpected screen-awake options"
            }
            val inputId = json.getString("durationInput")
            val input = manifest.ui?.inputs?.singleOrNull { it.id == inputId }
            require(input?.type == PluginInputType.CHOICE && input.options.all { it.value in durations }) {
                "Screen-awake duration must use supported choices"
            }
            manifest.quickSettings?.durationInput?.let { cycleInput ->
                require(cycleInput == inputId) { "Quick Settings cycle must use the screen-awake duration input." }
            }
            val offInput = if (json.has("screenOffBehaviorInput")) json.get("screenOffBehaviorInput") as? String
                ?: throw IllegalArgumentException("Expected a screen-off behavior input ID") else null
            if (offInput != null) {
                val choice = manifest.ui?.inputs?.singleOrNull { it.id == offInput }
                require(choice?.type == PluginInputType.CHOICE &&
                    choice.options.all { it.value in setOf("turn_off", "pause", "restart") }) {
                    "Screen-off behavior must use supported choices"
                }
            }
            return PluginNativeAction(operation, inputId, offInput)
        }
    }
}
