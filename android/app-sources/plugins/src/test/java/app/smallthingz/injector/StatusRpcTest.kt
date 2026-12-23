package app.smallthingz.injector

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.math.BigDecimal

class StatusRpcTest {
    private fun reviewedStagedArguments(): JSONObject = JSONObject()
        .put("request_id", "reviewed-stage")
        .put("plugin_id", MIUI_RETENTION_ID)
        .put("installation_id", "196994f6-1773-4dce-891e-3c363b7cd361")
        .put("boot_id", "062d71dc-f4d2-4139-9b68-eb97d242d7e8")
        .put("journal_sha256", "b".repeat(64))
        .put("predecessor_sha256", MIUI_INVENTORY_PACKAGE)
        .put("sha256", LOCAL_MIUI_ZIP_SHA256)
        .put("source_commit", LOCAL_MIUI_SOURCE_COMMIT)
        .put("zip_source", "reviewed_stage")

    private fun reviewedTransportFixture(): ByteArray {
        val path = System.getenv("MIUI_REVIEWED_ZIP")
        org.junit.Assume.assumeTrue("MIUI_REVIEWED_ZIP fixture unavailable", path != null)
        return File(requireNotNull(path)).readBytes().also { assertEquals(30650, it.size) }
    }

    @Test fun stagedZipTransportPreservesInlineBytesRecoveryAndFingerprint() {
        val bytes = reviewedTransportFixture()
        for (pending in listOf(null, LocalMiuiPendingRecovery(1600, 1651))) {
            val staged = reviewedStagedArguments()
            if (pending != null) staged.put("pending_recovery", pending.toJson())
            val inline = JSONObject(staged.toString()).apply {
                remove("zip_source")
                put("zip_base64", java.util.Base64.getEncoder().encodeToString(bytes))
            }
            val inlineRequest = LocalMiuiHandoff.parse(inline)
            val stagedRequest = LocalMiuiHandoff.parse(staged) { bytes }
            org.junit.Assert.assertArrayEquals(inlineRequest.bytes, stagedRequest.bytes)
            assertEquals(inlineRequest.fingerprint(), stagedRequest.fingerprint())
            assertEquals(pending, stagedRequest.pendingRecovery)
            assertEquals(inlineRequest.pendingRecovery, stagedRequest.pendingRecovery)
            val wire = call("replace_local_miui", staged)
            assertTrue(wire.toByteArray(Charsets.UTF_8).size < 16 * 1024)
            val routed = JSONObject().put("op", "call")
                .put("provider", "app.smallthingz.injector/app.smallthingz.injector.ControlProvider")
                .put("route_ref", "a".repeat(32)).put("tool", "replace_local_miui").put("arguments", staged)
            assertTrue(routed.toString().toByteArray(Charsets.UTF_8).size < 16 * 1024)
            var loads = 0
            var dispatches = 0
            val response = handleStatusRpc(wire, true, { loads++; bytes }) { tool, accepted ->
                dispatches++
                assertEquals(PluginTool.LOCAL_MIUI, tool)
                assertEquals(staged.getString("request_id"), accepted.getString("request_id"))
                val parsed = LocalMiuiHandoff.parse(accepted) { bytes }
                org.junit.Assert.assertArrayEquals(bytes, parsed.bytes)
                assertEquals(inlineRequest.fingerprint(), parsed.fingerprint())
                assertEquals(pending, parsed.pendingRecovery)
                JSONObject().put("status", "succeeded")
            }
            success(response, "fixture-1")
            assertEquals(1, loads)
            assertEquals(1, dispatches)
            var inlineLoads = 0
            success(handleStatusRpc(call("replace_local_miui", inline), true, {
                inlineLoads++
                throw AssertionError("Inline request accessed staged reader")
            }) { _, accepted ->
                assertEquals(stagedRequest.fingerprint(), LocalMiuiHandoff.parse(accepted).fingerprint())
                JSONObject().put("status", "succeeded")
            }, "fixture-1")
            assertEquals(0, inlineLoads)
        }
    }

    @Test fun stagedZipRequiresManagementBeforeReaderAccess() {
        var loads = 0
        val response = handleStatusRpc(call("replace_local_miui", reviewedStagedArguments()), false, {
            loads++
            throw AssertionError("Read scope accessed staged artifact")
        }, ::unexpectedDispatch)
        assertError(response, -32003, "fixture-1")
        assertEquals(0, loads)
    }

    @Test fun receiptLookupIgnoresUnavailableStagedArtifact() {
        val args = JSONObject().put("request_id", "reviewed-stage")
        for (canManage in listOf(false, true)) {
            var loads = 0
            var dispatches = 0
            val response = handleStatusRpc(call("get_plugin_receipt", args), canManage, {
                loads++
                throw java.io.FileNotFoundException("Reviewed staging cache is absent")
            }) { tool, accepted ->
                dispatches++
                assertEquals(PluginTool.RECEIPT, tool)
                assertEquals(args.getString("request_id"), accepted.getString("request_id"))
                JSONObject().put("status", "unknown").put("request_id", accepted.getString("request_id"))
            }
            assertEquals("unknown", success(response, "fixture-1").getJSONObject("structuredContent").getString("status"))
            assertEquals(0, loads)
            assertEquals(1, dispatches)
        }
    }

