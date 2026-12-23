package app.smallthingz.injector

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Pure source-folder validation and ZIP packaging for the existing plugin import review flow.
 *
 * The directory must be a host-owned, private, immutable generation exported from tracked source,
 * with plugin.json directly inside it. The host owns that provenance and must keep the generation
 * alive throughout each call; this adapter neither consults Git nor filters out untracked files.
 * The supplied root itself must not be a symlink; trusted ancestor aliases (for example Android
 * app-private directory aliases) are resolved before traversal. Entries inside it cannot be links.
 * Reads are bounded and packaging checks the bytes again, but this is not an atomic snapshot of
 * an arbitrary live checkout. No payload is built, installed, approved, enabled or executed.
 *
 * Invalid content, paths, file types, limits or observed source changes throw
 * [IllegalArgumentException]. Filesystem and output I/O failures propagate as [IOException].
 * Parser failures are wrapped in IllegalArgumentException with their cause. Error messages are
 * descriptive, not stable error codes. Each call validates the current payload, not a cached result.
 */
object NativePluginSource {
    data class Metadata(val id: String, val name: String, val version: String)

    /** Validates the entire source tree, including reading every regular file within the limits. */
    @JvmStatic
    @Throws(IOException::class)
    fun inspect(directory: File): Metadata = prepare(directory).metadata

