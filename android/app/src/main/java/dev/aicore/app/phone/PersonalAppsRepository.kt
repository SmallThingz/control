package dev.aicore.app.phone

import android.content.Context
import android.content.Intent
import android.app.ActivityManager
import android.os.Build
import app.smallthingz.injector.NativePluginSource
import dev.aicore.app.phone.browser.BrowserAppStore
import dev.aicore.app.phone.browser.browserAppAssetMime
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.io.IOException
import java.security.MessageDigest
import java.util.Properties
import java.util.UUID

internal const val personalAppsBackupKey = "personalAppsRepository"
internal const val personalAppsBackupRoot = "personal-apps"

internal data class PersonalAppsBackup(val selection: PersonalAppsSelection?, val hasPreview: Boolean) {
    fun toJson() = JSONObject().put("version", 1).put("hasPreview", hasPreview)
        .put("selection", selection?.let {
            JSONObject().put("account", it.account).put("remote", it.remote)
                .put("authentication", if (it.githubCli) "github-cli" else "git")
        } ?: JSONObject.NULL)
}

/** Nonsecret selection. Git credentials and the editable checkout belong to Termux. */
internal data class PersonalAppsSelection(
    val account: String,
    val remote: String,
    val githubCli: Boolean,
    val checkout: String,
    val preview: String? = null,
) {
    init {
        require(account.length in 1..128 && account.none { it.isWhitespace() || it.isISOControl() })
        require(remote.length in 1..2048 && remote.none { it.isWhitespace() || it.isISOControl() })
        if (remote.startsWith("https://") || remote.startsWith("ssh://")) {
            val uri = URI(remote)
            require(!uri.host.isNullOrEmpty() && uri.query == null && uri.fragment == null)
            require(uri.userInfo == null || uri.scheme == "ssh" && ':' !in uri.userInfo)
            require(!uri.path.isNullOrEmpty() && uri.path != "/")
        } else {
            require(Regex("[A-Za-z0-9._-]+@[A-Za-z0-9.-]+:[A-Za-z0-9_./~-]+").matches(remote))
            require(".." !in remote.substringAfter(':').split('/'))
        }
        if (githubCli) {
            require(Regex("[A-Za-z0-9-]+").matches(account))
            require(remote.startsWith("https://github.com/$account/"))
        }
        require(checkout.startsWith("/") && checkout.none { it.isISOControl() })
        require(preview == null || Regex("[0-9a-f-]{36}").matches(preview))
    }

    companion object {
        fun create(account: String, address: String, githubCli: Boolean, termuxHome: String): PersonalAppsSelection {
            val remote = address.trim().ifEmpty { "https://github.com/${account.trim()}/control-scripts.git" }
            val key = MessageDigest.getInstance("SHA-256").digest(remote.toByteArray())
                .joinToString("") { "%02x".format(it) }
            return PersonalAppsSelection(account.trim(), remote, githubCli,
                "$termuxHome/.control/apps-repository/checkouts/$key")
        }
    }
}