    @Test fun stagedZipRejectsAmbiguousTransportPathsAndChangedPins() {
        val bytes = reviewedTransportFixture()
        val staged = reviewedStagedArguments()
        val invalid = listOf(
            JSONObject(staged.toString()).put("zip_base64", java.util.Base64.getEncoder().encodeToString(bytes)),
            JSONObject(staged.toString()).apply { remove("zip_source") },
            JSONObject(staged.toString()).put("zip_source", true),
            JSONObject(staged.toString()).put("zip_source", 1),
            JSONObject(staged.toString()).put("zip_source", JSONObject.NULL),
            JSONObject(staged.toString()).put("zip_source", JSONObject()),
            JSONObject(staged.toString()).put("zip_source", "reviewed_stage "),
            JSONObject(staged.toString()).put("zip_source", "/data/local/tmp/reviewed.zip"),
            JSONObject(staged.toString()).put("path", "/data/local/tmp/reviewed.zip"),
            JSONObject(staged.toString()).put("zip_path", "/data/local/tmp/reviewed.zip"),
            JSONObject(staged.toString()).put("staged_path", "/data/local/tmp/reviewed.zip"),
            JSONObject(staged.toString()).put("sha256", "a".repeat(64)),
            JSONObject(staged.toString()).put("source_commit", "a".repeat(40)),
            JSONObject(staged.toString()).put("predecessor_sha256", "a".repeat(64)),
        )
        for (args in invalid) {
            assertError(handleStatusRpc(call("replace_local_miui", args), true, { bytes }, ::unexpectedDispatch),
                -32602, "fixture-1")
        }
    }

    @Test fun stagedZipReadAndArtifactFailuresPreventDispatch() {
        val request = call("replace_local_miui", reviewedStagedArguments())
        val loaders: List<() -> ByteArray> = listOf(
            { throw java.io.FileNotFoundException("Reviewed staging cache is absent") },
            { throw java.io.IOException("Reviewed staging read failed") },
            { byteArrayOf() },
            { ByteArray(30650) },
        )
        for (loader in loaders) {
            var loads = 0
            assertError(handleStatusRpc(request, true, { loads++; loader() }, ::unexpectedDispatch),
                -32602, "fixture-1")
            assertEquals(1, loads)
        }
        assertError(handleStatusRpc(request, true, null, ::unexpectedDispatch), -32602, "fixture-1")
        assertError(handleStatusRpc(request, true, ::unexpectedDispatch), -32602, "fixture-1")
    }

    @Test fun transportsReviewedLocalMiuiZipWithinRpcLimit() {
        val path = System.getenv("MIUI_REVIEWED_ZIP")
        org.junit.Assume.assumeTrue("MIUI_REVIEWED_ZIP fixture unavailable", path != null)
        val bytes = File(requireNotNull(path)).readBytes()
        assertEquals(30650, bytes.size)
        val generation = "196994f6-1773-4dce-891e-3c363b7cd361"
        val boot = "062d71dc-f4d2-4139-9b68-eb97d242d7e8"
        val journal = "b".repeat(64)
        val args = JSONObject().put("request_id", "audited-local").put("plugin_id", MIUI_RETENTION_ID)
            .put("installation_id", generation).put("boot_id", boot).put("journal_sha256", journal)
            .put("predecessor_sha256", MIUI_INVENTORY_PACKAGE).put("sha256", LOCAL_MIUI_ZIP_SHA256)
            .put("source_commit", LOCAL_MIUI_SOURCE_COMMIT)
            .put("zip_base64", java.util.Base64.getEncoder().encodeToString(bytes))
        val wire = call("replace_local_miui", args)
        assertTrue(wire.toByteArray(Charsets.UTF_8).size <= 64 * 1024)
        var calls = 0
        val response = handleStatusRpc(wire, true) { tool, accepted ->
            calls++
            assertEquals(PluginTool.LOCAL_MIUI, tool)
            assertEquals("audited-local", accepted.getString("request_id"))
            assertEquals(MIUI_RETENTION_ID, accepted.getString("plugin_id"))
            val handoff = LocalMiuiHandoff.parse(accepted)
            assertEquals(generation, handoff.installationId)
            assertEquals(boot, handoff.bootId)
            assertEquals(journal, handoff.journalSha256)
            assertEquals(MIUI_INVENTORY_PACKAGE, handoff.predecessorSha256)
            assertEquals(LOCAL_MIUI_ZIP_SHA256, handoff.sha256)
            assertEquals(LOCAL_MIUI_SOURCE_COMMIT, handoff.sourceCommit)
            org.junit.Assert.assertArrayEquals(bytes, handoff.bytes)
            JSONObject().put("status", "succeeded")
        }
        assertEquals("succeeded", success(response, "fixture-1").getJSONObject("structuredContent").getString("status"))
        assertEquals(1, calls)
        val original = LocalMiuiHandoff.parse(args)
        assertEquals(null, original.pendingRecovery)
        args.put("pending_recovery", LocalMiuiPendingRecovery(1600, 1651).toJson())
        val pendingWire = call("replace_local_miui", args)
        assertTrue(pendingWire.toByteArray(Charsets.UTF_8).size <= 64 * 1024)
        success(handleStatusRpc(pendingWire, true) { _, accepted ->
            val pending = LocalMiuiHandoff.parse(accepted)
            assertEquals(LocalMiuiPendingRecovery(1600, 1651), pending.pendingRecovery)
            assertFalse(original.fingerprint() == pending.fingerprint())
            org.junit.Assert.assertArrayEquals(bytes, pending.bytes)
            JSONObject().put("status", "succeeded")
        }, "fixture-1")
        for (invalid in listOf(JSONObject.NULL, JSONObject(),
            LocalMiuiPendingRecovery(1600, 1651).toJson().put("unknown_enable_receipt_revision", 1652),
            LocalMiuiPendingRecovery(1600, 1651).toJson().put("force", true))) {
            args.put("pending_recovery", invalid)
            assertError(handleStatusRpc(call("replace_local_miui", args), true, ::unexpectedDispatch), -32602, "fixture-1")
        }
    }

