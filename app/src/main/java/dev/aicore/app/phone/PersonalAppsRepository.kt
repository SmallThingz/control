package dev.aicore.app.phone

import android.content.Context
import android.content.Intent
import android.app.ActivityManager
import android.os.Build
import dev.aicore.app.phone.browser.BrowserAppStore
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
import java.security.MessageDigest
import java.util.Properties
import java.util.UUID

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
            val remote = address.trim().ifEmpty { "https://github.com/${account.trim()}/control-apps.git" }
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
        }.getOrNull() })
    internal constructor(files: File, privateRoot: File, currentTasks: () -> Set<Int>? = { null }) :
        this(files, privateRoot, {}, currentTasks)
    private val metadata get() = File(files, "apps-repository.properties")
    private val privateState = File(privateRoot, "apps-repository")
    val previews get() = File(files, ".apps-repository-previews")
    private val reviews get() = File(files, ".apps-repository-reviews")

    fun read(): PersonalAppsSelection? = locked { readSelection() }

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
        check(readSelection() == expected) { "Repository selection changed" }
        val values = Properties().apply {
            setProperty("version", "1")
            setProperty("account", selection.account)
            setProperty("remote", selection.remote)
            setProperty("authentication", if (selection.githubCli) "github-cli" else "git")
            setProperty("checkout", selection.checkout)
            selection.preview?.let { setProperty("preview", it) }
        }
        val stage = Files.createTempFile(files.toPath(), ".apps-repository-", ".tmp").toFile()
        try {
            stage.outputStream().use { stream -> values.store(stream, null); stream.fd.sync() }
            Files.move(stage.toPath(), metadata.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            syncTransferDirectory(files)
        } finally { stage.delete() }
        changed()
    }

    fun previewDirectory(): File? = locked { readSelection()?.preview?.let(::generationDirectory) }

    fun generationDirectory(generation: String): File {
        require(generationId.matches(generation))
        require(Files.isDirectory(previews.toPath(), NOFOLLOW_LINKS))
        return File(previews, generation).also { require(Files.isDirectory(it.toPath(), NOFOLLOW_LINKS)) }
    }

    /** A saved Activity lease survives recreation/process death until that viewer releases it. */
    fun pin(generation: String, existingLease: String? = null, taskId: Int = -1): String = locked {
        require(taskId >= -1)
        generationDirectory(generation)
        val leases = File(privateState, "viewers")
        Files.createDirectories(leases.toPath())
        require(Files.isDirectory(leases.toPath(), NOFOLLOW_LINKS))
        if (existingLease != null) {
            require(generationId.matches(existingLease))
            val existing = File(leases, existingLease)
            val owner = readLease(existing)
            if (owner?.first == generation && (owner.second == taskId || owner.second == -1)) {
                existing.outputStream().use { it.write("$generation\n$taskId".toByteArray()); it.fd.sync() }
                return@locked existingLease
            }
        }
        val id = UUID.randomUUID().toString()
        FileChannel.open(File(leases, id).toPath(), CREATE_NEW, WRITE).use {
            val bytes = java.nio.ByteBuffer.wrap("$generation\n$taskId".toByteArray())
            while (bytes.hasRemaining()) it.write(bytes)
            it.force(true)
        }
        syncTransferDirectory(leases)
        id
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
        val stage = reviewStageFile(lease)
        require(Files.isRegularFile(stage.toPath(), NOFOLLOW_LINKS))
        val archive = File(reviews, "$lease.zip")
        Files.move(stage.toPath(), archive.toPath(), ATOMIC_MOVE)
        syncTransferDirectory(reviews)
        archive
    }

    fun reviewArchive(lease: String): File = locked {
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
            val leases = File(privateState, "viewers")
            val owners = if (Files.notExists(leases.toPath(), NOFOLLOW_LINKS)) emptyArray()
                else leases.listFiles() ?: return@locked null
            val sampled = mutableMapOf<String, Pair<String, Int>>()
            for (lease in owners) sampled[lease.name] = readLease(lease) ?: return@locked null
            sampled
        } ?: return
        val tasks = runCatching(currentTasks).getOrNull()
        val retired = locked {
            val keep = mutableSetOf<String>()
            val retainedLeases = mutableSetOf<String>()
            readSelection()?.preview?.let(keep::add)
            previous?.let(keep::add)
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
        private val generationId = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
