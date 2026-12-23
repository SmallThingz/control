package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellCommandTest {
    @Test fun preservesExactArgumentsAndEscapesControlsInApproval() {
        val args = listOf("-c", "echo \"space here\"\n", "", "abc\u202edef", "a\u2028b\u2029c", "😀")
        val command = ShellCommand("/system/bin/sh", args, "/data/local/tmp")

        assertEquals(listOf("/system/bin/sh") + args, command.arguments())
        val review = command.review(10238)
        assertTrue(review.contains("UID 10238"))
        assertTrue(review.contains("\"/data/local/tmp\""))
        assertTrue(review.contains("\"echo \\\"space here\\\"\\n\""))
        assertTrue(review.contains("\"\""))
        assertTrue(review.contains("abc\\u202edef"))
        assertTrue(review.contains("a\\u2028b\\u2029c"))
        assertTrue(review.contains("\"😀\""))
    }

    @Test fun rejectsUnrepresentableCommandsBeforeDispatch() {
        assertThrows(IllegalArgumentException::class.java) { ShellCommand("pwd", emptyList(), "/") }
        assertThrows(IllegalArgumentException::class.java) { ShellCommand("/system/bin/pwd", emptyList(), "relative") }
        assertThrows(IllegalArgumentException::class.java) { ShellCommand("/system/bin/printf", listOf("before\u0000after"), "/") }
        assertThrows(IllegalArgumentException::class.java) { ShellCommand("/system/bin/printf", listOf("\ud800"), "/") }
        assertThrows(IllegalArgumentException::class.java) { ShellCommand("/system/bin/printf", listOf("\udc00"), "/") }
    }

    @Test fun onlyBinaryFileTransfersObserveBeyondThirtySeconds() {
        val start = 5_000L
        val deadline = start + 120_000L
        val shell = ShellCommand("/system/bin/pwd", emptyList(), "/")
        val textFile = shell.copy(stdin = "{}")
        val binaryFile = textFile.copy(binaryTransfer = true)

        assertEquals(start + 30_000L, shell.observationDeadline(deadline, start))
        assertEquals(start + 30_000L, textFile.observationDeadline(deadline, start))
        assertEquals(deadline, binaryFile.observationDeadline(deadline, start))
        assertEquals(deadline, binaryFile.observationDeadline(deadline, start + 35_000L))
        // A late launch must respect the original deadline on every backend.
        assertEquals(deadline, textFile.observationDeadline(deadline, deadline - 500L))
        assertEquals(deadline, binaryFile.observationDeadline(deadline, deadline + 1L))
    }

    @Test fun preservesTermuxLineEndingsWithoutAddingABlankSeparator() {
        val stdout = "cwd=/data/data/com.termux/files/usr\narg=RC26 Termux argv [x] %s\n"
        val stderr = "fixture-stderr\n"

        assertEquals("cwd=/data/data/com.termux/files/usr\narg=RC26 Termux argv [x] %s\nfixture-stderr\n",
            combineTermuxOutput(stdout, stderr))
        assertEquals("out\nerr\n", combineTermuxOutput("out", "err\n"))
        assertEquals(stdout, combineTermuxOutput(stdout, ""))
        assertEquals(stderr, combineTermuxOutput("", stderr))
    }
}
