package app.smallthingz.injector

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.math.BigDecimal

private const val MAX_RPC_BYTES = 64 * 1024
private const val MAX_JSON_DEPTH = 32
private const val PROTOCOL_VERSION = "2026-07-28"
private const val MCP = "io.modelcontextprotocol/"
internal enum class PluginTool(val wireName: String, val description: String, val mutates: Boolean) {
    SETTINGS("get_settings", "Read injector's selected, saved and effective theme and supported theme modes.", false),
    SET_THEME("set_theme", "Select system, light or dark using the same persistent theme controller as Settings. Requires a request_id; use get_plugin_receipt to resolve a pending result.", true),
    APPLICATION_DETAILS("get_plugin_application_details", "Read a grid application's saved selection, unavailable reason and raw-sensor declarations without opening a screen. Loading and unavailable declarations are reported explicitly.", false),
    LAUNCHER_TARGETS("list_launcher_targets", "List installed launcher choices, with package names for workflows and exact components for activity inputs. Follow next_offset until null.", false),
    INCIDENT_OCCURRENCES("list_incident_occurrences", "Read exact occurrence IDs for a group from list_plugin_incidents. Use those reviewed IDs with edit_plugin_incidents; no incident or recovery state is changed.", false),
    APPLICATIONS("list_plugin_applications", "Read the same cached application choices as a plugin's grid, separated into installed and system apps. Loading continues without blocking this call.", false),
    PERMISSIONS("get_permissions", "Read Android and privileged-access states; no permission prompts.", false),
    REQUEST_PERMISSION("request_permission", "Request one permission through injector's normal permission UI. User or Android consent is still required; read get_permissions for the actual grant.", true),
    CATALOGS("list_catalogs", "List pinned catalog sources, including the built-in catalog.", false),
    ADD_CATALOG("add_catalog", "Validate and pin an HTTPS catalog source.", true),
    REMOVE_CATALOG("remove_catalog", "Remove a custom catalog source. Installed plugins remain installed.", true),
    CATALOG_ENTRIES("list_catalog_plugins", "Read a catalog's cached/revalidated listing in pages.", false),
    CATALOG_MANIFEST("get_catalog_plugin", "Read the verified manifest as text chunks and the release pin for an exact catalog entry.", false),
    INSTALL_CATALOG("install_catalog_plugin", "Install the exact reviewed catalog entry, disabled. Require its reviewed ZIP SHA-256.", true),
    INCIDENTS("list_plugin_incidents", "List grouped failures with occurrence counts, or individual occurrences using grouped=false. Pages contain up to 20 rows.", false),
    INCIDENT("get_plugin_incident", "Read an incident's original evidence in bounded text chunks.", false),
    EDIT_INCIDENTS("edit_plugin_incidents", "Acknowledge, unacknowledge, or delete exact incident IDs. Never changes plugin receipts or recovery state.", true),
    HISTORY("list_plugin_history", "Read a plugin's execution receipts in pages, including removed plugins.", false),
    LOG("get_plugin_log", "Read one plugin receipt's original log in bounded chunks.", false),
    FILES("list_plugin_files", "List installed package files in pages.", false),
    FILE("read_plugin_file", "Read a file from an exact installed plugin generation as bounded base64 chunks.", false),
    CRASHES("list_app_exits", "Read injector process-exit and crash reports. Expected package updates are excluded by default.", false),
    CRASH_TRACE("get_app_exit_trace", "Read the available diagnostic trace for an exact injector process exit as base64 chunks.", false),
    INTEGRATIONS("list_integrations", "List approved MCP clients and their exact identities and scopes.", false),
    REVOKE_INTEGRATION("revoke_integration", "Revoke an exact approved client identity; never grants or elevates access.", true),
    AUTOMATIONS("list_automations", "Read workflows, schedules, and last results.", false),
    ADD_AUTOMATION("add_automation", "Create a disabled workflow: launch_app package, screen_timeout seconds, or haptics true/false.", true),
    CHANGE_AUTOMATION("change_automation", "Enable, disable, remove, run, or restore a workflow. App launches require a focused injector activity.", true),
    ADD_TILE("request_plugin_tile", "Request Android's Add tile UI for an exact installed plugin generation. User approval is required.", true),
    RESET_INPUTS("reset_plugin_inputs", "Reset inputs to manifest defaults on an exact installed generation.", true),
    RESTORE_CHANGES("restore_plugin_changes", "Use the plugin's existing guarded restoration action for an exact reviewed generation and receipt revision.", true),
    LIST("list_plugins", "List installed plugins and their enabled state in pages of up to 20. Follow next_offset until null.", false),
    STATUS("get_plugin_status", "Read the status of one installed plugin.", false),
    RECEIPT("get_plugin_receipt", "Read the receipt for your own mutation request ID.", false),
    GET_INPUTS("get_plugin_inputs", "Read an installed plugin's input schema and effective values. " +
        "Use projection schema or values separately when the combined result exceeds 64 KiB.", false),
    INSTALL("install_plugin", "Install a disabled plugin from an HTTPS ZIP URL or base64 ZIP content.", true),
    REPLACE("replace_plugin", "Replace an exact installed generation with a reviewed, verified GitHub release. " +
        "Uses ordinary disabled, presentation-only or declared live-update guards; never disables a plugin to replace it.", true),
    LOCAL_MIUI("replace_local_miui", "Hand off the exact installed MIUI generation to the reviewed local ZIP.", true),
    REMOVE("remove_plugin", "Remove an installed, disabled plugin.", true),
    ENABLE("enable_plugin", "Start enabling an installed plugin.", true),
    DISABLE("disable_plugin", "Start disabling an installed plugin.", true),
    VERIFY_RESTORATION("verify_plugin_restoration", "Verify restoration of a recorded Battery session using its native inspector or the legacy fallback " +
        "without writing to its controller. Settle injector's session only when restoration is verified.", true),
    RUN("run_plugin", "Start a plugin's run hook.", true),
    SET_INPUTS("set_plugin_inputs", "Requires plugin management approval. Save selected inputs for an installed plugin. " +
        "For an enabled plugin, this may run its configure hook or update its active session.", true);

