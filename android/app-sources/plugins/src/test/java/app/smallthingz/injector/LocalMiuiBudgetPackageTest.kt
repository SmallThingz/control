package app.smallthingz.injector

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipInputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal fun reviewedArtifact(variable: String): ByteArray {
    val path = System.getenv(variable)
    org.junit.Assume.assumeTrue("External reviewed artifact required: $variable", path != null)
    return File(requireNotNull(path)).readBytes()
}

class LocalMiuiBudgetPackageTest {
    @get:Rule val temp = TemporaryFolder()
    private val generation = "1aa5c79c-f824-4392-8b87-c99dd214a14c"
    private val boot = "dac16002-aabd-405f-a24f-8d58874e68a0"
    private val journal = "a".repeat(64)
    private val budget = requireNotNull(reviewedLocalMiuiPackage(BUDGET_MIUI_ZIP_SHA256))

    private fun bytes(reviewed: ReviewedLocalMiuiPackage): ByteArray =
        reviewedArtifact(if (reviewed == budget) "MIUI_BUDGET_ZIP" else "MIUI_REVIEWED_ZIP")

    private fun args(reviewed: ReviewedLocalMiuiPackage) = JSONObject()
        .put("plugin_id", MIUI_RETENTION_ID).put("installation_id", generation)
        .put("boot_id", boot).put("journal_sha256", journal).put("request_id", "budget-test")
        .put("predecessor_sha256", reviewed.predecessorSha256).put("sha256", reviewed.sha256)
        .put("source_commit", reviewed.sourceCommit).put("zip_source", "reviewed_stage")

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun plugin(reviewed: ReviewedLocalMiuiPackage): InstalledPlugin {
        val manifest = PluginManifest.parse("""{"id":"miui-activity-retention","name":"MIUI","version":"0.1.0",
            "description":"fixture","backend":"root","runtime":"shell",
            "hooks":{"run":"hook.sh","enable":"hook.sh","disable":"hook.sh","configure":"hook.sh"},
            "liveUpdate":{"fromSha256":"${reviewed.predecessorSha256}","inspect":"hook.sh"},
            "triggers":{"packageChanges":true,"intervalMinutes":15}}""")
        return InstalledPlugin(manifest, File(generation), File(boot), true, localProvenance =
            LocalPackageProvenance(reviewed.sha256, reviewed.sourceCommit, boot,
                reviewed.predecessorSha256, "reviewed-test", boot, journal))
    }

