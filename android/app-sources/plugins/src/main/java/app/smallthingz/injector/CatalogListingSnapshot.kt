package app.smallthingz.injector

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** A parsed listing is published atomically, separately from the advancing HTTP metadata. */
internal class CatalogListingSnapshot(
    private val directory: File,
    private val cache: CatalogHttpCache,
    private val clock: () -> Long,
) {
    fun invalidate(source: CatalogSource) = synchronized(lock) { file(source).delete(); Unit }

    fun read(source: CatalogSource): CatalogListing? = synchronized(lock) {
        val file = file(source)
        if (!file.isFile) return@synchronized null
        try {
            check(file.length() <= 2L * CatalogHttpCache.MAX_BODY)
            DataInputStream(file.inputStream().buffered()).use { input ->
                check(input.readInt() == 1)
                val hash = input.readUTF()
                val size = input.readInt()
                check(size in 1..CatalogHttpCache.MAX_BODY)
                val body = ByteArray(size).also(input::readFully)
                check(catalogDigest(body) == hash)
                val count = input.readInt()
                check(count in 1..18)
                val receipts = List(count) {
                    val uri = catalogHttps(URI(input.readUTF()))
                    val retentionId = input.readUTF()
                    val until = input.readLong()
                    check(until >= -1)
                    CatalogHttpReceipt(uri, retentionId, until.takeIf { it >= 0 })
                }
                check(input.read() == -1)
                val policy = cache.checkReceipts(receipts) ?: return@synchronized null
                val document = CatalogDocument.parse(body.toString(Charsets.UTF_8))
                file.setLastModified(clock())
                CatalogListing(document.entries, true, policy.retryAtMillis, policy.refreshError)
            }
        } catch (_: IOException) { file.delete(); null }
          catch (_: java.net.URISyntaxException) { file.delete(); null }
          catch (_: RuntimeException) { file.delete(); null }
    }

    /** Called only after the whole index has parsed and all release pins have validated. */
    fun save(source: CatalogSource, body: ByteArray, receipts: List<CatalogHttpReceipt>?) = synchronized(lock) {
        val target = file(source)
        if (receipts == null) {
            target.delete()
            return@synchronized
        }
        if (receipts.size !in 1..18 || cache.checkReceipts(receipts) == null) return@synchronized
        var temporary: File? = null
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return@synchronized
            temporary = File.createTempFile("listing-", ".tmp", directory)
            DataOutputStream(temporary.outputStream().buffered()).use { output ->
                output.writeInt(1)
                output.writeUTF(catalogDigest(body))
                output.writeInt(body.size)
                output.write(body)
                output.writeInt(receipts.size)
                for (receipt in receipts) {
                    output.writeUTF(receipt.uri.toASCIIString())
                    output.writeUTF(receipt.retentionId)
                    output.writeLong(receipt.validUntil ?: -1)
                }
            }
            Files.move(temporary.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            val files = directory.listFiles().orEmpty().filter { it.isFile && it.extension == "listing" }
                .sortedBy { it.lastModified() }
            var bytes = files.sumOf { it.length() }
            var count = files.size
            for (entry in files) {
                if (bytes <= 16L * CatalogHttpCache.MAX_BODY && count <= 33) break
                val size = entry.length()
                if (entry.delete()) { bytes -= size; count-- }
            }
        } catch (_: IOException) { /* Optional storage must not fail a valid listing. */ }
        finally { temporary?.delete() }
    }

    private fun file(source: CatalogSource) = File(directory, catalogDigest(source.url.toByteArray()) + ".listing")

    companion object { private val lock = Any() }
}
