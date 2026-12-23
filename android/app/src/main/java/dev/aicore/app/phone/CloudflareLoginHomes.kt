package dev.aicore.app.phone

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID

internal object CloudflareLoginHomes {
    private const val PREFIX = "cloudflare-login-"
    private const val MAX_ENTRIES = 64
    private const val MAX_HOMES = 4
    private val privateMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
    private val name = Regex("${PREFIX}v1-(0|[1-9][0-9]{0,9})-(0|[1-9][0-9]{0,18})-" +
        "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

    /** root is the unlocked app's credential-protected noBackupFilesDir. */
    fun create(root: Path, readBootCount: () -> Int, elapsedRealtime: () -> Long): Path {
        check(Files.isDirectory(root, NOFOLLOW_LINKS))
        val boot = try { readBootCount() } catch (_: RuntimeException) { -1 }
        if (boot < 0) return Files.createTempDirectory(root, PREFIX, privateMode)
        val elapsed = try { elapsedRealtime() } catch (_: RuntimeException) { -1L }
        if (elapsed < 0) return Files.createTempDirectory(root, PREFIX, privateMode)

        try {
            Files.newDirectoryStream(root.parent).use { parent ->
                if (parent is SecureDirectoryStream<Path>) {
                    parent.newDirectoryStream(root.fileName, NOFOLLOW_LINKS).use { homes ->
                        sweep(homes, boot, elapsedRealtime)
                    }
                }
            }
        } catch (_: Exception) { /* Best effort. A maintenance failure must allow a new login. */ }

        // Publish provenance atomically with mkdir. An empty HOME still needs only rmdir on launch failure.
        return Files.createDirectory(root.resolve("${PREFIX}v1-$boot-$elapsed-${UUID.randomUUID()}"), privateMode)
    }

    private fun sweep(homes: SecureDirectoryStream<Path>, boot: Int, elapsedRealtime: () -> Long) {
        var attempts = 0
        for (entry in homes.asSequence().take(MAX_ENTRIES)) {
            val candidate = entry.fileName
            val match = name.matchEntire(candidate.toString()) ?: continue
            val savedBoot = match.groupValues[1].toIntOrNull() ?: continue
            val savedElapsed = match.groupValues[2].toLongOrNull() ?: continue
            if (savedBoot >= boot) continue
            // A framework restart can advance BOOT_COUNT. Only a strict regression of time since
            // kernel boot proves the old writer is gone. Sample AFTER observing this entry.
            val now = elapsedRealtime()
            if (now < 0 || now >= savedElapsed) continue
            try {
                removeHome(homes, candidate)
            } catch (_: IOException) { /* Preserve unexpected contents and retry partial cleanup later. */ }
            if (++attempts == MAX_HOMES) break
        }
    }

    private fun removeHome(homes: SecureDirectoryStream<Path>, candidate: Path) {
        val config = candidate.fileSystem.getPath(".cloudflared")
        val cert = candidate.fileSystem.getPath("cert.pem")
        homes.newDirectoryStream(candidate, NOFOLLOW_LINKS).use { home ->
            try {
                home.newDirectoryStream(config, NOFOLLOW_LINKS).use { directory ->
                    try { directory.deleteFile(cert) } catch (_: NoSuchFileException) { /* Already absent. */ }
                }
                home.deleteDirectory(config)
            } catch (_: NoSuchFileException) { /* Empty or partially cleaned HOME. */ }
        }
        homes.deleteDirectory(candidate)
    }
}