    val appTool: Boolean get() = ordinal < LIST.ordinal

    val needsManagement: Boolean get() = mutates || appTool

    val runtimeEvent: String? get() = when (this) {
        ENABLE -> "enable"
        DISABLE -> "disable"
        RUN -> "run"
        else -> null
    }
}

private val requestKey = Regex("[A-Za-z0-9._-]{1,128}")
private const val INSTALLATION_ID_PATTERN = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"
private val installationId = Regex(INSTALLATION_ID_PATTERN)

/** Both text and structuredContent carry this field; bound their combined JSON expansion. */
internal fun JSONObject.withReceiptMessage(message: String): JSONObject {
    var preview = message.take(4096)
    if (preview.lastOrNull()?.isHighSurrogate() == true) preview = preview.dropLast(1)
    return put("message", preview).put("message_truncated", preview.length < message.length)
}

/** Handles one authorized request. The provider rechecks authorization at mutation dispatch. */
internal fun handleStatusRpc(
    request: String,
    canManage: Boolean,
    dispatch: (PluginTool, JSONObject) -> JSONObject?,
): String = handleStatusRpc(request, canManage, null, dispatch)

/** Staged artifact reads are available only to an authorized management request. */
internal fun handleStatusRpc(
    request: String,
    canManage: Boolean,
    readLocalMiuiStage: ((String) -> ByteArray)?,
    dispatch: (PluginTool, JSONObject) -> JSONObject?,
): String {
    if (!request.fitsRpc()) return rpcError(null, -32600, "Request exceeds 64 KiB")
    if (!Charsets.UTF_8.newEncoder().canEncode(request)) return rpcError(null, -32700, "Parse error")

    val reader = RequestReader(request)
    val message = try {
        reader.read() as? JSONObject
    } catch (_: JSONException) {
        return rpcError(null, -32700, "Parse error")
    }
    val id = reader.requestId
    val method = message?.opt("method") as? String
    if (message == null || id == null || message.opt("jsonrpc") != "2.0" || method == null ||
        !message.hasOnly("jsonrpc", "id", "method", "params")
    ) {
        return rpcError(id, -32600, "Invalid request")
    }
    if (method !in listOf("server/discover", "tools/list", "tools/call")) {
        return rpcError(id, -32601, "Method not found")
    }

    val params = message.optJSONObject("params") ?: return invalidParams(id)
    val meta = params.optJSONObject("_meta") ?: return invalidParams(id)
    val protocol = meta.opt(MCP + "protocolVersion") as? String ?: return invalidParams(id)
    if (meta.optJSONObject(MCP + "clientCapabilities") == null) return invalidParams(id)
    if (meta.has(MCP + "clientInfo")) {
        val client = meta.optJSONObject(MCP + "clientInfo") ?: return invalidParams(id)
        if (client.opt("name") !is String || client.opt("version") !is String) return invalidParams(id)
    }
    if (protocol != PROTOCOL_VERSION) {
        val data = JSONObject().put("supported", supportedVersions()).put("requested", protocol)
        return rpcError(id, -32022, "Unsupported protocol version", data)
    }

    val result = when (method) {
        "server/discover" -> {
            if (!params.hasOnly("_meta")) return invalidParams(id)
            cacheableResult()
                .put("supportedVersions", supportedVersions())
                .put("capabilities", JSONObject().put("tools", JSONObject()))
        }
        "tools/list" -> {
            if (!params.hasOnly("_meta", "cursor")) return invalidParams(id)
            val tools = PluginTool.entries.filter { canManage || !it.needsManagement }
            val prefix = "injector-tools-v3-" + (if (canManage) "manage-" else "read-")
            val offset = if (!params.has("cursor")) 0 else {
                val cursor = params.opt("cursor") as? String ?: return invalidParams(id)
                if (!cursor.startsWith(prefix)) return invalidParams(id)
                val raw = cursor.removePrefix(prefix)
                val value = raw.toIntOrNull() ?: return invalidParams(id)
                if (value.toString() != raw || value !in 1 until tools.size) return invalidParams(id)
                value
            }
            val page = JSONArray()
            var next = offset
            var bytes = 0
            while (next < tools.size && page.length() < 6) {
                val schema = tools[next].schema()
                val size = schema.toString().toByteArray(Charsets.UTF_8).size
                if (page.length() > 0 && bytes + size > 7168) break
                page.put(schema); bytes += size; next++
            }
            cacheableResult().put("tools", page).apply {
                if (next < tools.size) put("nextCursor", prefix + next)
            }
        }
        "tools/call" -> {
            if (!params.hasOnly("_meta", "name", "arguments")) return invalidParams(id)
            val name = params.opt("name") as? String ?: return invalidParams(id)
            val tool = PluginTool.entries.firstOrNull { it.wireName == name }
                ?: return rpcError(id, -32602, "Unknown tool")
            if (tool.needsManagement && !canManage) return rpcError(id, -32003, "Plugin management approval required")
            val arguments = if (params.has("arguments")) {
                params.optJSONObject("arguments") ?: return invalidParams(id)
            } else JSONObject()
            if (!tool.accepts(arguments, readLocalMiuiStage)) return invalidParams(id)
            val snapshot = try {
                dispatch(tool, arguments)
            } catch (_: Exception) {
                return rpcError(id, -32603, "Plugin request unavailable")
            } ?: return rpcError(id, -32003, "Plugin management approval required")
            val text = JSONObject().put("type", "text").put("text", snapshot.toString())
            JSONObject()
                .put("content", JSONArray().put(text))
                .put("structuredContent", snapshot)
                .put("isError", snapshot.optString("status") in setOf("failed", "cancelled", "conflict", "unknown", "not_found"))
        }
        else -> return rpcError(id, -32601, "Method not found")
    }
    result.put("resultType", "complete")
    val server = JSONObject()
        .put("name", "app.smallthingz.injector")
        .put("version", "0.1.0")
    result.put("_meta", JSONObject().put(MCP + "serverInfo", server))
    return rpcReply(id, "result", result,
        compactInputText = method == "tools/call" && params.opt("name") == PluginTool.GET_INPUTS.wireName)
}

