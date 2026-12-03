package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/** JVM source/ZIP tests and context-free Store admission; no runtime, Context or subprocess. */
class NativePluginSourceTest {
    @get:Rule val temp = TemporaryFolder()

    private val shellManifest = """{"id":"sample","name":"Sample","version":"1","description":"Fixture","backend":"app","runtime":"shell","hooks":{"run":"run.sh"}}"""
    private val caffeineFiles = listOf("acquire.json", "plugin.json", "release.json")

    private fun shellSource(): File = temp.newFolder().also {
        File(it, "plugin.json").writeText(shellManifest)
        File(it, "run.sh").writeText("#!/bin/sh\nexit 0\n")
    }

    private fun caffeineSource(): File {
        // Pinned test-only copy of the complete plugins/caffeine source at Injector commit
        // aca2489e1d6b2572359122a90845ad7133e050ef. Copied bytes verified against these Git blobs:
        // acquire.json: ee718b3c89ce2651025fe302703da1163e024afb
        // plugin.json:  b9429c5e278f95239a4f3b3ad5ecf1c4f0eb8d9e
        // release.json: a192c1e23c38c21abc023a925247ff1031579c1e
        // This tests the pinned three-file source closure, not a consumer's mutable checkout.
        return temp.newFolder().also { directory ->
            caffeineFiles.forEach { name ->
                val resource = "native-plugin-source/caffeine/$name"
                requireNotNull(javaClass.classLoader.getResourceAsStream(resource)) {
                    "Missing test fixture resource: $resource"
                }.use { input ->
                    File(directory, name).outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
    }

    private fun packageBytes(directory: File): ByteArray = ByteArrayOutputStream().also {
        NativePluginSource.writePackage(directory, it)
    }.toByteArray()

    private fun zipFiles(bytes: ByteArray): LinkedHashMap<String, ByteArray> {
        val files = linkedMapOf<String, ByteArray>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                assertFalse(entry.isDirectory)
                assertNull("Duplicate ZIP entry", files.put(entry.name, zip.readBytes()))
                zip.closeEntry()
            }
        }
        return files
    }

    private fun reject(directory: File, messagePart: String) {
        val inspectFailure = assertThrows(IllegalArgumentException::class.java) {
            NativePluginSource.inspect(directory)
        }
        assertTrue(inspectFailure.message, inspectFailure.message.orEmpty().contains(messagePart))
        val output = ObservedOutput()
        val writeFailure = assertThrows(IllegalArgumentException::class.java) {
            NativePluginSource.writePackage(directory, output)
        }
        assertTrue(writeFailure.message, writeFailure.message.orEmpty().contains(messagePart))
        assertEquals(0, output.bytes.size())
        assertFalse(output.closed)
        assertFalse(output.flushed)
    }

    @Test fun pinnedCaffeineThreeFileSourceRoundTripsAsFinishedDeterministicZip() {
        val source = caffeineSource()
        val expected = NativePluginSource.Metadata("caffeine", "Caffeine", "0.1.0")
        assertEquals(expected, NativePluginSource.inspect(source))
        val output = ObservedOutput()
        assertEquals(expected, NativePluginSource.writePackage(source, output))
        assertFalse(output.closed)
        assertFalse(output.flushed)
        val first = output.bytes.toByteArray()
        // Source timestamps and directory iteration order must not affect the package bytes.
        val reordered = temp.newFolder()
        caffeineFiles.reversed().forEach { name ->
            File(source, name).copyTo(File(reordered, name))
            assertTrue(File(reordered, name).setLastModified(1_600_000_000_000L))
        }
        assertArrayEquals(first, packageBytes(reordered))
        val archive = temp.newFile("caffeine.zip").apply { writeBytes(first) }
        val restored = temp.newFolder()
        // ZipFile needs a finished central directory; streaming entry reads alone don't prove that.
        ZipFile(archive).use { zip ->
            assertEquals(caffeineFiles, zip.entries().asSequence().map { it.name }.toList())
            for (name in caffeineFiles) {
                val bytes = zip.getInputStream(zip.getEntry(name)).use { it.readBytes() }
                assertArrayEquals(File(source, name).readBytes(), bytes)
                File(restored, name).writeBytes(bytes)
            }
        }
        assertEquals(expected, NativePluginSource.inspect(restored))
    }

    @Test fun generatedCaffeineZipPassesStoreAdmissionAsNewDisabledInstallation() {
        val source = caffeineSource()
        val before = snapshot(source)
        val expected = PluginManifest.parse(File(source, "plugin.json").readText())
        val storeRoot = temp.newFolder("private-store")
        val store = PluginStore(storeRoot, context = null)
        assertTrue(store.list().isEmpty())
        try {
            val installed = packageBytes(source).inputStream().use { store.install(it) }
            assertEquals(expected, installed.manifest)
            assertFalse(installed.enabled)
            assertEquals(File(storeRoot, "objects"), installed.directory.parentFile)
            assertEquals(File(storeRoot, "state"), installed.stateDirectory.parentFile)
            assertNotEquals(source.canonicalFile, installed.directory.canonicalFile)
            assertTrue(installed.stateDirectory.isDirectory)
            assertEquals(caffeineFiles.toSet(), installed.directory.list()!!.toSet())
            caffeineFiles.forEach { name ->
                assertArrayEquals(File(source, name).readBytes(), File(installed.directory, name).readBytes())
            }
            // Reopen through the ordinary File-backed index to verify persisted admission.
            assertEquals(listOf(installed), PluginStore(storeRoot, context = null).list())
            assertEquals(before, snapshot(source))
        } finally {
            // Store makes object files immutable; restore fixture permissions for JUnit cleanup.
            File(storeRoot, "objects").walkTopDown().forEach { it.setWritable(true, true) }
        }
    }

    @Test fun nestedAssetsAndEmptyFilesRetainExactBytesAndRelativeNames() {
        val source = shellSource()
        val asset = File(source, "assets/nested/data.bin")
        assertTrue(asset.parentFile.mkdirs())
        val payload = byteArrayOf(0, -1, 13, 10, 127)
        asset.writeBytes(payload)
        File(source, "assets/empty").writeBytes(byteArrayOf())
        assertTrue(File(source, "empty-directory").mkdir())
        val files = zipFiles(packageBytes(source))
        assertEquals(listOf("assets/empty", "assets/nested/data.bin", "plugin.json", "run.sh"), files.keys.toList())
        assertArrayEquals(payload, files.getValue("assets/nested/data.bin"))
        assertArrayEquals(byteArrayOf(), files.getValue("assets/empty"))
        assertArrayEquals(File(source, "plugin.json").readBytes(), files.getValue("plugin.json"))
        assertArrayEquals(File(source, "run.sh").readBytes(), files.getValue("run.sh"))
    }

    @Test fun missingBuiltHookFailsClearlyWithoutCreatingIt() {
        val source = shellSource()
        File(source, "plugin.json").writeText(shellManifest.replace("\"shell\"", "\"binary\"")
            .replace("run.sh", "bin/missing-built-payload"))
        reject(source, "Missing declared hook/payload: bin/missing-built-payload")
        assertFalse(File(source, "bin").exists())
    }

    @Test fun requiresDirectRootManifestAndRejectsBothAmbiguousMarkers() {
        val missing = shellSource()
        assertTrue(File(missing, "nested").mkdir())
        Files.move(File(missing, "plugin.json").toPath(), File(missing, "nested/plugin.json").toPath())
        reject(missing, "Missing direct-root plugin.json")
        for (marker in listOf("index.html", "drawing.ui")) {
            val source = shellSource()
            File(source, marker).writeText("ambiguous")
            reject(source, "Ambiguous source root")
        }
    }

    @Test fun currentNativePayloadIsValidatedEvenAfterSuccessfulInspect() {
        val source = caffeineSource()
        NativePluginSource.inspect(source)
        File(source, "release.json").writeText(File(source, "acquire.json").readText())
        reject(source, "Native action does not match its hook")
    }

    @Test fun missingDeclaredIconAndEscapingHookPathsAreRejected() {
        val icon = shellSource()
        File(icon, "plugin.json").writeText(shellManifest.replace("\"run\":\"run.sh\"",
            "\"enable\":\"run.sh\",\"disable\":\"run.sh\"").dropLast(1) +
            ""","quickSettings":{"icon":{"path":"missing.png"},"behavior":"toggle"}}""")
        reject(icon, "Missing declared icon payload")
        val escape = shellSource()
        File(escape, "plugin.json").writeText(shellManifest.replace("run.sh", "../outside.sh"))
        reject(escape, "Invalid plugin.json")
    }

    @Test fun manifestLimitCountsUtf8BytesAndAllowsExactBoundary() {
        val source = shellSource()
        val manifest = File(source, "plugin.json")
        manifest.writeText(shellManifest + " ".repeat(65536 - shellManifest.toByteArray().size))
        NativePluginSource.inspect(source)
        assertArrayEquals(manifest.readBytes(), zipFiles(packageBytes(source)).getValue("plugin.json"))
        manifest.appendText(" ")
        reject(source, "64 KiB maximum")
        // Fewer than 65536 characters, but more than 65536 UTF-8 bytes.
        val multibyte = shellManifest.replace("Fixture", "é".repeat(33000))
        assertTrue(multibyte.length < 65536)
        manifest.writeText(multibyte)
        reject(source, "64 KiB maximum")
    }

    @Test fun nativeActionLimitAllowsExactBoundaryAndRejectsNextByte() {
        val source = caffeineSource()
        val action = File(source, "acquire.json")
        action.appendText(" ".repeat(4096 - action.length().toInt()))
        NativePluginSource.inspect(source)
        assertArrayEquals(action.readBytes(), zipFiles(packageBytes(source)).getValue("acquire.json"))
        action.appendText(" ")
        reject(source, "4096 bytes maximum")
    }

    @Test fun storeZipEntryLimitAccepts512FilesAndRejects513() {
        val source = shellSource()
        repeat(510) { File(source, "asset-$it").writeBytes(byteArrayOf()) }
        NativePluginSource.inspect(source)
        assertEquals(512, zipFiles(packageBytes(source)).size)
        File(source, "one-too-many").writeBytes(byteArrayOf())
        reject(source, "at most 512 regular files")
    }

    @Test fun treeEntryLimitCountsDirectoriesEvenThoughZipOmitsThem() {
        val source = shellSource()
        repeat(4094) { assertTrue(File(source, "directory-$it").mkdir()) }
        NativePluginSource.inspect(source)
        assertEquals(setOf("plugin.json", "run.sh"), zipFiles(packageBytes(source)).keys)
        assertTrue(File(source, "one-too-many").mkdir())
        reject(source, "Source exceeds 4096 entries")
    }

    @Test fun outputFailurePropagatesWithoutClosingOrFlushingCallerStream() {
        val source = shellSource()
        val output = ObservedOutput(failAfter = 40)
        val failure = assertThrows(IOException::class.java) {
            NativePluginSource.writePackage(source, output)
        }
        assertEquals("Injected output failure", failure.message)
        assertTrue(output.bytes.size() > 0)
        assertFalse(output.closed)
        assertFalse(output.flushed)
        // The failed attempt must not poison future calls on the same immutable source.
        assertEquals(setOf("plugin.json", "run.sh"), zipFiles(packageBytes(source)).keys)
    }

    @Test fun rootAndTreeFileAndDirectorySymlinksAreRejected() {
        val source = shellSource()
        val rootLink = File(temp.root, "root-link")
        val leaf = File(source, "linked-file")
        val linkedDirectory = File(source, "linked-directory")
        try {
            Files.createSymbolicLink(rootLink.toPath(), source.toPath())
            reject(rootLink, "Source root must be a regular directory")
            Files.createSymbolicLink(leaf.toPath(), File(source, "run.sh").toPath())
            reject(source, "Symlinks and special files")
            Files.delete(leaf.toPath())
            val outside = temp.newFolder()
            Files.createSymbolicLink(linkedDirectory.toPath(), outside.toPath())
            reject(source, "Symlinks and special files")
        } finally {
            // TemporaryFolder's recursive deletion must not follow our test links.
            Files.deleteIfExists(linkedDirectory.toPath())
            Files.deleteIfExists(leaf.toPath())
            Files.deleteIfExists(rootLink.toPath())
        }
    }

    @Test fun trustedAncestorAliasWorksButDoesNotAllowSymlinkAtSuppliedRoot() {
        val source = shellSource()
        val alias = File(temp.newFolder(), "private-directory-alias")
        val leaf = File(source.parentFile, "aliased-leaf")
        try {
            Files.createSymbolicLink(alias.toPath(), source.parentFile.toPath())
            val aliasedSource = File(alias, source.name)
            assertEquals(NativePluginSource.inspect(source), NativePluginSource.inspect(aliasedSource))
            assertArrayEquals(packageBytes(source), packageBytes(aliasedSource))
            Files.createSymbolicLink(leaf.toPath(), source.toPath())
            reject(File(alias, leaf.name), "Source root must be a regular directory")
        } finally {
            Files.deleteIfExists(leaf.toPath())
            Files.deleteIfExists(alias.toPath())
        }
    }

    @Test fun gitDirectoryAndGitFileAreRejectedAtAnyDepth() {
        for (directory in listOf(false, true)) {
            val source = shellSource()
            val git = File(source, "nested/.git")
            assertTrue(git.parentFile.mkdir())
            if (directory) assertTrue(git.mkdir()) else git.writeText("gitdir: /outside")
            reject(source, "Git metadata is not allowed")
        }
    }

    @Test fun inspectAndWriteLeaveSourceAndHostStateUnchangedAndNeverRunShell() {
        val source = shellSource()
        val marker = File(temp.root, "hook-was-executed")
        val quotedMarker = "'" + marker.path.replace("'", "'\\''") + "'"
        File(source, "run.sh").writeText("#!/bin/sh\nprintf executed > $quotedMarker\n")
        val host = temp.newFolder("host-state")
        for (name in listOf("installed/sample", "enabled/sample", "approvals/sample", "state/sample")) {
            File(host, name).apply { parentFile.mkdirs(); writeText("unchanged") }
        }
        val before = snapshot(temp.root)
        assertEquals(NativePluginSource.Metadata("sample", "Sample", "1"), NativePluginSource.inspect(source))
        val output = ObservedOutput()
        NativePluginSource.writePackage(source, output)
        assertEquals(before, snapshot(temp.root))
        assertFalse(marker.exists())
        assertArrayEquals(File(source, "run.sh").readBytes(), zipFiles(output.bytes.toByteArray()).getValue("run.sh"))
    }

    private fun snapshot(root: File): Map<String, String> = root.walkTopDown().associate { file ->
        val digest = if (file.isDirectory) "directory" else MessageDigest.getInstance("SHA-256")
            .digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        file.relativeTo(root).invariantSeparatorsPath to "$digest:${file.lastModified()}:${file.canExecute()}"
    }

    private class ObservedOutput(private val failAfter: Int? = null) : OutputStream() {
        val bytes = ByteArrayOutputStream()
        var closed = false
        var flushed = false

        override fun write(value: Int) {
            if (failAfter != null && bytes.size() >= failAfter) throw IOException("Injected output failure")
            bytes.write(value)
        }

        override fun close() { closed = true }
        override fun flush() { flushed = true }
    }
}
