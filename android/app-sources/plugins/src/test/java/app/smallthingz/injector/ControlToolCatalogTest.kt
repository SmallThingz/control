package app.smallthingz.injector

import app.smallthingz.mcp.provider.McpTool
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class ControlToolCatalogTest {
    @Test fun catalogRetainsEveryExistingToolAndAppDescriptor() {
        val descriptors = ControlToolCatalog.descriptors()
        assertEquals(PluginTool.entries.map { it.wireName }.toSet(), descriptors.map { it.getString("name") }.toSet())
        assertEquals(PluginTool.entries.size, descriptors.size)
        PluginTool.entries.filter { it.appTool }.forEach { tool ->
            val actual = descriptors.single { it.getString("name") == tool.wireName }
            assertEquals(controlToolSchema(tool).toString(), actual.toString())
        }
    }

    @Test fun pluginInputsRetainStrictNumbersAndHistoricalFingerprintNormalization() {
        val values = JSONObject().put("fraction", BigDecimal("1.2500")).put("enabled", true).put("label", "x")
        val args = JSONObject().put("request_id", "input-test").put("plugin_id", "example").put("values", values)
        val accepted = ControlToolCatalog.validate(PluginTool.SET_INPUTS, args) { error("Unexpected stage read") }
        assertTrue(accepted.getJSONObject("values").get("fraction") is BigDecimal)
        assertEquals(pluginInputFingerprintPayload(values), pluginInputFingerprintPayload(accepted.getJSONObject("values")))
    }

    @Test fun rejectsInvalidPluginAndAppArgumentsBeforeDispatch() {
        val invalid = listOf(
            PluginTool.SET_THEME to JSONObject().put("request_id", "x").put("mode", "sepia"),
            PluginTool.STATUS to JSONObject().put("plugin_id", "../outside"),
            PluginTool.GET_INPUTS to JSONObject().put("plugin_id", "example").put("projection", "secret"),
            PluginTool.RECEIPT to JSONObject().put("request_id", "x").put("extra", true),
            PluginTool.SET_INPUTS to JSONObject().put("request_id", "x").put("plugin_id", "example")
                .put("values", JSONObject().put("nested", JSONObject())),
        )
        invalid.forEach { (tool, arguments) ->
            try {
                ControlToolCatalog.validate(tool, arguments) { error("Unexpected stage read") }
                fail("Accepted invalid ${tool.wireName}")
            } catch (_: McpTool.InvalidArguments) { }
        }
    }

    @Test fun stagedValidatorUsesTheAuthorizedReaderInsteadOfAppOnlyValidation() {
        val args = JSONObject().put("request_id", "staged")
            .put("plugin_id", MIUI_RETENTION_ID)
            .put("installation_id", "196994f6-1773-4dce-891e-3c363b7cd361")
            .put("boot_id", "062d71dc-f4d2-4139-9b68-eb97d242d7e8")
            .put("journal_sha256", "b".repeat(64))
            .put("predecessor_sha256", MIUI_INVENTORY_PACKAGE)
            .put("sha256", LOCAL_MIUI_ZIP_SHA256).put("source_commit", LOCAL_MIUI_SOURCE_COMMIT)
            .put("zip_source", "reviewed_stage")
        var reads = 0
        try {
            ControlToolCatalog.validate(PluginTool.LOCAL_MIUI, args) { digest ->
                assertEquals(LOCAL_MIUI_ZIP_SHA256, digest)
                reads++
                throw java.io.FileNotFoundException("Reviewed staging absent")
            }
            fail("Missing reviewed artifact accepted")
        } catch (_: McpTool.InvalidArguments) { }
        assertEquals(1, reads)
        ControlToolCatalog.validate(PluginTool.RECEIPT, JSONObject().put("request_id", "staged")) {
            error("Receipt inspection must not require or replay its source")
        }
    }
}
