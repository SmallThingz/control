package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class RootShellTest {
    @Test fun verificationStillRequiresExactUidZeroWorkspaceAndSuccessfulExit() {
        fun result(exit: Int, output: String) = RootShell.verification(ShellResult.completed(ROOT_UID, exit, output, false))
        assertEquals(RootShell.Identity.VERIFIED, result(0, "0\n/\n").identity)
        assertEquals(RootShell.Identity.VERIFIED, result(0, "0\n/\r\n").identity)
        for (output in listOf("2000\n/\n", "0\n/data\n", "warning\n0\n/\n", "0\n/\nextra", "")) {
            assertEquals(RootShell.Identity.UNVERIFIED, result(0, output).identity)
            assertEquals(RootShell.Failure.UNEXPECTED_IDENTITY, result(0, output).failure)
        }
        assertEquals(RootShell.Failure.NONZERO_EXIT, result(1, "0\n/\n").failure)
        assertEquals(RootShell.Identity.UNVERIFIED, result(1, "0\n/\n").identity)
    }

    @Test fun observationFailuresRetainTheirReasonWithoutChangingAdmission() {
        val cases = listOf(
            Triple("failed", ShellObservationFailure.LAUNCH, RootShell.Failure.LAUNCH_FAILED),
            Triple("unavailable", ShellObservationFailure.LAUNCH, RootShell.Failure.LAUNCH_FAILED),
            Triple("cancelled", ShellObservationFailure.TIMED_OUT, RootShell.Failure.TIMED_OUT),
            Triple("cancelled", ShellObservationFailure.CANCELLED, RootShell.Failure.CANCELLED),
            Triple("unknown", ShellObservationFailure.TIMED_OUT, RootShell.Failure.TIMED_OUT),
            Triple("unknown", ShellObservationFailure.CANCELLED, RootShell.Failure.CANCELLED),
            Triple("unknown", ShellObservationFailure.OBSERVATION, RootShell.Failure.OBSERVATION_FAILED),
        )
        for ((outcome, observation, expected) in cases) {
            val verified = RootShell.verification(ShellResult(outcome, observationFailure = observation))
            assertEquals(expected, verified.failure)
            assertEquals(if (outcome == "unknown") RootShell.Identity.UNVERIFIED else RootShell.Identity.UNAVAILABLE,
                verified.identity)
        }
    }

    @Test fun diagnosticMessagesNeverIncludeProbeOutputOrClaimDenial() {
        val privateOutput = "private-token /private/root/path manager-text"
        for (exit in listOf(0, 1)) {
            val verified = RootShell.verification(ShellResult.completed(ROOT_UID, exit, privateOutput, false))
            assertFalse(verified.message.contains(privateOutput))
            assertFalse(verified.toString().contains(privateOutput))
        }
        val messages = RootShell.Failure.entries.map { it.message }
        assertEquals(messages.size, messages.toSet().size)
        assertTrue(messages.none { it.contains("denied", ignoreCase = true) || it.contains("permission prompt", ignoreCase = true) })
        assertEquals(RootShell.Failure.MISSING_EXECUTABLE.message,
            RootShell.Verification(RootShell.Identity.UNAVAILABLE, RootShell.Failure.MISSING_EXECUTABLE).message)
    }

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
