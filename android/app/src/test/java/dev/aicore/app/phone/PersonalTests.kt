package dev.aicore.app.phone

import dev.aicore.app.phone.browser.BrowserAppSnapshot
import dev.aicore.app.phone.browser.BrowserAppStore
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.Properties
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonalAppsBackupTest {
    @get:Rule val temporary = TemporaryFolder()
    private val files by lazy { temporary.newFolder("files") }
    private val privateRoot by lazy { temporary.newFolder("private") }
    private val repository by lazy { PersonalAppsRepository(files, privateRoot, "/target/home") }
    private val cache by lazy { temporary.newFolder("cache") }

    private fun selection() = PersonalAppsSelection.create("owner", "ssh://git@example.test/owner/apps.git", false, "/source/home")

    private fun generation(content: String): String {
        val id = UUID.randomUUID().toString()
        val app = File(repository.previews, "$id/notes").apply { mkdirs() }
        File(app, "index.html").writeText(content)
        File(app.parentFile, ".control-preview").writeText("1")
        return id
    }

    private fun export(): File {
        val archive = File(temporary.root, UUID.randomUUID().toString() + ".zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            writeControlToolDataArchive(files, File(temporary.root, "topics-snapshot"), zip,
                "{}".toByteArray(), repository = repository, snapshotTopics = { _, _ -> error("unexpected topics") })
        }
        return archive
    }

    private fun unpack(archive: File): Pair<File, JSONObject> {
        val pending = File(privateRoot, "control-settings-restore").apply { mkdirs() }
        val payload = File(pending, toolDataPayload).apply { mkdir() }
        unpackControlToolDataArchive(archive, payload) {}
        val settings = JSONObject(File(payload, toolDataSettingsEntry).readText())
        repository.validateBackup(settings, payload)
        return pending to settings
    }

    private fun restore(pending: File, settings: JSONObject, failAfterApply: Boolean = false) {
        var previous: String? = null
        try {
            repository.withBackupRestore(pending, repository.readBackup(settings)) { transfer ->
                transfer.checkForwardResume(cache)
                transactControlSettings(pending, cache, {
                    transfer.capture()
                    "{}".toByteArray()
                }, {
                    previous = transfer.apply()
                    if (failAfterApply) throw IOException("synthetic later settings failure")
                }, { transfer.rollback() })
            }
        } finally { repository.cleanupRetiredBackups() }
        if (settings.has(personalAppsBackupKey)) repository.notifyBackupRestored(previous)
    }

    @Test fun abandonedExportPinsExpireAndRepeatedImportsRetainOnlyPreviousAndLeasedGenerations() {
        val abandoned = generation("abandoned")
        val pins = File(privateRoot, "apps-repository/exports").apply { mkdirs() }
        val abandonedPin = File(pins, UUID.randomUUID().toString()).apply { writeText(abandoned) }
        val incompletePin = File(pins, UUID.randomUUID().toString()).apply { createNewFile() }
        val leased = generation("leased")
        repository.save(selection().copy(preview = leased), null)
        val lease = repository.pin(leased, taskId = 34)
        repository.cleanupPreviews(null)
        assertFalse(abandonedPin.exists())
        assertFalse(incompletePin.exists())
        assertFalse(File(repository.previews, abandoned).exists())
        var previous = leased
        repeat(3) {
            previous = requireNotNull(repository.read()?.preview)
            val (pending, settings) = unpack(export())
            restore(pending, settings)
        }
        assertEquals(setOf(leased, previous, repository.read()!!.preview), repository.previews.list()!!.toSet())
        assertEquals(lease, repository.pin(leased, lease, taskId = 34))
    }

    @Test fun archiveRoundTripUsesFreshGenerationAndTargetCheckoutAndPreservesLeases() {
        val original = generation("published")
        repository.save(selection().copy(preview = original), null)
        val lease = repository.pin(original, taskId = 24)
        val root = File(repository.previews, original)
        File(root, ".lock").writeText("host lock")
        File(root, ".notes.origin").writeText("local identity")
        File(root, "notes/.installation").writeText("host identity")
        val review = repository.reviewStage(lease, original).apply { writeText("local review") }
        repository.publishReview(lease)
        val origins = File(privateRoot, "browser-apps/.repository-origins/$original").apply { mkdirs() }
        File(origins, "local").writeText("retain")
        val archive = export()
        ZipFile(archive).use { zip ->
            val metadata = JSONObject(zip.getInputStream(zip.getEntry(toolDataSettingsEntry)).bufferedReader().use { it.readText() })
                .getJSONObject(personalAppsBackupKey)
            assertEquals(setOf("account", "remote", "authentication"), metadata.getJSONObject("selection").keys().asSequence().toSet())
            assertFalse(zip.entries().asSequence().any { it.name.contains(".installation") || it.name.contains(".origin") ||
                it.name.contains(".lock") || it.name.contains(".control-preview") || it.name.contains("review") })
        }
        val (pending, settings) = unpack(archive)
        restore(pending, settings)
        val restored = requireNotNull(repository.read())
        assertNotEquals(original, restored.preview)
        assertTrue(restored.checkout.startsWith("/target/home/"))
        assertEquals("published", File(repository.previewDirectory(), "notes/index.html").readText())
        assertEquals("1", File(repository.previewDirectory(), ".control-preview").readText())
        assertEquals(lease, repository.pin(original, lease, taskId = 24))
        assertEquals("local review", repository.reviewArchive(lease).readText())
        assertEquals("retain", File(origins, "local").readText())
        assertTrue(root.isDirectory)
        assertFalse(review.exists())
    }

    @Test fun exportPinsItsSelectionWhileAnotherPublicationAndCleanupProceed() {
        val first = generation("first")
        val selected = selection().copy(preview = first)
        repository.save(selected, null)
        repository.withBackupSnapshot { backup, directory ->
            val second = generation("second")
            repository.save(selected.copy(preview = second), selected)
            repository.cleanupPreviews(null)
            assertEquals(first, backup.selection?.preview)
            assertEquals("first", File(directory, "notes/index.html").readText())
        }
        repository.cleanupPreviews(null)
        assertFalse(File(repository.previews, first).exists())
    }

    @Test fun oldAbsentClearAndEmptyPreviewRemainDistinct() {
        val old = generation("old")
        val selected = selection().copy(preview = old)
        repository.save(selected, null)
        val lease = repository.pin(old, taskId = 31)
        fun staged(value: PersonalAppsBackup?): Pair<File, JSONObject> {
            val pending = File(privateRoot, "control-settings-restore").apply { mkdir() }
            val payload = File(pending, toolDataPayload).apply { mkdir() }
            val settings = JSONObject()
            value?.let { settings.put(personalAppsBackupKey, it.toJson()) }
            if (value?.hasPreview == true) File(payload, personalAppsBackupRoot).mkdir()
            repository.validateBackup(settings, payload)
            return pending to settings
        }
        staged(null).let { (pending, settings) -> restore(pending, settings) }
        assertEquals(selected, repository.read())
        assertEquals(lease, repository.pin(old, lease, taskId = 31))
        staged(PersonalAppsBackup(selection(), false)).let { (pending, settings) -> restore(pending, settings) }
        assertNotNull(repository.read())
        assertNull(repository.read()?.preview)
        staged(PersonalAppsBackup(selection(), true)).let { (pending, settings) -> restore(pending, settings) }
        assertNotNull(repository.read()?.preview)
        assertEquals(listOf(".control-preview"), repository.previewDirectory()!!.list()!!.toList())
        staged(PersonalAppsBackup(null, false)).let { (pending, settings) -> restore(pending, settings) }
        assertNull(repository.read())
        assertTrue(File(repository.previews, old).isDirectory)
        assertEquals(lease, repository.pin(old, lease, taskId = 31))
    }

    @Test fun captureBeforeRollbackMarkerPreservesOriginalAndCanResumeAfterOriginalRecord() {
        val old = generation("old")
        val selected = selection().copy(preview = old)
        repository.save(selected, null)
        val lease = repository.pin(old, taskId = 32)
        val original = File(files, "apps-repository.properties").readBytes()
        for (originalRecorded in listOf(false, true)) {
            val (pending, settings) = unpack(export())
            repository.withBackupRestore(pending, repository.readBackup(settings)) { transfer -> transfer.capture() }
            assertFalse(File(pending, "rollback").exists())
            assertArrayEquals(original, File(files, "apps-repository.properties").readBytes())
            if (originalRecorded) {
                writeTransferRecord(File(pending, "original.json"), "{}".toByteArray())
                restore(pending, settings)
                assertNotEquals(old, repository.read()?.preview)
            } else {
                assertThrows(IllegalStateException::class.java) { restore(pending, settings) }
                assertEquals(selected, repository.read())
            }
            assertFalse(pending.exists())
            assertEquals(lease, repository.pin(old, lease, taskId = 32))
            assertTrue(File(repository.previews, old).isDirectory)
        }
    }

    @Test fun laterFailureRestoresExactMetadataAndRetiresOnlyImportedGeneration() {
        val old = generation("old")
        repository.save(selection().copy(preview = old), null)
        val metadata = File(files, "apps-repository.properties")
        metadata.appendText("# retain exact original bytes\n")
        val original = metadata.readBytes()
        val (pending, settings) = unpack(export())
        assertThrows(IOException::class.java) { restore(pending, settings, failAfterApply = true) }
        assertArrayEquals(original, metadata.readBytes())
        assertEquals(listOf(old), repository.previews.list()!!.toList())
        assertFalse(pending.exists())
    }

    @Test fun forwardResumeRejectsAnInterveningSelectionWithoutRestoringStaleMetadata() {
        val old = generation("old")
        val selected = selection().copy(preview = old)
        repository.save(selected, null)
        val (pending, settings) = unpack(export())
        repository.withBackupRestore(pending, repository.readBackup(settings)) { transfer -> transfer.capture() }
        writeTransferRecord(File(pending, "original.json"), "{}".toByteArray())
        val current = selected.copy(preview = generation("changed during interruption"))
        repository.save(current, selected)
        val currentBytes = File(files, "apps-repository.properties").readBytes()
        assertThrows(IOException::class.java) { restore(pending, settings, failAfterApply = true) }
        assertEquals(current, repository.read())
        assertArrayEquals(currentBytes, File(files, "apps-repository.properties").readBytes())
        assertFalse(pending.exists())
    }

    @Test fun interruptedPublicationBlocksReadersWritersAndCleanupUntilIdempotentRollback() {
        val old = generation("old")
        val selected = selection().copy(preview = old)
        repository.save(selected, null)
        val (pending, settings) = unpack(export())
        repository.withBackupRestore(pending, repository.readBackup(settings)) { transfer ->
            transfer.capture()
            writeTransferRecord(File(pending, "original.json"), "{}".toByteArray())
            writeTransferRecord(File(pending, "rollback"), byteArrayOf(1))
            transfer.apply()
        }
        assertThrows(IllegalStateException::class.java) { repository.read() }
        assertThrows(IllegalStateException::class.java) { repository.save(selection(), selected) }
        repository.cleanupPreviews(null)
        assertTrue(File(repository.previews, old).isDirectory)
        val restarted = PersonalAppsRepository(files, privateRoot, "/target/home")
        restarted.withBackupRestore(pending, restarted.readBackup(settings)) { transfer ->
            transfer.rollback()
            transfer.rollback()
        }
        assertThrows(IOException::class.java) { restore(pending, settings) }
        assertEquals(selected, restarted.read())
        assertEquals(listOf(old), repository.previews.list()!!.toList())
    }

    @Test fun rejectsOrphanMismatchedUnknownAndIdentityPayloadsBeforeRestore() {
        val payload = temporary.newFolder("payload")
        val root = File(payload, personalAppsBackupRoot)
        root.mkdir()
        assertThrows(IllegalArgumentException::class.java) { repository.validateBackup(JSONObject(), payload) }
        for (backup in listOf(PersonalAppsBackup(null, false), PersonalAppsBackup(selection(), false))) {
            assertThrows(IllegalArgumentException::class.java) {
                repository.validateBackup(JSONObject().put(personalAppsBackupKey, backup.toJson()), payload)
            }
        }
        root.delete()
        val selected = JSONObject().put(personalAppsBackupKey, PersonalAppsBackup(selection(), true).toJson())
        assertThrows(IllegalArgumentException::class.java) { repository.validateBackup(selected, payload) }
        selected.getJSONObject(personalAppsBackupKey).put("version", 2)
        assertThrows(IllegalArgumentException::class.java) { repository.validateBackup(selected, payload) }
        selected.getJSONObject(personalAppsBackupKey).put("version", 1)
        File(root, "notes").mkdirs()
        File(root, "notes/index.html").writeText("app")
        File(root, "notes/.installation").writeText("foreign identity")
        assertThrows(IllegalArgumentException::class.java) { repository.validateBackup(selected, payload) }
    }

    @Test fun archiveRejectsGitPathsAndLinksWithoutFollowingThem() {
        val archive = File(temporary.root, "unsafe.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            for (name in listOf(toolDataSettingsEntry, "personal-apps/notes/.git/config")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write("{}".toByteArray())
                zip.closeEntry()
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            unpackControlToolDataArchive(archive, temporary.newFolder("unpack")) {}
        }
        val old = generation("app")
        repository.save(selection().copy(preview = old), null)
        Files.createSymbolicLink(File(repository.previews, "$old/notes/leak.js").toPath(),
            File(temporary.root, "unavailable").toPath())
        assertThrows(IllegalArgumentException::class.java) { export() }
    }
}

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

class PersonalAppsRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val files by lazy { temporary.newFolder("files") }
    private val privateRoot by lazy { temporary.newFolder("private") }
    private val repository by lazy { PersonalAppsRepository(files, privateRoot) }
    private fun selection() = PersonalAppsSelection.create("owner", "", true, "/termux/home")

    private fun generation(text: String): String {
        val id = UUID.randomUUID().toString()
        val folder = File(repository.previews, "$id/notes").apply { mkdirs() }
        File(folder, "index.html").writeText(text)
        File(folder.parentFile, ".control-preview").writeText("1")
        return id
    }

    @Test fun selectionUsesOneNonsecretDiscoverableCheckoutAndRejectsStaleSave() {
        val selected = selection()
        assertEquals("https://github.com/owner/control-scripts.git", selected.remote)
        repository.save(selected, null)
        val metadata = Properties().apply { File(files, "apps-repository.properties").inputStream().use(::load) }
        assertEquals(selected.checkout, metadata.getProperty("checkout"))
        assertEquals("github-cli", metadata.getProperty("authentication"))
        val changed = PersonalAppsSelection.create("owner", "git@example.test:owner/my-apps.git", false, "/termux/home")
        assertThrows(IllegalStateException::class.java) { repository.save(changed, null) }
        assertEquals(selected, repository.read())
        repository.save(changed, selected)
        assertEquals(changed, repository.read())
    }

    @Test fun credentialsAndExecutableRemoteTransportsAreRejected() {
        for (remote in listOf("https://owner:secret@example.test/apps.git", "ext::command", "-option",
            "https://example.test/apps.git?token=secret", "ssh://owner:secret@example.test/apps.git")) {
            assertThrows(IllegalArgumentException::class.java) {
                PersonalAppsSelection.create("owner", remote, false, "/termux/home")
            }
        }
        assertEquals("ssh://git@example.test/owner/apps.git", PersonalAppsSelection.create("owner",
            "ssh://git@example.test/owner/apps.git", false, "/termux/home").remote)
    }

    @Test fun previewsHaveIndependentOriginsAndPinnedReadsSurviveRepeatedPublication() {
        val first = generation("first")
        repository.save(selection().copy(preview = first), null)
        val store = BrowserAppStore(File(privateRoot, "browser-apps"), File(files, "apps")) { revision ->
            if (revision == null) repository.previewDirectory() else repository.generationDirectory(revision)
        }
        val row = store.list().single()
        assertEquals(first, row.repositoryGeneration)
        val original = BrowserAppSnapshot(requireNotNull(store.read("notes", first)))
        val lease = repository.pin(first)
        var previous = first
        repeat(3) { index ->
            val next = generation("revision $index")
            repository.save(selection().copy(preview = next), repository.read())
            repository.cleanupPreviews(previous)
            assertNotEquals(original.app.originId, store.list().single().originId)
            assertEquals(original.revision, BrowserAppSnapshot(requireNotNull(store.read("notes", first))).revision)
            previous = next
        }
        assertEquals(lease, repository.pin(first, lease))
        repository.release(lease)
        repository.cleanupPreviews(previous)
        assertFalse(File(repository.previews, first).exists())
    }

    @Test fun localAndLegacyAppsWinWithoutReplacingRepositorySource() {
        val id = generation("repository")
        repository.save(selection().copy(preview = id), null)
        val local = File(files, "apps")
        val store = BrowserAppStore(File(privateRoot, "browser-apps"), local) { revision ->
            if (revision == null) repository.previewDirectory() else repository.generationDirectory(revision)
        }
        store.put("notes", "Legacy", "legacy")
        assertEquals("legacy", store.read("notes")?.html)
        assertNull(store.list().single().repositoryGeneration)
        val folder = File(local, "notes").apply { mkdirs() }
        File(folder, "index.html").writeText("local edit")
        assertEquals("local edit", store.read("notes")?.html)
        assertEquals("repository", store.read("notes", id)?.html)
        assertEquals("local edit", File(folder, "index.html").readText())
    }

    @Test fun cleanupPreservesUnknownOwnershipAndRemovesOnlyOwnedUnreferencedPreviews() {
        val discarded = generation("old")
        val previous = generation("previous")
        val current = generation("current")
        val unknown = File(repository.previews, UUID.randomUUID().toString()).apply { mkdirs() }
        val stage = File(repository.previews, ".receiving-abandoned").apply { mkdirs() }
        repository.save(selection().copy(preview = current), null)
        repository.cleanupPreviews(previous)
        assertFalse(File(repository.previews, discarded).exists())
        assertTrue(File(repository.previews, previous).exists())
        assertTrue(File(repository.previews, current).exists())
        assertTrue(unknown.exists())
        assertFalse(stage.exists())
        val preserved = generation("unknown lease")
        File(privateRoot, "apps-repository/viewers").mkdirs()
        File(privateRoot, "apps-repository/viewers/unknown").writeText("unreadable ownership")
        repository.cleanupPreviews(null)
        assertTrue(File(repository.previews, preserved).exists())
    }

    @Test fun failedLeaseEnumerationRetainsPreviewsAndOnlyRemovedTasksLoseTheirLease() {
        val current = generation("current")
        val removed = generation("removed task")
        val restored = generation("restorable task")
        val unknown = generation("unknown task")
        val state = PersonalAppsRepository(files, privateRoot) { setOf(22) }
        state.save(selection().copy(preview = current), null)
        state.pin(removed, taskId = 11)
        val retained = state.pin(restored, taskId = 22)
        state.pin(unknown)
        state.cleanupPreviews(null)
        assertFalse(File(state.previews, removed).exists())
        assertTrue(File(state.previews, restored).exists())
        assertTrue(File(state.previews, unknown).exists())
        assertEquals(retained, state.pin(restored, retained, 22))
        removeControlTree(File(privateRoot, "apps-repository/viewers"))
        File(privateRoot, "apps-repository/viewers").writeText("Cannot enumerate as a directory")
        state.cleanupPreviews(null)
        assertTrue(File(state.previews, restored).exists())
    }
}