    @Test fun localHandoffRejectsUnapprovedCallAndSubstitutedZip() {
        val uuid = "196994f6-1773-4dce-891e-3c363b7cd361"
        val args = JSONObject().put("request_id", "local").put("plugin_id", MIUI_RETENTION_ID)
            .put("installation_id", uuid).put("boot_id", uuid).put("journal_sha256", "a".repeat(64))
            .put("predecessor_sha256", MIUI_INVENTORY_PACKAGE).put("sha256", LOCAL_MIUI_ZIP_SHA256)
            .put("source_commit", LOCAL_MIUI_SOURCE_COMMIT).put("zip_base64", "YWJj")
        assertError(handleStatusRpc(call("replace_local_miui", args), false, ::unexpectedDispatch), -32003, "fixture-1")
        assertError(handleStatusRpc(call("replace_local_miui", args), true, ::unexpectedDispatch), -32602, "fixture-1")
    }

    @Test fun enableAcceptsOnlyExplicitCompleteMiuiRecoveryFromManagementCallers() {
        val id = "196994f6-1773-4dce-891e-3c363b7cd361"
        val proof = JSONObject().put("installation_id", id).put("package_sha256", "a".repeat(64))
            .put("failed_receipt_revision", 3).put("boot_id", id).put("journal_sha256", "b".repeat(64))
        val args = JSONObject().put("request_id", "reviewed").put("plugin_id", MIUI_RETENTION_ID)
            .put("recovery", proof)
        assertError(handleStatusRpc(call("enable_plugin", args), false, ::unexpectedDispatch), -32003, "fixture-1")
        val invalid = listOf(
            JSONObject(args.toString()).put("plugin_id", "other"),
            JSONObject(args.toString()).put("recovery", JSONObject.NULL),
            JSONObject(args.toString()).apply { getJSONObject("recovery").remove("boot_id") },
            JSONObject(args.toString()).apply { getJSONObject("recovery").put("force", true) },
            JSONObject(args.toString()).apply { getJSONObject("recovery").put("settled_active", "true") },
        )
        for (bad in invalid) {
            assertError(handleStatusRpc(call("enable_plugin", bad), true, ::unexpectedDispatch), -32602, "fixture-1")
        }
        success(handleStatusRpc(call("enable_plugin", args), true) { tool, accepted ->
            assertEquals(PluginTool.ENABLE, tool)
            assertEquals(3L, MiuiRefreshRecovery.parse(accepted.getJSONObject("recovery")).failedReceiptRevision)
            JSONObject().put("status", "running")
        }, "fixture-1")
        val extra = "additional_periodic_receipt_revisions"
        proof.put(extra, JSONArray(listOf(5, 4))).put("settled_active", true)
        success(handleStatusRpc(call("enable_plugin", args), true) { _, accepted ->
            val recovery = MiuiRefreshRecovery.parse(accepted.getJSONObject("recovery"))
            assertEquals(listOf(5L, 4L), recovery.additionalPeriodicReceiptRevisions)
            assertTrue(recovery.settledActive)
            JSONObject().put("status", "running")
        }, "fixture-1")
        for (invalidList in listOf(JSONArray(listOf(5, 5)), JSONArray(listOf(3)), JSONArray(listOf("5")), JSONObject.NULL)) {
            proof.put(extra, invalidList)
            assertError(handleStatusRpc(call("enable_plugin", args), true, ::unexpectedDispatch), -32602, "fixture-1")
        }
        args.remove("recovery")
        success(handleStatusRpc(call("enable_plugin", args), true) { tool, accepted ->
            assertEquals(PluginTool.ENABLE, tool)
            assertFalse(accepted.has("recovery"))
            JSONObject().put("status", "running")
        }, "fixture-1")
    }