private fun supportedVersions() = JSONArray().put(PROTOCOL_VERSION)

private fun cacheableResult() = JSONObject().put("ttlMs", 0).put("cacheScope", "private")

private fun PluginTool.accepts(args: JSONObject, readLocalMiuiStage: ((String) -> ByteArray)?): Boolean {
    if (appTool) return controlToolAccepts(this, args)
    fun validRequestKey() = (args.opt("request_id") as? String)?.matches(requestKey) == true
    fun validPluginId() = (args.opt("plugin_id") as? String)?.let(PluginManifest::validId) == true
    return when (this) {
        PluginTool.LIST -> controlToolAccepts(this, args)
        PluginTool.STATUS -> args.hasOnly("plugin_id") && validPluginId()
        PluginTool.GET_INPUTS -> args.hasOnly("plugin_id", "projection") && validPluginId() &&
            (!args.has("projection") || args.opt("projection") in setOf("all", "schema", "values"))
        PluginTool.RECEIPT -> args.hasOnly("request_id") && validRequestKey()
        PluginTool.LOCAL_MIUI -> args.hasOnly("request_id", "plugin_id", "installation_id", "predecessor_sha256",
            "sha256", "source_commit", "boot_id", "journal_sha256", "zip_base64", "zip_source", "pending_recovery",
            "code_only_pending_enable") && validRequestKey() &&
            runCatching { LocalMiuiHandoff.parse(args, readLocalMiuiStage) }.isSuccess
        PluginTool.REPLACE -> args.hasOnly("request_id", "plugin_id", "installation_id", "release", "manifest") &&
            validRequestKey() && validPluginId() && (args.opt("installation_id") as? String)?.matches(installationId) == true &&
            runCatching { ControlReplacement.parse(args) }.isSuccess
        PluginTool.VERIFY_RESTORATION -> args.hasOnly("request_id", "plugin_id", "installation_id") &&
            validRequestKey() && args.opt("plugin_id") == "battery-charge-limit" &&
            (args.opt("installation_id") as? String)?.matches(installationId) == true
        PluginTool.ENABLE -> args.hasOnly("request_id", "plugin_id", "recovery") &&
            validRequestKey() && validPluginId() && (!args.has("recovery") ||
                args.opt("plugin_id") == MIUI_RETENTION_ID &&
                runCatching { MiuiRefreshRecovery.parse(args.getJSONObject("recovery")) }.isSuccess)
        PluginTool.SET_INPUTS -> args.hasOnly("request_id", "plugin_id", "values") &&
            validRequestKey() && validPluginId() && args.optJSONObject("values")?.let { values ->
                values.keys().asSequence().all { key ->
                    val value = values.get(key)
                    Charsets.UTF_8.newEncoder().canEncode(key) && when (value) {
                        is String -> Charsets.UTF_8.newEncoder().canEncode(value)
                        is Boolean, is BigDecimal -> true
                        else -> false
                    }
                }
            } == true
        PluginTool.INSTALL -> {
            val url = args.opt("package_url") as? String
            val zip = args.opt("zip_base64") as? String
            args.hasOnly("request_id", "package_url", "zip_base64") && validRequestKey() &&
                (args.has("package_url") && !args.has("zip_base64") && url != null && url.length in 1..4096 ||
                    args.has("zip_base64") && !args.has("package_url") && !zip.isNullOrEmpty())
        }
        else -> args.hasOnly("request_id", "plugin_id") && validRequestKey() && validPluginId()
    }
}

