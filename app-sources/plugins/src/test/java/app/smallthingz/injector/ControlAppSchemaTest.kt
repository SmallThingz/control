package app.smallthingz.injector

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class ControlAppSchemaTest {
    private fun args(vararg fields: Pair<String,Any>)=JSONObject().apply { fields.forEach { put(it.first,it.second) } }

    @Test fun newToolsCannotExpandExistingReadOnlyGrants() {
        for(tool in PluginTool.entries.filter { it.appTool }) {
            assertTrue(tool.needsManagement)
            val request=JSONObject().put("jsonrpc","2.0").put("id","test").put("method","tools/call")
                .put("params",JSONObject().put("name",tool.wireName).put("arguments",JSONObject())
                    .put("_meta",JSONObject().put("io.modelcontextprotocol/protocolVersion","2026-07-28")
                        .put("io.modelcontextprotocol/clientCapabilities",JSONObject())))
            var dispatched=false
            val response=JSONObject(handleStatusRpc(request.toString(),false) { _,_ -> dispatched=true;JSONObject() })
            assertEquals(-32003,response.getJSONObject("error").getInt("code"))
            assertFalse(dispatched)
            assertEquals(!tool.mutates,controlToolSchema(tool).getJSONObject("annotations").getBoolean("readOnlyHint"))
        }
    }

    @Test fun incidentsRequireExactBoundedIdsAndExplicitIdempotentAction() {
        val valid=args("request_id" to "case-1","incident_ids" to JSONArray(listOf(1,2)),
            "action" to "acknowledge")
        assertTrue(controlToolAccepts(PluginTool.EDIT_INCIDENTS,valid))
        assertFalse(controlToolAccepts(PluginTool.EDIT_INCIDENTS,JSONObject(valid.toString()).put("action","toggle")))
        assertFalse(controlToolAccepts(PluginTool.EDIT_INCIDENTS,JSONObject(valid.toString()).put("incident_ids",JSONArray(listOf(1.5)))))
        assertFalse(controlToolAccepts(PluginTool.EDIT_INCIDENTS,JSONObject(valid.toString()).put("incident_ids",JSONArray(List(101){1}))))
        assertFalse(controlToolAccepts(PluginTool.EDIT_INCIDENTS,JSONObject(valid.toString()).put("all",true)))
    }

    @Test fun exactIntegersRejectFractionOverflowAndNegativePagination() {
        assertNull(controlInteger(BigDecimal("1.2")))
        assertNull(controlInteger(BigDecimal("9223372036854775808")))
        assertEquals(20L,controlInteger(BigDecimal("20.0")))
        assertFalse(controlToolAccepts(PluginTool.INCIDENTS,args("offset" to -1)))
        assertFalse(controlToolAccepts(PluginTool.INCIDENTS,args("limit" to 21)))
        assertFalse(controlToolAccepts(PluginTool.INCIDENTS,args("limit" to "20")))
        assertTrue(controlToolAccepts(PluginTool.INCIDENTS,args("limit" to 20,"grouped" to false)))
    }

    @Test fun fingerprintIsStableButDifferentPermissionOrCatalogDoesNotReplay() {
        val a=args("request_id" to "one","permission" to "overlay")
        val b=args("permission" to "overlay","request_id" to "two")
        assertEquals(controlFingerprint(a),controlFingerprint(b))
        assertNotEquals(controlFingerprint(a),controlFingerprint(b.put("permission","root")))
        assertFalse(controlToolAccepts(PluginTool.REQUEST_PERMISSION,args("request_id" to "ok","permission" to "arbitrary")))
        assertFalse(controlToolAccepts(PluginTool.REMOVE_CATALOG,args("request_id" to "../bad","url" to "https://example.org/catalog")))
    }

    @Test fun textPagesPreserveSurrogatePairsAndDoNotRepeatTrailingData() {
        val value="a".repeat(2047)+"😀"+"z"
        val first=textChunk(value,JSONObject())
        assertEquals(2047,first.getInt("next_offset"))
        val next=textChunk(value,args("offset" to first.getInt("next_offset")))
        assertEquals(value,first.getString("text")+next.getString("text"))
        assertTrue(next.isNull("next_offset"))
        assertEquals("",textChunk(value,args("offset" to Int.MAX_VALUE)).getString("text"))
    }

    @Test fun boundedListsReportContinuationWithoutIntegerOverflow() {
        val values=(1..25).toList()
        val first=controlPage(values,JSONObject()) { JSONObject().put("id",it) }
        assertEquals(20,first.getJSONArray("items").length())
        assertEquals(20,first.getInt("next_offset"))
        val last=controlPage(values,args("offset" to 20)) { JSONObject().put("id",it) }
        assertEquals(5,last.getJSONArray("items").length())
        assertTrue(last.isNull("next_offset"))
        val beyond=controlPage(values,args("offset" to Int.MAX_VALUE)) { JSONObject().put("id",it) }
        assertEquals(0,beyond.getJSONArray("items").length())
        assertTrue(beyond.isNull("next_offset"))
    }
    @Test fun workflowRefusalsAndUnconfirmedEffectsNeverClaimSuccess() {
        assertEquals("succeeded",controlAutomationStatus("Setting already matches."))
        assertEquals("failed",controlAutomationStatus("Bring injector to the foreground to open the app."))
        assertEquals("unknown",controlAutomationStatus("The setting change could not be verified."))
        assertEquals("unknown",controlAutomationStatus("Setting applied. The result could not be saved."))
    }

    @Test fun applicationGridSchemaSeparatesSectionsAndBoundsQueries() {
        val a=args("plugin_id" to "sensor-blocker","section" to "system","query" to "maps")
        assertTrue(controlToolAccepts(PluginTool.APPLICATIONS,a))
        assertFalse(controlToolAccepts(PluginTool.APPLICATIONS,JSONObject(a.toString()).put("section","all")))
        assertFalse(controlToolAccepts(PluginTool.APPLICATIONS,JSONObject(a.toString()).put("query","x".repeat(256))))
    }

    @Test fun appToolsAcceptTheSamePluginIdLengthAsTheDomain() {
        val id = "p".repeat(96)
        assertTrue(PluginManifest.validId(id))
        assertTrue(controlToolAccepts(PluginTool.HISTORY, args("plugin_id" to id)))
        assertTrue(controlToolAccepts(PluginTool.INCIDENTS, args("plugin_id" to id)))
        assertFalse(controlToolAccepts(PluginTool.HISTORY, args("plugin_id" to id + "p")))
    }

    @Test fun listBudgetReturnsContinuationBeforeLargeNamesExhaustTransport() {
        val result=controlPage((1..20).toList(),JSONObject()) { JSONObject().put("name","a".repeat(1000)) }
        assertEquals(4,result.getJSONArray("items").length())
        assertEquals(4,result.getInt("next_offset"))
        assertEquals(20,result.getInt("total"))
    }
    @Test fun diagnosticChunksRespectUtf8BytesAndKeepCompleteEmoji() {
        val value="😀".repeat(1024)
        val first=textChunk(value,JSONObject())
        assertTrue(first.getString("text").toByteArray(Charsets.UTF_8).size<=2048)
        val second=textChunk(value,args("offset" to first.getInt("next_offset")))
        assertEquals(value,first.getString("text")+second.getString("text"))
    }
}