    @Test fun replacementRequiresManagementCompletePinGenerationAndReviewedManifest() {
        val args = JSONObject().put("request_id", "replace-1").put("plugin_id", "fixture")
            .put("installation_id", "196994f6-1773-4dce-891e-3c363b7cd361")
            .put("release", GithubReleasePin("https://github.com/example/plugins", "a".repeat(40),
                "release", "fixture.zip", "b".repeat(64), "plugin.json").toJson())
            .put("manifest", JSONObject("""{"id":"fixture","name":"Fixture","version":"0.1.0",
                "description":"Fixture","backend":"app","runtime":"shell","hooks":{"run":"run.sh"}}"""))
        assertError(handleStatusRpc(call("replace_plugin", args), false, ::unexpectedDispatch), -32003, "fixture-1")
        for (field in listOf("installation_id", "release", "manifest")) {
            val missing = JSONObject(args.toString()).apply { remove(field) }
            assertError(handleStatusRpc(call("replace_plugin", missing), true, ::unexpectedDispatch), -32602, "fixture-1")
        }
        for (field in listOf("repository", "commit", "tag", "asset", "sha256", "manifestPath")) {
            val missing = JSONObject(args.toString()).apply { getJSONObject("release").remove(field) }
            assertError(handleStatusRpc(call("replace_plugin", missing), true, ::unexpectedDispatch), -32602, "fixture-1")
        }
        val invalid = listOf(
            JSONObject(args.toString()).put("installation_id", "latest"),
            JSONObject(args.toString()).put("force", true),
            JSONObject(args.toString()).apply { getJSONObject("release").put("sha256", "unchecked") },
            JSONObject(args.toString()).apply { getJSONObject("release").put("url", "https://example.com/unpinned.zip") },
            JSONObject(args.toString()).apply { getJSONObject("manifest").put("id", "other") },
        )
        invalid.forEach { assertError(handleStatusRpc(call("replace_plugin", it), true, ::unexpectedDispatch), -32602, "fixture-1") }
        success(handleStatusRpc(call("replace_plugin", args), true) { tool, accepted ->
            assertEquals(PluginTool.REPLACE, tool)
            assertEquals(null, tool.runtimeEvent)
            assertEquals("fixture", ControlReplacement.parse(accepted).manifest.id)
            JSONObject().put("status", "succeeded")
        }, "fixture-1")
    }

    @Test fun publicStatusExposesTheInstalledGenerationNeededForVerification() {
        val generation = "196994f6-1773-4dce-891e-3c363b7cd361"
        val manifest = PluginManifest.parse("""{
            "id":"battery-charge-limit","name":"Battery","version":"0.1.0","description":"Charge window",
            "backend":"root","runtime":"shell","hooks":{"enable":"hook.sh","disable":"hook.sh"},
            "session":{"protocol":"stdin-lease-v1","hook":"hook.sh"}
        }""")
        val plugin = InstalledPlugin(manifest, File("objects", generation), File("states", "different-state"),
            enabled = true, approvalId = "different-approval")
        val response = handleStatusRpc(call("get_plugin_status", JSONObject().put("plugin_id", manifest.id)), false) { tool, _ ->
            assertEquals(PluginTool.STATUS, tool)
            plugin.publicStatus()
        }
        val status = success(response, "fixture-1").getJSONObject("structuredContent")
        assertEquals(manifest.id, status.getString("plugin_id"))
        assertEquals(generation, status.getString("installation_id"))
        val local = plugin.copy(localProvenance = LocalPackageProvenance(LOCAL_MIUI_ZIP_SHA256,
            LOCAL_MIUI_SOURCE_COMMIT, generation, MIUI_INVENTORY_PACKAGE, "private-key", generation, "a".repeat(64)))
        assertFalse(local.publicStatus().has("local_provenance"))
        val detailed = local.publicStatus(includeSource = true)
        assertFalse(detailed.has("source_pin"))
        val provenance = detailed.getJSONObject("local_provenance")
        assertEquals(setOf("sha256", "source_commit", "predecessor_sha256", "predecessor_generation"),
            provenance.keys().asSequence().toSet())
        assertEquals(LOCAL_MIUI_ZIP_SHA256, provenance.getString("sha256"))
        assertEquals(LOCAL_MIUI_SOURCE_COMMIT, provenance.getString("source_commit"))
        assertEquals(MIUI_INVENTORY_PACKAGE, provenance.getString("predecessor_sha256"))
        assertEquals(generation, provenance.getString("predecessor_generation"))
    }

    @Test fun verifiesOnlyAnExactBatteryGenerationWithManagementApproval() {
        val generation = "196994f6-1773-4dce-891e-3c363b7cd361"
        val args = JSONObject().put("plugin_id", "battery-charge-limit").put("installation_id", generation)
            .put("request_id", "verify-1")
        val name = "verify_plugin_restoration"
        assertError(handleStatusRpc(call(name, args), false, ::unexpectedDispatch), -32003, "fixture-1")
        for ((field, value) in listOf("installation_id" to "latest", "plugin_id" to "demo", "nonce" to generation)) {
            val invalid = JSONObject(args.toString()).put(field, value)
            assertError(handleStatusRpc(call(name, invalid), true, ::unexpectedDispatch), -32602, "fixture-1")
        }
        val response = handleStatusRpc(call(name, args), true) { tool, accepted ->
            assertEquals(PluginTool.VERIFY_RESTORATION, tool)
            assertEquals(null, tool.runtimeEvent)
            assertEquals(generation, accepted.getString("installation_id"))
            JSONObject().put("status", "running")
        }
        assertEquals("running", success(response, "fixture-1").getJSONObject("structuredContent").getString("status"))
    }

