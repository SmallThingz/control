package dev.aicore.app.phone

import dev.aicore.app.phone.PhoneMcpProviderRequest.Batch
import dev.aicore.app.phone.mcp.AndroidMcpException
import org.json.JSONArray
import org.json.JSONObject

private fun JSONObject.wireBytes() = toString().toByteArray(Charsets.UTF_8).size

private fun Batch.Binding.resolve(results: JSONArray): Any {
    var value: Any = results.getJSONObject(from)
    for (segment in path) {
        value = when (segment) {
            is Batch.Segment.Key -> (value as? JSONObject)?.opt(segment.name)
            is Batch.Segment.Index -> (value as? JSONArray)?.opt(segment.index)
        } ?: throw AndroidMcpException("invalid_binding")
    }
    return value
}

private fun Batch.argumentsFor(step: Batch.Step, results: JSONArray): JSONObject {
    val literal = step.arguments
    val call = JSONObject().put("op", "call").put("provider", provider).put("route_ref", routeRef)
        .put("tool", step.tool).put("arguments", literal)
    var bytes = call.wireBytes()
    if (bytes > PhoneMcpProviderRequest.maxJsonBytes) throw AndroidMcpException("invalid_request")
    if (step.bindings.isEmpty()) return literal

    val arguments = JSONObject()
    for (name in literal.keys()) arguments.put(name, literal.get(name))
    for ((name, binding) in step.bindings) {
        val value = binding.resolve(results)
        // Each individual value comes from a bounded result. Charge one member at a time so
        // repeated bindings cannot cause serialization of an arbitrarily large expanded object.
        val memberBytes = JSONObject().put(name, value).wireBytes() - 2
        bytes += memberBytes + (if (arguments.length() == 0) 0 else 1)
        if (bytes > PhoneMcpProviderRequest.maxJsonBytes) throw AndroidMcpException("invalid_request")
        arguments.put(name, value)
    }
    return arguments
}

private fun batchFailure(index: Int, code: String) = JSONObject().put("index", index).put("error", code)

internal fun executePhoneMcpBatch(
    batch: Batch,
    isAllowed: () -> Boolean,
    call: (String, JSONObject) -> JSONObject,
): JSONObject {
    val results = JSONArray()
    val value = JSONObject().put("results", results)
    var reportBytes = phoneMcpProviderReport(batch.op, value).wireBytes()
    val smallestResult = JSONObject().put("resultType", "complete").put("content", JSONArray()).wireBytes()
    for ((index, step) in batch.calls.withIndex()) {
        try {
            if (!isAllowed()) throw AndroidMcpException("provider_forbidden")
            val arguments = batch.argumentsFor(step, results)
            // A later failure must fit with this prefix. Reserve a comma and the failed member
            // with the next index and the longest normalized provider error.
            val reserve = if (index == batch.calls.lastIndex) 0 else {
                JSONObject().put("failed", batchFailure(index + 1, "provider_revoke_unsupported")).wireBytes() - 1
            }
            val comma = if (index == 0) 0 else 1
            val available = PhoneMcpProviderRequest.maxJsonBytes - reportBytes - comma - reserve
            if (available < smallestResult) throw AndroidMcpException("provider_result_too_large")

            val result = call(step.tool, arguments)
            if (result.opt("isError") == true) throw AndroidMcpException("tool_error")
            val size = result.wireBytes()
            if (size > available) throw AndroidMcpException("provider_result_too_large")
            results.put(result)
            reportBytes += comma + size
        } catch (failure: AndroidMcpException) {
            if (failure.code == "provider_outcome_unknown") throw failure
            return value.put("failed", batchFailure(index, failure.code))
        } catch (_: Exception) {
            return value.put("failed", batchFailure(index, "provider_unavailable"))
        }
    }
    return value
}
