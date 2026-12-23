package dev.aicore.app.phone

import java.net.URI
import org.json.JSONObject

internal data class PhoneAction(val id: String, val target: String, val name: String, val argument: String = "",
    val command: ShellCommand? = null, val file: JSONObject? = null, val expectedUid: Int? = null,
    val process: PhoneProcessRequest? = null, val processGeneration: Long? = null, val text: String? = null,
    val providerRequest: PhoneMcpProviderRequest? = null, val userRequest: AgentRequestCommand? = null,
    val browserSelection: PhoneBrowserSelection? = null,
    val browserPackage: String? = null, val fileRoute: PhoneFileRoute? = null) {
    fun bindBrowser(selection: PhoneBrowserSelection?): PhoneAction =
        if (name.startsWith("browser_") || name.startsWith("cdp_")) copy(browserSelection = selection) else this

    fun browserCurrent(selection: PhoneBrowserSelection): Boolean = browserSelection == null || browserSelection == selection

    val description: String get() = when (name) {
        "mcp_provider" -> "Use an authorized Android MCP provider."
        "user_request" -> "Send or check a user request."
        "execution_status" -> "Share control’s app UID, visible su availability, Shizuku state and Termux access status."
        "shell_identity" -> "Check the $target process identity and verify its fixed working directory."
        "browser_open_external" -> "Open an HTTPS page visibly in $browserPackage."
        "cdp_status" -> "Check the selected browser’s CDP connection."
        "cdp_snapshot" -> "Inspect controls in the selected installed browser tab."
        "cdp_click" -> "Click a control in the selected installed browser tab."
        "cdp_fill" -> "Fill a field in the selected installed browser tab."
        "cdp_enter" -> "Submit a form in the selected installed browser tab."
        "cdp_scroll" -> "Scroll the selected installed browser tab."
        "cdp_tabs" -> "List tabs in the selected installed browser."
        "cdp_select" -> "Select a tab in the installed browser."
        "cdp_open" -> "Open an HTTPS page in the selected CDP browser\n$argument"
        "cdp_back" -> "Go back in the selected CDP browser."
        "cdp_forward" -> "Go forward in the selected CDP browser."
        "cdp_reload" -> "Reload the selected CDP browser page."
        "workspace_status" -> "Run pwd in the Termux home directory and report whether it matches."
        "open_termux" -> "Hand off to Termux."
        "show_controls" -> "Show control."
        "browser_open" -> "Open in control browser\n$argument"
        "browser_snapshot" -> "Share ordinary visible browser controls with field values omitted."
        "browser_fill" -> "Replace text in the selected browser control. Page handlers may respond to edits."
        "browser_click" -> "Click the selected browser control."
        "browser_enter" -> "Dispatch a form-submission attempt for the selected browser field."
        "browser_links" -> "Share page information and visible links with the paired controller."
        "browser_follow" -> "Open the selected browser link."
        "browser_back" -> "Go back in control browser."
        "browser_forward" -> "Go forward in control browser."
        "browser_reload" -> "Reload the current page."
        "browser_scroll" -> "Scroll $argument in control browser."
        else -> error("Unknown phone action")
    }

    companion object {
        private val requestId = Regex("[0-9a-f]{32}")
        private val linkRef = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        fun generation(request: JSONObject): Long? {
            if (request.opt("action") !in setOf("process_start", "process_io")) return null
            return when (val value = request.opt("process_generation")) {
                is Int -> value.toLong()
                is Long -> value
                else -> null
            }?.takeIf { it >= 0L }
        }

        fun parse(request: JSONObject, allowed: Set<String>, allowInstalledCdp: Boolean = false): PhoneAction {
            val id = request.getString("id")
            require(requestId.matches(id))
            val target = request.getString("target")
            val name = request.getString("action")
            require(PhoneNative.allowedAction(target, name))
            if (name == "user_request") {
                require(target == "android" && request.keys().asSequence().toSet() ==
                    setOf("id", "target", "action", "user_request"))
                return PhoneAction(id, target, name,
                    userRequest = AgentRequestCommand.parse(request.getJSONObject("user_request")))
            }
            val installedCdp = allowInstalledCdp && target == "android" && name.startsWith("cdp_")
            require(target in allowed || installedCdp)
            if (name == "mcp_provider") {
                require(target == "android" && request.keys().asSequence().toSet() ==
                    setOf("id", "target", "action", "provider_request"))
                return PhoneAction(id, target, name,
                    providerRequest = PhoneMcpProviderRequest.parse(request.getJSONObject("provider_request")))
            }
            if (name in setOf("file_op", "shell_exec", "process_start", "process_io")) {
                val payload = when (name) {
                    "file_op" -> "file"
                    "shell_exec" -> "command"
                    else -> "process"
                }
                require(name != "process_io" || request.has("expected_uid"))
                val generation = if (payload == "process") generation(request)
                    ?: throw IllegalArgumentException("Invalid process generation") else null
                val route = if (payload == "file" && request.has("file_route")) {
                    require(request.has("expected_uid"))
                    val info = request.getJSONObject("file_route")
                    require(info.keys().asSequence().toSet() == setOf("scope", "root"))
                    PhoneFileRoute(info.get("scope") as String, info.get("root") as String)
                } else null
                val fields = setOf("id", "target", "action", payload) +
                    (if (route != null) setOf("file_route") else emptySet()) +
                    if (generation != null) setOf("process_generation") else emptySet()
                val expectedUid = if (request.has("expected_uid")) {
                    require(request.keys().asSequence().toSet() == fields + "expected_uid")
                    (request.get("expected_uid") as? Int)?.takeIf { it >= 0 }
                        ?: throw IllegalArgumentException("Invalid expected UID")
                } else {
                    require(request.keys().asSequence().toSet() == fields)
                    null
                }
                val body = request.getJSONObject(payload)
                return when (payload) {
                    "file" -> PhoneAction(id, target, name, file = body, expectedUid = expectedUid, fileRoute = route)
                    "command" -> PhoneAction(id, target, name, command = ShellCommand.parse(body), expectedUid = expectedUid)
                    else -> PhoneAction(id, target, name, expectedUid = expectedUid,
                        process = PhoneProcessRequest.parse(name, body), processGeneration = generation)
                }
            }
            val fields = when (name) {
                "browser_open_external" -> setOf("url", "browser_package")
                "cdp_open", "browser_open" -> setOf("url")
                "cdp_select" -> setOf("target_id")
                "browser_fill", "cdp_fill" -> setOf("ref", "text")
                "browser_follow", "browser_click", "browser_enter", "cdp_click", "cdp_enter" -> setOf("ref")
                "browser_scroll", "cdp_scroll" -> setOf("direction")
                else -> emptySet()
            } + setOf("id", "target", "action")
            require(request.keys().asSequence().toSet() == fields && fields.all { request.opt(it) is String })
            if (name.startsWith("cdp_")) require(target == "android")
            val argument = when (name) {
                "cdp_select" -> request.getString("target_id").also {
                    require(Regex("[A-Za-z0-9_-]{1,128}").matches(it))
                }
                "cdp_open", "browser_open", "browser_open_external" -> request.getString("url").also { address ->
                    val uri = URI(address)
                    require(address.length <= 2048 && address.all { it.code in 33..126 } &&
                        uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null)
                }
                "browser_follow", "browser_click", "browser_fill", "browser_enter", "cdp_click", "cdp_fill", "cdp_enter" -> request.getString("ref").also { ref ->
                    require(linkRef.matches(ref))
                }
                "browser_scroll", "cdp_scroll" -> request.getString("direction").also { require(it in setOf("up", "down")) }
                "workspace_status", "open_termux" -> { require(target == "termux"); "" }
                "shell_identity" -> { require(target in setOf("android", "shizuku", "root")); "" }
                "execution_status", "cdp_status", "cdp_tabs", "cdp_snapshot", "cdp_back", "cdp_forward", "cdp_reload", "show_controls", "browser_links", "browser_snapshot", "browser_back", "browser_forward", "browser_reload" -> { require(target == "android"); "" }
                else -> throw IllegalArgumentException("Unknown phone action")
            }
            val text = if (name == "browser_fill" || name == "cdp_fill") request.getString("text").also {
                require(dev.aicore.app.phone.crossapp.ordinaryUiText(it))
            } else null
            val browserPackage = if (name == "browser_open_external") request.getString("browser_package").also {
                require(target == "android" && dev.aicore.app.phone.browser.BrowserBackend.isPackageName(it))
            } else null
            return PhoneAction(id, target, name, argument, text = text, browserPackage = browserPackage)
        }
    }
}