    @Test fun inputProjectionIsOptionalStrictAndReadOnly() {
        for (projection in listOf("all", "schema", "values")) {
            val response = handleStatusRpc(call("get_plugin_inputs", JSONObject().put("plugin_id", "demo")
                .put("projection", projection)), false) { tool, args ->
                assertEquals(PluginTool.GET_INPUTS, tool)
                assertEquals(projection, args.getString("projection"))
                JSONObject().put("plugin_id", "demo")
            }
            success(response, "fixture-1")
        }
        for (projection in listOf(JSONObject.NULL, true, 1, JSONObject(), "unknown")) {
            assertError(handleStatusRpc(call("get_plugin_inputs", JSONObject().put("plugin_id", "demo")
                .put("projection", projection)), false, ::unexpectedDispatch), -32602, "fixture-1")
        }
        val listed = success(handleStatusRpc(request("tools/list"), false, ::unexpectedDispatch), "fixture-1")
            .getJSONArray("tools")
        val tool = (0 until listed.length()).map(listed::getJSONObject).single { it.getString("name") == "get_plugin_inputs" }
        val schema = tool.getJSONObject("inputSchema")
        assertEquals("[\"plugin_id\"]", schema.getJSONArray("required").toString())
        assertEquals("all", schema.getJSONObject("properties").getJSONObject("projection").getString("default"))
    }

    @Test fun aProjectionStillHonorsTheTransportLimit() {
        val request = call("get_plugin_inputs", JSONObject().put("plugin_id", "demo").put("projection", "schema"))
        val response = handleStatusRpc(request, false) { _, _ ->
            JSONObject().put("schema", JSONObject().put("label", "x".repeat(70000)))
        }
        assertTrue(response.toByteArray().size <= 65536)
        assertError(response, -32603, "fixture-1")
    }

    @Test
    fun discoversPinnedRevisionAndToolsCapability() {
        val result = success(handleStatusRpc(request("server/discover"), false, ::unexpectedDispatch), "fixture-1")
        val versions = result.getJSONArray("supportedVersions")
        assertEquals(1, versions.length())
        assertEquals("2026-07-28", versions.getString(0))
        val capabilities = result.getJSONObject("capabilities")
        assertEquals(1, capabilities.length())
        assertEquals(0, capabilities.getJSONObject("tools").length())
        assertPrivateCacheHints(result)
    }

    @Test
    fun listsToolsForTheApprovedScope() {
        fun tools(canManage: Boolean): List<JSONObject> {
            val collected = mutableListOf<JSONObject>()
            var cursor: String? = null
            do {
                val wire = handleStatusRpc(request("tools/list", 42) { cursor?.let { put("cursor",it) } },
                    canManage, ::unexpectedDispatch)
                assertTrue(wire.toByteArray().size < 12 * 1024)
                val result = success(wire, 42)
                assertPrivateCacheHints(result)
                val page = result.getJSONArray("tools")
                assertTrue(page.length() in 1..6)
                collected += List(page.length()) { page.getJSONObject(it) }
                cursor = result.opt("nextCursor") as? String
                assertTrue(collected.size <= PluginTool.entries.size)
            } while (cursor != null)
            return collected
        }
        assertEquals(listOf("list_plugins", "get_plugin_status", "get_plugin_receipt", "get_plugin_inputs"),
            tools(false).map { it.getString("name") })
        assertEquals(PluginTool.entries.map { it.wireName }, tools(true).map { it.getString("name") })
        for (tool in tools(true)) {
            val input = tool.getJSONObject("inputSchema")
            assertFalse(input.getBoolean("additionalProperties"))
            if (!tool.getJSONObject("annotations").getBoolean("readOnlyHint")) {
                assertTrue(input.getJSONArray("required").toString().contains("request_id"))
            }
        }
        val setInputs = tools(true).single { it.getString("name") == "set_plugin_inputs" }
        val schema = setInputs.getJSONObject("inputSchema")
        assertEquals("object", schema.getJSONObject("properties").getJSONObject("values").getString("type"))
        assertEquals(listOf("request_id", "plugin_id", "values"), schema.getJSONArray("required").let { required ->
            List(required.length()) { required.getString(it) }
        })
        val annotations = setInputs.getJSONObject("annotations")
        assertFalse(annotations.getBoolean("readOnlyHint"))
        assertTrue(annotations.getBoolean("openWorldHint"))
        assertTrue(setInputs.getString("description").contains("configure hook"))
    }

