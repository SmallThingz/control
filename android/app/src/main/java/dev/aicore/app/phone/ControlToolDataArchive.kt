package dev.aicore.app.phone

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributes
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

private const val appsRoot = "apps"
private const val integrationRoot = "integration-files"
private val optionalTrees = listOf(appsRoot, integrationRoot)
private val appSlug = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")
private val receiptId = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")

private fun safeTreeEntry(name: String, directory: Boolean): Boolean {
    val parts = name.split('/')
    if (name.toByteArray().size > 2048 || parts.size > 64 || parts.any {
        it.isEmpty() || it == "." || it == ".." || it.toByteArray().size > 255 ||
            '\\' in it || it.any(Char::isISOControl)
    }) return false
    if (parts.size == 1) return directory && (name == skillRoot || name in optionalTrees || name == personalAppsBackupRoot)
    return when (parts.first()) {
        skillRoot -> true
        appsRoot -> parts[1].length <= 64 && appSlug.matches(parts[1]) &&
            (parts.size > 2 || directory) && parts.drop(2).none { it.startsWith(".") }
        personalAppsBackupRoot -> parts[1].length <= 64 && appSlug.matches(parts[1]) &&
            (parts.size > 2 || directory) && parts.drop(2).none { it.equals(".git", ignoreCase = true) }
        integrationRoot -> receiptId.matches(parts[1]) && parts.size == (if (directory) 2 else 3)
        else -> false
    }
}

private fun toolDataEntry(name: String) =
    name == toolDataSettingsEntry || name in portableStores.drop(1) || safeTreeEntry(name, false)

private fun entryLimit(name: String): Long = when {
    name == toolDataSettingsEntry -> 64 * 1024L
    name.startsWith("$personalAppsBackupRoot/") -> 2L * 1024 * 1024
    name.startsWith("$integrationRoot/") -> 100L * 1024 * 1024
    else -> maxProfileBytes
}

private fun File.existsWithoutLinks() = Files.exists(toPath(), NOFOLLOW_LINKS)

private fun ownedChild(parent: File, name: String): File {
    val child = File(parent, name)
    require(child.canonicalFile == child && !Files.isSymbolicLink(child.toPath()))
    return child
}

private fun fileIdentity(path: Path, attributes: BasicFileAttributes): Any =
    attributes.fileKey() ?: android.system.Os.lstat(path.toString()).let { it.st_dev to it.st_ino }

private fun requireSingleLink(path: Path) {
    val count = if (System.getProperty("java.vm.name") == "Dalvik") {
        android.system.Os.lstat(path.toString()).st_nlink.toLong()
    } else {
        (Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS) as Number).toLong()
    }
    require(count == 1L)
}

internal fun unpackControlToolDataArchive(archive: File, directory: File, checkCancelled: () -> Unit) {
    unpackControlToolDataArchive(archive, directory, false, checkCancelled)
}

