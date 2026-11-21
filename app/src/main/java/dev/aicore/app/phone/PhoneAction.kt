package dev.aicore.app.phone

import java.net.URI
import org.json.JSONObject

internal data class PhoneAction(val id: String, val target: String, val name: String, val argument: String = "",
    val command: ShellCommand? = null, val file: JSONObject? = null, val expectedUid: Int? = null,
    val process: PhoneProcessRequest? = null, val processGeneration: Long? = null, val text: String? = null) {
    val description: String get() = when (name) {
        "execution_status" -> "Share control’s app UID, visible su availability, Shizuku state and Termux access status."
        "shell_identity" -> "Check the $target process identity and verify its fixed working directory."
        "cdp_status" -> "Share whether debugging is enabled and ready in the control browser."
        "cdp_open" -> "Open in the control browser through its debug adapter\n$argument"
        "cdp_back" -> "Go back through the control browser debug adapter."
        "cdp_forward" -> "Go forward through the control browser debug adapter."
        "cdp_reload" -> "Reload through the control browser debug adapter."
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

        fun parse(request: JSONObject, allowed: Set<String>): PhoneAction {
            val id = request.getString("id")
            require(requestId.matches(id))
            val target = request.getString("target")
            val name = request.getString("action")
            require(target in allowed && PhoneNative.allowedAction(target, name))
            if (name in setOf("file_op", "shell_exec", "process_start", "process_io")) {
                val payload = when (name) {
                    "file_op" -> "file"
                    "shell_exec" -> "command"
                    else -> "process"
                }
                require(name != "process_io" || request.has("expected_uid"))
                val generation = if (payload == "process") generation(request)
                    ?: throw IllegalArgumentException("Invalid process generation") else null
                val fields = setOf("id", "target", "action", payload) +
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
                    "file" -> PhoneAction(id, target, name, file = body, expectedUid = expectedUid)
                    "command" -> PhoneAction(id, target, name, command = ShellCommand.parse(body), expectedUid = expectedUid)
                    else -> PhoneAction(id, target, name, expectedUid = expectedUid,
                        process = PhoneProcessRequest.parse(name, body), processGeneration = generation)
                }
            }
            val fields = when (name) {
                "cdp_open", "browser_open" -> setOf("url")
                "browser_fill" -> setOf("ref", "text")
                "browser_follow", "browser_click", "browser_enter" -> setOf("ref")
                "browser_scroll" -> setOf("direction")
                else -> emptySet()
            } + setOf("id", "target", "action")
            require(request.keys().asSequence().toSet() == fields && fields.all { request.opt(it) is String })
            val argument = when (name) {
                "cdp_open", "browser_open" -> request.getString("url").also { address ->
                    val uri = URI(address)
                    require(address.length <= 2048 && address.all { it.code in 33..126 } &&
                        uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null)
                }
                "browser_follow", "browser_click", "browser_fill", "browser_enter" -> request.getString("ref").also { ref ->
                    require(linkRef.matches(ref))
                }
                "browser_scroll" -> request.getString("direction").also { require(it in setOf("up", "down")) }
                "workspace_status", "open_termux" -> { require(target == "termux"); "" }
                "shell_identity" -> { require(target in setOf("android", "shizuku", "root")); "" }
                "execution_status", "cdp_status", "cdp_back", "cdp_forward", "cdp_reload", "show_controls", "browser_links", "browser_snapshot", "browser_back", "browser_forward", "browser_reload" -> { require(target == "android"); "" }
                else -> throw IllegalArgumentException("Unknown phone action")
            }
            val text = if (name == "browser_fill") request.getString("text").also {
                require(dev.aicore.app.phone.crossapp.ordinaryUiText(it))
            } else null
            return PhoneAction(id, target, name, argument, text = text)
        }
    }
}
