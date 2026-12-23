package app.smallthingz.injector

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalMiuiStagedZipTest {
    @get:Rule val temp = TemporaryFolder()

    private fun reviewedZip(): ByteArray = File(requireNotNull(System.getenv("MIUI_REVIEWED_ZIP")) {
        "MIUI_REVIEWED_ZIP must name the actual reviewed ZIP for this test suite."
    }).readBytes().also { assertEquals(30_650, it.size) }

    private fun stage(cache: File, bytes: ByteArray): File = LocalMiuiStagedZip.file(cache).also {
        Files.createDirectory(it.parentFile.toPath())
        Files.setPosixFilePermissions(it.parentFile.toPath(), PosixFilePermissions.fromString("rwx------"))
        it.writeBytes(bytes)
        Files.setPosixFilePermissions(it.toPath(), PosixFilePermissions.fromString("r--------"))
    }

    private fun snapshot(path: Path): List<Any?> {
        if (!Files.exists(path, NOFOLLOW_LINKS)) return listOf("missing")
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        return listOf(attributes.isRegularFile, attributes.isDirectory, attributes.isSymbolicLink,
            attributes.size(), attributes.lastModifiedTime(), attributes.fileKey()?.toString(),
            Files.getPosixFilePermissions(path, NOFOLLOW_LINKS),
            when {
                attributes.isRegularFile -> Files.readAllBytes(path).toList()
                attributes.isSymbolicLink -> Files.readSymbolicLink(path).toString()
                else -> null
            })
    }

    private fun readUnchanged(cache: File, vararg extra: File): ByteArray {
        val file = LocalMiuiStagedZip.file(cache)
        val paths = (listOf(cache, file.parentFile, file) + extra).map { it.toPath() }.distinct()
        val before = paths.map(::snapshot)
        try {
            return LocalMiuiStagedZip.read(cache)
        } finally {
            assertEquals("Reading must not change staged files or their metadata", before, paths.map(::snapshot))
        }
    }

    @Test fun readsActualReviewedZipFromOnlyTheFixedPathWithoutChangingIt() {
        val cache = temp.newFolder("cache")
        val bytes = reviewedZip()
        val file = stage(cache, bytes)
        assertEquals(File(cache, "miui-reviewed-stage/$LOCAL_MIUI_ZIP_SHA256.zip"), file)
        assertArrayEquals(bytes, readUnchanged(cache))
        assertArrayEquals(bytes, readUnchanged(cache))
    }

    @Test fun rejectsMissingDirectoryAndMissingFileWithoutCreatingEither() {
        val cache = temp.newFolder("cache")
        assertThrows(Exception::class.java) { readUnchanged(cache) }
        Files.createDirectory(LocalMiuiStagedZip.file(cache).parentFile.toPath())
        assertThrows(Exception::class.java) { readUnchanged(cache) }
    }

    @Test fun rejectsSameSizeHashMismatch() {
        val cache = temp.newFolder("cache")
        val bytes = reviewedZip()
        bytes[0] = (bytes[0].toInt() xor 1).toByte()
        stage(cache, bytes)
        assertThrows(IllegalArgumentException::class.java) { readUnchanged(cache) }
    }

    @Test fun rejectsTruncatedAndOversizedFiles() {
        for (size in listOf(0, 30_649, 30_651, 1_048_576)) {
            val cache = temp.newFolder("cache-$size")
            stage(cache, reviewedZip().copyOf(size))
            assertThrows(IllegalArgumentException::class.java) { readUnchanged(cache) }
        }
    }

    @Test fun rejectsSymlinkStagingDirectoryEvenWhenItContainsTheValidZip() {
        val cache = temp.newFolder("cache")
        val otherCache = temp.newFolder("other-cache")
        val other = stage(otherCache, reviewedZip())
        Files.createSymbolicLink(LocalMiuiStagedZip.file(cache).parentFile.toPath(), other.parentFile.toPath())
        assertThrows(IllegalArgumentException::class.java) { readUnchanged(cache, other.parentFile, other) }
    }

    @Test fun rejectsSymlinkFileEvenWhenItsTargetIsTheValidZip() {
        val cache = temp.newFolder("cache")
        val otherCache = temp.newFolder("other-cache")
        val other = stage(otherCache, reviewedZip())
        val file = LocalMiuiStagedZip.file(cache)
        Files.createDirectory(file.parentFile.toPath())
        Files.createSymbolicLink(file.toPath(), other.toPath())
        assertThrows(IllegalArgumentException::class.java) { readUnchanged(cache, other) }
    }

    @Test fun rejectsRegularFileAsStagingDirectoryAndDirectoryAsZip() {
        val cache = temp.newFolder("cache")
        LocalMiuiStagedZip.file(cache).parentFile.writeText("not a directory")
        assertThrows(IllegalArgumentException::class.java) { readUnchanged(cache) }
        val otherCache = temp.newFolder("other-cache")
        Files.createDirectories(LocalMiuiStagedZip.file(otherCache).toPath())
        assertThrows(IllegalArgumentException::class.java) { readUnchanged(otherCache) }
    }

    @Test fun rejectsFifoWithoutOpeningIt() {
        val cache = temp.newFolder("cache")
        val file = LocalMiuiStagedZip.file(cache)
        Files.createDirectory(file.parentFile.toPath())
        val process = ProcessBuilder("mkfifo", file.path).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
        assertTrue(Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS).isOther)
        // No FIFO endpoint is opened by the test; the reader must reject its metadata before open.
        assertThrows(IllegalArgumentException::class.java) { readUnchanged(cache) }
    }
}
