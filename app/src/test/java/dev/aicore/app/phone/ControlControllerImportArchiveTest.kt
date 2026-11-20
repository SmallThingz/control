package dev.aicore.app.phone

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ControlControllerImportArchiveTest {
    @Test fun acceptsBothControllerAndSettingsArchiveNames() {
        val fixture = "synthetic payload".toByteArray(Charsets.UTF_8)
        assertArrayEquals(fixture, readControllerZip(archive("controller.json" to fixture)))
        assertArrayEquals(fixture, readControllerZip(archive("app-settings.json" to fixture)))
    }

    @Test fun rejectsExtraEntriesAndTraversalNames() {
        val fixture = byteArrayOf(1, 2)
        assertThrows(IllegalArgumentException::class.java) {
            readControllerZip(archive("controller.json" to fixture, "extra.json" to fixture))
        }
        assertThrows(IllegalArgumentException::class.java) {
            readControllerZip(archive("../controller.json" to fixture))
        }
    }

    @Test fun rejectsTruncatedDirectoryAndExcessiveExpandedContent() {
        val fixture = archive("controller.json" to byteArrayOf(1, 2))
        assertThrows(IllegalArgumentException::class.java) { readControllerZip(fixture.copyOf(fixture.size - 1)) }
        assertThrows(IllegalArgumentException::class.java) {
            readControllerZip(archive("controller.json" to ByteArray(32 * 1024 + 1)))
        }
    }

    private fun archive(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, value) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(value)
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }
}
