package dev.aicore.app.phone

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal const val toolDataSettingsEntry = "control-data-settings.json"
internal const val toolDataPayload = "tool-data"
private const val skillRoot = "skills"
private const val skillInit = ".control-skills-initialized"
private const val memory = "memory.json"
internal const val topicsDatabase = "topics.sqlite3"
private val portableStores = listOf(skillRoot, skillInit, memory, topicsDatabase)
private val liveStores = portableStores + listOf("$topicsDatabase-wal", "$topicsDatabase-shm", "$topicsDatabase-journal")
private const val previousName = "previous-tool-data"

private fun safeSkillPath(name: String): Boolean {
    val parts = name.split('/')
    return name.toByteArray(Charsets.UTF_8).size <= 2048 && parts.size in 2..64 &&
        parts.first() == skillRoot && parts.drop(1).all {
            it.isNotEmpty() && it != "." && it != ".." && it.length <= 255 &&
                '\\' !in it && it.none(Char::isISOControl)
        }
}

private fun toolDataEntry(name: String) =
    name == toolDataSettingsEntry || name in portableStores.drop(1) || safeSkillPath(name)

private fun File.existsWithoutLinks() = Files.exists(toPath(), NOFOLLOW_LINKS)

private fun ownedChild(parent: File, name: String): File {
    val child = File(parent, name)
    require(child.canonicalFile == child && !Files.isSymbolicLink(child.toPath()))
    return child
}

internal fun unpackControlToolDataArchive(archive: File, directory: File, checkCancelled: () -> Unit) {
    checkControlZipDirectory(archive)
    val seen = mutableSetOf<String>()
    var remaining = maxProfileBytes
    ZipFile(archive).use { zip ->
        require(zip.size() in 1..maxProfileEntries)
        for (entry in zip.entries()) {
            checkCancelled()
            val name = if (entry.isDirectory) entry.name.removeSuffix("/") else entry.name
            require(seen.add(name))
            if (entry.isDirectory) {
                require(entry.size == 0L && (name == skillRoot || safeSkillPath(name)))
                val target = ownedChild(directory, name)
                require(target.isDirectory || target.mkdirs())
                continue
            }
            require(toolDataEntry(name))
            val limit = if (name == toolDataSettingsEntry) 64 * 1024L else remaining
            require(entry.size in 0..minOf(limit, remaining))
            remaining -= entry.size
            val destination = ownedChild(directory, name)
            require(destination.parentFile!!.let { it.isDirectory || it.mkdirs() })
            require(destination.createNewFile())
            val crc = CRC32()
            FileOutputStream(destination).use { output ->
                zip.getInputStream(entry).use { input ->
                    require(copyControlBytes(input, output, entry.size, checkCancelled, crc) == entry.size)
                }
                output.fd.sync()
            }
            require(crc.value == entry.crc)
        }
    }
    require(toolDataSettingsEntry in seen)
    syncToolDataDirectories(directory)
}

internal fun writeControlToolDataArchive(
    files: File,
    snapshot: File,
    zip: ZipOutputStream,
    settings: ByteArray,
    snapshotTopics: (File, File) -> Unit,
) {
    var remaining = maxProfileBytes - settings.size
    var entries = 1
    require(settings.size <= 64 * 1024)
    zip.putNextEntry(ZipEntry(toolDataSettingsEntry))
    zip.write(settings)
    zip.closeEntry()
    fun addFile(name: String, source: File) {
        checkControlExportInterrupted()
        require(toolDataEntry(name) && source.isFile && ++entries <= maxProfileEntries)
        zip.putNextEntry(ZipEntry(name))
        source.inputStream().use { remaining -= copyControlBytes(it, zip, remaining, ::checkControlExportInterrupted) }
        zip.closeEntry()
    }
    fun addSkills(directory: File, prefix: String) {
        checkControlExportInterrupted()
        val children = requireNotNull(directory.listFiles())
        if (children.isEmpty()) {
            require(++entries <= maxProfileEntries)
            zip.putNextEntry(ZipEntry("$prefix/"))
            zip.closeEntry()
        }
        for (child in children) {
            val path = ownedChild(directory, child.name)
            val name = "$prefix/${child.name}"
            require(safeSkillPath(name))
            if (path.isDirectory) addSkills(path, name) else addFile(name, path)
        }
    }
    for (name in portableStores) {
        val source = ownedChild(files, name)
        if (!source.existsWithoutLinks()) continue
        when (name) {
            skillRoot -> addSkills(source, skillRoot)
            topicsDatabase -> {
                require(source.isFile)
                snapshotTopics(source, snapshot)
                addFile(name, snapshot)
            }
            else -> addFile(name, source)
        }
    }
}

private fun syncToolDataDirectories(root: File) {
    Files.walk(root.toPath()).use { paths ->
        paths.filter { Files.isDirectory(it, NOFOLLOW_LINKS) }.sorted(Comparator.reverseOrder()).forEach {
            syncTransferDirectory(it.toFile())
        }
    }
}

/** Persist the complete original presence list before the shared settings transaction can arm rollback. */
internal fun captureOriginalToolData(pending: File, files: File) {
    val previous = ownedChild(pending, previousName)
    check(previous.mkdir())
    val present = liveStores.filter { name -> ownedChild(files, name).existsWithoutLinks() }
    writeTransferRecord(File(previous, "present"), present.joinToString("\n").toByteArray(Charsets.UTF_8))
    syncTransferDirectory(pending)
}

internal fun applyControlToolData(pending: File, files: File) {
    val previous = ownedChild(pending, previousName)
    val incoming = ownedChild(pending, toolDataPayload)
    for (name in liveStores) {
        checkControlExportInterrupted()
        val live = ownedChild(files, name)
        val saved = ownedChild(previous, name)
        if (live.existsWithoutLinks()) moveControlStore(live, saved)
        val replacement = ownedChild(incoming, name)
        if (replacement.existsWithoutLinks()) moveControlStore(replacement, live)
    }
}

internal fun rollbackControlToolData(pending: File, files: File) {
    val previous = ownedChild(pending, previousName)
    val present = ownedChild(previous, "present").readLines().filter(String::isNotEmpty).toSet()
    require(present.all { it in liveStores })
    for (name in liveStores) {
        val live = ownedChild(files, name)
        val saved = ownedChild(previous, name)
        if (saved.existsWithoutLinks() || name !in present) {
            removeControlTree(live)
            syncTransferDirectory(files)
            if (saved.existsWithoutLinks()) moveControlStore(saved, live)
        }
    }
}

private fun moveControlStore(from: File, to: File) {
    require(!to.existsWithoutLinks())
    Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE)
    syncTransferDirectory(requireNotNull(to.parentFile))
    syncTransferDirectory(requireNotNull(from.parentFile))
}

internal fun canRestoreControlToolData(backgroundGrant: Boolean, listenerRunning: Boolean) =
    !backgroundGrant && !listenerRunning
