package dev.aicore.app.phone

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertThrows
import org.junit.Test

class ControlSettingsImportTest {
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

    @Test fun acceptsSettingsWithOrWithoutCredentials() {
        validateControlSettings(settings())
        validateControlSettings(settings().put("preparedControllerBearer", "0".repeat(64))
            .put("chatgpt", JSONObject().put("tunnelId", "tunnel_fixture").put("apiKey", "fixture")))
    }

    @Test fun rejectsUnknownSchemaWrongTypesAndMalformedCredentials() {
        for (invalid in listOf(
            settings().put("format", "other"),
            settings().put("schemaVersion", 2),
            settings().put("rootSelected", "true"),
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
