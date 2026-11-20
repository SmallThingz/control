package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RootShellTest {
    @Test fun shellQuotingPreservesArgumentsWithoutExpansion() {
        val arguments = listOf("", "two words", "quote'argument", "\$(printf expanded)", "`printf expanded`",
            "a;b|c&d", "line\nbreak", "*?[abc]", "\$HOME", "\\backslash")
        val child = ProcessBuilder("/bin/sh", "-c",
            "printf '%s\\000' " + arguments.joinToString(" ", transform = RootShell::quote)).start()
        val bytes = child.inputStream.readBytes()
        assertEquals(0, child.waitFor())
        assertEquals(arguments.joinToString("\u0000", postfix = "\u0000"), bytes.toString(Charsets.UTF_8))
    }

    @Test fun approvedCommandFollowsTheUidGuardAndUsesExactArgvAndDirectory() {
        val command = ShellCommand("/system/bin/printf", listOf("%s", "a'\n\$(id)"), "/data/local/tmp/a'b")
        val script = RootShell.script(command, "test-marker")
        assertTrue(script.startsWith("[ \"\$(/system/bin/id -u)\" = 0 ] || exit 126\n"))
        assertTrue(script.contains("printf '%s\\n' 'test-marker'\n"))
        assertTrue(script.endsWith("cd '/data/local/tmp/a'\\''b' || exit 125\n" +
            "exec '/system/bin/printf' '%s' 'a'\\''\n\$(id)'"))
    }
}