    @Test fun toolPaginationRejectsWrongScopeAndMalformedCursors() {
        val page = success(handleStatusRpc(request("tools/list"),true,::unexpectedDispatch),"fixture-1")
        val cursor = page.getString("nextCursor")
        assertError(handleStatusRpc(request("tools/list") { put("cursor",cursor) },false,::unexpectedDispatch),-32602,"fixture-1")
        for (bad in listOf("injector-tools-v3-manage-0","injector-tools-v3-manage-01",
            "injector-tools-v3-manage-999","injector-tools-v3-manage-1.2",
            "injector-tools-v2-manage-6",JSONObject.NULL)) {
            assertError(handleStatusRpc(request("tools/list") { put("cursor",bad) },true,::unexpectedDispatch),-32602,"fixture-1")
        }
    }

    @Test
    fun readsPluginInputsWithReadApproval() {
        val response = handleStatusRpc(call("get_plugin_inputs", JSONObject().put("plugin_id", "demo")), false) { tool, args ->
            assertEquals(PluginTool.GET_INPUTS, tool)
            assertEquals("demo", args.getString("plugin_id"))
            JSONObject().put("schema", JSONObject().put("inputs", JSONArray()))
                .put("values", JSONObject().put("gain", 5))
        }
        val payload = success(response, "fixture-1").getJSONObject("structuredContent")
        assertTrue(payload.has("schema"))
        assertEquals(5, payload.getJSONObject("values").getInt("gain"))
    }

    @Test
    fun savesOnlyUnderManagementAndPassesTypedValuesToDispatch() {
        val args = JSONObject("""{"plugin_id":"demo","request_id":"save-1","values":{"gain":1.25,"enabled":false,"mode":"quiet"}}""")
        val request = call("set_plugin_inputs", args)
        assertError(handleStatusRpc(request, false, ::unexpectedDispatch), -32003, "fixture-1")
        val response = handleStatusRpc(request, true) { tool, submitted ->
            assertEquals(PluginTool.SET_INPUTS, tool)
            assertEquals(null, tool.runtimeEvent)
            assertEquals("save-1", submitted.getString("request_id"))
            val values = submitted.getJSONObject("values")
            assertEquals(BigDecimal("1.25"), values.get("gain"))
            assertEquals(false, values.get("enabled"))
            assertEquals("quiet", values.get("mode"))
            JSONObject().put("request_id", "save-1").put("status", "succeeded")
        }
        assertFalse(success(response, "fixture-1").getBoolean("isError"))

        for (invalid in listOf(
            """{"plugin_id":"demo","values":{}}""",
            """{"plugin_id":"demo","request_id":"save-1"}""",
            """{"plugin_id":"demo","request_id":"save-1","values":[]}""",
            """{"plugin_id":"demo","request_id":"save-1","values":{"gain":null}}""",
        )) {
            assertError(handleStatusRpc(call("set_plugin_inputs", JSONObject(invalid)), true, ::unexpectedDispatch),
                -32602, "fixture-1")
        }
    }

    @Test
    fun fingerprintsEquivalentInputObjectsAndDistinguishesDifferentEdits() {
        fun fingerprint(values: String): String {
            var payload = ""
            val request = call("set_plugin_inputs", JSONObject().put("plugin_id", "demo")
                .put("request_id", "save-1").put("values", JSONObject()))
                .replace("\"values\":{}", "\"values\":$values")
            val response = handleStatusRpc(request, true) { _, args ->
                payload = pluginInputFingerprintPayload(args.getJSONObject("values"))
                JSONObject()
            }
            success(response, "fixture-1")
            return payload
        }
        val original = fingerprint("""{"gain":2,"mode":"quiet"}""")
        assertEquals(original, fingerprint("""{"mode":"quiet","gain":2.00}"""))
        assertFalse(original == fingerprint("""{"gain":"2","mode":"quiet"}"""))
        assertFalse(original == fingerprint("""{"gain":3,"mode":"quiet"}"""))
    }

    @Test
    fun dispatchesAValidReadAndReturnsStructuredContent() {
        val result = success(handleStatusRpc(fixtureCall, false) { tool, args ->
            assertEquals(PluginTool.LIST, tool)
            assertEquals(0, args.length())
            JSONObject().put("plugins", JSONArray().put(JSONObject().put("plugin_id", "demo")))
        }, "fixture-1")
        assertFalse(result.getBoolean("isError"))
        val snapshot = result.getJSONObject("structuredContent")
        assertEquals("demo", snapshot.getJSONArray("plugins").getJSONObject(0).getString("plugin_id"))
        assertEquals(snapshot.toString(), result.getJSONArray("content").getJSONObject(0).getString("text"))
    }

    @Test
    fun rejectsDirectMutationWithReadApprovalAndRechecksAtDispatch() {
        for (tool in listOf(PluginTool.ENABLE, PluginTool.RUN)) {
            val mutation = call(tool.wireName, JSONObject().put("plugin_id", "example").put("request_id", "start-1"))
            assertError(handleStatusRpc(mutation, false, ::unexpectedDispatch), -32003, "fixture-1")
            assertError(handleStatusRpc(mutation, true) { dispatched, args ->
                assertEquals(tool, dispatched)
                assertEquals("start-1", args.getString("request_id"))
                null
            }, -32003, "fixture-1")
        }
    }

