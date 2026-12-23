package dev.aicore.app.phone

import dev.aicore.app.phone.browser.BrowserPermissionChoice
import dev.aicore.app.phone.browser.BrowserSitePermission
import dev.aicore.app.phone.browser.browserSitePermissionKey
import dev.aicore.app.phone.browser.browserSitePermissionPrefix
import dev.aicore.app.phone.browser.defaultBrowserPermissionChoice
import dev.aicore.app.phone.browser.maxBrowserSitePermissions
import dev.aicore.app.phone.browser.validBrowserPermissionOrigin
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32
import java.util.zip.ZipFile

internal const val maxProfileEntries = 16_384
internal const val maxProfileBytes = 512L * 1024 * 1024
internal const val maxBrowserSettingsBytes = 2 * 1024 * 1024
internal const val browserSettingsSchemaVersion = 2
internal const val browserSitePermissionsField = "sitePermissions"

internal fun exportBrowserSitePermissions(preferences: Map<String, *>): JSONArray = JSONArray().apply {
    for (key in preferences.keys.filter { it.startsWith(browserSitePermissionPrefix) }.sorted()) {
        require(length() < maxBrowserSitePermissions)
        val suffix = key.removePrefix(browserSitePermissionPrefix)
        val origin = suffix.substringAfter('.', "")
        val permission = BrowserSitePermission.valueOf(suffix.substringBefore('.'))
        val choice = BrowserPermissionChoice.valueOf(preferences[key] as String)
        require(validBrowserPermissionOrigin(origin))
        put(JSONObject().put("origin", origin).put("permission", permission.name).put("choice", choice.name))
    }
}

internal fun readBrowserSitePermissions(
    settings: JSONObject,
    legacyProtectedMediaOrigins: Set<String> = emptySet(),
): Map<String, String> {
    when (settings.get("schemaVersion")) {
        1 -> return emptyMap()
        browserSettingsSchemaVersion -> Unit
        else -> throw IllegalArgumentException("Unsupported browser settings version")
    }
    val entries = settings.getJSONArray(browserSitePermissionsField)
    require(entries.length() <= maxBrowserSitePermissions)
    val seen = mutableSetOf<String>()
    return buildMap {
        for (index in 0 until entries.length()) {
            val entry = entries.getJSONObject(index)
            require(entry.length() == 3)
            val origin = entry.get("origin") as String
            require(validBrowserPermissionOrigin(origin))
            val permission = BrowserSitePermission.valueOf(entry.get("permission") as String)
            val choice = BrowserPermissionChoice.valueOf(entry.get("choice") as String)
            val key = browserSitePermissionKey(origin, permission)
            require(seen.add(key))
            if (choice != defaultBrowserPermissionChoice(permission, origin in legacyProtectedMediaOrigins)) {
                put(key, choice.name)
            }
        }
    }
}

internal fun browserSitePermissionChanges(existingKeys: Set<String>, restored: Map<String, String>): Map<String, String?> =
    buildMap {
        existingKeys.filter { it.startsWith(browserSitePermissionPrefix) && it !in restored }
            .forEach { put(it, null) }
        putAll(restored)
    }

/** The staging directory is freshly created, private, and contains no symlinks. */
internal fun unpackControlBrowserArchive(archive: File, directory: File, checkCancelled: () -> Unit) =
    unpackControlBrowserArchive(archive, directory, false, checkCancelled)

internal fun unpackControlBrowserArchive(archive: File, directory: File, unified: Boolean, checkCancelled: () -> Unit) {
    checkControlZipDirectory(archive)
    val seen = mutableSetOf<String>()
    var total = 0L
    ZipFile(archive).use { zip ->
        require(zip.size() in 1..maxProfileEntries)
        for (entry in zip.entries()) {
            checkCancelled()
            val name = entry.name
            if (unified && !safeProfileEntry(name)) continue
            require(!entry.isDirectory && safeProfileEntry(name) && seen.add(name))
            val limit = if (name == "browser-settings.json") maxBrowserSettingsBytes.toLong() else maxProfileBytes - total
            require(entry.size in 0..limit)
            total += entry.size
            require(total <= maxProfileBytes)
            val destination = File(directory, name)
            require(destination.canonicalFile == destination && destination.parentFile!!.let { it.isDirectory || it.mkdirs() })
            require(destination.createNewFile())
            val crc = CRC32()
            destination.outputStream().use { out ->
                zip.getInputStream(entry).use { input ->
                    require(copyControlBytes(input, out, entry.size, checkCancelled, crc) == entry.size)
                }
                out.fd.sync()
            }
            require(crc.value == entry.crc)
        }
    }
    require("browser-settings.json" in seen)
}

