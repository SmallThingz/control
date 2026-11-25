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

    private fun fixture(run: (File) -> Unit) {
        val root = Files.createTempDirectory("control-oauth-settings-test-").toFile()
        try { run(root) } finally { root.deleteRecursively() }
    }
}
