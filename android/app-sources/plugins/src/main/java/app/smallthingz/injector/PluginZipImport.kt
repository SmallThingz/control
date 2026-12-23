package app.smallthingz.injector

import java.io.File
import java.io.InputStream
import java.io.Closeable
import java.io.ByteArrayOutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Cleanup cannot change a committed store result or mask the primary read/install failure. */
private fun discardZipArchive(file: File) {
    try { file.delete() } catch (_: Exception) { /* Private cache orphan; never replayed as work. */ }
}

/** Review binds the entire archive. Null installationId requires absence, never replacement. */
internal data class PluginZipReview(val manifest: PluginManifest, val sha256: String, val installationId: String?)
internal data class PluginZipSelection(val plugin: InstalledPlugin?, val review: PluginZipReview?,
    val archive: PluginZipArchive? = null) : Closeable {
    override fun close() { archive?.close() }
}

/** One UI owner plus leases for already accepted work. Acquiring a lease performs no file IO. */
internal class PluginZipArchive(private val file: File) : Closeable {
    private var closed = false
    private var leases = 0

    @Synchronized fun acquire(): Lease {
        check(!closed) { "The ZIP review is closed. Choose the ZIP again." }
        leases++
        return Lease(this)
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        deleteIfUnowned()
    }

    @Synchronized private fun release() {
        check(leases > 0)
        leases--
        deleteIfUnowned()
    }

    private fun deleteIfUnowned() { if (closed && leases == 0) discardZipArchive(file) }

    class Lease internal constructor(private val owner: PluginZipArchive) : Closeable {
        private var closed = false

        @Synchronized internal fun <T> read(action: (File) -> T): T {
            check(!closed) { "The ZIP operation is closed." }
            return action(owner.file)
        }

        @Synchronized override fun close() {
            if (closed) return
            closed = true
            owner.release()
        }
    }
}

internal class PluginZipImport(private val store: PluginStore, private val cache: File) {
    fun select(input: InputStream, reviewNew: Boolean = false): PluginZipSelection = staged(input, retain = reviewNew) { archive, digest ->
        val manifest = manifest(archive)
        val current = store.get(manifest.id)
        if (reviewNew) PluginZipSelection(current, PluginZipReview(manifest, digest, current?.installationId),
            PluginZipArchive(archive))
        else if (current != null) PluginZipSelection(current, PluginZipReview(manifest, digest, current.installationId))
        else PluginZipSelection(archive.inputStream().use { store.install(it) }, null)
    }

    fun install(review: PluginZipReview, input: InputStream): InstalledPlugin = staged(input) { archive, digest ->
        installReviewed(review, archive, digest)
    }

    fun install(review: PluginZipReview, lease: PluginZipArchive.Lease): InstalledPlugin = lease.read { archive ->
        installReviewed(review, archive, digest(archive))
    }

    private fun installReviewed(review: PluginZipReview, archive: File, digest: String): InstalledPlugin {
        check(review.installationId == null) { "Review the existing installation before replacing it." }
        verify(review, archive, digest)
        check(store.get(review.manifest.id) == null) { "This plugin was installed after review. Choose the ZIP again." }
        return archive.inputStream().use {
            // replace=false is rechecked under the Store's publication claim/monitor. A competing
            // install after the absence check still fails without replacing its package or state.
            store.installChecked(it, false, review.manifest)
        }
    }

    fun replace(review: PluginZipReview, input: InputStream,
                publication: (() -> InstalledPlugin) -> InstalledPlugin): InstalledPlugin = staged(input) { archive, digest ->
        replaceReviewed(review, archive, digest, publication)
    }

    fun replace(review: PluginZipReview, lease: PluginZipArchive.Lease,
                publication: (() -> InstalledPlugin) -> InstalledPlugin): InstalledPlugin = lease.read { archive ->
        replaceReviewed(review, archive, digest(archive), publication)
    }

    private fun replaceReviewed(review: PluginZipReview, archive: File, digest: String,
                publication: (() -> InstalledPlugin) -> InstalledPlugin): InstalledPlugin {
        check(review.installationId != null) { "A fresh ZIP review cannot replace an installation." }
        verify(review, archive, digest)
        return archive.inputStream().use {
            // No catalog pin or inherited publisher approval is fabricated for a manual import.
            store.installChecked(it, true, review.manifest, review.installationId, publication)
        }
    }

    private fun digest(archive: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        archive.inputStream().use { input ->
            val buffer = ByteArray(8192)
            var remaining = PluginStore.ARCHIVE_LIMIT
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                remaining -= count
                require(remaining >= 0) { "The reviewed ZIP exceeds the archive limit." }
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun verify(review: PluginZipReview, archive: File, digest: String) {
        check(digest == review.sha256 && manifest(archive) == review.manifest) {
            "The selected ZIP changed. Choose it again and review the package."
        }
    }

    private fun manifest(archive: File): PluginManifest = ZipFile(archive).use { zip ->
        val entries = zip.entries().asSequence().filter { it.name == "plugin.json" }.toList()
        require(entries.size == 1 && !entries.single().isDirectory) { "Missing or duplicate plugin.json" }
        val bytes = ByteArrayOutputStream().also { output ->
            zip.getInputStream(entries.single()).use { PluginStore.boundedCopy(it, output, 65536) }
        }.toByteArray()
        PluginManifest.parse(bytes.toString(Charsets.UTF_8)).also {
            it.ui?.validateDefaultSize()
            it.validateSettingsContract()
        }
    }

    private fun <T> staged(input: InputStream, retain: Boolean = false, use: (File, String) -> T): T {
        var archive: File? = null
        var retained = false
        try {
            val digest = input.use { source ->
                val file = File.createTempFile("zip-review-", ".zip", cache).also { archive = it }
                val sha = MessageDigest.getInstance("SHA-256")
                DigestOutputStream(file.outputStream(), sha).use { output ->
                    PluginStore.boundedCopy(source, output, PluginStore.ARCHIVE_LIMIT)
                }
                sha.digest().joinToString("") { "%02x".format(it) }
            }
            // Close the external stream before transferring ownership: even a close failure must
            // delete the private file rather than strand a snapshot whose result never returned.
            return use(checkNotNull(archive), digest).also { retained = retain }
        } finally { if (!retained) archive?.let(::discardZipArchive) }
    }
}