    /** Uses the same explicit artifact-fixture convention as the two historical package tests. */
    @Test fun exactCodeOnlyPackageBindsManifestPayloadAndSeparateAdmission() {
        val pin = REVIEWED_LOCAL_MIUI_CODE_ONLY_PACKAGES.single()
        val artifact = reviewedArtifact("MIUI_CODE_ONLY_ZIP")
        assertEquals(pin.size, artifact.size)
        assertEquals(pin.sha256, hash(artifact))
        val members = mutableMapOf<String, ByteArray>()
        ZipInputStream(artifact.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                assertFalse("Duplicate package member", members.containsKey(entry.name))
                members[entry.name] = zip.readBytes()
            }
        }
        assertEquals(pin.hookSha256, hash(members.getValue("hook.sh")))
        assertEquals(pin.payloadDigest, hash(members.getValue("payload.sha256")))
        val manifest = JSONObject(String(members.getValue("plugin.json"), Charsets.UTF_8))
        assertEquals(MIUI_RETENTION_ID, manifest.getString("id"))
        assertEquals(BUDGET_MIUI_ZIP_SHA256, manifest.getJSONObject("liveUpdate").getString("fromSha256"))
        for (line in String(members.getValue("payload.sha256"), Charsets.US_ASCII).trimEnd().lines()) {
            val fields = line.split("  ", limit = 2)
            assertEquals(2, fields.size)
            assertEquals(fields[0], hash(members.getValue(fields[1])))
        }
        val evidence = LocalMiuiCodeOnlyEvidence(generation, boot, "original-enable",
            "b".repeat(64), "c".repeat(64))
        val request = args(pin).put("code_only_pending_enable", evidence.toJson())
        val parsed = LocalMiuiHandoff.parse(request) { selected ->
            assertEquals(pin.sha256, selected); artifact
        }
        assertEquals(evidence, parsed.codeOnly)
        assertArrayEquals(artifact, parsed.bytes)
        assertThrows(IllegalArgumentException::class.java) {
            LocalMiuiHandoff.parse(args(pin)) { error("Code-only artifact is not an ordinary handoff") }
        }
        val corrupt = artifact.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) { LocalMiuiHandoff.parse(request) { corrupt } }
    }

    @Test fun historicalAndSuccessorBytesKeepTransportIndependentIdentity() {
        for (reviewed in REVIEWED_LOCAL_MIUI_PACKAGES) {
            val bytes = bytes(reviewed)
            val staged = LocalMiuiHandoff.parse(args(reviewed)) { selected ->
                assertEquals(reviewed.sha256, selected)
                bytes
            }
            val inlineArgs = args(reviewed).apply {
                remove("zip_source"); put("zip_base64", Base64.getEncoder().encodeToString(bytes))
            }
            val inline = LocalMiuiHandoff.parse(inlineArgs) { error("Inline must not read staging") }
            assertEquals(staged.fingerprint(), inline.fingerprint())
            assertArrayEquals(bytes, inline.bytes)
            assertEquals(reviewed.sha256, hash(bytes))
        }
    }

    @Test fun mixedReviewedFieldsAndNewPendingRecoveryFailBeforeArtifactRead() {
        val historical = REVIEWED_LOCAL_MIUI_PACKAGES.first()
        for (invalid in listOf(args(budget).put("source_commit", historical.sourceCommit),
            args(budget).put("predecessor_sha256", historical.predecessorSha256),
            args(budget).put("pending_recovery", LocalMiuiPendingRecovery(1600, 1651).toJson()))) {
            var reads = 0
            assertThrows(IllegalArgumentException::class.java) {
                LocalMiuiHandoff.parse(invalid) { reads++; bytes(budget) }
            }
            assertEquals(0, reads)
        }
    }

    @Test fun successorStillRequiresManagementBeforeReadingOrDispatch() {
        val wire = JSONObject().put("jsonrpc", "2.0").put("id", "budget-test").put("method", "tools/call")
            .put("params", JSONObject().put("name", "replace_local_miui").put("arguments", args(budget))
                .put("_meta", JSONObject().put("io.modelcontextprotocol/protocolVersion", "2026-07-28")
                    .put("io.modelcontextprotocol/clientCapabilities", JSONObject()))).toString()
        val response = handleStatusRpc(wire, false, { error("Unauthorized staged read") }) { _, _ ->
            error("Unauthorized dispatch")
        }
        assertEquals(-32003, JSONObject(response).getJSONObject("error").getInt("code"))
    }

    @Test fun eachArtifactUsesItsOwnBoundedFileAndCannotSubstituteTheOther() {
        val cache = temp.newFolder()
        val stage = File(cache, "miui-reviewed-stage").apply { mkdir() }
        for (reviewed in REVIEWED_LOCAL_MIUI_PACKAGES) {
            val file = LocalMiuiStagedZip.file(cache, reviewed.sha256)
            assertEquals(File(stage, "${reviewed.sha256}.zip"), file)
            file.writeBytes(bytes(reviewed))
            assertArrayEquals(bytes(reviewed), LocalMiuiStagedZip.read(cache, reviewed.sha256))
        }
        val file = LocalMiuiStagedZip.file(cache, budget.sha256)
        file.writeBytes(bytes(REVIEWED_LOCAL_MIUI_PACKAGES.first()))
        assertThrows(IllegalArgumentException::class.java) { LocalMiuiStagedZip.read(cache, budget.sha256) }
        for (size in listOf(budget.size - 1, budget.size, budget.size + 1)) {
            file.writeBytes(ByteArray(size))
            assertThrows(IllegalArgumentException::class.java) { LocalMiuiStagedZip.read(cache, budget.sha256) }
        }
        assertThrows(IllegalArgumentException::class.java) { LocalMiuiStagedZip.file(cache, "../other") }
    }

    @Test fun successorCannotFollowLinkedLeafOrParent() {
        val cache = temp.newFolder()
        val file = LocalMiuiStagedZip.file(cache, budget.sha256)
        file.parentFile.mkdir()
        val actual = temp.newFile().apply { writeBytes(bytes(budget)) }
        Files.createSymbolicLink(file.toPath(), actual.toPath())
        assertThrows(IllegalArgumentException::class.java) { LocalMiuiStagedZip.read(cache, budget.sha256) }
        val second = temp.newFolder()
        Files.createSymbolicLink(LocalMiuiStagedZip.file(second, budget.sha256).parentFile.toPath(), file.parentFile.toPath())
        assertThrows(IllegalArgumentException::class.java) { LocalMiuiStagedZip.read(second, budget.sha256) }
        assertArrayEquals(bytes(budget), actual.readBytes())
    }

    @Test fun intervalChecksBindActualPackageMembersForBothGenerations() {
        for (reviewed in REVIEWED_LOCAL_MIUI_PACKAGES) {
            val members = mutableMapOf<String, ByteArray>()
            ZipInputStream(bytes(reviewed).inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    members[entry.name] = zip.readBytes()
                }
            }
            assertEquals(reviewed.hookSha256, hash(members.getValue("hook.sh")))
            assertEquals(reviewed.payloadDigest, hash(members.getValue("payload.sha256")))
            assertEquals(reviewed.predecessorSha256,
                JSONObject(String(members.getValue("plugin.json"))).getJSONObject("liveUpdate").getString("fromSha256"))
            val script = PluginProcess.stageScript(generation, boot, "hook.sh", "shell", "interval", true,
                refreshChallenge = generation, localMiuiPackage = reviewed)
            assertTrue(script.contains("${reviewed.hookSha256}  hook.sh"))
            assertTrue(script.contains("${reviewed.payloadDigest}  payload.sha256"))
        }
    }

    @Test fun recoveryAndPredecessorMatchTheInstalledGenerationRatherThanHistoricalConstant() {
        for (reviewed in REVIEWED_LOCAL_MIUI_PACKAGES) {
            val current = plugin(reviewed)
            assertTrue(current.isReviewedLocalMiui())
            assertTrue(current.matchesLocalMiuiPredecessor(reviewed.sha256))
            assertFalse(current.matchesLocalMiuiPredecessor(reviewed.predecessorSha256))
            val recovery = MiuiRefreshRecovery(generation, reviewed.sha256, 13, boot, journal)
            assertTrue(recovery.matches(current))
            assertFalse(recovery.copy(packageSha256 = reviewed.predecessorSha256).matches(current))
            assertFalse(recovery.matches(current.copy(refreshSuppressed = true)))
            assertFalse(current.copy(localProvenance = current.localProvenance!!.copy(sourceCommit = "b".repeat(40)))
                .matchesLocalMiuiPredecessor(reviewed.sha256))
        }
    }
}