private fun PluginTool.schema(): JSONObject {
    if (appTool || this == PluginTool.LIST) return controlToolSchema(this)
    val properties = JSONObject()
    val required = JSONArray()
    fun string(name: String, description: String, mandatory: Boolean) {
        val value = JSONObject().put("type", "string").put("description", description)
        if (name == "request_id") value.put("pattern", "^[A-Za-z0-9._-]{1,128}$")
        if (name == "installation_id") value.put("pattern", "^${INSTALLATION_ID_PATTERN}$")
        if (name == "package_url") value.put("maxLength", 4096)
        properties.put(name, value)
        if (mandatory) required.put(name)
    }
    if (mutates || this == PluginTool.RECEIPT) {
        string("request_id", "Caller-local idempotency key. Reuse only for the same operation.", true)
    }
    if (this == PluginTool.STATUS || this == PluginTool.GET_INPUTS || mutates && this != PluginTool.INSTALL) {
        string("plugin_id", "Installed plugin identifier.", true)
    }
    if (this == PluginTool.VERIFY_RESTORATION)
        string("installation_id", "Exact installed Battery generation to verify.", true)
    if (this == PluginTool.LOCAL_MIUI) {
        properties.getJSONObject("plugin_id").put("const", MIUI_RETENTION_ID)
        string("installation_id", "Current installation UUID.", true)
        string("boot_id", "Reviewed boot UUID.", true)
        string("journal_sha256", "Reviewed transaction journal digest.", true)
        string("zip_base64", "Base64 of the audited ZIP.", false)
        string("zip_source", "Use the exact digest-named ZIP in injector's private reviewed staging directory.", false)
        properties.getJSONObject("zip_source").put("const", "reviewed_stage")
        properties.put("pending_recovery", LocalMiuiPendingRecovery.schema())
        properties.put("code_only_pending_enable", LocalMiuiCodeOnlyEvidence.schema())
        val localPackages = REVIEWED_LOCAL_MIUI_PACKAGES + REVIEWED_LOCAL_MIUI_CODE_ONLY_PACKAGES
        for ((field, pins) in mapOf(
            "predecessor_sha256" to localPackages.map { it.predecessorSha256 },
            "sha256" to localPackages.map { it.sha256 },
            "source_commit" to localPackages.map { it.sourceCommit })) {
            string(field, "Required reviewed identity.", true)
            properties.getJSONObject(field).put("enum", JSONArray(pins))
        }
    }
    if (this == PluginTool.REPLACE) {
        string("installation_id", "Exact current installation_id from get_plugin_status; rejects stale reviews.", true)
        val fields = listOf("repository", "commit", "tag", "asset", "sha256", "manifestPath")
        val release = JSONObject().put("type", "object").put("additionalProperties", false)
            .put("required", JSONArray(fields)).put("properties", JSONObject().apply {
                fields.forEach { put(it, JSONObject().put("type", "string")) }
            }).put("description", "Complete GithubReleasePin: canonical GitHub repository, full commit, published tag, asset, SHA-256, manifestPath.")
        properties.put("release", release)
        properties.put("manifest", JSONObject().put("type", "object")
            .put("description", "Reviewed plugin.json object. Must match the pinned source manifest and downloaded ZIP manifest."))
        required.put("release").put("manifest")
    }
    if (this == PluginTool.VERIFY_RESTORATION) properties.getJSONObject("plugin_id").put("const", "battery-charge-limit")
    if (this == PluginTool.ENABLE) properties.put("recovery", MiuiRefreshRecovery.schema())
    if (this == PluginTool.SET_INPUTS) {
        properties.put("values", JSONObject().put("type", "object")
            .put("description", "Input IDs and values from this plugin's schema. Omitted inputs keep their current values.")
            .put("additionalProperties", JSONObject().put("type", JSONArray(listOf("string", "boolean", "number")))))
        required.put("values")
    }
    if (this == PluginTool.GET_INPUTS) {
        properties.put("projection", JSONObject().put("type", "string")
            .put("enum", JSONArray(listOf("all", "schema", "values"))).put("default", "all")
            .put("description", "Read both parts, or request schema and values separately for a large result."))
    }
    if (this == PluginTool.INSTALL) {
        string("package_url", "HTTPS URL of a plugin ZIP.", false)
        string("zip_base64", "Base64 ZIP payload within the 64 KiB RPC envelope.", false)
    }
    val input = JSONObject().put("type", "object").put("additionalProperties", false)
        .put("properties", properties).put("required", required)
    if (this == PluginTool.INSTALL) {
        input.put("oneOf", JSONArray(listOf("package_url", "zip_base64").map { field ->
            JSONObject().put("required", JSONArray().put(field))
        }))
    }
    if (this == PluginTool.LOCAL_MIUI) {
        input.put("oneOf", JSONArray(listOf("zip_base64", "zip_source").map { field ->
            JSONObject().put("required", JSONArray().put(field))
        }))
        input.put("anyOf", JSONArray((REVIEWED_LOCAL_MIUI_PACKAGES + REVIEWED_LOCAL_MIUI_CODE_ONLY_PACKAGES).map { reviewed ->
            JSONObject().put("properties", JSONObject()
                .put("predecessor_sha256", JSONObject().put("const", reviewed.predecessorSha256))
                .put("sha256", JSONObject().put("const", reviewed.sha256))
                .put("source_commit", JSONObject().put("const", reviewed.sourceCommit))).also { variant ->
                val codeOnly = reviewed in REVIEWED_LOCAL_MIUI_CODE_ONLY_PACKAGES
                if (codeOnly) variant.put("required", JSONArray().put("code_only_pending_enable"))
                val forbidden = buildList {
                    if (!codeOnly) add("code_only_pending_enable")
                    if (reviewed.sha256 != LOCAL_MIUI_ZIP_SHA256) add("pending_recovery")
                }
                variant.put("not", JSONObject().put("anyOf", JSONArray(forbidden.map {
                    JSONObject().put("required", JSONArray().put(it))
                })))
            }
        }))
    }
    val annotations = JSONObject().put("readOnlyHint", !mutates)
        .put("openWorldHint", this in setOf(PluginTool.INSTALL, PluginTool.REPLACE, PluginTool.SET_INPUTS, PluginTool.VERIFY_RESTORATION) ||
            runtimeEvent != null)
    if (mutates) annotations.put("idempotentHint", true)
        .put("destructiveHint", this !in setOf(PluginTool.INSTALL, PluginTool.VERIFY_RESTORATION))
    return JSONObject().put("name", wireName).put("description", description)
        .put("inputSchema", input).put("annotations", annotations)
}