    /**
     * Writes a ZIP with sorted relative file paths, original bytes and fixed entry timestamps.
     * Empty directories are omitted. The caller owns [output], its destination and its lifetime:
     * this method never closes or flushes it, and the caller must discard all output on failure.
     * Output must not modify the source generation. Success finishes the ZIP before returning.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun writePackage(directory: File, output: OutputStream): Metadata {
        val source = prepare(directory)
        // Closing ZipOutputStream releases its deflater, but must not close the caller's stream.
        ZipOutputStream(PackageOutput(output)).use { zip ->
            for (file in source.files) {
                zip.putNextEntry(ZipEntry(file.entry.relative).apply { time = 0L })
                val digest = readFile(file.entry, zip)
                require(MessageDigest.isEqual(file.digest, digest)) {
                    "Source changed while packaging: ${file.entry.relative}"
                }
                zip.closeEntry()
            }
        }
        return source.metadata
    }

    private const val MANIFEST_LIMIT = 64L * 1024
    private const val NATIVE_ACTION_LIMIT = 4096L
    private const val TREE_ENTRY_LIMIT = 4096
    // PluginStore.checkCentralDirectory currently accepts only 512 ZIP entries. Keep output
    // compatible without coupling this pure adapter to the Android-backed store.
    private const val ZIP_ENTRY_LIMIT = 512
    // PluginStore bounds both the input archive and the total extracted payload at 128 MiB.
    private const val BYTE_LIMIT = 128L * 1024 * 1024

    private data class Entry(val path: Path, val relative: String, val size: Long)
    private data class ValidatedFile(val entry: Entry, val digest: ByteArray)
    private data class Prepared(val metadata: Metadata, val files: List<ValidatedFile>)

    private fun prepare(directory: File): Prepared {
        val entries = scan(directory)
        val manifestEntry = requireNotNull(entries.find { it.relative == "plugin.json" }) {
            "Missing direct-root plugin.json"
        }
        val manifestBytes = ByteArrayOutputStream()
        require(manifestEntry.size in 1..MANIFEST_LIMIT) { "Missing or oversized plugin.json (64 KiB maximum)" }
        val manifestDigest = readFile(manifestEntry, manifestBytes)
        val manifest = parseContent("plugin.json") {
            PluginManifest.parse(manifestBytes.toString(Charsets.UTF_8.name())).also {
                it.ui?.validateDefaultSize()
                it.validateSettingsContract()
            }
        }
        val hooks = manifest.hooks
        val paths = entries.mapTo(HashSet()) { it.relative }
        listOfNotNull(hooks.enable, hooks.disable, hooks.run, hooks.configure, hooks.inspect,
            manifest.liveUpdate?.inspect, manifest.session?.hook).distinct().forEach { hook ->
            require(hook in paths) {
                "Missing declared hook/payload: $hook. Publish the required file before packaging; no payloads are built here."
            }
        }
        (manifest.quickSettings?.icon as? PluginIconSpec.LocalPng)?.let { icon ->
            require(icon.path in paths) { "Missing declared icon payload: ${icon.path}" }
        }
        // Match PluginStore's prepublication native-action checks using its existing pure parser.
        val actions = if (manifest.runtime == "native") {
            listOf("enable" to hooks.enable, "run" to hooks.run, "disable" to hooks.disable)
                .filter { it.second != null }
        } else emptyList()
        val files = entries.map { entry ->
            val events = actions.filter { it.second == entry.relative }.map { it.first }
            if (events.isNotEmpty()) {
                require(entry.size in 1..NATIVE_ACTION_LIMIT) {
                    "Missing or oversized native action: ${entry.relative} (4096 bytes maximum)"
                }
            }
            val bytes = if (entry == manifestEntry) manifestBytes
                else if (events.isNotEmpty()) ByteArrayOutputStream() else null
            val digest = if (entry == manifestEntry) manifestDigest else readFile(entry, bytes)
            for (event in events) {
                parseContent("${entry.relative} ($event)") {
                    PluginNativeAction.parse(requireNotNull(bytes).toString(Charsets.UTF_8.name()), manifest, event)
                }
            }
            ValidatedFile(entry, digest)
        }
        return Prepared(Metadata(manifest.id, manifest.name, manifest.version), files)
    }

    private inline fun <T> parseContent(path: String, parse: () -> T): T = try {
        parse()
    } catch (failure: Exception) {
        throw IllegalArgumentException("Invalid $path: ${failure.message ?: failure.javaClass.simpleName}", failure)
    }

    private fun scan(directory: File): List<Entry> = try {
        scanTree(directory)
    } catch (failure: DirectoryIteratorException) {
        throw failure.cause ?: failure
    }

    private fun scanTree(directory: File): List<Entry> {
        val suppliedRoot = directory.toPath().toAbsolutePath().normalize()
        require(Files.readAttributes(suppliedRoot, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isDirectory) {
            "Source root must be a regular directory, not a symlink"
        }
        val root = suppliedRoot.toRealPath()
        require(root.none { it.toString().equals(".git", ignoreCase = true) }) { "Git metadata is not a plugin source" }
        val pending = ArrayDeque<Path>()
        pending.add(root)
        val files = mutableListOf<Entry>()
        var entryCount = 0
        var totalBytes = 0L
        while (pending.isNotEmpty()) {
            val parent = pending.removeFirst()
            require(Files.readAttributes(parent, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isDirectory &&
                parent.toRealPath() == parent) { "Source directory changed or traverses a symlink" }
            Files.newDirectoryStream(parent).use { children ->
                for (child in children) {
                    require(++entryCount <= TREE_ENTRY_LIMIT) { "Source exceeds 4096 entries" }
                    require(child.startsWith(root) && child.normalize() == child) { "Source path escapes its root" }
                    val relative = root.relativize(child).joinToString("/") { it.toString() }
                    parseContent("source path $relative") { PluginManifest.path(relative) }
                    require(!child.fileName.toString().equals(".git", ignoreCase = true)) {
                        "Git metadata is not allowed: $relative"
                    }
                    require(relative != "index.html" && relative != "drawing.ui") {
                        "Ambiguous source root: plugin.json cannot coexist with $relative"
                    }
                    val attributes = Files.readAttributes(child, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                    require(attributes.isDirectory || attributes.isRegularFile) {
                        "Symlinks and special files are not allowed: $relative"
                    }
                    if (attributes.isDirectory) {
                        pending.add(child)
                    } else {
                        require(files.size < ZIP_ENTRY_LIMIT) { "PluginStore packages support at most 512 regular files" }
                        require(attributes.size() in 0..(BYTE_LIMIT - totalBytes)) { "Source exceeds 128 MiB" }
                        totalBytes += attributes.size()
                        files.add(Entry(child, relative, attributes.size()))
                    }
                }
            }
        }
        return files.sortedBy { it.relative }
    }

    /** Reads at most the inventoried size plus one byte; only bounded descriptor bytes are retained. */
    private fun readFile(entry: Entry, output: OutputStream?): ByteArray {
        fun checkFile() {
            val attributes = Files.readAttributes(entry.path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            require(attributes.isRegularFile && attributes.size() == entry.size && entry.path.toRealPath() == entry.path) {
                "Source changed or traverses a symlink: ${entry.relative}"
            }
        }
        checkFile()
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(entry.path, READ, NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(8192)
            var count = 0L
            while (true) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), entry.size - count + 1).toInt())
                if (read < 0) break
                count += read
                require(count <= entry.size) { "Source grew during read: ${entry.relative}" }
                digest.update(buffer, 0, read)
                output?.write(buffer, 0, read)
            }
            require(count == entry.size) { "Source shrank during read: ${entry.relative}" }
        }
        checkFile()
        return digest.digest()
    }

    /** Bounds compressed archive bytes too, including headers and the central directory. */
    private class PackageOutput(private val destination: OutputStream) : OutputStream() {
        private var count = 0L

        override fun write(value: Int) {
            require(count < BYTE_LIMIT) { "ZIP exceeds PluginStore's 128 MiB archive limit" }
            destination.write(value)
            count++
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            require(length.toLong() <= BYTE_LIMIT - count) { "ZIP exceeds PluginStore's 128 MiB archive limit" }
            destination.write(bytes, offset, length)
            count += length
        }

        // OutputStream's default close/flush are no-ops: ownership stays with the caller.
    }
}
