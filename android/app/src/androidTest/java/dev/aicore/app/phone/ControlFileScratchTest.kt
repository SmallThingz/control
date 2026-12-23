package dev.aicore.app.phone

import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class ControlFileScratchTest {
    @Test fun rootTextAndBinaryUseExclusiveSameParentAppInodes() {
        val files = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        val folder = Files.createTempDirectory(files.toPath(), "scratch-test-").toFile()
        val route = PhoneFileRoute("control", files.absolutePath)
        val path = File(folder, "item")
        try {
            for ((op, kind) in listOf("write" to "", "patch" to "", "transfer" to "upload")) {
                assertTrue(ControlFileScratch.required(0, "control", op, kind))
                assertFalse(ControlFileScratch.required(Os.getuid(), "control", op, kind))
                val scratch = ControlFileScratch.create(files, route, path.path)
                try {
                    val frame = scratch.frame()
                    val entry = File(folder, frame.getString("name"))
                    val inode = Os.lstat(entry.path)
                    assertEquals(Os.getuid(), inode.st_uid)
                    assertEquals(Os.getgid(), inode.st_gid)
                    assertEquals(0x180, inode.st_mode and 0xfff)
                    assertEquals(inode.st_ino, frame.getLong("ino"))
                    assertEquals(Os.stat(folder.path).st_ino, frame.getLong("parent_ino"))
                    // Model a successful publication followed by unrelated reuse of the old name.
                    Os.rename(entry.path, path.path)
                    entry.writeText("replacement")
                    assertTrue(scratch.release())
                    assertEquals("replacement", entry.readText())
                    assertEquals(inode.st_ino, Os.stat(path.path).st_ino)
                    entry.delete()
                    path.delete()
                } finally { scratch.release() }
            }
            val pending = ControlFileScratch.create(files, route, path.path)
            try {
                val entry = File(folder, pending.frame().getString("name"))
                assertTrue(pending.release())
                assertFalse(entry.exists())
            } finally { pending.release() }
            assertFalse(ControlFileScratch.required(0, "control", "transfer", "download"))
            assertFalse(ControlFileScratch.required(0, "shared", "write", ""))
        } finally { folder.deleteRecursively() }
    }
}
