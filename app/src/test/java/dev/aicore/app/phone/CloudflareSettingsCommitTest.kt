package dev.aicore.app.phone

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class CloudflareSettingsCommitTest {
    @Test fun failedApplyRestoresConnectorAndOwnerWithoutRestoringTokenSnapshots() = fixture { root ->
        val pending = File(root, "pending").apply { mkdir() }
        val connector = File(root, "connector").apply { writeText("old-connector") }
        val owner = File(root, "owner-config").apply { writeText("old-owner-generation") }
        val tokens = File(root, "oauth-tokens").apply { writeText("latest-rotated-snapshot") }
        assertThrows(IOException::class.java) {
            transactControlSettings(pending, File(root, "cache"), {
                (connector.readText() + "\n" + owner.readText()).toByteArray()
            }, {
                connector.writeText("new-connector")
                owner.writeText("new-owner-generation")
                throw IOException("injected settings failure")
            }, { original ->
                val fields = original.toString(Charsets.UTF_8).split('\n')
                connector.writeText(fields[0]); owner.writeText(fields[1])
            })
        }
        assertEquals("old-connector", connector.readText())
        assertEquals("old-owner-generation", owner.readText())
        assertEquals("latest-rotated-snapshot", tokens.readText())
        assertFalse(pending.exists())
    }

    @Test fun committedApplyRetiresJournalAndKeepsTheNewConfiguration() = fixture { root ->
        val pending = File(root, "pending").apply { mkdir() }
        var value = "old"
        transactControlSettings(pending, File(root, "cache"), { value.toByteArray() },
            { value = "new" }, { value = it.toString(Charsets.UTF_8) })
        assertEquals("new", value)
        assertFalse(pending.exists())
    }

    // These controls cover the existing record journal only, not the Android confirmation route or a durable erasure promise.
    @Test fun partialForgetRollsBackBothRecordsAndPreservesOtherData() = fixture { root ->
        val pending = File(root, "pending").apply { mkdir() }
        val connector = File(root, "connector").apply { writeText("synthetic-connector") }
        val owner = File(root, "owner-config").apply { writeText("synthetic-owner-generation") }
        val unrelated = listOf("chatgpt", "provider", "theme", "controller", "topics").associateWith {
            File(root, it).apply { writeText("unchanged-$it") }
        }
        val oauth = File(root, "oauth-tokens").apply { writeText("synthetic-grant-snapshot") }
        assertThrows(IOException::class.java) {
            transactControlSettings(pending, File(root, "cache"), {
                (connector.readText() + "\n" + owner.readText()).toByteArray()
            }, {
                Files.delete(connector.toPath())
                throw IOException("injected second-record removal failure")
            }, { original ->
                val fields = original.decodeToString().split('\n')
                connector.writeText(fields[0]); owner.writeText(fields[1])
            })
        }
        assertEquals("synthetic-connector", connector.readText())
        assertEquals("synthetic-owner-generation", owner.readText())
        unrelated.forEach { (name, file) -> assertEquals("unchanged-$name", file.readText()) }
        assertEquals("synthetic-grant-snapshot", oauth.readText())
        assertFalse(pending.exists())
    }

    @Test fun interruptedForgetRestoresRecordsBeforeAnyNewApply() = fixture { root ->
        class ProcessDeath : Error()
        val pending = File(root, "pending").apply { mkdir() }
        val cache = File(root, "cache")
        val connector = File(root, "connector").apply { writeText("synthetic-connector") }
        val owner = File(root, "owner-config").apply { writeText("synthetic-owner-generation") }
        val oauth = File(root, "oauth-tokens").apply { writeText("synthetic-grant-snapshot") }
        assertThrows(ProcessDeath::class.java) {
            transactControlSettings(pending, cache, {
                (connector.readText() + "\n" + owner.readText()).toByteArray()
            }, {
                Files.delete(connector.toPath())
                Files.delete(owner.toPath())
                throw ProcessDeath()
            }, { throw AssertionError("Process is gone") })
        }
        assertTrue(File(pending, "rollback").isFile)
        assertFalse(connector.exists())
        assertFalse(owner.exists())
        assertThrows(IOException::class.java) {
            transactControlSettings(pending, cache,
                { throw AssertionError("Must not recapture missing records") },
                { throw AssertionError("Must not apply a second forget") }, { original ->
                    val fields = original.decodeToString().split('\n')
                    connector.writeText(fields[0]); owner.writeText(fields[1])
                })
        }
        assertEquals("synthetic-connector", connector.readText())
        assertEquals("synthetic-owner-generation", owner.readText())
        assertEquals("synthetic-grant-snapshot", oauth.readText())
        assertFalse(pending.exists())
    }

    @Test fun successfulRecordRemovalAloneDoesNotEraseOAuthState() = fixture { root ->
        val pending = File(root, "pending").apply { mkdir() }
        val connector = File(root, "connector").apply { writeText("synthetic-connector") }
        val owner = File(root, "owner-config").apply { writeText("synthetic-owner-generation") }
        val oauth = File(root, "oauth-tokens").apply { writeText("synthetic-grant-snapshot") }
        val chatGpt = File(root, "chatgpt").apply { writeText("unchanged-chatgpt") }
        transactControlSettings(pending, File(root, "cache"), {
            (connector.readText() + "\n" + owner.readText()).toByteArray()
        }, {
            Files.delete(connector.toPath())
            Files.delete(owner.toPath())
        }, { original ->
            val fields = original.decodeToString().split('\n')
            connector.writeText(fields[0]); owner.writeText(fields[1])
        })
        assertFalse(connector.exists())
        assertFalse(owner.exists())
        assertFalse(pending.exists())
        assertEquals("synthetic-grant-snapshot", oauth.readText())
        assertEquals("unchanged-chatgpt", chatGpt.readText())
    }

    private fun fixture(run: (File) -> Unit) {
        val root = Files.createTempDirectory("control-oauth-settings-test-").toFile()
        try { run(root) } finally { root.deleteRecursively() }
    }
}
