package dev.aicore.app.phone

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlFileReadbackTest {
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
