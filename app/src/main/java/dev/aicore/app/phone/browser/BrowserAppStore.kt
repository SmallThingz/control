package dev.aicore.app.phone.browser

import android.content.Context
import android.content.Intent
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID

data class BrowserAppSummary(val id: String, val title: String, val originId: String)
data class BrowserApp(val id: String, val title: String, val html: String, val originId: String)

/** Stores opaque HTML. All operations are synchronous and suitable for a worker thread. */
class BrowserAppStore internal constructor(private val directory: File, private val changed: () -> Unit) {
    internal constructor(directory: File) : this(directory, {})
    constructor(context: Context) : this(File(context.applicationContext.noBackupFilesDir, "browser-apps"), {
        context.sendBroadcast(Intent(ACTION_CHANGED).setPackage(context.packageName))
    })

    fun list(): List<BrowserAppSummary> = locked { root ->
        Files.newDirectoryStream(root, "*$SUFFIX").use { entries ->
            entries.map { path ->
                val id = path.fileName.toString().removeSuffix(SUFFIX)
                checkId(id)
                input(path) { stream ->
                    val origin = readOrigin(stream)
                    val title = readText(stream, MAX_TITLE_BYTES)
                    val identity = origin ?: upgrade(root, id, title, readHtml(stream))
                    BrowserAppSummary(id, title, identity.asOriginId())
                }
            }.sortedBy { it.id }
        }
    }

    fun read(id: String): BrowserApp? {
        checkId(id)
        return locked { root ->
            try {
                input(root.resolve(id + SUFFIX)) { stream ->
                    val origin = readOrigin(stream)
                    val title = readText(stream, MAX_TITLE_BYTES)
                    val html = readHtml(stream)
                    val identity = origin ?: upgrade(root, id, title, html)
                    BrowserApp(id, title, html, identity.asOriginId())
                }
            } catch (_: NoSuchFileException) {
                null
            }
        }
    }

    fun put(id: String, title: String, html: String): BrowserAppSummary {
        checkId(id)
        require(title.isNotBlank() && title.none { it.isISOControl() }) { "Invalid mini-site title" }
        val titleBytes = encode(title, MAX_TITLE_BYTES)
        val htmlBytes = encode(html, MAX_HTML_BYTES)
        return locked { root ->
            val destination = root.resolve(id + SUFFIX)
            val origin = if (Files.notExists(destination, NOFOLLOW_LINKS)) {
                Files.newDirectoryStream(root, "*$SUFFIX").use { entries ->
                    require(entries.take(MAX_APPS).size < MAX_APPS) { "Mini-site limit reached" }
                }
                UUID.randomUUID()
            } else {
                input(destination, ::readOrigin) ?: UUID.randomUUID()
            }
            writeRecord(root, id, origin, titleBytes, htmlBytes)
            BrowserAppSummary(id, title, origin.asOriginId())
        }.also { changed() }
    }

    private fun UUID.asOriginId() = toString().replace("-", "")

    private fun upgrade(root: Path, id: String, title: String, html: String) = UUID.randomUUID().also {
        writeRecord(root, id, it, title.toByteArray(), html.toByteArray())
    }

    private fun readHtml(stream: DataInputStream): String {
        val html = readText(stream, MAX_HTML_BYTES)
        if (stream.read() != -1) throw IOException("Unexpected trailing mini-site data")
        return html
    }

    private fun writeRecord(root: Path, id: String, origin: UUID, titleBytes: ByteArray, htmlBytes: ByteArray) {
        // A killed writer can leave at most one temporary file. Readers only see the committed name.
        val stage = root.resolve(".pending")
        Files.deleteIfExists(stage)
        try {
            stage.toFile().outputStream().use { file ->
                val out = DataOutputStream(file)
                out.writeInt(FORMAT)
                out.writeLong(origin.mostSignificantBits)
                out.writeLong(origin.leastSignificantBits)
                out.writeInt(titleBytes.size)
                out.write(titleBytes)
                out.writeInt(htmlBytes.size)
                out.write(htmlBytes)
                file.fd.sync()
            }
            Files.move(stage, root.resolve(id + SUFFIX), ATOMIC_MOVE, REPLACE_EXISTING)
            syncDirectory(root)
        } finally {
            Files.deleteIfExists(stage)
        }
    }

    fun remove(id: String): Boolean {
        checkId(id)
        return locked { root ->
            Files.deleteIfExists(root.resolve(id + SUFFIX)).also { if (it) syncDirectory(root) }
        }.also { removed -> if (removed) changed() }
    }

    private fun <T> locked(block: (Path) -> T): T = synchronized(processLock) {
        val root = Files.createDirectories(directory.toPath())
        FileChannel.open(root.resolve(".lock"), CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
            channel.lock().use { block(root) }
        }
    }

    private fun syncDirectory(root: Path) = FileChannel.open(root, READ).use { it.force(true) }

    private fun <T> input(path: Path, block: (DataInputStream) -> T): T =
        DataInputStream(Files.newInputStream(path, NOFOLLOW_LINKS).buffered()).use(block)

    private fun readOrigin(stream: DataInputStream): UUID? = when (stream.readInt()) {
        1 -> null // The first read or overwrite upgrades an existing development record under lock.
        FORMAT -> UUID(stream.readLong(), stream.readLong())
        else -> throw IOException("Unsupported mini-site format")
    }

    private fun readText(stream: DataInputStream, limit: Int): String {
        val size = stream.readInt()
        if (size !in 1..limit) throw IOException("Invalid mini-site field size")
        return ByteArray(size).also(stream::readFully).decodeToString(throwOnInvalidSequence = true)
    }

    private fun encode(value: String, limit: Int): ByteArray {
        require(value.length in 1..limit) { "Invalid mini-site field size" }
        require(Charsets.UTF_8.newEncoder().canEncode(value)) { "Invalid mini-site Unicode text" }
        return value.toByteArray(Charsets.UTF_8).also {
            require(it.size <= limit) { "Mini-site field exceeds UTF-8 byte limit" }
        }
    }

    private fun checkId(id: String) {
        require(id.length in 1..MAX_ID_LENGTH && slug.matches(id)) { "Invalid mini-site ID" }
    }

    companion object {
        const val ACTION_CHANGED = "dev.aicore.app.browser.SITES_CHANGED"
        const val MAX_ID_LENGTH = 64
        const val MAX_TITLE_BYTES = 256
        const val MAX_HTML_BYTES = 512 * 1024
        const val MAX_APPS = 64
        private const val FORMAT = 2
        private const val SUFFIX = ".site"
        private val slug = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")
        private val processLock = Any()
    }
}
