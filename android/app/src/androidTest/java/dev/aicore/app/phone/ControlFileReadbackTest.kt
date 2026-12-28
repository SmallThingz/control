package dev.aicore.app.phone

import androidx.test.platform.app.InstrumentationRegistry
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlFileReadbackTest {
    @Test fun rejectsSameSizeMutationOfAlreadyReadBytesUsingRealDescriptorAndNameMetadata() {
        val files = InstrumentationRegistry.getInstrumentation().targetContext.filesDir.canonicalFile
        val scratch = Files.createTempDirectory(files.toPath(), "readback-stability-").toFile()
        val item = File(scratch, "item")
        try {
            item.writeText("aaaa")
            val fd = Os.open(item.path, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or
                OsConstants.O_NONBLOCK or OsConstants.O_NOFOLLOW, 0)
            try {
                val before = ControlFileReadbackIdentity.from(Os.fstat(fd))
                val initialName = ControlFileReadbackIdentity.from(Os.lstat(item.path))
                val bytes = ByteArray(4)
                assertEquals(4, Os.read(fd, bytes, 0, bytes.size))
                assertEquals("aaaa", String(bytes, Charsets.UTF_8))
                assertTrue(controlFileReadbackStable(before, initialName,
                    ControlFileReadbackIdentity.from(Os.fstat(fd)),
                    ControlFileReadbackIdentity.from(Os.lstat(item.path)), 4))
                // Deterministically mutate the already-read bytes without
                // changing inode or length; force a different observed mtime
                // even on a filesystem with coarse timestamp updates.
                RandomAccessFile(item, "rw").use { it.seek(0); it.write("bbbb".toByteArray(Charsets.UTF_8)) }
                Files.setLastModifiedTime(item.toPath(), FileTime.fromMillis((before.modifiedSeconds - 1) * 1000))
                val descriptorAfter = ControlFileReadbackIdentity.from(Os.fstat(fd))
                val nameAfter = ControlFileReadbackIdentity.from(Os.lstat(item.path))
                assertEquals(before.device, nameAfter.device)
                assertEquals(before.inode, nameAfter.inode)
                assertEquals(before.size, nameAfter.size)
                assertFalse(controlFileReadbackStable(before, initialName, descriptorAfter, nameAfter, 4))
            } finally {
                Os.close(fd)
            }
        } finally {
            item.delete()
            scratch.delete()
        }
    }

    @Test fun checksTheAppReadableDigestAndRejectsSymlinks() {
        val files = InstrumentationRegistry.getInstrumentation().targetContext.filesDir.canonicalFile
        val scratch = Files.createTempDirectory(files.toPath(), "readback-").toFile()
        val item = File(scratch, "item")
        val link = File(scratch, "link")
        val emptyDigest = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        try {
            item.writeBytes(byteArrayOf())
            assertTrue(ControlFileReadback.matches(files.path, item.path, emptyDigest, Long.MAX_VALUE))
            Files.createSymbolicLink(link.toPath(), item.toPath())
            assertFalse(ControlFileReadback.matches(files.path, link.path, emptyDigest, Long.MAX_VALUE))
            item.writeText("changed")
            assertFalse(ControlFileReadback.matches(files.path, item.path, emptyDigest, Long.MAX_VALUE))
        } finally {
            link.delete()
            item.delete()
            scratch.delete()
        }
    }
}
