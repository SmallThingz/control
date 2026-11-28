package dev.aicore.app.phone

import org.json.JSONObject

/** Synthetic pipe fixture: real parser/store, no Android UI or permission claim. */
object AgentRequestPipe {
    @JvmStatic fun main(args: Array<String>) {
        generateSequence(::readLine).forEach { line ->
            val input = JSONObject(line)
            val wire = input.getJSONObject("request")
            val show = AgentRequestCommand.parse(wire) as AgentRequestCommand.Show
            var sequence = 0
            val store = AgentRequestStore({ 1000L }, { (++sequence).toString(16).padStart(32, '0') })
            val actualDelivery = input.optString("actual_delivery", show.spec.delivery)
            val created = store.show("fixture-owner", "fixture-job", show.spec, actualDelivery)
            val receipt = created.result("show")
            store.rememberCreationReceipt(created.owner, "fixture-job", receipt.toString())
            val answer = if (input.has("answer")) {
                val value = input.getJSONObject("answer")
                require(value.keys().asSequence().toSet().all { it in setOf("option_id", "text") })
                fun optional(key: String): String? = if (!value.has(key)) null
                    else value.get(key) as? String ?: error("Synthetic answer field must be a string")
                AgentRequestAnswer(optional("option_id"), optional("text"))
            } else null
            val token = requireNotNull(store.responseToken(created.id))
            val response = input.getString("response")
            val statusWire = JSONObject().put("op", "status").put("request_id", created.id)
            val cancelWire = JSONObject().put("op", "cancel").put("request_id", created.id)
            val status = AgentRequestCommand.parse(statusWire) as AgentRequestCommand.Status
            val cancel = AgentRequestCommand.parse(cancelWire) as AgentRequestCommand.Cancel
            if (input.optBoolean("cancel_first", false)) store.cancel(created.owner, cancel.id)
            val committed = store.respond(created.owner, created.id, token, response, answer)
            val observed = store.get(created.owner, status.id).result(status.op)
            val afterCancel = store.cancel(created.owner, cancel.id).result(cancel.op)
            println(JSONObject().put("request", wire).put("show", receipt).put("committed", committed)
                .put("status_request", statusWire).put("status", observed)
                .put("cancel_request", cancelWire).put("cancel", afterCancel)
                .put("show_replay", JSONObject(requireNotNull(store.creationReceipt(created.owner, "fixture-job", show.spec)))))
        }
    }
}
