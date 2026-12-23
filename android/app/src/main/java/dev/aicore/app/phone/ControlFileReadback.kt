package dev.aicore.app.phone

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.security.MessageDigest

/** Reopen a root publication with Control's own credentials before reporting success. */
internal object ControlFileReadback {
    fun matches(root: String, path: String, digest: String, deadline: Long): Boolean = runCatching {
        val suffix = path.removePrefix("$root/")
        if (suffix == path || suffix.split('/').any { it.isEmpty() || it == "." || it == ".." }) return false
        val expected = File(File(root).canonicalFile, suffix)
        val fd = Os.open(expected.path, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or
            OsConstants.O_NONBLOCK or OsConstants.O_NOFOLLOW, 0)
        try {
            val before = Os.fstat(fd)
            if (!OsConstants.S_ISREG(before.st_mode) || before.st_size !in 0L..(100L * 1024 * 1024)) return false
            ParcelFileDescriptor.dup(fd).use { pinned ->
                val descriptorPath = "/proc/self/fd/${pinned.fd}"
                if (Os.readlink(descriptorPath) != expected.path) return false
                val hash = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(32 * 1024)
                var total = 0L
                while (SystemClock.elapsedRealtime() < deadline) {
                    val count = Os.read(fd, buffer, 0, buffer.size)
                    if (count == 0) {
                        val named = Os.lstat(expected.path)
                        return total == before.st_size && named.st_dev == before.st_dev &&
                            named.st_ino == before.st_ino && named.st_size == total &&
                            Os.readlink(descriptorPath) == expected.path &&
                            hash.digest().joinToString("") { "%02x".format(it) } == digest
                    }
                    total += count
                    if (total > before.st_size) return false
                    hash.update(buffer, 0, count)
                }
                false
            }
        } finally {
            Os.close(fd)
        }
    }.getOrDefault(false)
}