    @Test
    fun requiresAnExplicitRequestIdAndExactlyOneInstallSource() {
        val key = JSONObject().put("request_id", "install-1")
        for (invalid in listOf(JSONObject(), key, JSONObject(key.toString()).put("package_url", JSONObject.NULL),
            JSONObject(key.toString()).put("zip_base64", "YQ==").put("package_url", "https://example.com/p.zip"),
            JSONObject().put("request_id", "spaces forbidden").put("zip_base64", "YQ=="),
        )) {
            assertError(handleStatusRpc(call("install_plugin", invalid), true, ::unexpectedDispatch), -32602, "fixture-1")
        }
        val response = handleStatusRpc(call("install_plugin", key.put("zip_base64", "YQ==")), true) { tool, args ->
            assertEquals(PluginTool.INSTALL, tool)
            assertEquals("install-1", args.getString("request_id"))
            JSONObject().put("request_id", "install-1").put("status", "unknown")
        }
        val result = success(response, "fixture-1")
        assertTrue(result.getBoolean("isError"))
        assertEquals("unknown", result.getJSONObject("structuredContent").getString("status"))
    }

    @Test
    fun preservesIdsWithoutNumberCoercionOrReescaping() {
        for (rawId in listOf("9223372036854775808", "-0", "\"fixture\\/\\u0022\"")) {
            val source = listRequestWithId(rawId)
            val response = handleStatusRpc(source, false, ::unexpectedDispatch)
            assertTrue(response.contains(""""id":$rawId,"""))
            assertTrue(JSONObject(response).has("result"))
        }
    }

    @Test
    fun rejectsMalformedJsonAndAmbiguousKeysBeforeDispatch() {
        for (source in listOf(
            "",
            "{",
            "$fixtureCall {}",
            "$fixtureCall\u0000",
            """{'jsonrpc':'2.0'}""",
            fixtureCall.replace("\"arguments\":{}", "\"arguments\":{,}"),
            fixtureCall.replace("\"arguments\":{}", "\"arguments\":{/*comment*/}"),
            fixtureCall.replace("\"id\":\"fixture-1\"", "\"id\":1,\"\\u0069d\":2"),
            fixtureCall.replace("\"arguments\":{}", "\"arguments\":" + "[".repeat(40) + "]".repeat(40)),
        )) {
            assertError(handleStatusRpc(source, false, ::unexpectedDispatch), -32700, JSONObject.NULL)
        }
    }

    @Test
    fun rejectsBatchesNotificationsAndInvalidRequestIds() {
        for (source in listOf("[$fixtureCall]", "true", fixtureCall.replace("\"id\":\"fixture-1\",", ""))) {
            assertError(handleStatusRpc(source, false, ::unexpectedDispatch), -32600, JSONObject.NULL)
        }
        for (rawId in listOf("null", "true", "{}", "[]", "1.5")) {
            assertError(handleStatusRpc(listRequestWithId(rawId), false, ::unexpectedDispatch), -32600, JSONObject.NULL)
        }
        val wrongVersion = fixtureCall.replace("\"jsonrpc\":\"2.0\"", "\"jsonrpc\":2.0")
        assertError(handleStatusRpc(wrongVersion, false, ::unexpectedDispatch), -32600, "fixture-1")
    }

    @Test
    fun validatesMetadataAndReportsUnsupportedVersions() {
        val base = JSONObject(fixtureCall)
        base.remove("params")
        assertError(handleStatusRpc(base.toString(), false, ::unexpectedDispatch), -32602, "fixture-1")
        base.put("params", JSONArray())
        assertError(handleStatusRpc(base.toString(), false, ::unexpectedDispatch), -32602, "fixture-1")
        for (meta in listOf(JSONObject.NULL, JSONArray(), JSONObject(),
            JSONObject(clientMeta).put("io.modelcontextprotocol/protocolVersion", 2026),
            JSONObject(clientMeta).put("io.modelcontextprotocol/clientCapabilities", JSONArray()),
            JSONObject(clientMeta).put("io.modelcontextprotocol/clientInfo", JSONObject().put("name", "control")),
        )) {
            val source = request("tools/list") { put("_meta", meta) }
            assertError(handleStatusRpc(source, false, ::unexpectedDispatch), -32602, "fixture-1")
        }

        val source = fixtureCall.replace("2026-07-28", "2025-11-25")
        val error = assertError(handleStatusRpc(source, false, ::unexpectedDispatch), -32022, "fixture-1")
        val data = error.getJSONObject("data")
        assertEquals("2025-11-25", data.getString("requested"))
        assertEquals("2026-07-28", data.getJSONArray("supported").getString(0))
    }

