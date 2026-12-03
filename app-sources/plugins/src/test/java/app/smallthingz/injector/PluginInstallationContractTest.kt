package app.smallthingz.injector

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginInstallationContractTest {
    @get:Rule val temp = TemporaryFolder()

    private fun archive(default: String = ""): ByteArray {
        val manifest = JSONObject("""{"id":"contract","name":"Contract","version":"0.1.0","description":"Fixture",
            "backend":"app","runtime":"shell","hooks":{"run":"run.sh"},
            "ui":{"inputs":[{"id":"note","label":"Note","type":"text","default":""}]}}""")
        manifest.getJSONObject("ui").getJSONArray("inputs").getJSONObject(0).put("default", default)
        assertTrue(manifest.toString().toByteArray().size < 65536)
        return ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                for ((name, content) in listOf("plugin.json" to manifest.toString(), "run.sh" to "exit 0")) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(content.toByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray()
    }

    @Test fun rejectsOversizedDefaultsBeforePublishingOrReplacing() {
        val store = PluginStore(temp.newFolder())
        assertThrows(IllegalArgumentException::class.java) { store.install(archive("x".repeat(40000)).inputStream()) }
        assertTrue(store.list().isEmpty())
        val old = store.install(archive().inputStream())
        for (default in listOf("x".repeat(40000), "\u00e9".repeat(16379))) {
            assertTrue(JSONObject().put("note", default).toString().toByteArray().size > 32768)
            assertThrows(IllegalArgumentException::class.java) {
                store.install(archive(default).inputStream(), replace = true)
            }
            assertEquals(old, store.get("contract"))
            assertEquals("", PluginInputs.load(old).getString("note"))
        }
    }

    @Test fun acceptsExactlyFittingUtf8Defaults() {
        val value = "\u00e9".repeat(16378) + "x"
        assertEquals(32768, JSONObject().put("note", value).toString().toByteArray().size)
        val store = PluginStore(temp.newFolder())
        val plugin = store.install(archive(value).inputStream())
        assertEquals(value, PluginInputs.load(plugin).getString("note"))
        assertEquals(value, PluginInputs.reset(store, plugin)["note"])
    }

    @Test fun olderOversizedDefaultsDoNotHideInstalledPlugins() {
        val store = PluginStore(temp.newFolder())
        val installed = store.install(archive().inputStream())
        val manifest = File(installed.directory, "plugin.json")
        val old = JSONObject(manifest.readText())
        old.getJSONObject("ui").getJSONArray("inputs").getJSONObject(0).put("default", "x".repeat(40000))
        check(manifest.setWritable(true))
        manifest.writeText(old.toString())
        assertEquals(listOf("contract"), store.list().map { it.manifest.id })
        assertThrows(IllegalArgumentException::class.java) { PluginInputs.load(store.get("contract")!!) }
    }

    private fun readInputs(plugin: InstalledPlugin, projection: String? = null): JSONObject {
        val args = JSONObject().put("plugin_id", "contract")
        if (projection != null) args.put("projection", projection)
        val request = JSONObject("""{"jsonrpc":"2.0","id":"read","method":"tools/call","params":{
            "name":"get_plugin_inputs","arguments":{},
            "_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28",
            "io.modelcontextprotocol/clientCapabilities":{}}}}""")
        request.getJSONObject("params").put("arguments", args)
        val response = handleStatusRpc(request.toString(), false) { tool, submitted ->
            assertEquals(PluginTool.GET_INPUTS, tool)
            plugin.publicInputs(submitted.optString("projection", "all"))
        }
        assertTrue(response.toByteArray().size <= 65536)
        return JSONObject(response)
    }

    @Test fun largeSchemaAndValuesCanBeReadSeparatelyWithoutLoss() {
        val value = "\u00e9".repeat(16378) + "x"
        val store = PluginStore(temp.newFolder())
        val plugin = store.install(archive(value).inputStream())
        assertTrue(readInputs(plugin).getJSONObject("error").getString("message").contains("projection"))
        val schema = readInputs(plugin, "schema").getJSONObject("result").getJSONObject("structuredContent")
        val values = readInputs(plugin, "values").getJSONObject("result").getJSONObject("structuredContent")
        assertFalse(schema.has("values"))
        assertFalse(values.has("schema"))
        assertEquals(value, schema.getJSONObject("schema").getJSONArray("inputs").getJSONObject(0).getString("default"))
        assertEquals(value, values.getJSONObject("values").getString("note"))
    }

    @Test fun escapedValuesAreNeitherTruncatedNorDroppedFromCompactReplies() {
        val store = PluginStore(temp.newFolder())
        val plugin = store.install(archive().inputStream())
        val value = "\u0001".repeat(5000)
        PluginInputs.save(store, plugin, mapOf("note" to value))
        val result = readInputs(plugin).getJSONObject("result")
        assertEquals(value, result.getJSONObject("structuredContent").getJSONObject("values").getString("note"))
    }

    @Test fun savedInputsRemainReadableThroughTheRpcEnvelope() {
        val store = PluginStore(temp.newFolder())
        val plugin = store.install(archive().inputStream())
        val value = "x".repeat(32750)
        PluginInputs.save(store, plugin, mapOf("note" to value))
        assertEquals(32761, File(plugin.stateDirectory, ".injector-inputs.json").length())
        val request = """{"jsonrpc":"2.0","id":"read","method":"tools/call","params":{
            "name":"get_plugin_inputs","arguments":{"plugin_id":"contract"},
            "_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28",
            "io.modelcontextprotocol/clientCapabilities":{}}}}"""
        val response = handleStatusRpc(request, false) { tool, _ ->
            assertEquals(PluginTool.GET_INPUTS, tool)
            plugin.publicInputs()
        }
        assertTrue(response.toByteArray().size <= 65536)
        val reply = JSONObject(response)
        assertFalse(reply.toString().take(200), reply.has("error"))
        val result = reply.getJSONObject("result")
        assertEquals(value, result.getJSONObject("structuredContent").getJSONObject("values").getString("note"))
        assertTrue(result.getJSONArray("content").getJSONObject(0).getString("text").isNotBlank())
    }

    @Test fun knownRejectionsReturnFailedAndKeepInstalledInventory() {
        val store = PluginStore(temp.newFolder())
        val zip = temp.newFile()
        fun install() = installControlPackage(store, zip, "install",
            authorize = { publish -> ControlAccess.dispatchManagement({ ControlAccess.Scope.MANAGE }, publish) },
            unknown = { fail("Rejection was misclassified as unknown"); JSONObject() })
        zip.writeBytes(byteArrayOf(97)) // Valid base64 YQ==, invalid ZIP.
        assertEquals("failed", install().getString("status"))
        assertTrue(store.list().isEmpty())
        zip.writeBytes(archive())
        assertEquals("succeeded", install().getString("status"))
        val original = store.get("contract")
        assertEquals("failed", install().getString("status"))
        assertEquals(original, store.get("contract"))
    }

    @Test fun stagingFailuresBeforePublicationAreKnownFailures() {
        val root = temp.newFolder()
        val store = PluginStore(root)
        val zip = temp.newFile().apply { writeBytes(archive()) }
        fun install(file: File) = installControlPackage(store, file, "install",
            authorize = { fail("Publication should not be reached"); null },
            unknown = { fail("No publication was attempted"); JSONObject() })
        assertEquals("failed", install(File(root, "missing.zip")).getString("status"))
        // Only this test's empty store is removed, simulating loss of its staging directory.
        for (directory in root.listFiles().orEmpty()) check(directory.delete())
        check(root.delete())
        assertEquals("failed", install(zip).getString("status"))
    }

    @Test fun failureAfterPublicationKeepsTheUnknownReceipt() {
        val store = PluginStore(temp.newFolder())
        val zip = temp.newFile().apply { writeBytes(archive()) }
        val unknown = JSONObject().put("request_id", "install").put("status", "unknown")
        val reply = installControlPackage(store, zip, "install", authorize = { publish ->
            publish()
            throw IOException("Lost acknowledgement after publication")
        }, unknown = { unknown })
        assertSame(unknown, reply)
        assertNotNull(store.get("contract"))
        assertFalse(store.get("contract")!!.enabled)
    }

    @Test fun missingGrantCannotPublishOrApproveAnInstallation() {
        val store = PluginStore(temp.newFolder())
        val zip = temp.newFile().apply { writeBytes(archive()) }
        val result = installControlPackage(store, zip, "install",
            authorize = { publish -> ControlAccess.dispatchManagement({ null }, publish) },
            unknown = { fail("Revocation is not uncertain"); JSONObject() })
        assertEquals("cancelled", result.getString("status"))
        assertTrue(store.list().isEmpty())
    }

    @Test fun revocationAndAccessReadsProceedWhilePreparationIsPaused() {
        val root = temp.newFolder()
        val store = PluginStore(root)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        var scope: ControlAccess.Scope? = ControlAccess.Scope.MANAGE
        val stream = object : ByteArrayInputStream(archive()) {
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                entered.countDown()
                check(release.await(2, SECONDS))
                return super.read(bytes, offset, length)
            }
        }
        try {
            val installation = executor.submit<Boolean> {
                try {
                    store.installFromControl(stream) { publish ->
                        ControlAccess.dispatchManagement({ scope }, publish)
                    }
                    false
                } catch (_: PluginInstallCancelled) { true }
            }
            assertTrue(entered.await(2, SECONDS))
            executor.submit {
                synchronized(ControlAccess) { scope = null }
            }.get(1, SECONDS)
            release.countDown()
            assertTrue(installation.get(2, SECONDS))
            assertTrue(store.list().isEmpty())
            assertTrue(File(root, "objects").list().orEmpty().isEmpty())
            assertTrue(File(root, "state").list().orEmpty().isEmpty())
        } finally {
            release.countDown()
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(2, SECONDS))
        }
    }

    @Test fun publicationAndRevocationHaveOneSerializedBoundary() {
        val store = PluginStore(temp.newFolder())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val revokeStarted = CountDownLatch(1)
        val revoked = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        var scope: ControlAccess.Scope? = ControlAccess.Scope.MANAGE
        try {
            val installation = executor.submit<InstalledPlugin> {
                store.installFromControl(archive().inputStream()) { publish ->
                    ControlAccess.dispatchManagement({ scope }) {
                        entered.countDown()
                        check(release.await(2, SECONDS))
                        publish()
                    }
                }
            }
            assertTrue(entered.await(2, SECONDS))
            val revocation = executor.submit {
                revokeStarted.countDown()
                synchronized(ControlAccess) { scope = null }
                revoked.countDown()
            }
            assertTrue(revokeStarted.await(2, SECONDS))
            assertFalse(revoked.await(100, MILLISECONDS))
            release.countDown()
            assertEquals("contract", installation.get(2, SECONDS).manifest.id)
            revocation.get(2, SECONDS)
            assertNull(ControlAccess.dispatchManagement({ scope }) { fail("Dispatch after revocation") })
        } finally {
            release.countDown()
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(2, SECONDS))
        }
    }

    @Test fun controlledPublicationStillRequiresThePluginClaim() {
        val store = PluginStore(temp.newFolder())
        store.claimRun("contract").use {
            val rejected = assertThrows(PluginInstallRejected::class.java) {
                store.installFromControl(archive().inputStream()) { publish -> publish() }
            }
            assertTrue(rejected.cause is PluginBusy)
        }
        assertTrue(store.list().isEmpty())
    }
}
