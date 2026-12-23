package app.smallthingz.injector

import org.json.JSONArray
import org.json.JSONObject

/** Declarative controls only; current values and authorized edit dispatch remain host-owned. */
internal fun PluginInputs.publicSchema() = JSONObject()
    .put("layout", layout)
    .put("groups", JSONArray(groups.map { group ->
        JSONObject().put("id", group.id).put("label", group.label).apply {
            if (group.cpuMembers.isNotEmpty()) put("cpuMembers", JSONArray(group.cpuMembers.sorted()))
        }
    }))
    .put("inputs", JSONArray(inputs.map { input ->
        JSONObject().put("id", input.id).put("label", input.label).put("type", input.type.name.lowercase())
            .put("default", input.default).put("group", input.group).put("min", input.min)
            .put("max", input.max).put("step", input.step).also { field ->
                input.applicationFilter?.let { field.put("applicationFilter", it) }
                if (input.choiceLayout != "auto") field.put("choiceLayout", input.choiceLayout)
                if (input.options.isNotEmpty()) field.put("options", JSONArray(input.options.map {
                    JSONObject().put("value", it.value).put("label", it.label)
                }))
            }
    }))
    .apply {
        monitor?.let { put("monitor", it) }
        if (cpuPolicies) put("cpuPolicies", true)
        if (ranges.isNotEmpty()) put("ranges", JSONArray(ranges.map { range ->
            JSONObject().put("id", range.id).put("label", range.label)
                .put("lower", range.lower).put("upper", range.upper)
                .put("unit", range.unit).put("minGap", range.minGap)
        }))
    }

/** Uses one existing observation; a tool read never starts a probe or changes saved inputs. */
internal fun InstalledPlugin.publicInputs(): JSONObject = publicInputs("all")

internal fun InstalledPlugin.publicInputs(projection: String): JSONObject {
    require(projection in setOf("all", "schema", "values"))
    val declared = manifest.ui
    val dynamic = declared?.cpuPolicies == true
    return JSONObject().put("plugin_id", manifest.id).apply {
        if (projection != "values") {
            val observed = if (dynamic) CpuPolicyProjection.observedSchema(this@publicInputs) else declared
            put("schema", (observed ?: declared)?.publicSchema() ?: JSONObject.NULL)
            if (dynamic) put("schema_status", if (observed == null) "unavailable" else "ready")
        }
        if (projection != "schema") put("values", PluginInputs.load(this@publicInputs))
    }
}