internal sealed interface PhoneMcpProviderRequest {
    val op: String

    data object Providers : PhoneMcpProviderRequest {
        override val op = "providers"
    }

    data object Discover : PhoneMcpProviderRequest {
        override val op = "discover"
    }

    enum class PluginMode(val wireValue: String) {
        ACTIVE("active"), INACTIVE("inactive")
    }

    data class Plugins(val mode: PluginMode, val showTools: Boolean = false) : PhoneMcpProviderRequest {
        override val op = "plugins"
    }

    sealed interface ConsentChange : PhoneMcpProviderRequest {
        val provider: String
    }

    data class RequestEnable(override val provider: String) : ConsentChange {
        override val op = "request_enable"
    }

    data class RequestDisable(override val provider: String, val routeRef: String) : ConsentChange {
        override val op = "request_disable"
    }

    sealed interface Routed : PhoneMcpProviderRequest {
        val provider: String
        val routeRef: String
    }

    data class Tools(override val provider: String, override val routeRef: String, val cursor: String?) : Routed {
        override val op = "tools"
    }

    data class Call(override val provider: String, override val routeRef: String, val tool: String,
        val arguments: JSONObject) : Routed {
        override val op = "call"
    }

    data class SaveFile(override val provider: String, override val routeRef: String, val uri: String,
        val name: String) : Routed {
        override val op = "save_file"
    }