internal fun safeProfileEntry(name: String): Boolean {
    if (name == "browser-settings.json") return true
    if (!name.startsWith("app_webview/") || name.toByteArray(Charsets.UTF_8).size > 2048 || '\\' in name) return false
    val parts = name.split('/')
    return parts.size <= 64 && parts.all { part ->
        part.isNotEmpty() && part.length <= 255 && part != "." && part != ".." && part.none(Char::isISOControl)
    }
}

internal fun copyControlBytes(input: InputStream, output: OutputStream, limit: Long,
                              checkCancelled: () -> Unit, crc: CRC32? = null): Long {
    var size = 0L
    val buffer = ByteArray(32 * 1024)
    try {
        while (true) {
            checkCancelled()
            val count = input.read(buffer)
            if (count == -1) return size
            require(count > 0 && count <= limit - size)
            size += count
            output.write(buffer, 0, count)
            crc?.update(buffer, 0, count)
        }
    } finally {
        buffer.fill(0)
    }
}


// Bound the central directory before ZipFile allocates its per-entry index.
// Control creates classic ZIPs without an archive comment.
internal fun checkControlZipDirectory(archive: File) {
    RandomAccessFile(archive, "r").use { file ->
        fun u16() = java.lang.Short.reverseBytes(file.readShort()).toInt() and 0xffff
        fun u32() = Integer.reverseBytes(file.readInt()).toLong() and 0xffffffffL
        require(file.length() >= 22)
        val end = file.length() - 22
        file.seek(end)
        require(u32() == 0x06054b50L && u16() == 0 && u16() == 0)
        val count = u16()
        require(count in 1..maxProfileEntries && u16() == count)
        val size = u32()
        val start = u32()
        require(u16() == 0 && start + size == end)
        file.seek(start)
        repeat(count) {
            val header = file.filePointer
            require(end - header >= 46 && u32() == 0x02014b50L)
            file.seek(header + 28)
            val name = u16()
            val extra = u16()
            val comment = u16()
            require(name in 1..8192 && extra <= 1024 && comment <= 1024)
            val next = header + 46 + name + extra + comment
            require(next <= end)
            file.seek(next)
        }
        require(file.filePointer == end)
    }
}

/** The old profile stays inside the approved staging directory until preference commit succeeds. */
internal fun installControlProfile(pending: File, live: File, commitPreferences: () -> Unit) {
    val previous = File(pending, "previous")
    val incoming = File(pending, "app_webview")
    if (incoming.exists()) {
        if (live.exists()) {
            require(!previous.exists())
            moveProfile(live, previous)
        }
        moveProfile(incoming, live)
    }
    check(live.isDirectory)
    commitPreferences()
}

private fun moveProfile(from: File, to: File) {
    Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
    syncTransferDirectory(requireNotNull(to.parentFile))
    syncTransferDirectory(requireNotNull(from.parentFile))
}

internal fun captureProfilePresence(pending: File, live: File) {
    require(!Files.isSymbolicLink(live.toPath()) && (!live.exists() || live.isDirectory))
    writeTransferRecord(File(pending, "profile-present"), byteArrayOf(if (live.exists()) 1 else 0))
}

internal fun rollbackControlProfile(pending: File, live: File) {
    val previous = File(pending, "previous")
    val present = File(pending, "profile-present").inputStream().use { readControlBytes(it, 1) }.single()
    require(present == 0.toByte() || present == 1.toByte())
    if (previous.exists() || present == 0.toByte()) {
        removeControlTree(live)
        syncTransferDirectory(requireNotNull(live.parentFile))
        if (previous.exists()) moveProfile(previous, live)
    }
}
