package dev.aicore.app.phone

import java.io.BufferedInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Runs the shipped shell against local fixture repositories; HTTP transports are disabled. */
class PersonalAppsGitEngineTest {
    @get:Rule val temporary = TemporaryFolder()
    private data class Reply(val checkout: File?, val files: Map<String, String>, val error: String?)
    private lateinit var source: File
    private lateinit var commands: File
    private lateinit var originalCheckout: File

    private fun ProcessBuilder.isolateGitConfiguration() = apply {
        // The Gradle launcher may inject the real workspace's include.path and remote refspecs.
        environment().keys.removeAll { it == "GIT_CONFIG_COUNT" || it == "GIT_CONFIG_PARAMETERS" ||
            it == "GIT_CONFIG" || it.startsWith("GIT_CONFIG_KEY_") || it.startsWith("GIT_CONFIG_VALUE_") }
        environment()["GIT_CONFIG_GLOBAL"] = "/dev/null"
        environment()["GIT_CONFIG_NOSYSTEM"] = "1"
    }

    private fun git(directory: File, vararg arguments: String): String {
        val process = ProcessBuilder(listOf("/usr/bin/git", "-c", "user.name=Apps fixture", "-c",
            "user.email=apps@example.invalid", "-c", "protocol.file.allow=always", "-c",
            "protocol.ssh.allow=never", "-c", "protocol.https.allow=never", "-C", directory.path) + arguments)
            .isolateGitConfiguration().redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0) { output }
        return output.trim()
    }

    private fun fixture() {
        source = temporary.newFolder("source")
        val dependency = File(source, "dependency").apply { mkdirs() }
        git(dependency, "init", "-b", "main")
        File(dependency, "index.html").writeText("dependency one")
        git(dependency, "add", ".")
        git(dependency, "commit", "-m", "one")
        File(dependency, "index.html").writeText("dependency two")
        git(dependency, "commit", "-am", "two")
        val root = File(source, "apps").apply { mkdirs() }
        git(root, "init", "-b", "main")
        File(root, "notes").mkdirs()
        File(root, "notes/index.html").writeText("one")
        git(root, "add", ".")
        git(root, "commit", "-m", "one")
        git(root, "submodule", "add", dependency.toPath().toUri().toString(), "form")
        git(root, "config", "-f", ".gitmodules", "submodule.form.url", "https://apps.test/dependency")
        File(root, "notes/index.html").writeText("two")
        git(root, "add", ".")
        git(root, "commit", "-m", "two")
        commands = temporary.newFolder("commands")
        val replacement = "url.${source.toPath().toUri()}.insteadOf=https://apps.test/"
        File(commands, "git").apply {
            writeText("""#!/bin/bash
args=()
for argument in "${'$'}@"; do
    if [[ "${'$'}argument" == protocol.file.allow=never ]]; then
        args+=(protocol.file.allow=always)
    else
        args+=("${'$'}argument")
    fi
done
exec /usr/bin/git -c '${replacement.replace("'", "'\\''")}' -c protocol.https.allow=never -c protocol.ssh.allow=never "${'$'}{args[@]}"
""")
            setExecutable(true)
        }
        originalCheckout = File(temporary.root, "home/.control/apps-repository/checkouts/" + "a".repeat(64))
    }

    private fun operation(name: String, checkout: File = originalCheckout, previous: File? = null): Reply {
        val script = listOf(File("src/main/res/raw/personal_apps_git.sh"),
            File("app/src/main/res/raw/personal_apps_git.sh")).first { it.isFile }.absoluteFile
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 20000
            val proof = UUID.randomUUID().toString()
            val acknowledgement = UUID.randomUUID().toString()
            val process = ProcessBuilder("/bin/bash", script.path, name, "https://apps.test/apps",
                "fixture", "git", checkout.path, server.localPort.toString(), proof, acknowledgement,
                previous?.path.orEmpty()).isolateGitConfiguration().apply {
                environment()["PATH"] = commands.path + ":/usr/bin:/bin"
            }.redirectErrorStream(true).start()
            try {
                var error: String? = null
                var selected: File? = null
                val files = linkedMapOf<String, String>()
                server.accept().use { socket ->
                    socket.soTimeout = 20000
                    val input = BufferedInputStream(socket.getInputStream())
                    fun line(): String {
                        val bytes = ArrayList<Byte>()
                        while (true) {
                            val value = input.read()
                            check(value >= 0)
                            if (value == 10) return bytes.toByteArray().toString(Charsets.UTF_8)
                            check(bytes.size < 4096)
                            bytes.add(value.toByte())
                        }
                    }
                    assertEquals(proof, line())
                    socket.getOutputStream().write((acknowledgement + "\n").toByteArray())
                    loop@ while (true) {
                        when (val kind = line()) {
                            "READY" -> selected = File(line())
                            "ERROR" -> { error = line(); break@loop }
                            "FILE" -> {
                                val path = line()
                                val size = line().toInt()
                                val bytes = input.readNBytes(size)
                                assertEquals(size, bytes.size)
                                files[path] = bytes.toString(Charsets.UTF_8)
                            }
                            "DONE" -> {
                                socket.getOutputStream().write("COMMITTED\n".toByteArray())
                                break@loop
                            }
                            else -> error("Unexpected frame $kind")
                        }
                    }
                }
                assertTrue(process.waitFor(20, TimeUnit.SECONDS))
                if (error == null) assertEquals(0, process.exitValue())
                return Reply(selected, files, error)
            } finally { process.destroyForcibly() }
        }
    }

    @Test fun rootAndRecursiveSubmoduleAreShallowAndPreviewIncludesOnlyTrackedSources() {
        fixture()
        val checkout = requireNotNull(operation("select").checkout)
        assertEquals("1", git(checkout, "rev-list", "--count", "HEAD"))
        assertEquals("1", git(File(checkout, "form"), "rev-list", "--count", "HEAD"))
        File(checkout, "notes/index.html").writeText("edited")
        File(checkout, "notes/new.js").writeText("added")
        File(checkout, "notes/private.json").writeText("private untracked data")
        git(checkout, "add", "notes/new.js")
        val preview = operation("preview", checkout)
        assertNull(preview.error)
        assertEquals("edited", preview.files["notes/index.html"])
        assertEquals("added", preview.files["notes/new.js"])
        assertEquals("dependency two", preview.files["form/index.html"])
        assertFalse(preview.files.containsKey("notes/private.json"))
        assertEquals("dirty_checkout", operation("update", checkout).error)
        assertEquals("edited", File(checkout, "notes/index.html").readText())
    }

    @Test fun refreshNamesStayBoundedAndPruningPreservesSubmoduleUnpublishedReferences() {
        fixture()
        val first = requireNotNull(operation("select").checkout)
        val submodule = File(first, "form")
        val head = git(submodule, "rev-parse", "HEAD")
        git(submodule, "switch", "-c", "unpublished")
        File(submodule, "index.html").writeText("local work")
        git(submodule, "commit", "-am", "unpublished")
        val localCommit = git(submodule, "rev-parse", "HEAD")
        git(submodule, "checkout", "--detach", head)
        assertEquals("", git(first, "status", "--porcelain", "--ignore-submodules=none"))
        var selected = first
        repeat(4) {
            val successor = operation("update", selected, selected)
            assertNull(successor.error)
            selected = requireNotNull(successor.checkout)
            assertTrue(selected.name.length < 100)
        }
        assertTrue(first.isDirectory)
        assertEquals(localCommit, git(submodule, "rev-parse", "unpublished"))
        assertEquals(3, requireNotNull(requireNotNull(first.parentFile).listFiles()).count { it.isDirectory && !it.name.startsWith('.') })
    }

    @Test fun pushedLocalCommitCanRefreshWhileUnpublishedWorkRemainsSelected() {
        fixture()
        val first = requireNotNull(operation("select").checkout)
        File(first, "notes/index.html").writeText("authored")
        git(first, "commit", "-am", "authored")
        assertEquals("unpublished_commits", operation("update", first, first).error)
        val remote = File(source, "apps")
        git(remote, "config", "receive.denyCurrentBranch", "updateInstead")
        git(first, "push", remote.toPath().toUri().toString(), "HEAD:main")
        val refreshed = operation("update", first, first)
        assertNull(refreshed.error)
        assertEquals("authored", File(requireNotNull(refreshed.checkout), "notes/index.html").readText())
        assertTrue(first.exists())
    }
}
