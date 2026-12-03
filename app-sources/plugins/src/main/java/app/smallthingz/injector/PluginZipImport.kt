package app.smallthingz.injector

import java.io.File
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Review binds the entire archive. Null installationId requires absence, never replacement. */
internal data class PluginZipReview(val manifest: PluginManifest, val sha256: String, val installationId: String?)
internal data class PluginZipSelection(val plugin: InstalledPlugin?, val review: PluginZipReview?)

internal class PluginZipImport(private val store: PluginStore, private val cache: File) {
    fun select(input: InputStream, reviewNew: Boolean = false): PluginZipSelection = staged(input) { archive, digest ->
        val manifest = manifest(archive)
        val current = store.get(manifest.id)
        if (current != null) PluginZipSelection(current, PluginZipReview(manifest, digest, current.installationId))
        else if (reviewNew) PluginZipSelection(null, PluginZipReview(manifest, digest, null))
        else PluginZipSelection(archive.inputStream().use { store.install(it) }, null)
    }

    fun install(review: PluginZipReview, input: InputStream): InstalledPlugin = staged(input) { archive, digest ->
        check(review.installationId == null) { "Review the existing installation before replacing it." }
        verify(review, archive, digest)
        check(store.get(review.manifest.id) == null) { "This plugin was installed after review. Choose the ZIP again." }
        archive.inputStream().use {
            // replace=false is rechecked under the Store's publication claim/monitor. A competing
            // install after the absence check still fails without replacing its package or state.
            store.installChecked(it, false, review.manifest)
        }
    }

    fun replace(review: PluginZipReview, input: InputStream,
                publication: (() -> InstalledPlugin) -> InstalledPlugin): InstalledPlugin = staged(input) { archive, digest ->
        check(review.installationId != null) { "A fresh ZIP review cannot replace an installation." }
        verify(review, archive, digest)
        archive.inputStream().use {
            // No catalog pin or inherited publisher approval is fabricated for a manual import.
            store.installChecked(it, true, review.manifest, review.installationId, publication)
        }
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

    private fun <T> staged(input: InputStream, use: (File, String) -> T): T = input.use { source ->
        val archive = File.createTempFile("zip-review-", ".zip", cache)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            DigestOutputStream(archive.outputStream(), digest).use { output ->
                PluginStore.boundedCopy(source, output, PluginStore.ARCHIVE_LIMIT)
            }
            use(archive, digest.digest().joinToString("") { "%02x".format(it) })
        } finally { archive.delete() }
    }
}