/** Stable scalar encoding for the receipt fingerprint, independent of input key order. */
internal fun pluginInputFingerprintPayload(values: JSONObject): String =
    values.keys().asSequence().sorted().joinToString(separator = ",", prefix = "{", postfix = "}") { key ->
        val encoded = when (val value = values.get(key)) {
            is BigDecimal -> value.stripTrailingZeros().toString()
            is String -> JSONObject.quote(value)
            else -> value.toString()
        }
        "${JSONObject.quote(key)}:$encoded"
    }

private fun JSONObject.hasOnly(vararg names: String) = keys().asSequence().all { it in names }

private fun invalidParams(id: String) = rpcError(id, -32602, "Invalid params")

private fun rpcError(id: String?, code: Int, message: String, data: JSONObject? = null): String {
    val error = JSONObject().put("code", code).put("message", message)
    if (data != null) error.put("data", data)
    return rpcReply(id, "error", error)
}

private fun rpcReply(id: String?, member: String, payload: JSONObject, compactInputText: Boolean = false): String {
    // The reader has already validated the raw ID as a JSON string or integer token.
    fun envelope(id: String?, field: String, body: JSONObject) =
        """{"jsonrpc":"2.0","id":${id ?: "null"},"$field":$body}"""

    val response = envelope(id, member, payload)
    if (response.fitsRpc()) return response

    if (compactInputText) {
        // Keep every input value in structuredContent; omit only the redundant text copy.
        payload.put("content", JSONArray().put(JSONObject().put("type", "text")
            .put("text", "Requested input data is in structuredContent.")))
        val compact = envelope(id, member, payload)
        if (compact.fitsRpc()) return compact
    }

    val error = JSONObject().put("code", -32603).put("message", if (compactInputText)
        "Response exceeds 64 KiB. Request projection schema or values separately; each reply must fit."
        else "Response exceeds 64 KiB")
    val bounded = envelope(id, "error", error)
    if (bounded.fitsRpc()) return bounded

    // A malformed envelope can leave even less room than the smallest error with its ID.
    return envelope(null, "error", JSONObject().put("code", -32600).put("message", "Invalid request"))
}

