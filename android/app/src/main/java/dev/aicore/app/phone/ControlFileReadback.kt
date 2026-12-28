package dev.aicore.app.phone

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.security.MessageDigest

/** A regular descriptor/name observation, not an immutable snapshot. Reading may change atime. */
internal data class ControlFileReadbackIdentity(
    val device: Long, val inode: Long, val size: Long,
    val modifiedSeconds: Long, val modifiedNanos: Long,
    val changedSeconds: Long, val changedNanos: Long,
) {
    companion object {
        // StructTimespec's nanosecond fields are available from API 27 (minSdk 28).
        fun from(stat: StructStat) = ControlFileReadbackIdentity(stat.st_dev, stat.st_ino, stat.st_size,
            stat.st_mtim.tv_sec, stat.st_mtim.tv_nsec, stat.st_ctim.tv_sec, stat.st_ctim.tv_nsec)
    }
}

internal fun controlFileReadbackStable(before: ControlFileReadbackIdentity,
    initialName: ControlFileReadbackIdentity, descriptorAfter: ControlFileReadbackIdentity,
    nameAfter: ControlFileReadbackIdentity, bytesRead: Long): Boolean =
    bytesRead == before.size && before == initialName && before == descriptorAfter && before == nameAfter

/** Reopen a root publication with Control's own credentials before reporting success. */
internal object ControlFileReadback {
    fun matches(root: String, path: String, digest: String, deadline: Long): Boolean = runCatching {
        val suffix = path.removePrefix("$root/")
        if (suffix == path || suffix.split('/').any { it.isEmpty() || it == "." || it == ".." }) return false
        val expected = File(File(root).canonicalFile, suffix)
        val fd = Os.open(expected.path, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or
            OsConstants.O_NONBLOCK or OsConstants.O_NOFOLLOW, 0)
        try {
            val stat = Os.fstat(fd)
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size !in 0L..(100L * 1024 * 1024)) return false
            val before = ControlFileReadbackIdentity.from(stat)
            val initialName = ControlFileReadbackIdentity.from(Os.lstat(expected.path))
            if (before != initialName) return false
            ParcelFileDescriptor.dup(fd).use { pinned ->
                val descriptorPath = "/proc/self/fd/${pinned.fd}"
                if (Os.readlink(descriptorPath) != expected.path) return false
                val hash = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(32 * 1024)
                var total = 0L
                while (SystemClock.elapsedRealtime() < deadline) {
                    val count = Os.read(fd, buffer, 0, buffer.size)
                    if (count == 0) {
                        val descriptorAfter = ControlFileReadbackIdentity.from(Os.fstat(fd))
                        val nameAfter = ControlFileReadbackIdentity.from(Os.lstat(expected.path))
                        return controlFileReadbackStable(before, initialName, descriptorAfter, nameAfter, total) &&
                            Os.readlink(descriptorPath) == expected.path &&
                            hash.digest().joinToString("") { "%02x".format(it) } == digest
                    }
                    total += count
                    if (total > before.size) return false
                    hash.update(buffer, 0, count)
                }
                false
            }
        } finally {
            Os.close(fd)
        }
    }.getOrDefault(false)
}