internal fun unpackControlToolDataArchive(archive: File, directory: File, unified: Boolean = false, checkCancelled: () -> Unit) {
    checkControlZipDirectory(archive)
    val seen = mutableSetOf<String>()
    val paths = mutableSetOf<String>()
    var remaining = maxProfileBytes
    ZipFile(archive).use { zip ->
        require(zip.size() in 1..maxProfileEntries)
        for (entry in zip.entries()) {
            checkCancelled()
            if (unified && safeProfileEntry(entry.name)) continue
            val name = if (entry.isDirectory) entry.name.removeSuffix("/") else entry.name
            require(seen.add(name))
            require(if (entry.isDirectory) safeTreeEntry(name, true) else toolDataEntry(name))
            // Count implied parent directories too, before creating any filesystem entries.
            var component = name
            while (paths.add(component)) {
                require(paths.size <= maxProfileEntries)
                val slash = component.lastIndexOf('/')
                if (slash < 0) break
                component = component.substring(0, slash)
            }
            if (entry.isDirectory) {
                require(entry.size == 0L)
                val target = ownedChild(directory, name)
                require(target.isDirectory || target.mkdirs())
                continue
            }
            require(entry.size in 0..minOf(entryLimit(name), remaining))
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
    exportLegacyApps: (File) -> Unit = {},
    repository: PersonalAppsRepository? = null,
    snapshotTopics: (File, File) -> Unit,
) {
    if (repository == null) {
        writeControlToolDataEntries(files, snapshot, zip, settings, exportLegacyApps, null, snapshotTopics)
        return
    }
    repository.withBackupSnapshot { backup, preview ->
        val portable = JSONObject(settings.toString(Charsets.UTF_8))
            .put(personalAppsBackupKey, backup.toJson()).toString().toByteArray(Charsets.UTF_8)
        try {
            writeControlToolDataEntries(files, snapshot, zip, portable, exportLegacyApps, preview, snapshotTopics)
        } finally { portable.fill(0) }
    }
}

private fun writeControlToolDataEntries(
    files: File, snapshot: File, zip: ZipOutputStream, settings: ByteArray,
    exportLegacyApps: (File) -> Unit, preview: File?, snapshotTopics: (File, File) -> Unit,
) {
    var remaining = maxProfileBytes - settings.size
    var entries = 1
    require(settings.size <= 64 * 1024)
    zip.putNextEntry(ZipEntry(toolDataSettingsEntry))
    zip.write(settings)
    zip.closeEntry()
    fun addFile(name: String, source: File) {
        checkControlExportInterrupted()
        require(toolDataEntry(name) && ++entries <= maxProfileEntries)
        val path = source.toPath()
        val before = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(before.isRegularFile && before.size() in 0..minOf(remaining, entryLimit(name)))
        val identity = fileIdentity(path, before)
        // A hard link could alias a private file outside the portable stores.
        requireSingleLink(path)
        zip.putNextEntry(ZipEntry(name))
        Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
            require(copyControlBytes(input, zip, before.size(), ::checkControlExportInterrupted) == before.size())
        }
        val after = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(fileIdentity(path, after) == identity && after.size() == before.size() &&
            after.lastModifiedTime() == before.lastModifiedTime())
        remaining -= before.size()
        zip.closeEntry()
    }
    fun addDirectory(name: String) {
        require(++entries <= maxProfileEntries)
        zip.putNextEntry(ZipEntry("$name/"))
        zip.closeEntry()
    }
    var scanned = 0
    fun addTree(directory: File, prefix: String, emitRoot: Boolean = true, omitHidden: Boolean = false) {
        val path = directory.toPath()
        val before = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(before.isDirectory)
        val directoryIdentity = fileIdentity(path, before)
        if (emitRoot) addDirectory(prefix)
        Files.newDirectoryStream(path).use { children ->
            for (child in children) {
                checkControlExportInterrupted()
                require(++scanned <= maxProfileEntries)
                val base = child.fileName.toString()
                if (prefix.startsWith("$appsRoot/") && base.startsWith(".")) continue
                // Preview roots also contain host lock/origin files. Web folders have local identity markers.
                if ((prefix == personalAppsBackupRoot || omitHidden) && base.startsWith(".")) continue
                val source = ownedChild(directory, base)
                val name = "$prefix/$base"
                val attrs = Files.readAttributes(child, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                require(safeTreeEntry(name, attrs.isDirectory))
                if (attrs.isDirectory) addTree(source, name, omitHidden = omitHidden ||
                    prefix == personalAppsBackupRoot && !Files.isRegularFile(File(source, "plugin.json").toPath(), NOFOLLOW_LINKS))
                else addFile(name, source)
            }
        }
        val after = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(fileIdentity(path, after) == directoryIdentity && after.lastModifiedTime() == before.lastModifiedTime())
    }
    preview?.let { addTree(it, personalAppsBackupRoot) }
    for (tree in optionalTrees) {
        addDirectory(tree)
        val live = ownedChild(files, tree)
        if (live.existsWithoutLinks()) addTree(live, tree, false)
    }
    val legacy = Files.createTempDirectory(snapshot.parentFile.toPath(), "legacy-apps-").toFile()
    try {
        exportLegacyApps(legacy)
        addTree(legacy, appsRoot, false)
    } finally {
        removeControlTree(legacy)
    }
    for (name in portableStores) {
        val source = ownedChild(files, name)
        if (!source.existsWithoutLinks()) continue
        when (name) {
            skillRoot -> addTree(source, skillRoot)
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
    val incoming = ownedChild(pending, toolDataPayload)
    val optional = optionalTrees.filter { ownedChild(incoming, it).isDirectory }
    writeTransferRecord(File(previous, "optional"), optional.joinToString("\n").toByteArray())
    val present = (liveStores + optional).filter { name -> ownedChild(files, name).existsWithoutLinks() }
    writeTransferRecord(File(previous, "present"), present.joinToString("\n").toByteArray(Charsets.UTF_8))
    syncTransferDirectory(pending)
}

// Journals created by earlier releases only managed liveStores.
private fun optionalStores(previous: File): List<String> {
    val record = ownedChild(previous, "optional")
    if (!record.existsWithoutLinks()) return emptyList()
    require(record.isFile && record.length() <= 64)
    return record.readLines().filter(String::isNotEmpty).also { names ->
        require(names == optionalTrees.filter { it in names })
    }
}

internal fun applyControlToolData(pending: File, files: File, stageLegacy: (File) -> Unit = {}) {
    val previous = ownedChild(pending, previousName)
    val incoming = ownedChild(pending, toolDataPayload)
    val optional = optionalStores(previous)
    if (appsRoot in optional) stageLegacy(pending)
    for (name in liveStores + optional) {
        checkControlExportInterrupted()
        val live = ownedChild(files, name)
        val saved = ownedChild(previous, name)
        if (live.existsWithoutLinks()) moveControlStore(live, saved)
        val replacement = ownedChild(incoming, name)
        if (replacement.existsWithoutLinks()) moveControlStore(replacement, live)
    }
}

internal fun rollbackControlToolData(pending: File, files: File, rollbackLegacy: (File) -> Unit = {}) {
    val previous = ownedChild(pending, previousName)
    val present = ownedChild(previous, "present").readLines().filter(String::isNotEmpty).toSet()
    val optional = optionalStores(previous)
    val stores = liveStores + optional
    require(present.all { it in stores })
    if (appsRoot in optional) rollbackLegacy(pending)
    for (name in stores) {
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