private fun String.fitsRpc() = length <= MAX_RPC_BYTES && toByteArray(Charsets.UTF_8).size <= MAX_RPC_BYTES

private val jsonToken = Regex(
    """"(?:[^"\\\x00-\x1F]|\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4}))*+"|-?(?:0|[1-9][0-9]*+)(?:\.[0-9]++)?(?:[eE][+-]?[0-9]++)?|true|false|null|[{}\[\],:]"""
).toPattern()

// Android's JSONTokener accepts non-JSON syntax and duplicate keys. Read strict tokens here,
// using JSONTokener only to decode validated strings and keeping the ID's original spelling.
private class RequestReader(private val source: String) {
    private val matcher = jsonToken.matcher(source)
    private var offset = 0
    private var token: String? = null
    var requestId: String? = null
        private set

    fun read(): Any {
        advance()
        val value = readValue(0)
        if (token != null) malformed()
        return value
    }

    private fun readValue(depth: Int): Any {
        if (depth > MAX_JSON_DEPTH) malformed()
        val value = token ?: malformed()
        advance()
        return when (value) {
            "{" -> readObject(depth)
            "[" -> readArray(depth)
            "true" -> true
            "false" -> false
            "null" -> JSONObject.NULL
            "}", "]", ",", ":" -> malformed()
            else -> if (value.startsWith('"')) decodeString(value) else decodeNumber(value)
        }
    }