    @Test
    fun rejectsUnlistedMethodsToolsAndParametersWithoutReadingStatus() {
        for (method in listOf("initialize", "get_tweak_status", "resources/read", "exec", "notifications/initialized")) {
            assertError(handleStatusRpc(request(method), false, ::unexpectedDispatch), -32601, "fixture-1")
        }
        for (source in listOf(
            request("tools/list") { put("cursor", "unknown") },
            request("server/discover") { put("command", "settings put") },
            request("tools/call") { put("name", "set_tweak_status") },
            request("tools/call") { put("name", "shell") },
            request("tools/call") { put("name", true) },
            fixtureCall.replace("\"arguments\":{}", "\"arguments\":null"),
            fixtureCall.replace("\"arguments\":{}", "\"arguments\":[]"),
            fixtureCall.replace("\"arguments\":{}", """"arguments":{"command":"settings put"}"""),
            fixtureCall.replace("\"arguments\":{}", """"arguments":{},"requestState":"replay""""),
        )) {
            assertError(handleStatusRpc(source, false, ::unexpectedDispatch), -32602, "fixture-1")
        }
    }

    @Test
    fun redactsDispatchFailures() {
        val failure = handleStatusRpc(fixtureCall, false) { _, _ -> error("private failure details") }
        assertError(failure, -32603, "fixture-1")
        assertFalse(failure.contains("private failure details"))
    }

    @Test
    fun boundsRequestAndResponseInUtf8Bytes() {
        val limit = 64 * 1024
        val shortRequest = request("tools/list")
        val paddedRequest = shortRequest + " ".repeat(limit - shortRequest.toByteArray().size)
        success(handleStatusRpc(paddedRequest, false, ::unexpectedDispatch), "fixture-1")

        val idBudget = limit - listRequestWithId("\"\"").toByteArray().size
        val id = "\u00e9".repeat(idBudget / 2) + "x".repeat(idBudget % 2)
        val atLimit = listRequestWithId("\"$id\"")
        assertEquals(limit, atLimit.toByteArray().size)
        val response = handleStatusRpc(atLimit, false, ::unexpectedDispatch)
        assertError(response, -32603, id)
        assertTrue(response.toByteArray().size <= limit)
        assertError(handleStatusRpc("$atLimit ", false, ::unexpectedDispatch), -32600, JSONObject.NULL)
    }

    @Test
    fun verboseHookReceiptRetainsStatusAndBoundedOutput() {
        for (output in listOf("\u0000".repeat(65536), "x".repeat(4095) + "\uD83D\uDE00" + "tail")) {
            val response = handleStatusRpc(call("get_plugin_receipt", JSONObject().put("request_id", "run-1")), false) { _, _ ->
                JSONObject().put("request_id", "run-1").put("status", "succeeded").withReceiptMessage(output)
            }
            assertTrue(response.toByteArray(Charsets.UTF_8).size < 65536)
            val result = success(response, "fixture-1")
            val receipt = result.getJSONObject("structuredContent")
            assertEquals("succeeded", receipt.getString("status"))
            assertTrue(receipt.getBoolean("message_truncated"))
            val preview = receipt.getString("message")
            assertTrue(output.startsWith(preview))
            assertTrue(preview.length <= 4096)
            assertFalse(preview.last().isHighSurrogate())
        }
    }

    private fun success(response: String, id: Any): JSONObject {
        val reply = JSONObject(response)
        assertEquals("2.0", reply.getString("jsonrpc"))
        assertEquals(id, reply.get("id"))
        assertFalse(reply.has("error"))
        val result = reply.getJSONObject("result")
        assertEquals("complete", result.getString("resultType"))
        val server = result.getJSONObject("_meta").getJSONObject("io.modelcontextprotocol/serverInfo")
        assertEquals("app.smallthingz.injector", server.getString("name"))
        assertEquals("0.1.0", server.getString("version"))
        return result
    }

    private fun assertError(response: String, code: Int, id: Any): JSONObject {
        val reply = JSONObject(response)
        assertEquals("2.0", reply.getString("jsonrpc"))
        assertEquals(id, reply.get("id"))
        assertFalse(reply.has("result"))
        val error = reply.getJSONObject("error")
        assertEquals(code, error.getInt("code"))
        assertTrue(error.getString("message").isNotEmpty())
        return error
    }

    private fun assertPrivateCacheHints(result: JSONObject) {
        assertEquals(0, result.getInt("ttlMs"))
        assertEquals("private", result.getString("cacheScope"))
    }

    private fun request(method: String, id: Any = "fixture-1", params: JSONObject.() -> Unit = {}): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method)
            .put("params", JSONObject().put("_meta", JSONObject(clientMeta)).apply(params)).toString()

    private fun listRequestWithId(rawId: String) =
        """{"jsonrpc":"2.0","id":$rawId,"method":"tools/list","params":{"_meta":$clientMeta}}"""

    private fun unexpectedDispatch(tool: PluginTool, args: JSONObject): JSONObject =
        throw AssertionError("Unexpected dispatch of $tool with $args")

    private fun call(tool: String, arguments: JSONObject) = request("tools/call") {
        put("name", tool)
        put("arguments", arguments)
    }

    private val clientMeta = """{"io.modelcontextprotocol/protocolVersion":"2026-07-28","io.modelcontextprotocol/clientCapabilities":{},"io.modelcontextprotocol/clientInfo":{"name":"control","version":"0.1.0"}}"""

    private val fixtureCall = """{"jsonrpc":"2.0","id":"fixture-1","method":"tools/call","params":{"name":"list_plugins","arguments":{},"_meta":$clientMeta}}"""

}