internal class PersonalAppsRepository private constructor(
    private val files: File,
    private val privateRoot: File,
    private val changed: () -> Unit,
    private val currentTasks: () -> Set<Int>?,
    private val termuxHome: String,
) {
    constructor(context: Context) : this(context.applicationContext.filesDir,
        context.applicationContext.noBackupFilesDir, {
            context.sendBroadcast(Intent(BrowserAppStore.ACTION_CHANGED).setPackage(context.packageName))
        }, { runCatching {
            context.applicationContext.getSystemService(ActivityManager::class.java)?.appTasks?.map { task ->
                val info = requireNotNull(task.taskInfo)
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT >= 29) info.taskId else info.id
            }?.toSet()
        }.getOrNull() }, termuxHomeForUser(android.os.Process.myUid() / 100000))
    internal constructor(files: File, privateRoot: File, termuxHome: String = "/termux/home",
                         currentTasks: () -> Set<Int>? = { null }) :
        this(files, privateRoot, {}, currentTasks, termuxHome)
    private val metadata get() = File(files, "apps-repository.properties")
    private val privateState = File(privateRoot, "apps-repository")
    private val exportPins get() = File(privateState, "exports")
    val previews get() = File(files, ".apps-repository-previews")
    private val reviews get() = File(files, ".apps-repository-reviews")
    private val pendingRestore get() = File(privateRoot, "control-settings-restore")

    private fun restorePending() = CommittedPhoneSettings.markerPresent(File(pendingRestore, "rollback"))

    private fun checkReadable() = check(!restorePending()) { "Repository is unavailable during restore" }

    fun read(): PersonalAppsSelection? = locked { checkReadable(); readSelection() }

    private fun readSelection(): PersonalAppsSelection? {
        if (!metadata.exists()) return null
        require(Files.isRegularFile(metadata.toPath(), NOFOLLOW_LINKS) && metadata.length() <= 8192)
        val values = Properties().apply { metadata.inputStream().use(::load) }
        require(values.getProperty("version") == "1")
        return PersonalAppsSelection(
            values.getProperty("account"), values.getProperty("remote"),
            when (values.getProperty("authentication")) {
                "github-cli" -> true
                "git" -> false
                else -> error("Unsupported repository authentication")
            },
            values.getProperty("checkout"), values.getProperty("preview"),
        )
    }

    fun save(selection: PersonalAppsSelection, expected: PersonalAppsSelection?) = locked {
        checkReadable()
        check(readSelection() == expected) { "Repository selection changed" }
        writeSelection(selection)
    }.also { changed() }

    private fun writeSelection(selection: PersonalAppsSelection) {
        val values = Properties().apply {
            setProperty("version", "1")
            setProperty("account", selection.account)
            setProperty("remote", selection.remote)
            setProperty("authentication", if (selection.githubCli) "github-cli" else "git")
            setProperty("checkout", selection.checkout)
            selection.preview?.let { setProperty("preview", it) }
        }
        val bytes = java.io.ByteArrayOutputStream().also { values.store(it, null) }.toByteArray()
        writeMetadata(bytes)
    }

    private fun writeMetadata(bytes: ByteArray) {
        require(bytes.size <= 8192)
        val stage = Files.createTempFile(files.toPath(), ".apps-repository-", ".tmp").toFile()
        try {
            stage.outputStream().use { stream -> stream.write(bytes); stream.fd.sync() }
            Files.move(stage.toPath(), metadata.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            syncTransferDirectory(files)
        } finally { stage.delete() }
    }

    fun previewDirectory(): File? = locked { checkReadable(); readSelection()?.preview?.let(::generationFile) }

    fun generationDirectory(generation: String): File = locked { checkReadable(); generationFile(generation) }

    private fun generationFile(generation: String): File {
        require(generationId.matches(generation))
        require(Files.isDirectory(previews.toPath(), NOFOLLOW_LINKS))
        return File(previews, generation).also { require(Files.isDirectory(it.toPath(), NOFOLLOW_LINKS)) }
    }

    /** A saved Activity lease survives recreation/process death until that viewer releases it. */
    fun pin(generation: String, existingLease: String? = null, taskId: Int = -1): String = locked {
        checkReadable()
        pinLocked(generation, existingLease, taskId)
    }

    fun pinSelected(generation: String, taskId: Int = -1): String = locked {
        checkReadable()
        check(readSelection()?.preview == generation) { "Repository selection changed" }
        pinLocked(generation, existingLease = null, taskId = taskId)
    }

    private fun pinLocked(generation: String, existingLease: String?, taskId: Int): String {
        require(taskId >= -1)
        generationFile(generation)
        val leases = File(privateState, "viewers")
        Files.createDirectories(leases.toPath())
        require(Files.isDirectory(leases.toPath(), NOFOLLOW_LINKS))
        if (existingLease != null) {
            require(generationId.matches(existingLease))
            val existing = File(leases, existingLease)
            val owner = readLease(existing)
            if (owner?.first == generation && (owner.second == taskId || owner.second == -1)) {
                existing.outputStream().use { it.write("$generation\n$taskId".toByteArray()); it.fd.sync() }
                return existingLease
            }
        }
        val id = UUID.randomUUID().toString()
        FileChannel.open(File(leases, id).toPath(), CREATE_NEW, WRITE).use {
            val bytes = java.nio.ByteBuffer.wrap("$generation\n$taskId".toByteArray())
            while (bytes.hasRemaining()) it.write(bytes)
            it.force(true)
        }
        syncTransferDirectory(leases)
        return id
    }

    /** The caller can hold the browser lock. Copy outside the repository lock while a lease pins this selection. */
    fun <T> withBackupSnapshot(copy: (PersonalAppsBackup, File?) -> T): T {
        val (selection, pin) = locked {
            checkReadable()
            val selection = readSelection()
            selection to selection?.preview?.let(::pinExport)
        }
        try {
            return copy(PersonalAppsBackup(selection, selection?.preview != null),
                selection?.preview?.let(::generationFile)?.canonicalFile)
        } finally {
            pin?.let { (file, channel) ->
                try {
                    locked {
                        Files.deleteIfExists(file.toPath())
                        syncTransferDirectory(exportPins)
                    }
                } finally {
                    synchronized(lock) {
                        try { channel.close() } finally { activeExports.remove(file.canonicalFile) }
                    }
                }
            }
        }
    }

    /** The kernel releases this operation's lock if its exporting process dies. */
    private fun pinExport(generation: String): Pair<File, FileChannel> {
        generationFile(generation)
        Files.createDirectories(exportPins.toPath())
        require(Files.isDirectory(exportPins.toPath(), NOFOLLOW_LINKS))
        val file = File(exportPins, UUID.randomUUID().toString())
        val channel = FileChannel.open(file.toPath(), CREATE_NEW, WRITE, NOFOLLOW_LINKS)
        try {
            channel.lock()
            val bytes = java.nio.ByteBuffer.wrap(generation.toByteArray(Charsets.US_ASCII))
            while (bytes.hasRemaining()) channel.write(bytes)
            channel.force(true)
            syncTransferDirectory(exportPins)
            activeExports[file.canonicalFile] = generation
            return file to channel
        } catch (error: Throwable) {
            channel.close()
            Files.deleteIfExists(file.toPath())
            throw error
        }
    }

    private fun retainExportPins(keep: MutableSet<String>): Boolean {
        if (Files.notExists(exportPins.toPath(), NOFOLLOW_LINKS)) return true
        if (!Files.isDirectory(exportPins.toPath(), NOFOLLOW_LINKS)) return false
        val pins = exportPins.listFiles() ?: return false
        for (pin in pins) {
            if (!Files.isRegularFile(pin.toPath(), NOFOLLOW_LINKS)) return false
            // Even a read-and-close can release this process's POSIX locks on the same inode.
            val localGeneration = activeExports[pin.canonicalFile]
            if (localGeneration != null) {
                keep.add(localGeneration)
                continue
            }
            FileChannel.open(pin.toPath(), WRITE, NOFOLLOW_LINKS).use { channel ->
                val owner = try { channel.tryLock() } catch (_: OverlappingFileLockException) { null }
                if (owner == null) keep.add(readExportGeneration(pin) ?: return false)
                else owner.use {
                    // Process death can leave the record empty or partial before its first force().
                    Files.delete(pin.toPath())
                    syncTransferDirectory(exportPins)
                }
            }
        }
        return true
    }

    private fun readExportGeneration(pin: File): String? =
        if (pin.length() == 36L) pin.readText().takeIf(generationId::matches) else null

    fun readBackup(settings: JSONObject): PersonalAppsBackup? {
        if (!settings.has(personalAppsBackupKey)) return null
        val record = settings.getJSONObject(personalAppsBackupKey)
        require(record.length() == 3 && record.get("version") == 1)
        val preview = record.get("hasPreview") as Boolean
        val selection = if (record.isNull("selection")) {
            require(record.has("selection") && !preview)
            null
        } else {
            val value = record.getJSONObject("selection")
            require(value.length() == 3)
            val auth = value.get("authentication") as String
            require(auth == "github-cli" || auth == "git")
            PersonalAppsSelection.create(value.get("account") as String, value.get("remote") as String,
                auth == "github-cli", termuxHome)
        }
        return PersonalAppsBackup(selection, preview)
    }

    /** Validate only staged source. Browser validation creates fresh local identity files in this private stage. */
    fun validateBackup(settings: JSONObject, payload: File) {
        val backup = readBackup(settings)
        val root = File(payload, personalAppsBackupRoot)
        require(Files.exists(root.toPath(), NOFOLLOW_LINKS) == (backup?.hasPreview == true))
        if (backup?.hasPreview != true) return
        require(Files.isDirectory(root.toPath(), NOFOLLOW_LINKS))
        val folders = requireNotNull(root.listFiles())
        require(folders.size <= BrowserAppStore.MAX_APPS)
        val validationRoot = Files.createTempDirectory(payload.toPath(), ".repository-validation-").toFile()
        val web = mutableListOf<File>()
        try {
            val validation = BrowserAppStore(validationRoot, root) { null }
            for (folder in folders) {
                require(Files.isDirectory(folder.toPath(), NOFOLLOW_LINKS))
                var bytes = 0L
                var count = 0
                val native = Files.isRegularFile(File(folder, "plugin.json").toPath(), NOFOLLOW_LINKS)
                Files.walk(folder.toPath()).use { paths ->
                    paths.filter { it != folder.toPath() }.forEach { path ->
                        val relative = folder.toPath().relativize(path).joinToString("/")
                        require(relative.split('/').size <= 17)
                        require(relative.split('/').none { it.equals(".git", ignoreCase = true) })
                        if (!native) require(relative.split('/').none { it.startsWith('.') })
                        if (Files.isDirectory(path, NOFOLLOW_LINKS)) return@forEach
                        require(Files.isRegularFile(path, NOFOLLOW_LINKS) && ++count <= 512)
                        val size = Files.size(path)
                        require(size <= 2L * 1024 * 1024)
                        bytes += size
                        require(bytes <= 8L * 1024 * 1024)
                        if (!native) {
                            val limit = when (relative) {
                                "index.html" -> BrowserAppStore.MAX_HTML_BYTES
                                "drawing.ui", "start.sh" -> BrowserAppStore.MAX_SCRIPT_BYTES
                                "title.txt" -> BrowserAppStore.MAX_TITLE_BYTES
                                "backend.port" -> 7
                                "autostart" -> 6
                                else -> { require(browserAppAssetMime(relative) != null); 2 * 1024 * 1024 }
                            }
                            require(size <= limit)
                        }
                    }
                }
                if (native) {
                    require(Files.notExists(File(folder, "index.html").toPath(), NOFOLLOW_LINKS) &&
                        Files.notExists(File(folder, "drawing.ui").toPath(), NOFOLLOW_LINKS))
                    NativePluginSource.inspect(folder)
                } else {
                    web += folder
                    require(validation.read(folder.name) != null) { "Invalid published app source" }
                }
            }
        } finally {
            removeControlTree(validationRoot)
            web.forEach { Files.deleteIfExists(File(it, ".installation").toPath()) }
        }
    }

    /** Acquire after BrowserAppStore's lock. Only this participant can bypass the shared rollback marker. */
    fun <T> withBackupRestore(pending: File, backup: PersonalAppsBackup?, action: (BackupRestore) -> T): T =
        locked {
            require(pending.canonicalFile == pendingRestore.canonicalFile)
            action(BackupRestore(pending, backup))
        }

    fun notifyBackupRestored(previousGeneration: String?) {
        changed()
        runCatching { cleanupPreviews(previousGeneration) }
    }

    /** Only retired generations are collected after failed restore, once all transaction locks are released. */
    fun cleanupRetiredBackups() {
        val retired = locked {
            if (restorePending()) return@locked emptyList<File>()
            previews.listFiles().orEmpty().filter {
                it.name.startsWith(".retired-") && generationId.matches(it.name.removePrefix(".retired-")) &&
                    Files.isDirectory(it.toPath(), NOFOLLOW_LINKS)
            }
        }
        retired.forEach { runCatching { removeControlTree(it) } }
    }

    inner class BackupRestore internal constructor(private val pending: File, private val backup: PersonalAppsBackup?) {
        private val journal = File(pending, "previous-personal-apps")

        fun capture() {
            if (backup == null) return
            check(journal.mkdir())
            val previous = readSelection()
            val present = Files.exists(metadata.toPath(), NOFOLLOW_LINKS)
            if (present) writeTransferRecord(File(journal, "metadata"), metadata.readBytes())
            val generation = if (backup.hasPreview) UUID.randomUUID().toString() else ""
            writeTransferRecord(File(journal, "state"),
                "$present\n${previous?.preview.orEmpty()}\n$generation\n".toByteArray())
            syncTransferDirectory(pending)
        }

        private fun record(): List<String> = File(journal, "state").let { file ->
            require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() <= 128)
            file.readLines().also { fields ->
                require(fields.size == 3 && fields[0] in listOf("true", "false"))
                require(fields.drop(1).all { it.isEmpty() || generationId.matches(it) })
            }
        }

        fun checkForwardResume(cache: File) {
            if (backup == null || !File(pending, "original.json").exists() || restorePending()) return
            val present = Files.exists(metadata.toPath(), NOFOLLOW_LINKS)
            val original = File(journal, "metadata")
            val matches = present == (record()[0] == "true") && (!present ||
                Files.isRegularFile(metadata.toPath(), NOFOLLOW_LINKS) && metadata.length() <= 8192 &&
                    metadata.readBytes().contentEquals(original.readBytes()))
            if (!matches) {
                retireControlImport(pending, cache)
                throw IOException("Repository selection changed after the interrupted import was staged")
            }
        }

        fun apply(): String? {
            if (backup == null) return null
            val fields = record()
            val generation = fields[2].ifEmpty { null }
            if (generation != null) {
                val source = File(File(pending, toolDataPayload), personalAppsBackupRoot)
                Files.createDirectories(previews.toPath())
                require(Files.isDirectory(previews.toPath(), NOFOLLOW_LINKS))
                val target = File(previews, generation)
                check(Files.notExists(target.toPath(), NOFOLLOW_LINKS))
                writeTransferRecord(File(source, ".control-preview"), byteArrayOf('1'.code.toByte()))
                Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE)
                syncTransferDirectory(source.parentFile!!)
                syncTransferDirectory(previews)
            }
            val selection = backup.selection
            if (selection == null) {
                Files.deleteIfExists(metadata.toPath())
                syncTransferDirectory(files)
            } else writeSelection(selection.copy(preview = generation))
            return fields[1].ifEmpty { null }
        }

        fun rollback() {
            if (!Files.exists(journal.toPath(), NOFOLLOW_LINKS)) return
            val fields = record()
            if (fields[0] == "true") writeMetadata(File(journal, "metadata").readBytes())
            else {
                Files.deleteIfExists(metadata.toPath())
                syncTransferDirectory(files)
            }
            fields[2].takeIf(String::isNotEmpty)?.let { generation ->
                val target = File(previews, generation)
                val retired = File(previews, ".retired-$generation")
                if (Files.exists(target.toPath(), NOFOLLOW_LINKS)) {
                    require(Files.isDirectory(target.toPath(), NOFOLLOW_LINKS))
                    val marker = File(target, ".control-preview")
                    require(Files.isRegularFile(marker.toPath(), NOFOLLOW_LINKS) && marker.readText() == "1")
                    check(Files.notExists(retired.toPath(), NOFOLLOW_LINKS))
                    Files.move(target.toPath(), retired.toPath(), ATOMIC_MOVE)
                    syncTransferDirectory(previews)
                }
                // Recursive retirement runs after the transaction releases browser and repository locks.
            }
        }
    }

    fun release(lease: String) = locked {
        require(generationId.matches(lease))
        if (Files.isDirectory(reviews.toPath(), NOFOLLOW_LINKS)) {
            Files.deleteIfExists(File(reviews, "$lease.zip").toPath())
            Files.deleteIfExists(File(reviews, "$lease.part").toPath())
        }
        Files.deleteIfExists(File(privateState, "viewers/$lease").toPath())
    }

    fun reviewStage(lease: String, generation: String): File = locked {
        checkReadable()
        require(readLease(File(privateState, "viewers/$lease"))?.first == generation)
        reviewStageFile(lease)
    }

    private fun reviewStageFile(lease: String): File {
        require(generationId.matches(lease) && readLease(File(privateState, "viewers/$lease")) != null)
        Files.createDirectories(reviews.toPath())
        require(Files.isDirectory(reviews.toPath(), NOFOLLOW_LINKS))
        return File(reviews, "$lease.part")
    }

    fun publishReview(lease: String): File = locked {
        checkReadable()
        val stage = reviewStageFile(lease)
        require(Files.isRegularFile(stage.toPath(), NOFOLLOW_LINKS))
        val archive = File(reviews, "$lease.zip")
        Files.move(stage.toPath(), archive.toPath(), ATOMIC_MOVE)
        syncTransferDirectory(reviews)
        archive
    }

    fun reviewArchive(lease: String): File = locked {
        checkReadable()
        require(generationId.matches(lease) && readLease(File(privateState, "viewers/$lease")) != null)
        require(Files.isDirectory(reviews.toPath(), NOFOLLOW_LINKS))
        File(reviews, "$lease.zip").also { require(Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS)) }
    }

    private fun readLease(file: File): Pair<String, Int>? = runCatching {
        require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() in 36..64)
        val parts = file.readText().split('\n')
        require(parts.size in 1..2 && generationId.matches(parts[0]))
        val task = if (parts.size == 1) -1 else parts[1].toInt()
        require(task >= -1)
        parts[0] to task
    }.getOrNull()

    fun cleanupPreviews(previous: String?) {
        // Binder queries and recursive disk work stay outside the lock used by Activity pin/read.
        val sampledOwners = locked {
            if (restorePending()) return@locked null
            val leases = File(privateState, "viewers")
            val owners = if (Files.notExists(leases.toPath(), NOFOLLOW_LINKS)) emptyArray()
                else leases.listFiles() ?: return@locked null
            val sampled = mutableMapOf<String, Pair<String, Int>>()
            for (lease in owners) sampled[lease.name] = readLease(lease) ?: return@locked null
            sampled
        } ?: return
        val tasks = runCatching(currentTasks).getOrNull()
        val retired = locked {
            if (restorePending()) return@locked emptyList<File>()
            val keep = mutableSetOf<String>()
            val retainedLeases = mutableSetOf<String>()
            readSelection()?.preview?.let(keep::add)
            previous?.let(keep::add)
            if (!retainExportPins(keep)) return@locked emptyList<File>()
            val leases = File(privateState, "viewers")
            val owners = if (Files.notExists(leases.toPath(), NOFOLLOW_LINKS)) emptyArray()
                else leases.listFiles() ?: return@locked emptyList<File>()
            for (lease in owners) {
                val owner = readLease(lease) ?: return@locked emptyList<File>()
                // A newly pinned/restored viewer can appear after the task inventory was sampled.
                if (sampledOwners[lease.name] == owner && owner.second >= 0 && tasks != null && owner.second !in tasks) {
                    Files.delete(lease.toPath())
                } else {
                    keep.add(owner.first)
                    retainedLeases.add(lease.name)
                }
            }
            val garbage = mutableListOf<File>()
            fun claim(candidate: File) {
                val target = File(candidate.parentFile, ".retired-${UUID.randomUUID()}")
                Files.move(candidate.toPath(), target.toPath(), ATOMIC_MOVE)
                garbage.add(target)
            }
            if (Files.isDirectory(reviews.toPath(), NOFOLLOW_LINKS)) {
                for (archive in reviews.listFiles().orEmpty()) {
                    if (!Files.isRegularFile(archive.toPath(), NOFOLLOW_LINKS)) continue
                    val lease = archive.name.substringBeforeLast('.')
                    if (archive.extension in setOf("zip", "part") && generationId.matches(lease) &&
                        lease !in retainedLeases) claim(archive)
                    else if (archive.name.startsWith(".retired-") &&
                        generationId.matches(archive.name.removePrefix(".retired-"))) garbage.add(archive)
                }
            }
            for (candidate in previews.listFiles().orEmpty()) {
                if (candidate.name in keep || !Files.isDirectory(candidate.toPath(), NOFOLLOW_LINKS)) continue
                val owned = File(candidate, ".control-preview")
                if (generationId.matches(candidate.name) && Files.isRegularFile(owned.toPath(), NOFOLLOW_LINKS) &&
                    owned.length() == 1L && owned.readText() == "1") {
                    claim(candidate)
                    val origins = File(privateRoot, "browser-apps/.repository-origins/${candidate.name}")
                    if (Files.isDirectory(origins.toPath(), NOFOLLOW_LINKS)) claim(origins)
                } else if (candidate.name.startsWith(".receiving-")) claim(candidate)
                else if (candidate.name.startsWith(".retired-") &&
                    generationId.matches(candidate.name.removePrefix(".retired-"))) garbage.add(candidate)
            }
            val origins = File(privateRoot, "browser-apps/.repository-origins")
            origins.listFiles().orEmpty().filter { it.name.startsWith(".retired-") &&
                Files.isDirectory(it.toPath(), NOFOLLOW_LINKS) }.forEach { if (it !in garbage) garbage.add(it) }
            garbage
        }
        retired.forEach { runCatching { removeControlTree(it) } }
    }

    private fun <T> locked(action: () -> T): T = synchronized(lock) {
        Files.createDirectories(privateState.toPath())
        require(Files.isDirectory(privateState.toPath(), NOFOLLOW_LINKS))
        FileChannel.open(File(privateState, ".lock").toPath(), CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
            channel.lock().use { action() }
        }
    }

    companion object {
        private val lock = Any()
        private val activeExports = mutableMapOf<File, String>()
        private val generationId = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
