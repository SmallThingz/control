package app.smallthingz.injector

import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

internal object LocalMiuiStagedZip {
    fun file(cacheDir: File, sha256: String = LOCAL_MIUI_ZIP_SHA256): File {
        requireNotNull(reviewedLocalMiuiPackage(sha256))
        return File(File(cacheDir, "miui-reviewed-stage"), "$sha256.zip")
    }

    fun read(cacheDir: File, sha256: String = LOCAL_MIUI_ZIP_SHA256): ByteArray {
        val reviewed = requireNotNull(reviewedLocalMiuiPackage(sha256))
        val size = reviewed.size
        val path = file(cacheDir, sha256).toPath()
        require(Files.readAttributes(path.parent, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isDirectory) {
            "Reviewed MIUI staging path must be a directory."
        }
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(attributes.isRegularFile && attributes.size() == size.toLong()) {
            "Reviewed MIUI ZIP must be a regular $size-byte file."
        }
        val bytes = FileChannel.open(path, READ, NOFOLLOW_LINKS).use { channel ->
            require(channel.size() == size.toLong()) { "Reviewed MIUI ZIP size changed." }
            // One extra byte detects growth while keeping every read bounded.
            val buffer = ByteBuffer.allocate(size + 1)
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) == -1) break
            }
            require(buffer.position() == size && channel.size() == size.toLong()) {
                "Reviewed MIUI ZIP size changed."
            }
            buffer.array().copyOf(size)
        }
        val actualSha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }
        require(actualSha256 == reviewed.sha256) { "Reviewed MIUI ZIP hash does not match." }
        return bytes
    }
}
