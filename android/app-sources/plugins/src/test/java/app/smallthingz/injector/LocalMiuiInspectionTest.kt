package app.smallthingz.injector

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalMiuiInspectionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun stagedInspectionChecksBootFormatAndBothCodeCopiesBeforeRunningTheReadOnlyHook() {
        val state = "74cc6212-a065-42b5-a4a3-ec5c64ce50c1"
        val generation = "138a9716-c0b2-44bc-ad39-94c05472eba4"
        val challenge = "017db854-a4d2-4434-85d3-60a59bd6c47e"
        val boot = File("/proc/sys/kernel/random/boot_id").readText().trim()
        val journalHash = "1".repeat(64)
        val objectDir = folder.newFolder("objects", generation)
        val manifest = """{"id":"miui-activity-retention","name":"MIUI","version":"0.1.0",
            "description":"Fixture","backend":"root","runtime":"shell","hooks":{"run":"hook.sh"}}"""
        File(objectDir, "plugin.json").writeText(manifest)
        File(objectDir, "hook.sh").writeText("""
            set -eu
            [ "${'$'}INJECTOR_EVENT" = inspect-state ]
            printf 'MIUI_STATE %s %s ACTIVE %s 12\n' "${'$'}INJECTOR_INSPECT_ID" '$boot' '$journalHash'
        """.trimIndent())
        File(objectDir, "payload.sha256").writeText("fixture")
        File(objectDir, "activity-lists.jar").writeText("fixture")
        val plugin = InstalledPlugin(PluginManifest.parse(manifest), objectDir, File(state), true)
        val home = folder.newFolder("staged")
        val staged = File(home, generation)
        objectDir.copyRecursively(staged)
        val journal = File(home, "state/txn.journal")
        check(journal.parentFile!!.mkdir())
        fun inspect(expectedBoot: String): PluginOutput {
            val command = PluginProcess.localMiuiInspection(plugin, expectedBoot, challenge).command().last()
                .replace("/data/local/injector-$state", home.absolutePath)
                .replace("/system/bin/sh", "/bin/sh")
            val child = ProcessBuilder("/bin/sh", "-c", command).redirectErrorStream(true).start()
            val output = child.inputStream.readBytes()
            return PluginOutput(child.waitFor(), output)
        }
        journal.writeText("TXN3")
        assertNotEquals(0, inspect(boot).code)
        journal.writeText("TXN2")
        assertNotEquals(0, inspect(challenge).code)
        val proof = inspect(boot)
        assertEquals(journalHash, miuiActiveJournal(proof, challenge, boot))
        assertNull(miuiActiveJournal(proof, generation, boot))
        File(staged, "activity-lists.jar").appendText("changed")
        assertNotEquals(0, inspect(boot).code)
    }
}
