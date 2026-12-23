package dev.aicore.app.phone
import dev.aicore.app.phone.mcp.normalizeAndroidMcpDescription
import java.io.File
import org.json.JSONObject
import org.json.JSONArray
import dev.aicore.app.phone.mcp.AndroidMcpException

fun main(args: Array<String>) {
    val descriptions = JSONObject(File(args[0]).readText()).getJSONArray("cases")
    for (i in 0 until descriptions.length()) {
        val case = descriptions.getJSONObject(i)
        val input = if (case.isNull("input")) "" else case.getString("input")
        val actual = normalizeAndroidMcpDescription(input)
        check(actual == case.getString("expected")) { "Description mismatch: ${case.getString("case")}" }
        check(actual.toByteArray(Charsets.UTF_8).size == case.getInt("expected_utf8_bytes"))
    }
    val fixture = JSONObject(File(args[1]).readText())
    val valid = fixture.getJSONArray("valid_discovery")
    for (i in 0 until valid.length()) {
        val case = valid.getJSONObject(i)
        val args = case.getJSONObject("request").getJSONObject("params").getJSONObject("arguments")
        val request = JSONObject(args.toString()).put("op", "plugins")
        val parsed = PhoneMcpProviderRequest.parse(request) as PhoneMcpProviderRequest.Plugins
        val expected = case.getJSONObject("expected_provider_request")
        check(parsed.mode.wireValue == expected.getString("mode"))
        check(parsed.showTools == expected.getBoolean("show_tools"))
    }
    val invalid = fixture.getJSONArray("invalid_provider_requests")
    for (i in 0 until invalid.length()) {
        val case = invalid.getJSONObject(i)
        check(runCatching { PhoneMcpProviderRequest.parse(case.getJSONObject("provider_request")) }.isFailure) {
            "Accepted invalid provider request: ${case.getString("case")}"
        }
    }
    val workflow = fixture.getJSONObject("workflow_requests")
    var routed = 0
    for (key in workflow.keys()) {
        val params = workflow.getJSONObject(key).getJSONObject("params")
        if (params.getString("name") == "mcp") {
            val args = params.getJSONObject("arguments")
            val request = JSONObject(args.getJSONObject("arguments").toString()).put("op", args.getString("tool"))
            PhoneMcpProviderRequest.parse(request)
            routed++
        }
    }
    val numeric = JSONObject(File(args[2]).readText())
    val boundaryCases = numeric.getJSONArray("cases")
    val wireCases = JSONArray()
    for (i in 0 until boundaryCases.length()) {
        val case = boundaryCases.getJSONObject(i)
        val report = JSONObject(numeric.getJSONObject("report_template").toString())
        val tool = report.getJSONObject("value").getJSONArray("providers").getJSONObject(0)
            .getJSONObject("tools").getJSONArray("tools").getJSONObject(0)
        tool.getJSONObject("inputSchema").getJSONObject("properties").getJSONObject("n")
            .put("maximum", numeric.getString("number_as_java_double").toDouble())
        if (case.has("mutation")) {
            val mutation = case.getJSONObject("mutation")
            val path = mutation.getJSONArray("path")
            var parent: Any = report
            for (part in 0 until path.length() - 1) {
                parent = when (val value = parent) {
                    is JSONObject -> value.get(path.getString(part))
                    is JSONArray -> value.get(path.getInt(part))
                    else -> error("Invalid fixture mutation path")
                }
            }
            (parent as JSONObject).put(path.getString(path.length() - 1), mutation.get("value"))
        }
        val emptySize = report.toString().toByteArray(Charsets.UTF_8).size
        val padding = case.getInt("java_bytes") - emptySize
        check(padding >= 0)
        tool.put("description", "x".repeat(padding))
        val wire = report.toString()
        check(wire.toByteArray(Charsets.UTF_8).size == case.getInt("java_bytes"))
        check(wire.contains(numeric.getString("number_as_java_double")))
        val outcome = try {
            val checked = phoneMcpProviderReport(report.getString("op"), report.getJSONObject("value"))
            check(checked.toString() == wire)
            "ok"
        } catch (failure: AndroidMcpException) {
            check(failure.code == "provider_result_too_large")
            "size_error"
        }
        check(outcome == case.getString("android_helper")) { case.getString("case") }
        wireCases.put(JSONObject().put("case", case.getString("case"))
            .put("provider_request", case.optJSONObject("request") ?: numeric.getJSONObject("provider_request"))
            .put("wire", wire).put("java_bytes", case.getInt("java_bytes"))
            .put("native_bytes", case.getInt("native_bytes"))
            .put("native_receipt", case.getString("native_receipt"))
            .put("android_helper", outcome))
    }
    File(args[3]).writeText(wireCases.toString())
    println(JSONObject()
        .put("descriptions", descriptions.length())
        .put("valid_plugin_requests", valid.length())
        .put("invalid_provider_requests", invalid.length())
        .put("routed_workflow_requests", routed)
        .put("numeric_report_budget", boundaryCases.length()))
}
