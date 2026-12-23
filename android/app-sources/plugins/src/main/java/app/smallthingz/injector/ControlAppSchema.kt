package app.smallthingz.injector

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

internal data class ControlField(val type: String, val required: Boolean = true,
    val choices: List<String>? = null, val minimum: Long? = null, val maximum: Long? = null,
    val maxLength: Int = 4096)
internal val controlPage = mapOf("offset" to ControlField("integer",false,minimum=0,maximum=Int.MAX_VALUE.toLong()),
    "limit" to ControlField("integer",false,minimum=1,maximum=20))
private val pluginField = "plugin_id" to ControlField("string",maxLength=96)
private val idField = "incident_id" to ControlField("integer",minimum=1,maximum=Long.MAX_VALUE)
private val textPage = mapOf("offset" to ControlField("integer",false,minimum=0,maximum=Int.MAX_VALUE.toLong()))
internal fun controlFields(tool: PluginTool): Map<String, ControlField> = when(tool) {
    PluginTool.SETTINGS -> emptyMap()
    PluginTool.SET_THEME -> mapOf("mode" to ControlField("string",choices=listOf("system","light","dark")))
    PluginTool.APPLICATION_DETAILS -> mapOf(pluginField,
        "package_name" to ControlField("string",maxLength=255))
    PluginTool.LAUNCHER_TARGETS -> controlPage + ("query" to ControlField("string",false,maxLength=255))
    PluginTool.INCIDENT_OCCURRENCES -> controlPage + ("group_id" to ControlField("integer",minimum=1,maximum=Long.MAX_VALUE))
    PluginTool.APPLICATIONS -> controlPage + mapOf(pluginField,
        "section" to ControlField("string",false,choices=listOf("installed","system")),
        "query" to ControlField("string",false,maxLength=255),
        "refresh" to ControlField("boolean",false),
        "settings_revision" to ControlField("integer",false,minimum=0,maximum=Long.MAX_VALUE),
        "inventory_revision" to ControlField("string",false,maxLength=64))
    PluginTool.PERMISSIONS -> emptyMap()
    PluginTool.CATALOGS, PluginTool.AUTOMATIONS, PluginTool.INTEGRATIONS, PluginTool.LIST -> controlPage
    PluginTool.REQUEST_PERMISSION -> mapOf("permission" to ControlField("string",choices=Capability.entries.map { it.name.lowercase() }))
    PluginTool.ADD_CATALOG, PluginTool.REMOVE_CATALOG -> mapOf("url" to ControlField("string"))
    PluginTool.CATALOG_ENTRIES -> controlPage + ("url" to ControlField("string"))
    PluginTool.CATALOG_MANIFEST -> textPage + mapOf("url" to ControlField("string"),"entry_key" to ControlField("string"))
    PluginTool.INSTALL_CATALOG -> mapOf("url" to ControlField("string"),"entry_key" to ControlField("string"),
        "sha256" to ControlField("string",maxLength=64))
    PluginTool.INCIDENTS -> controlPage + mapOf("plugin_id" to ControlField("string",false,maxLength=96),
        "grouped" to ControlField("boolean",false))
    PluginTool.INCIDENT -> textPage + idField
    PluginTool.EDIT_INCIDENTS -> mapOf("incident_ids" to ControlField("ids"),
        "action" to ControlField("string",choices=listOf("acknowledge","unacknowledge","delete")))
    PluginTool.HISTORY -> controlPage + pluginField
    PluginTool.LOG -> textPage + mapOf(pluginField,"receipt_key" to ControlField("string",maxLength=256))
    PluginTool.FILES -> controlPage + pluginField
    PluginTool.FILE -> textPage + mapOf(pluginField,"path" to ControlField("string",maxLength=1024),
        "installation_id" to ControlField("string",maxLength=36))
    PluginTool.CRASHES -> controlPage + ("include_expected" to ControlField("boolean",false))
    PluginTool.CRASH_TRACE -> textPage + mapOf("pid" to ControlField("integer",minimum=1,maximum=Int.MAX_VALUE.toLong()),
        "timestamp" to ControlField("integer",minimum=0,maximum=Long.MAX_VALUE))
    PluginTool.REVOKE_INTEGRATION -> mapOf("client_id" to ControlField("string",maxLength=512))
    PluginTool.ADD_AUTOMATION -> mapOf("action" to ControlField("string",choices=listOf("launch_app","screen_timeout","haptics")),
        "value" to ControlField("string",maxLength=255),"interval_minutes" to ControlField("integer",minimum=15,maximum=10080))
    PluginTool.CHANGE_AUTOMATION -> mapOf("automation_id" to ControlField("integer",minimum=1,maximum=65535),
        "action" to ControlField("string",choices=listOf("enable","disable","remove","run","restore")))
    PluginTool.RESET_INPUTS -> mapOf(pluginField,"installation_id" to ControlField("string",maxLength=36))
    PluginTool.RESTORE_CHANGES -> mapOf(pluginField,"installation_id" to ControlField("string",maxLength=36),
        "receipt_revision" to ControlField("integer",minimum=1,maximum=Long.MAX_VALUE))
    PluginTool.ADD_TILE -> mapOf(pluginField,"installation_id" to ControlField("string",maxLength=36))
    else -> error("Not an app tool")
}
internal fun controlToolAccepts(tool: PluginTool, args: JSONObject): Boolean {
    val fields = controlFields(tool) + if(tool.mutates) mapOf("request_id" to ControlField("string",maxLength=128)) else emptyMap()
    if(args.keys().asSequence().any { it !in fields } || fields.any { it.value.required && !args.has(it.key) }) return false
    return fields.all { (name,field) ->
        if(!args.has(name)) true else when(field.type) {
            "string" -> (args.opt(name) as? String)?.let {
                (name == "query" || it.isNotBlank()) && it.length <= field.maxLength && Charsets.UTF_8.newEncoder().canEncode(it) &&
                    (field.choices == null || it in field.choices) &&
                    (name != "request_id" || it.matches(Regex("[A-Za-z0-9._-]{1,128}"))) &&
                    (name != "plugin_id" || PluginManifest.validId(it)) &&
                    (name != "package_name" || ApplicationSelection.validPackage(it)) &&
                    (name != "sha256" || it.matches(Regex("[0-9a-f]{64}"))) &&
                    (name != "inventory_revision" || it.matches(Regex("[0-9a-f]{64}"))) &&
                    (name != "installation_id" || it.matches(Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")))
            } == true
            "boolean" -> args.opt(name) is Boolean
            "integer" -> controlInteger(args.opt(name))?.let { it >= (field.minimum ?: Long.MIN_VALUE) && it <= (field.maximum ?: Long.MAX_VALUE) } == true
            "ids" -> (args.opt(name) as? JSONArray)?.let { a ->
                a.length() in 1..100 && (0 until a.length()).all { controlInteger(a.opt(it))?.let { id -> id > 0 } == true }
            } == true
            else -> false
        }
    }
}
internal fun controlInteger(value: Any?): Long? = try {
    when(value) { is BigDecimal -> value.longValueExact(); is Int -> value.toLong(); is Long -> value; else -> null }
} catch (_: ArithmeticException) { null }

internal fun controlToolSchema(tool: PluginTool): JSONObject {
    val fields = controlFields(tool) + if(tool.mutates) mapOf("request_id" to ControlField("string",maxLength=128)) else emptyMap()
    val properties = JSONObject()
    fields.forEach { (name,f) -> properties.put(name,JSONObject().put("type",if(f.type=="ids") "array" else f.type).apply {
        if(f.type=="ids") { put("minItems",1);put("maxItems",100);put("items",JSONObject().put("type","integer").put("minimum",1)) }
        if(f.type=="string") { put("minLength",if(name=="query") 0 else 1);put("maxLength",f.maxLength) }
        f.choices?.let { put("enum",JSONArray(it)) }
        f.minimum?.let { put("minimum",it) }; f.maximum?.let { put("maximum",it) }
        if(name=="request_id") put("pattern","^[A-Za-z0-9._-]{1,128}$")
        controlFieldDescription(tool, name)?.let { put("description", it) }
        when(name) {
            "offset" -> put("default", 0)
            "limit" -> put("default", 20)
            "section" -> put("default", "installed")
            "grouped" -> put("default", true)
            "refresh", "include_expected" -> put("default", false)
        }
    }) }
    return JSONObject().put("name",tool.wireName).put("description",tool.description)
        .put("inputSchema",JSONObject().put("type","object").put("additionalProperties",false)
            .put("properties",properties).put("required",JSONArray(fields.filterValues { it.required }.keys.toList())))
        .put("annotations",JSONObject().put("readOnlyHint",!tool.mutates).put("idempotentHint",true)
            .put("destructiveHint",tool.mutates).put("openWorldHint",tool in setOf(PluginTool.CATALOG_ENTRIES,
                PluginTool.CATALOG_MANIFEST,PluginTool.ADD_CATALOG,PluginTool.INSTALL_CATALOG,PluginTool.REQUEST_PERMISSION,PluginTool.CHANGE_AUTOMATION)))
}

private fun controlFieldDescription(tool: PluginTool, name: String): String? = when(name) {
    "request_id" -> "Caller-local idempotency key. Reuse only with the same tool and arguments; get_plugin_receipt resolves a lost response."
    "limit" -> "Maximum rows, default 20. Byte budgeting may return fewer; always follow next_offset until null."
    "offset" -> when(tool) {
        PluginTool.FILE, PluginTool.CRASH_TRACE -> "Byte offset returned as next_offset by the previous reply."
        PluginTool.INCIDENT, PluginTool.LOG, PluginTool.CATALOG_MANIFEST -> "UTF-16 character offset returned as next_offset by the previous reply."
        else -> "Row offset returned as next_offset by the previous reply; default 0."
    }
    "plugin_id" -> "Exact installed plugin ID (history and incidents also support removed plugins)."
    "installation_id" -> "Exact installed generation UUID from get_plugin_status; stale generations are rejected."
    "package_name" -> "Exact Android package from list_plugin_applications."
    "group_id" -> "Group ID from list_plugin_incidents; returned occurrence IDs can be reviewed before an exact-ID edit."
    "query" -> "Case-insensitive label or package search; omit or pass empty text for all matches."
    "refresh" -> "Explicitly refresh the cached inventory. Omit while paging or polling loading to avoid restarting scans."
    "inventory_revision" -> "Revision from the first page. Changed inventory or search/section returns conflict; restart at offset 0. Selection has a separate settings_revision."
    "settings_revision" -> "Optional saved selection revision from the first page. A change or pending write returns conflict."
    "value" -> if(tool == PluginTool.ADD_AUTOMATION) "String value: launch_app package name, screen_timeout seconds 15–600, or haptics true/false." else null
    else -> null
}

/** Canonical typed arguments, not object insertion order, identify a replay. */
internal fun controlFingerprint(value: Any?): String = when(value) {
    is JSONObject -> value.keys().asSequence().filter { it != "request_id" }.sorted()
        .joinToString(",","{","}") { JSONObject.quote(it)+":"+controlFingerprint(value.get(it)) }
    is JSONArray -> (0 until value.length()).joinToString(",","[","]") { controlFingerprint(value.get(it)) }
    is String -> JSONObject.quote(value)
    is BigDecimal -> value.stripTrailingZeros().toPlainString()
    null, JSONObject.NULL -> "null"
    else -> value.toString()
}