    private fun readObject(depth: Int): JSONObject {
        val objectValue = JSONObject()
        if (consume("}")) return objectValue
        do {
            val key = token?.takeIf { it.startsWith('"') }?.let(::decodeString) ?: malformed()
            if (objectValue.has(key)) malformed()
            advance()
            if (!consume(":")) malformed()
            if (depth == 0 && key == "id") {
                requestId = token?.takeIf { it.startsWith('"') || integerId.matches(it) }
            }
            objectValue.put(key, readValue(depth + 1))
        } while (consume(","))
        if (!consume("}")) malformed()
        return objectValue
    }

    private fun readArray(depth: Int): JSONArray {
        val array = JSONArray()
        if (consume("]")) return array
        do {
            array.put(readValue(depth + 1))
        } while (consume(","))
        if (!consume("]")) malformed()
        return array
    }

    private fun consume(expected: String): Boolean {
        if (token != expected) return false
        advance()
        return true
    }

    private fun advance() {
        while (offset < source.length && source[offset] in " \t\r\n") offset++
        if (offset == source.length) {
            token = null
            return
        }
        matcher.region(offset, source.length)
        if (!matcher.lookingAt()) malformed()
        token = matcher.group()
        offset = matcher.end()
    }

    private fun decodeString(value: String) = JSONTokener(value).nextValue() as String

    private fun decodeNumber(value: String): Any =
        value.toBigDecimalOrNull()?.takeIf { it.toDouble().isFinite() } ?: JsonNumber

    private fun malformed(): Nothing = throw JSONException("Invalid JSON request")

    // IDs are echoed from the raw token. Out-of-range numbers cannot be input values.
    private object JsonNumber
}

private val integerId = Regex("""-?(?:0|[1-9][0-9]*+)""")
