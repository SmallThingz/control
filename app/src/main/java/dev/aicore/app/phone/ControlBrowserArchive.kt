package dev.aicore.app.phone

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

/** The staging directory is freshly created, private, and contains no symlinks. */
internal fun unpackControlBrowserArchive(archive: File, directory: File, checkCancelled: () -> Unit) {
    checkControlZipDirectory(archive)
    val seen = mutableSetOf<String>()
    var total = 0L
    ZipFile(archive).use { zip ->
        require(zip.size() in 1..maxProfileEntries)
        for (entry in zip.entries()) {
            checkCancelled()
            val name = entry.name
            require(!entry.isDirectory && safeProfileEntry(name) && seen.add(name))
            val limit = if (name == "browser-settings.json") maxBrowserSettingsBytes.toLong() else maxProfileBytes - total
            require(entry.size in 0..limit)
            total += entry.size
            require(total <= maxProfileBytes)
            val destination = File(directory, name)
            require(destination.canonicalFile == destination && destination.parentFile!!.let { it.isDirectory || it.mkdirs() })
            require(destination.createNewFile())
            val crc = CRC32()
            destination.outputStream().buffered().use { out ->
                zip.getInputStream(entry).use { input ->
                    require(copyControlBytes(input, out, entry.size, checkCancelled, crc) == entry.size)
                }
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
            Files.move(live.toPath(), previous.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
        Files.move(incoming.toPath(), live.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }
    check(live.isDirectory)
    commitPreferences()
}
