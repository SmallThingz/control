package dev.aicore.app.phone

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.json.JSONObject
import java.io.File
import java.io.FileDescriptor
import java.util.UUID

/** Keep both inodes pinned until the helper exits, including cancellation before adoption. */
internal class ControlFileScratch private constructor(
    private val parent: ParcelFileDescriptor,
    private val file: FileDescriptor,
    private val name: String,
) {
    private val entry get() = "/proc/self/fd/${parent.fd}/$name"

    fun frame(): JSONObject {
        val directory = Os.fstat(parent.fileDescriptor)
        val inode = Os.fstat(file)
        check(OsConstants.S_ISREG(inode.st_mode) && inode.st_uid == Os.getuid() && inode.st_gid == Os.getgid() &&
            inode.st_nlink == 1L && inode.st_size == 0L && inode.st_mode and 0xfff == 0x180)
        return JSONObject().put("name", name).put("parent_dev", directory.st_dev).put("parent_ino", directory.st_ino)
            .put("dev", inode.st_dev).put("ino", inode.st_ino)
    }

    private var cleanupResult: Boolean? = null

    @Synchronized fun release(): Boolean {
        cleanupResult?.let { return it }
        val removed = try {
            val held = Os.fstat(file)
            val named = Os.lstat(entry)
            // A replacement belongs to another writer. Never unlink by name alone.
            if (held.st_dev == named.st_dev && held.st_ino == named.st_ino) Os.remove(entry)
            true
        } catch (e: ErrnoException) {
            e.errno == OsConstants.ENOENT
        }
        val fileClosed = runCatching { Os.close(file) }.isSuccess
        val parentClosed = runCatching { parent.close() }.isSuccess
        return (removed && fileClosed && parentClosed).also { cleanupResult = it }
    }

    companion object {
        fun required(uid: Int, scope: String?, op: String, kind: String) =
            uid == 0 && scope == "control" && (op == "write" || op == "patch" || op == "transfer" && kind == "upload")

        private fun openDirectory(path: String): ParcelFileDescriptor {
            val fd = Os.open(path, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK or
                OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0)
            return try {
                require(OsConstants.S_ISDIR(Os.fstat(fd).st_mode))
                ParcelFileDescriptor.dup(fd)
            } finally {
                Os.close(fd)
            }
        }

        fun create(filesDir: File, route: PhoneFileRoute, path: String): ControlFileScratch {
            require(route.scope == "control" && route.root == filesDir.absolutePath && path.startsWith(route.root + "/"))
            val components = path.substring(route.root.length + 1).split('/')
            require(components.none { it.isEmpty() || it == "." || it == ".." })
            var parent = openDirectory(filesDir.absolutePath)
            try {
                for (component in components.dropLast(1)) {
                    val next = openDirectory("/proc/self/fd/${parent.fd}/$component")
                    parent.close()
                    parent = next
                }
                val name = ".rc-file-" + UUID.randomUUID().toString().replace("-", "")
                require(name != components.last())
                val fd = Os.open("/proc/self/fd/${parent.fd}/$name", OsConstants.O_RDWR or OsConstants.O_CREAT or
                    OsConstants.O_EXCL or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0x180)
                return ControlFileScratch(parent, fd, name)
            } catch (failure: Throwable) {
                parent.close()
                throw failure
            }
        }
    }
}
