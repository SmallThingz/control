package dev.aicore.app.phone

import dev.aicore.app.phone.browser.BrowserContentSettings
import dev.aicore.app.phone.browser.BrowserSearchEngine
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertThrows
import org.junit.Test

class ControlSettingsImportTest {
    @Test fun rootRequestedBackupIsBackwardCompatibleAndCannotClaimConflictingProof() {
        validateControlSettings(settings())
        validateControlSettings(settings().put("rootSelected", true))
        validateControlSettings(settings().put("rootRequested", true))
        validateControlSettings(settings().put("rootRequested", false))
        assertThrows(Exception::class.java) { validateControlSettings(settings().put("rootRequested", "true")) }
        assertThrows(Exception::class.java) {
            validateControlSettings(settings().put("rootSelected", true).put("rootRequested", false))
        }
    }

    @Test fun settingsJournalRestoresThemeCredentialAndIntegrationOnWriteFailure() {
        val temp = java.nio.file.Files.createTempDirectory("control-synthetic-settings").toFile()
        try {
            val pending = java.io.File(temp, "pending").apply { mkdir() }
            val cache = java.io.File(temp, "cache").apply { mkdir() }
            var theme = "system"
            var tunnel = "synthetic-old-key"
            var enabled = "synthetic-old-provider"
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                transactControlSettings(pending, cache, {
                    listOf(theme, tunnel, enabled).joinToString("\n").toByteArray(Charsets.UTF_8)
                }, {
                    theme = "dark"
                    tunnel = "synthetic-new-key"
                    enabled = "synthetic-new-provider"
                    throw java.io.IOException("synthetic write failure")
                }, { original ->
                    val fields = original.toString(Charsets.UTF_8).split('\n')
                    theme = fields[0]
                    tunnel = fields[1]
                    enabled = fields[2]
                })
            }
            assertEquals("system", theme)
            assertEquals("synthetic-old-key", tunnel)
            assertEquals("synthetic-old-provider", enabled)
            assertFalse(pending.exists())
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test fun historyLimitIsOptionalAndAcceptsOnlyBoundedIntegers() {
        validateControlSettings(settings())
        for (limit in listOf(256, 1234, 4096, 65536)) {
            validateControlSettings(settings().put(PhoneHistoryLimit.SETTINGS_KEY, limit))
        }
        for (invalid in listOf(255, 65537, "4096", 4096.5, true, JSONObject.NULL)) {
            assertThrows(IllegalArgumentException::class.java) {
                validateControlSettings(settings().put(PhoneHistoryLimit.SETTINGS_KEY, invalid))
            }
        }
    }

    @Test fun acceptsSettingsWithOrWithoutCredentials() {
        validateControlSettings(settings())
        validateControlSettings(settings().put("preparedControllerBearer", "0".repeat(64))
            .put("chatgpt", JSONObject().put("tunnelId", "tunnel_fixture").put("apiKey", "fixture")))
    }

    @Test fun acceptsBrowserSelectionAndAgentPreferencesAsOptionalFields() {
        validateControlSettings(settings().put("browserBackend", ""))
        validateControlSettings(settings().put("browserBackend", "com.example.browser")
            .put("agentRequestsEnabled", true).put("agentRequestOverlaysEnabled", false))
    }

    @Test fun cloudflareConnectionModeIsOptionalButStrictWhenPresent() {
        validateControlSettings(settings()) // Existing backups continue to select named connections.
        for (mode in listOf("NAMED", "QUICK")) {
            validateControlSettings(settings().put("cloudflareMode", mode))
        }
        for (invalid in listOf("quick", "", "OTHER", 1, true, JSONObject.NULL)) {
            assertThrows(Exception::class.java) {
                validateControlSettings(settings().put("cloudflareMode", invalid))
            }
        }
    }

    @Test fun localSettingsBackupCarriesOnlyTheValidatedEndpointAndAcceptsOlderBackups() {
        val legacy = settings()
        validateControlSettings(legacy)
        val local = LocalMcpEndpoint("192.0.2.4", 8100, "http://203.0.113.8:9100")
        val backup = settings().put("tunnelProvider", "LOCAL").put("localEndpoint", local.toSettingsJson())
        validateControlSettings(backup)
        assertEquals(local, backup.getJSONObject("localEndpoint").toLocalMcpEndpoint())
        for (invalid in listOf(JSONObject.NULL, JSONObject(), JSONObject().put("host", local.host).put("port", "8100"),
            local.toSettingsJson().put("port", PhoneRuntimeEndpoints.current.pairPort),
            local.toSettingsJson().put("host", "0.0.0.0"),
            local.toSettingsJson().put("publicOrigin", "http://example.com/path"))) {
            assertThrows(Exception::class.java) { validateControlSettings(backup.put("localEndpoint", invalid)) }
        }
    }

    @Test fun inactiveImportedPortSurvivesDestinationPairingCollisionUntilEdited() {
        // QA reserves 18765 and production reserves 8765. Either is an ordinary MCP port in the other variant.
        val reserved = PhoneRuntimeEndpoints.current.pairPort
        val imported = JSONObject().put("host", "192.0.2.4").put("port", reserved)
            .put("publicOrigin", "https://forward.example.com")
        for (provider in listOf("CHATGPT", "CLOUDFLARE")) {
            val backup = settings().put("tunnelProvider", provider).put("theme", "DARK").put("localEndpoint", imported)
            validateControlSettings(backup)
            val retained = JSONObject(backup.getJSONObject("localEndpoint").toLocalMcpEndpoint().toSettingsJson().toString())
                .toLocalMcpEndpoint()
            assertEquals(LocalMcpEndpoint("192.0.2.4", reserved, "https://forward.example.com"), retained)
            assertThrows(IllegalArgumentException::class.java) { retained.forListener() }

            val values = PhoneTunnelCredentialValues()
            values.restore(TunnelProvider.LOCAL, listOf(retained.host, retained.port.toString(), retained.publicOrigin.orEmpty()))
            val error = requireNotNull(phoneTunnelValidationFailure(mapOf(TunnelProvider.LOCAL to values.snapshot(TunnelProvider.LOCAL))))
            assertEquals(error.message, error.errorFor(PhoneTunnelCredentialField.LOCAL_PORT))
            values.edit(PhoneTunnelCredentialField.LOCAL_PORT, "8100")
            val fixed = requireNotNull(values.localEndpoint()).forListener()
            assertEquals(retained.copy(port = 8100), fixed)

            backup.put("tunnelProvider", "LOCAL")
            assertThrows(IllegalArgumentException::class.java) { validateControlSettings(backup) }
            validateControlSettings(backup.put("localEndpoint", fixed.toSettingsJson()))
        }
    }

    @Test fun rejectsUnknownSchemaWrongTypesAndMalformedCredentials() {
        for (invalid in listOf(
            settings().put("format", "other"),
            settings().put("schemaVersion", 2),
            settings().put("rootSelected", "true"),
            settings().put("browserBackend", "https://example.com"),
            settings().put("agentRequestsEnabled", "true"),
            settings().put("agentRequestOverlaysEnabled", 1),
            settings().put("selectedTargets", JSONArray().put("invalid target")),
            settings().put("preparedControllerBearer", "invalid"),
            settings().put("cloudflareToken", "short"),
            settings().put("chatgpt", JSONObject()),
        )) {
            assertThrows(Exception::class.java) { validateControlSettings(invalid) }
        }
    }

    @Test fun lateWriteFailureRestoresSettingsAndCredential() = withTransaction { pending, cache ->
        var credential = "old credential"
        var provider = "old provider"
        assertThrows(IOException::class.java) {
            transactControlSettings(pending, cache, { "$credential\n$provider".toByteArray() }, {
                credential = "new credential"
                provider = "new provider"
                throw IOException("synthetic late settings write failure")
            }, { bytes ->
                val original = bytes.decodeToString().lines()
                credential = original[0]
                provider = original[1]
            })
        }
        assertEquals("old credential", credential)
        assertEquals("old provider", provider)
        assertFalse(pending.exists())
    }

    @Test fun interruptedApplyKeepsOriginalAndRetriesRollbackBeforeAnyNewWrite() = withTransaction { pending, cache ->
        var credential = "old"
        class ProcessDeath : Error()
        assertThrows(ProcessDeath::class.java) {
            transactControlSettings(pending, cache, { credential.toByteArray() }, {
                credential = "new"
                throw ProcessDeath()
            }, { throw AssertionError("Running process died") })
        }
        assertTrue(File(pending, "original.json").exists())
        assertThrows(IOException::class.java) {
            transactControlSettings(pending, cache, { throw AssertionError("Baseline already recorded") },
                { throw AssertionError("Interrupted transaction must roll back") }, { credential = it.decodeToString() })
        }
        assertEquals("old", credential)
        assertFalse(pending.exists())
    }

    @Test fun failureBeforeSnapshotLeavesOriginalAndNeverApplies() = withTransaction { pending, cache ->
        var applied = false
        assertThrows(IOException::class.java) {
            transactControlSettings(pending, cache, { throw IOException("synthetic staging failure") },
                { applied = true }, { throw AssertionError("Nothing changed") })
        }
        assertFalse(applied)
        assertFalse(File(pending, "rollback").exists())
    }

    @Test fun interruptedRollbackRetriesFromOriginalSnapshot() = withTransaction { pending, cache ->
        var credential = "old"
        var target = "old"
        assertThrows(IOException::class.java) {
            transactControlSettings(pending, cache, { "old".toByteArray() }, {
                credential = "new"
                target = "new"
                throw IOException("synthetic late failure")
            }, { bytes ->
                credential = bytes.decodeToString()
                throw IOException("synthetic rollback failure")
            })
        }
        assertTrue(File(pending, "rollback").exists())
        assertEquals("old", credential)
        assertEquals("new", target)
        assertThrows(IOException::class.java) {
            transactControlSettings(pending, cache, { throw AssertionError("Original already captured") },
                { throw AssertionError("New data must not be reapplied") }, { bytes ->
                    credential = bytes.decodeToString()
                    target = bytes.decodeToString()
                })
        }
        assertEquals("old", credential)
        assertEquals("old", target)
        assertFalse(pending.exists())
    }

    @Test fun successfulCommitRetiresRollbackMarker() = withTransaction { pending, cache ->
        var value = "old"
        transactControlSettings(pending, cache, { value.toByteArray() }, { value = "new" },
            { throw AssertionError("Successful commit must retain new settings") })
        assertEquals("new", value)
        assertFalse(pending.exists())
    }

    @Test fun committedReadersSeeOriginalOnlyAfterRollback() = readersWaitForTransaction(fail = true)

    @Test fun committedReadersSeeNewSettingsOnlyAfterCommit() = readersWaitForTransaction(fail = false)

    @Test fun failedRecoveryReadsOriginalScalarsInsteadOfStagedPreferences() = withTransaction { pending, cache ->
        var theme = "SYSTEM"
        var provider = "CHATGPT"
        assertThrows(IOException::class.java) {
            CommittedPhoneSettings.access {
                transactControlSettings(pending, cache, {
                    JSONObject().put("theme", theme).put("tunnelProvider", provider).toString().toByteArray()
                }, {
                    theme = "DARK"
                    provider = "CLOUDFLARE"
                    throw IOException("synthetic commit failure")
                }, { throw IOException("synthetic restore failure") })
            }
        }
        assertTrue(File(pending, "rollback").isFile)
        assertEquals("SYSTEM", readScalar(pending, "theme") { theme })
        assertEquals("CHATGPT", readScalar(pending, "tunnelProvider") { provider })
    }

    @Test fun browserReaderStaysOnCommittedOptionsThroughFailedImportAndRecovery() = withTransaction { pending, cache ->
        val initial = BrowserContentSettings()
        val staged = initial.copy(disableThirdPartyCookies = false, javaScript = false,
            blockPopups = false, searchEngine = BrowserSearchEngine.GOOGLE)
        var current = initial
        val workers = Executors.newFixedThreadPool(2)
        val written = CountDownLatch(1)
        val reading = CountDownLatch(1)
        val allowFailure = CountDownLatch(1)
        fun read() = readCommittedBrowserContentPreferences(pending, { current }) { JSONObject(it.readText()) }

        try {
            val writer = workers.submit<Unit> {
                assertThrows(IOException::class.java) {
                    CommittedPhoneSettings.access {
                        transactControlSettings(pending, cache, {
                            JSONObject().put(BROWSER_CONTENT_SETTINGS_FIELD,
                                writeBrowserContentBackup(JSONObject(), current)).toString().toByteArray()
                        }, {
                            current = staged
                            written.countDown()
                            assertTrue(allowFailure.await(5, TimeUnit.SECONDS))
                            throw IOException("synthetic late import failure")
                        }, { throw IOException("synthetic rollback failure") })
                    }
                }
            }
            assertTrue(written.await(5, TimeUnit.SECONDS))
            val reader = workers.submit<BrowserContentSettings> {
                reading.countDown()
                read()
            }
            assertTrue(reading.await(5, TimeUnit.SECONDS))
            assertThrows(TimeoutException::class.java) { reader.get(100, TimeUnit.MILLISECONDS) }

            allowFailure.countDown()
            writer.get(5, TimeUnit.SECONDS)
            assertEquals(staged, current)
            assertEquals(initial, reader.get(5, TimeUnit.SECONDS))
            assertTrue(File(pending, "rollback").isFile)

            assertThrows(IOException::class.java) {
                CommittedPhoneSettings.access {
                    transactControlSettings(pending, cache,
                        { throw AssertionError("Recovery must use the saved snapshot") },
                        { throw AssertionError("Recovery must roll back the failed import") },
                        { bytes ->
                            val original = JSONObject(bytes.decodeToString()).getJSONObject(BROWSER_CONTENT_SETTINGS_FIELD)
                            current = readBrowserContentBackup(original)
                        })
                }
            }
            assertFalse(pending.exists())
            assertEquals(initial, current)
            assertEquals(initial, read())
        } finally {
            allowFailure.countDown()
            workers.shutdownNow()
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test fun directBootWaitsForInterruptedSettingsRollback() = withTransaction { pending, cache ->
        val marker = File(pending.parentFile, "device-settings-marker")
        var provider = "CHATGPT"
        class ProcessDeath : Error()
        assertFalse(settingsDeviceRecoveryRequired(marker, null))
        assertThrows(ProcessDeath::class.java) {
            withSettingsDeviceMarker(marker, pending, provider) {
                transactControlSettings(pending, cache, { provider.toByteArray() }, {
                    assertTrue(settingsDeviceRecoveryRequired(marker, null))
                    assertEquals("CHATGPT", marker.readText())
                    provider = "CLOUDFLARE"
                    throw ProcessDeath()
                }, { throw AssertionError("Process died") })
            }
        }
        assertTrue(settingsDeviceRecoveryRequired(marker, null))
        assertTrue(settingsDeviceRecoveryRequired(marker, pending))
        assertThrows(IOException::class.java) {
            withSettingsDeviceMarker(marker, pending, provider) {
                assertEquals("CHATGPT", marker.readText())
                transactControlSettings(pending, cache, { throw AssertionError("Baseline already written") },
                    { throw AssertionError("New settings cannot replay") }, { provider = it.decodeToString() })
            }
        }
        assertEquals("CHATGPT", provider)
        assertFalse(settingsDeviceRecoveryRequired(marker, null))
    }

    @Test fun unlockedStartupRetiresOrphanedDeviceMarkerAfterCommit() = withTransaction { pending, cache ->
        val marker = File(pending.parentFile, "device-settings-marker")
        var provider = "CHATGPT"
        writeTransferRecord(marker, "malformed marker".toByteArray())
        transactControlSettings(pending, cache, { provider.toByteArray() }, { provider = "CLOUDFLARE" },
            { throw AssertionError("Commit succeeded") })
        // Simulate power loss after retiring the CE journal and before deleting the DP marker.
        assertEquals("CLOUDFLARE", provider)
        assertTrue(settingsDeviceRecoveryRequired(marker, null))
        assertFalse(settingsDeviceRecoveryRequired(marker, pending))
        assertFalse(settingsDeviceRecoveryRequired(marker, null))
    }

    private fun readersWaitForTransaction(fail: Boolean) = withTransaction { pending, cache ->
        val workers = Executors.newFixedThreadPool(2)
        val written = CountDownLatch(1)
        val allowCompletion = CountDownLatch(1)
        val reading = CountDownLatch(1)
        var theme = "SYSTEM"
        var provider = "CHATGPT"
        try {
            val writer = workers.submit<Unit> {
                val write = {
                    CommittedPhoneSettings.access {
                        transactControlSettings(pending, cache, {
                            JSONObject().put("theme", theme).put("tunnelProvider", provider).toString().toByteArray()
                        }, {
                            theme = "DARK"
                            provider = "CLOUDFLARE"
                            written.countDown()
                            assertTrue(allowCompletion.await(5, TimeUnit.SECONDS))
                            if (fail) throw IOException("synthetic write failure")
                        }, { bytes ->
                            val original = JSONObject(bytes.decodeToString())
                            theme = original.getString("theme")
                            provider = original.getString("tunnelProvider")
                        })
                    }
                }
                if (fail) assertThrows(IOException::class.java) { write() } else write()
            }
            assertTrue(written.await(5, TimeUnit.SECONDS))
            val reader = workers.submit<List<String?>> {
                reading.countDown()
                listOf(readScalar(pending, "theme") { theme }, readScalar(pending, "tunnelProvider") { provider })
            }
            assertTrue(reading.await(5, TimeUnit.SECONDS))
            assertThrows(TimeoutException::class.java) { reader.get(100, TimeUnit.MILLISECONDS) }
            allowCompletion.countDown()
            writer.get(5, TimeUnit.SECONDS)
            assertEquals(if (fail) listOf("SYSTEM", "CHATGPT") else listOf("DARK", "CLOUDFLARE"),
                reader.get(5, TimeUnit.SECONDS))
            assertFalse(pending.exists())
        } finally {
            allowCompletion.countDown()
            workers.shutdownNow()
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    private fun readScalar(pending: File, key: String, current: () -> String): String =
        CommittedPhoneSettings.read(pending, original = { JSONObject(it.readText()).getString(key) }, current = current)

    private fun withTransaction(test: (File, File) -> Unit) {
        val root = Files.createTempDirectory("control-settings-test").toFile()
        try {
            val pending = File(root, "pending").apply { mkdir() }
            test(pending, File(root, "cache"))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun settings() = JSONObject().put("format", "control-settings").put("schemaVersion", 1)
        .put("theme", "SYSTEM").put("rootSelected", false).put("tunnelProvider", "CHATGPT")
}
