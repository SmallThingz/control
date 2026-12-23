package dev.aicore.app.phone.browser

import android.content.Context
import android.content.Intent
import dev.aicore.app.phone.PersonalAppsRepository
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

data class BrowserAppSummary @JvmOverloads constructor(val id: String, val title: String, val originId: String,
    val repositoryGeneration: String? = null)
data class BrowserApp(val id: String, val title: String, val html: String, val originId: String) {
    var startScript: String? = null
        private set
    var backendPort: Int? = null
        private set
    var bootAutostart: Boolean = false
        private set
    internal var drawing: String? = null
        private set
    internal var assets: Map<String, BrowserAppAsset> = emptyMap()
        private set

    internal companion object {
        fun folder(id: String, title: String, html: String, origin: String,
                   script: String?, port: Int?, assets: Map<String, BrowserAppAsset>, bootAutostart: Boolean = false,
                   drawing: String? = null) =
            BrowserApp(id, title, html, origin).also {
                it.startScript = script
                it.backendPort = port
                it.bootAutostart = bootAutostart
                it.drawing = drawing
                it.assets = java.util.Collections.unmodifiableMap(HashMap(assets))
            }
    }
}

class BrowserAppStore private constructor(
    private val directory: File,
    private val folders: File,
    private val changed: () -> Unit,
    private val repositoryFolders: (String?) -> File? = { null },
) {
    internal constructor(directory: File, changed: () -> Unit = {}) : this(directory, directory, changed)
    internal constructor(directory: File, folders: File, repositoryFolders: (String?) -> File?) :
        this(directory, folders, {}, repositoryFolders)
    constructor(context: Context) : this(File(context.applicationContext.noBackupFilesDir, "browser-apps"),
        File(context.applicationContext.filesDir, "apps"), {
            context.sendBroadcast(Intent(ACTION_CHANGED).setPackage(context.packageName))
        }, { generation -> runCatching {
            val repository = PersonalAppsRepository(context)
            if (generation == null) repository.previewDirectory() else repository.generationDirectory(generation)
        }.getOrNull() })

    private val restoreRoot = ThreadLocal<Path>()

    /** Hold the store lock through apply, rollback, and disarming the durable rollback marker. */
    internal fun withFullRestoreLock(action: () -> Unit) = locked { root ->
        val previous = restoreRoot.get()
        restoreRoot.set(root)
        try {
            action()
        } finally {
            if (previous == null) restoreRoot.remove() else restoreRoot.set(previous)
        }
    }

    private fun checkReadable(root: Path) {
        if (!Files.notExists(root.resolveSibling("control-settings-restore").resolve("rollback"), NOFOLLOW_LINKS)) {
            throw IOException("Local apps are unavailable during restore")
        }
    }

    fun list(): List<BrowserAppSummary> = locked { root ->
        checkReadable(root)
        val rows = sortedMapOf<String, BrowserAppSummary>()
        val apps = folderRoot()
        val preview = repositoryFolders(null)?.toPath()
        fun collect(parent: Path, legacy: Boolean) {
            val fromRepository = parent == preview
            Files.newDirectoryStream(parent).use { entries ->
                for (path in entries.asSequence().take(MAX_ROOT_ENTRIES)) {
                    if (rows.size == MAX_APPS) break
                    val name = path.fileName.toString()
                    if (legacy && !name.endsWith(SUFFIX)) continue
                    val id = if (legacy) name.removeSuffix(SUFFIX) else name
                    if (id.length > MAX_ID_LENGTH || !slug.matches(id)) continue
                    if (id in rows) continue
                    if (fromRepository && (!Files.notExists(apps.resolve(id), NOFOLLOW_LINKS) ||
                        !Files.notExists(root.resolve(id + SUFFIX), NOFOLLOW_LINKS))) continue
                    val row = readable {
                        if (fromRepository) folderSummary(path, id, repositoryOrigins(root, parent.fileName.toString()))
                            .copy(repositoryGeneration = parent.fileName.toString())
                        else if (!legacy) folderSummary(path, id, root)
                        else if (Files.notExists(apps.resolve(id), NOFOLLOW_LINKS)) legacySummary(root, id)
                        else null
                    }
                    if (row != null) rows[id] = row
                }
            }
        }
        collect(apps, false)
        collect(root, true)
        if (preview != null) collect(preview, false)
        rows.values.toList()
    }

    private fun folderRoot(): Path = Files.createDirectories(folders.toPath()).also {
        if (!Files.isDirectory(it, NOFOLLOW_LINKS)) throw IOException("Invalid apps directory")
    }

    private inline fun <T> readable(block: () -> T): T? = try {
        block()
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    fun read(id: String): BrowserApp? = read(id, null)

    fun read(id: String, repositoryGeneration: String?): BrowserApp? {
        checkId(id)
        return locked { root ->
            checkReadable(root)
            readable {
                if (repositoryGeneration != null) {
                    return@readable repositoryFolders(repositoryGeneration)?.toPath()?.resolve(id)?.let {
                        folderApp(it, id, repositoryOrigins(root, repositoryGeneration))
                    }
                }
                val folder = folderRoot().resolve(id)
                when {
                    !Files.notExists(folder, NOFOLLOW_LINKS) -> folderApp(folder, id, root)
                    !Files.notExists(root.resolve(id + SUFFIX), NOFOLLOW_LINKS) -> legacyApp(root, id)
                    else -> repositoryFolders(null)?.toPath()?.let { preview ->
                        folderApp(preview.resolve(id), id, repositoryOrigins(root, preview.fileName.toString()))
                    }
                }
            }
        }
    }

    private fun repositoryOrigins(root: Path, generation: String): Path {
        require(Regex("[0-9a-f-]{36}").matches(generation))
        val parent = root.resolve(".repository-origins")
        Files.createDirectories(parent)
        require(Files.isDirectory(parent, NOFOLLOW_LINKS))
        return Files.createDirectories(parent.resolve(generation)).also {
            require(Files.isDirectory(it, NOFOLLOW_LINKS))
        }
    }

    private fun legacySummary(root: Path, id: String): BrowserAppSummary =
        input(root.resolve(id + SUFFIX)) { stream ->
            val origin = readOrigin(stream)
            val title = readText(stream, MAX_TITLE_BYTES)
            val identity = if (origin == null) upgrade(root, id, title, readHtml(stream)) else {
                val htmlSize = stream.readInt()
                require(htmlSize in 1..MAX_HTML_BYTES)
                val headerBytes = 28L + title.toByteArray().size
                require(Files.size(root.resolve(id + SUFFIX)) == headerBytes + htmlSize)
                origin
            }
            BrowserAppSummary(id, title, identity.asOriginId())
        }

    private fun folderSummary(folder: Path, id: String, root: Path): BrowserAppSummary {
        require(Files.isDirectory(folder, NOFOLLOW_LINKS))
        val before = directoryAttributes(folder)
        val web = folder.resolve("index.html")
        val index = if (Files.notExists(web, NOFOLLOW_LINKS)) folder.resolve("drawing.ui") else web
        val limit = if (index == web) MAX_HTML_BYTES else DrawingAppSpec.MAX_BYTES
        require(Files.isRegularFile(index, NOFOLLOW_LINKS) && Files.size(index) <= limit &&
            (index == web || Files.size(index) > 0))
        val titleFile = folder.resolve("title.txt")
        val title = if (Files.notExists(titleFile, NOFOLLOW_LINKS)) id
            else folderTitle(boundedFile(titleFile, MAX_TITLE_BYTES))
        val origin = folderOrigin(folder, root, id)
        require(directoryAttributes(folder).fileKey() == before.fileKey())
        require(Files.isSameFile(folder.resolve(".installation"), root.resolve(".$id.installation")))
        return BrowserAppSummary(id, title, origin)
    }

    private fun folderTitle(bytes: ByteArray) = bytes.decodeToString(throwOnInvalidSequence = true).trim().also {
        require(it.isNotEmpty() && it.none(Char::isISOControl))
    }

    private fun legacyApp(root: Path, id: String): BrowserApp =
        input(root.resolve(id + SUFFIX)) { stream ->
            val origin = readOrigin(stream)
            val title = readText(stream, MAX_TITLE_BYTES)
            val html = readHtml(stream)
            BrowserApp(id, title, html, (origin ?: upgrade(root, id, title, html)).asOriginId())
        }

    private fun folderApp(folder: Path, id: String, root: Path): BrowserApp {
        if (!Files.isDirectory(folder, NOFOLLOW_LINKS)) throw IOException("Invalid app directory")
        directoryAttributes(folder)
        val origin = folderOrigin(folder, root, id)
        val assets = mutableMapOf<String, BrowserAppAsset>()
        var html: String? = null
        var drawing: String? = null
        var title = id
        var script: String? = null
        var port: Int? = null
        var bootAutostart = false
        var remaining = MAX_FOLDER_BYTES
        var entries = 0
        val drawingSelected = Files.notExists(folder.resolve("index.html"), NOFOLLOW_LINKS)

        fun visit(parent: Path, depth: Int) {
            require(depth <= 16)
            val before = directoryAttributes(parent)
            Files.newDirectoryStream(parent).use { children ->
                for (child in children) {
                    require(++entries <= 512)
                    val name = child.fileName.toString()
                    val path = folder.relativize(child).toString()
                    val attrs = Files.readAttributes(child, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                    require(attrs.isDirectory || attrs.isRegularFile)
                    if (name.startsWith(".")) continue
                    if (path == "drawing.ui" && !drawingSelected) continue
                    if (attrs.isDirectory) {
                        require(path !in setOf("index.html", "drawing.ui", "title.txt", "start.sh", "backend.port", "autostart"))
                        visit(child, depth + 1)
                        continue
                    }
                    val mime = browserAppAssetMime(path)
                    val limit = when (path) {
                        "index.html" -> MAX_HTML_BYTES
                        "drawing.ui" -> DrawingAppSpec.MAX_BYTES
                        "title.txt" -> MAX_TITLE_BYTES
                        "backend.port" -> 7
                        "autostart" -> 6
                        "start.sh" -> MAX_SCRIPT_BYTES
                        else -> if (mime != null) MAX_ASSET_BYTES else continue
                    }
                    val bytes = boundedFile(child, minOf(limit, remaining))
                    remaining -= bytes.size
                    when (path) {
                        "index.html" -> html = bytes.decodeToString(throwOnInvalidSequence = true)
                        "drawing.ui" -> drawing = bytes.decodeToString(throwOnInvalidSequence = true)
                        "title.txt" -> title = folderTitle(bytes)
                        "backend.port" -> {
                            val value = bytes.decodeToString(throwOnInvalidSequence = true)
                            require(Regex("[1-9][0-9]{3,4}(?:\\r?\\n)?").matches(value))
                            port = value.trimEnd().toInt().also { require(it in 1024..65535) }
                        }
                        "start.sh" -> script = bytes.decodeToString(throwOnInvalidSequence = true)
                        "autostart" -> {
                            require(Regex("boot(?:\\r?\\n)?").matches(bytes.decodeToString(throwOnInvalidSequence = true)))
                            bootAutostart = true
                        }
                        else -> assets[path] = BrowserAppAsset(requireNotNull(mime), bytes)
                    }
                }
            }
            val after = directoryAttributes(parent)
            require(before.fileKey() == after.fileKey() && before.lastModifiedTime() == after.lastModifiedTime())
        }
        visit(folder, 0)
        require(port == null && !bootAutostart || script != null)
        val nativeForm = drawing.takeIf { html == null }
        require(html != null || !nativeForm.isNullOrEmpty())
        val entry = html.orEmpty()
        require(Files.isSameFile(folder.resolve(".installation"), root.resolve(".$id.installation")))
        return BrowserApp.folder(id, title, entry, origin, script, port, assets, bootAutostart, nativeForm)
    }

    private fun directoryAttributes(path: Path): BasicFileAttributes {
        require(path.toRealPath() == path.toAbsolutePath().parent.toRealPath().resolve(path.fileName))
        return Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
            require(it.isDirectory)
        }
    }

    private fun folderOrigin(folder: Path, root: Path, id: String): String {
        // The private hard link pins the installation marker. Copying a folder or
        // replacing it with another directory cannot claim another slug's origin.
        val marker = folder.resolve(".installation")
        val anchor = root.resolve(".$id.installation")
        if (Files.notExists(marker, NOFOLLOW_LINKS)) Files.createFile(marker)
        require(Files.isRegularFile(marker, NOFOLLOW_LINKS))
        val identity = root.resolve(".$id.origin")
        val same = Files.isRegularFile(anchor, NOFOLLOW_LINKS) && Files.isSameFile(marker, anchor)
        val origin = if (same) boundedFile(identity, 32).decodeToString() else {
            val fresh = UUID.randomUUID().asOriginId()
            Files.deleteIfExists(anchor)
            val stage = Files.createTempFile(root, ".origin", ".tmp")
            try {
                Files.write(stage, fresh.toByteArray())
                Files.move(stage, identity, ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(stage)
            }
            Files.createLink(anchor, marker)
            fresh
        }
        require(origin.matches(Regex("[0-9a-f]{32}")))
        return origin
    }

    private fun boundedFile(path: Path, limit: Int): ByteArray {
        val before = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(before.isRegularFile && before.size() <= limit)
        return Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(count <= limit - out.size())
                out.write(buffer, 0, count)
            }
            val after = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            require(before.fileKey() == after.fileKey() && before.lastModifiedTime() == after.lastModifiedTime() &&
                before.size() == out.size().toLong())
            out.toByteArray()
        }
    }

    /** Add portable folders to a private archive workspace. The caller discards the stage on failure. */
    internal fun exportLegacyApps(stagedApps: File) = locked { root ->
        val stage = privateWorkspace(stagedApps, root, create = true)
        val live = folders.toPath()
        require(Files.notExists(live, NOFOLLOW_LINKS) || Files.isDirectory(live, NOFOLLOW_LINKS))
        for (record in legacyRecords(root)) {
            val id = record.fileName.toString().removeSuffix(SUFFIX)
            if (!Files.notExists(live.resolve(id), NOFOLLOW_LINKS)) continue
            val target = stage.resolve(id)
            if (Files.isDirectory(target, NOFOLLOW_LINKS)) continue
            input(record) { stream ->
                readOrigin(stream) // The exported folder gets a new identity on restore.
                val title = readText(stream, MAX_TITLE_BYTES)
                folderTitle(title.toByteArray())
                val html = readHtml(stream)
                Files.createDirectory(target)
                Files.write(target.resolve("title.txt"), title.toByteArray(), CREATE_NEW, WRITE)
                Files.write(target.resolve("index.html"), html.toByteArray(), CREATE_NEW, WRITE)
            }
        }
    }

    /** Call after arming full-restore rollback, while ordinary app writes are quiesced. */
    internal fun stageLegacyForFullRestore(pending: File) = locked { root ->
        val previous = privateWorkspace(pending, root).resolve(PREVIOUS_SITES)
        val records = legacyRecords(root)
        if (Files.notExists(previous, NOFOLLOW_LINKS)) {
            Files.createDirectory(previous)
            syncDirectory(previous.parent)
        }
        moveLegacyRecords(records, root, previous)
    }

    /** Idempotent during recovery. After commit the caller discards pending with its other backups. */
    internal fun rollbackLegacyFullRestore(pending: File) = locked { root ->
        val previous = privateWorkspace(pending, root).resolve(PREVIOUS_SITES)
        if (!Files.notExists(previous, NOFOLLOW_LINKS)) {
            require(Files.isDirectory(previous, NOFOLLOW_LINKS))
            moveLegacyRecords(legacyRecords(previous), previous, root)
        }
    }

    private fun privateWorkspace(workspace: File, root: Path, create: Boolean = false): Path {
        val path = workspace.toPath().toAbsolutePath().normalize()
        val resolved = path.parent.toRealPath().resolve(path.fileName)
        for (liveRoot in listOf(root.toRealPath(), folders.canonicalFile.toPath())) {
            require(!resolved.startsWith(liveRoot) && !liveRoot.startsWith(resolved))
        }
        if (create && Files.notExists(resolved, NOFOLLOW_LINKS)) Files.createDirectory(resolved)
        require(Files.isDirectory(resolved, NOFOLLOW_LINKS))
        return resolved
    }

    private fun legacyRecords(root: Path): List<Path> {
        val records = mutableListOf<Path>()
        Files.newDirectoryStream(root).use { entries ->
            for ((index, path) in entries.withIndex()) {
                require(index < MAX_ROOT_ENTRIES) { "Legacy store enumeration limit reached" }
                val name = path.fileName.toString()
                if (!name.endsWith(SUFFIX)) continue
                checkId(name.removeSuffix(SUFFIX))
                require(Files.isRegularFile(path, NOFOLLOW_LINKS))
                require(records.size < MAX_APPS) { "Legacy app limit exceeded" }
                records.add(path)
            }
        }
        return records
    }

    private fun moveLegacyRecords(records: List<Path>, from: Path, to: Path) {
        require(Files.isDirectory(to, NOFOLLOW_LINKS))
        for (record in records) {
            val destination = to.resolve(record.fileName)
            require(Files.notExists(destination, NOFOLLOW_LINKS))
            Files.move(record, destination, ATOMIC_MOVE)
            syncDirectory(to)
            syncDirectory(from)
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
        restoreRoot.get()?.let { return@synchronized block(it) }
        val root = Files.createDirectories(directory.toPath())
        require(Files.isDirectory(root, NOFOLLOW_LINKS))
        FileChannel.open(root.resolve(".lock"), CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
            channel.lock().use { block(root) }
        }
    }

    private fun syncDirectory(root: Path) = FileChannel.open(root, READ).use { it.force(true) }

    private fun <T> input(path: Path, block: (DataInputStream) -> T): T {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw IOException("Invalid mini-site record")
        return DataInputStream(Files.newInputStream(path, NOFOLLOW_LINKS).buffered()).use(block)
    }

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
        const val MAX_SCRIPT_BYTES = 64 * 1024
        private const val MAX_ASSET_BYTES = 2 * 1024 * 1024
        private const val MAX_FOLDER_BYTES = 8 * 1024 * 1024
        const val MAX_APPS = 64
        private const val MAX_ROOT_ENTRIES = 2048
        private const val PREVIOUS_SITES = "previous-browser-sites"
        private const val FORMAT = 2
        private const val SUFFIX = ".site"
        private val slug = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")
        private val processLock = Any()
    }
}
