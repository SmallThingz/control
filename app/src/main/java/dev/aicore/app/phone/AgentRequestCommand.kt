package dev.aicore.app.phone

import org.json.JSONObject

internal sealed interface AgentRequestCommand {
    val op: String
    data class Show(val spec: AgentRequestSpec) : AgentRequestCommand { override val op = "show" }
    data class Status(val id: String) : AgentRequestCommand { override val op = "status" }
    data class Cancel(val id: String) : AgentRequestCommand { override val op = "cancel" }

    companion object {
        fun parse(value: JSONObject): AgentRequestCommand {
            require(agentRequestEncodedSize(value.toString()) <= 8192)
            val keys = value.keys().asSequence().toSet()
            return when (value.getString("op")) {
                "show" -> {
                    val common = setOf("op", "title", "message", "kind", "delivery", "timeout_seconds")
                    require(keys == common || keys == common + "options")
                    val seconds = when (val n = value.get("timeout_seconds")) {
                        is Int -> n
                        is Long -> n.takeIf { it in 30L..3600L }?.toInt() ?: error("Invalid timeout")
                        else -> error("Invalid timeout")
                    }
                    fun string(key: String) = value.get(key) as? String ?: error("Invalid request text")
                    val kind = string("kind")
                    val options = if (value.has("options")) {
                        require(kind == "question")
                        val array = value.getJSONArray("options")
                        require(array.length() <= 8)
                        List(array.length()) { index ->
                            val option = array.getJSONObject(index)
                            require(option.keys().asSequence().toSet() == setOf("id", "label"))
                            AgentRequestOption(option.get("id") as? String ?: error("Invalid option ID"),
                                option.get("label") as? String ?: error("Invalid option label"))
                        }
                    } else emptyList()
                    Show(AgentRequestSpec(string("title"), string("message"), kind, string("delivery"), seconds, options))
                }
                "status", "cancel" -> {
                    require(keys == setOf("op", "request_id"))
                    val id = value.get("request_id") as? String ?: error("Invalid request ID")
                    require(AgentRequestStore.ID.matches(id))
                    if (value.getString("op") == "status") Status(id) else Cancel(id)
                }
                else -> error("Invalid request operation")
            }
        }
    }
}