    data class Batch(override val provider: String, override val routeRef: String, val calls: List<Step>) : Routed {
        override val op = "batch"

        data class Step(val tool: String, val arguments: JSONObject, val bindings: Map<String, Binding>)
        data class Binding(val from: Int, val path: List<Segment>)
        sealed interface Segment {
            data class Key(val name: String) : Segment
            data class Index(val index: Int) : Segment
        }
    }

    companion object {
        const val maxJsonBytes = 16 * 1024
        private val routeRefPattern = Regex("[0-9a-f]{32}")
        private val toolNamePattern = Regex("[A-Za-z0-9_.-]{1,128}")
        private val contentAuthority = Regex("[A-Za-z0-9._-]+")
        private val invalidPercentEscape = Regex("%(?![A-Fa-f0-9]{2})")

        private fun nonnegativeInteger(value: Any?): Int = when (value) {
            is Int -> value.toLong()
            is Long -> value
            else -> throw IllegalArgumentException("Expected an integer")
        }.also { require(it in 0..Int.MAX_VALUE.toLong()) }.toInt()

        private fun parseBatchStep(step: JSONObject, index: Int): Batch.Step {
            require(step.keys().asSequence().all { it in setOf("tool", "arguments", "bindings") })
            val tool = requireNotNull(step.opt("tool") as? String)
            require(toolNamePattern.matches(tool))
            fun objectField(name: String) =
                if (step.has(name)) requireNotNull(step.optJSONObject(name)) else JSONObject()
            val arguments = objectField("arguments")
            val bindings = objectField("bindings")
            return Batch.Step(tool, arguments, bindings.keys().asSequence().associateWith { name ->
                require(!arguments.has(name))
                val binding = requireNotNull(bindings.optJSONObject(name))
                require(binding.keys().asSequence().toSet() == setOf("from", "path"))
                val from = nonnegativeInteger(binding.opt("from"))
                require(from < index)
                val path = requireNotNull(binding.optJSONArray("path"))
                require(path.length() <= 16)
                Batch.Binding(from, List(path.length()) { part ->
                    when (val segment = path.opt(part)) {
                        is String -> Batch.Segment.Key(segment)
                        else -> Batch.Segment.Index(nonnegativeInteger(segment))
                    }
                })
            })
        }

        fun parse(body: JSONObject): PhoneMcpProviderRequest {
            require(body.toString().toByteArray(Charsets.UTF_8).size <= maxJsonBytes)
            val keys = body.keys().asSequence().toSet()
            val op = body.opt("op") as? String ?: throw IllegalArgumentException("Invalid provider operation")
            if (op == "providers" || op == "discover") {
                require(keys == setOf("op"))
                return if (op == "providers") Providers else Discover
            }
            if (op == "plugins") {
                require(keys == setOf("op", "mode") || keys == setOf("op", "mode", "show_tools"))
                val mode = PluginMode.entries.firstOrNull { it.wireValue == body.opt("mode") }
                    ?: throw IllegalArgumentException("Invalid plugin mode")
                val showTools = if (body.has("show_tools")) {
                    body.opt("show_tools") as? Boolean
                        ?: throw IllegalArgumentException("Invalid plugin tools option")
                } else false
                require(mode == PluginMode.ACTIVE || !showTools)
                return Plugins(mode, showTools)
            }
            val provider = body.opt("provider") as? String
                ?: throw IllegalArgumentException("Invalid provider ID")
            val components = provider.split('/')
            require(provider.toByteArray(Charsets.UTF_8).size <= 512 && components.size == 2 &&
                components.all(String::isNotEmpty) && provider.none { it.isISOControl() || it.isWhitespace() })
            if (op == "request_enable") {
                require(keys == setOf("op", "provider"))
                return RequestEnable(provider)
            }
            val routeRef = body.opt("route_ref") as? String
                ?: throw IllegalArgumentException("Invalid provider route")
            require(routeRefPattern.matches(routeRef))
            val common = setOf("op", "provider", "route_ref")
            return when (op) {
                "request_disable" -> {
                    require(keys == common)
                    RequestDisable(provider, routeRef)
                }
                "tools" -> {
                    val cursor = if (body.has("cursor")) {
                        (body.opt("cursor") as? String)?.also {
                            require(it.toByteArray(Charsets.UTF_8).size in 1..4096)
                        } ?: throw IllegalArgumentException("Invalid provider cursor")
                    } else null
                    require(keys == if (cursor == null) common else common + "cursor")
                    Tools(provider, routeRef, cursor)
                }
                "call" -> {
                    require(keys == common + setOf("tool", "arguments"))
                    val tool = body.opt("tool") as? String
                        ?: throw IllegalArgumentException("Invalid provider tool")
                    require(toolNamePattern.matches(tool))
                    Call(provider, routeRef, tool, body.getJSONObject("arguments"))
                }
                "save_file" -> {
                    require(keys == common + "uri" || keys == common + setOf("uri", "name"))
                    val uri = requireNotNull(body.opt("uri") as? String)
                    val name = if (body.has("name")) requireNotNull(body.opt("name") as? String) else "file"
                    require(uri.startsWith("content://") && '#' !in uri && '\\' !in uri &&
                        uri.none { it.isISOControl() || it.isWhitespace() } &&
                        !invalidPercentEscape.containsMatchIn(uri) && Charsets.UTF_8.newEncoder().canEncode(uri))
                    val authority = uri.removePrefix("content://").substringBefore('/').substringBefore('?')
                    require(contentAuthority.matches(authority))
                    require(Charsets.UTF_8.newEncoder().canEncode(name) &&
                        name.toByteArray(Charsets.UTF_8).size in 1..255 && name != "." && name != ".." &&
                        name.none { it == '/' || it == '\\' || it.isISOControl() })
                    SaveFile(provider, routeRef, uri, name)
                }
                "batch" -> {
                    require(keys == common + "calls")
                    val calls = requireNotNull(body.optJSONArray("calls"))
                    require(calls.length() in 1..32)
                    Batch(provider, routeRef, List(calls.length()) { index ->
                        parseBatchStep(requireNotNull(calls.optJSONObject(index)), index)
                    })
                }
                else -> throw IllegalArgumentException("Invalid provider operation")
            }
        }
    }
}
