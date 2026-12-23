package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PluginStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val raw = """{"id":"custom.task","name":"Task","version":"1","description":"Example","backend":"app","runtime":"binary","hooks":{"run":"bin/task"}}"""
    private val payload = byteArrayOf(0, -1, 10, 42)
    private fun archive(manifest: String = raw, path: String = "bin/task"): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, data) in listOf("plugin.json" to manifest.toByteArray(), path to payload)) {
                zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test fun explicitReplacementAndRunExclusion() {
        val root = temp.newFolder()
        val store = PluginStore(root)
        val id = "custom.task"
        val first = store.install(archive().inputStream())
        assertFalse(first.enabled)
        assertArrayEquals(payload, File(first.directory, "bin/task").readBytes())
        assertEquals(first, PluginStore(root).get(id))
        File(first.stateDirectory, "prior").writeText("saved")
        assertThrows(IllegalStateException::class.java) { store.install(archive().inputStream()) }
        store.setEnabled(id, true)
        assertThrows(IllegalStateException::class.java) { store.install(archive().inputStream(), true) }
        assertThrows(IllegalStateException::class.java) { store.remove(id) }
        store.setEnabled(id, false)
        store.claimRun(id).use {
            assertThrows(IllegalStateException::class.java) { PluginStore(root).remove(id) }
        }
        val next = store.install(archive(raw.replace("\"1\"", "\"2\"")).inputStream(), true)
        assertNotEquals(first.installationId, next.installationId)
        assertEquals("saved", File(next.stateDirectory, "prior").readText())
        assertEquals(listOf(next), store.list())
        store.remove(id)
        assertTrue(store.list().isEmpty())
        assertFalse(next.stateDirectory.exists())
    }

    @Test fun uncertainControllerRemovalRetainsEvidenceUntilFencedDisable() {
        val root = temp.newFolder("registry")
        val store = PluginStore(root)
        val pkg = archive("""{"id":"custom.task","name":"Controller","version":"1","description":"Fixture",
            "backend":"root","runtime":"binary","hooks":{"run":"bin/task","disable":"bin/task",
            "configure":"bin/task","inspect":"bin/task"}}""")
        val old = store.install(pkg.inputStream())
        val id = old.manifest.id
        val generation = old.installationId
        val pointer = File(root, "installed/$id")
        val savedPointer = pointer.readText()
        val evidence = File(old.stateDirectory, "evidence").apply { writeText("original") }
        val db = temp.newFile("receipts.db")
        fun sql(command: String): String {
            val process = ProcessBuilder("sqlite3", "-batch", "-bail", db.path).redirectErrorStream(true).start()
            process.outputStream.bufferedWriter().use { it.appendLine(command) }
            val result = process.inputStream.bufferedReader().readText()
            assertEquals(result, 0, process.waitFor())
            return result.trim()
        }
        sql("CREATE TABLE receipts(key TEXT,id TEXT,generation TEXT,event TEXT,status TEXT);" +
            "CREATE TABLE configure_dispatch(key TEXT,superseded_by TEXT);")
        fun record(key: String, event: String, status: String) {
            sql("INSERT INTO receipts VALUES('$key','$id','$generation','$event','$status');")
        }
        fun remove() = store.removeChecked(id, generation) {
            assertThrows(PluginBusy::class.java) { store.claimRun(id).close() }
            sql(".parameter set ?1 '$id'\n.parameter set ?2 '$generation'\n$BLOCK_CONTROLLER_REMOVAL;").isEmpty()
        }
        val base = temp.newFolder("backend")
        val state = old.stateDirectory.name
        val staged = File(base, "injector-$state/$generation").apply { mkdirs() }
        File(staged, "plugin.json").writeText("{}")
        File(staged, "bin").mkdir()
        val writes = File(base, "writes")
        File(staged, "bin/task").writeText("""#!/bin/sh
            set -eu
            if [ "${'$'}{INJECTOR_INPUT_hold:-no}" = yes ]; then echo admitted; read release < gate; fi
            echo "${'$'}INJECTOR_EVENT" >> "${writes.path}"
        """.trimIndent())
        val gate = File(staged, "gate")
        assertEquals(0, ProcessBuilder("mkfifo", gate.path).start().waitFor())
        fun script(event: String, permit: File, inputs: String = "{}") = PluginProcess.stageScript(generation, state,
            "bin/task", "binary", event, true, inputs, permit).replace("/data/local", base.path).replace("$(id -u)", "0")
        val latePermit = temp.newFile("late")
        val enteredPermit = temp.newFile("entered")
        val delayed = ProcessBuilder("/bin/sh", "-c", "echo waiting; read release\n" + script("run", latePermit)).start()
        val entered = ProcessBuilder("/bin/sh", "-c", script("run", enteredPermit, """{"hold":"yes"}""")).start()
        try {
            assertEquals("waiting", delayed.inputStream.bufferedReader().readLine())
            assertEquals("admitted", entered.inputStream.bufferedReader().readLine())
            record("late", "run", "unknown")
            record("entered", "run", "unknown")
            assertThrows(ControllerRemovalBlocked::class.java) { store.remove(id) }
            assertThrows(ControllerRemovalBlocked::class.java) { remove() }
            check(latePermit.delete() && enteredPermit.delete())
            fun disable(key: String): Int {
                val result = PluginProcess.finish(ProcessBuilder("/bin/sh", "-c", script("disable", temp.newFile(key))))
                record(key, "disable", if (result.code == 0) "success" else "fail")
                return result.code
            }
            assertNotEquals(0, disable("busy-stop"))
            assertThrows(ControllerRemovalBlocked::class.java) { remove() }
            assertEquals(savedPointer, pointer.readText())
            assertEquals("original", evidence.readText())
            gate.writeText("release\n")
            assertEquals(0, entered.waitFor())
            assertEquals(0, disable("confirmed-stop"))
            remove()
            assertNull(store.get(id))
            val successor = store.install(pkg.inputStream())
            assertNotEquals(generation, successor.installationId)
            assertNotEquals(state, successor.stateDirectory.name)
            delayed.outputStream.bufferedWriter().use { it.appendLine("release") }
            assertNotEquals(0, delayed.waitFor())
            assertEquals(listOf("run", "disable"), writes.readLines())
            assertEquals("2", sql("SELECT COUNT(*) FROM receipts WHERE event='run' AND status='unknown';"))
        } finally {
            delayed.destroyForcibly()
            entered.destroyForcibly()
        }
    }

    @Test fun malformedImportsLeaveInstalledVersionIntact() {
        val store = PluginStore(temp.newFolder())
        val first = store.install(archive().inputStream())
        val link = archive()
        val header = (0 until link.size - 46).last { i -> link[i] == 80.toByte() && link[i+1] == 75.toByte() && link[i+2] == 1.toByte() && link[i+3] == 2.toByte() }
        link[header + 41] = 0xa0.toByte()
        for (bad in listOf(archive(path = "../outside"), archive(path = "/outside"), archive(path = "other"), link, archive().copyOf(20))) {
            assertThrows(Exception::class.java) { store.install(bad.inputStream(), true) }
            assertEquals(first, store.get(first.manifest.id))
        }
    }

    @Test fun rejectsInvalidSchedulesAndHookPaths() {
        val scheduled = raw.dropLast(1) + ""","triggers":{"intervalMinutes":15,"boot":true}}"""
        assertEquals(PluginTriggers(true, 15, false), PluginManifest.parse(scheduled).triggers)
        for (bad in listOf(scheduled.replace("15", "14"), raw.replace("bin/task", "../task"), raw.replace("custom.task", "../id"))) {
            assertThrows(IllegalArgumentException::class.java) { PluginManifest.parse(bad) }
        }
    }

    @Test fun installsAndRemovesNativeToolSizedPayload() {
        val archive = temp.newFile("native-tool.zip")
        val length = 84_714_304L
        ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("plugin.json")); zip.write(raw.toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("bin/task"))
            val block = ByteArray(8192) { 90 }
            var left = length
            while (left > 0) {
                val count = minOf(left, block.size.toLong()).toInt()
                zip.write(block, 0, count)
                left -= count
            }
            zip.closeEntry()
        }
        val store = PluginStore(temp.newFolder())
        val plugin = archive.inputStream().use { store.install(it) }
        val binary = File(plugin.directory, "bin/task")
        assertEquals(length, binary.length())
        RandomAccessFile(binary, "r").use { file ->
            assertEquals(90, file.read())
            file.seek(length - 1)
            assertEquals(90, file.read())
        }
        store.remove(plugin.manifest.id)
        assertFalse(binary.exists())
    }
}
