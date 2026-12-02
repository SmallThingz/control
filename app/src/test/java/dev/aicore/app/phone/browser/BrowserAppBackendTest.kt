package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class BrowserAppBackendTest {
    @Test fun passesCapturedScriptAsStdinInTermuxHome() {
        val script = "# café\r\nprintf '%s' \"\$(pwd)\"\n"
        val origin = "https://site.invalid"
        val command = backendCommand(script, origin, 8080, 54321, "proof", "ack")
        assertEquals("/data/data/com.termux/files/usr/bin/setsid", command.executable)
        assertEquals(listOf(origin, "8080", "54321", "proof", "ack"), command.argv.subList(4, 9))
        assertEquals("", backendCommand(script, origin, null, 54321, "proof", "ack").argv[5])
        assertEquals(false, command.argv.contains(script))
        assertEquals("/data/data/com.termux/files/home", command.cwd)
        assertEquals(script, command.stdin)
    }

    @Test fun approvalDigestCoversExactUtf8IncludingFinalNewline() {
        assertNotEquals(backendApproval("abc", null), backendApproval("abc", 8080))
        assertNotEquals(backendApproval("abc", null), backendApproval("abc\n", null))
        assertNotEquals(backendApproval("é", null), backendApproval("e\u0301", null))
    }

    @Test fun closingLeaseStopsTheForegroundScriptInItsOwnGroup() {
        val bin = java.io.File("/usr/bin")
        org.junit.Assume.assumeTrue(listOf("bash", "setsid", "sleep", "flock").all { bin.resolve(it).canExecute() })
        val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        server.use {
            val command = backendCommand("printf '%s\n' \"\$1 \$2\"; exec sleep 60", "https://app.invalid",
                8080, server.localPort, "proof", "ack")
            val args = command.argv.map { it.replace("/data/data/com.termux/files/usr/bin", bin.path) }
            val temp = java.nio.file.Files.createTempDirectory("local-backend-test").toFile()
            val builder = ProcessBuilder(listOf(bin.resolve("setsid").path) + args)
            builder.environment()["TMPDIR"] = temp.path
            val process = builder.start()
            try {
                process.outputStream.use { stream -> stream.write(checkNotNull(command.stdin).toByteArray()) }
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    assertEquals("proof", socket.getInputStream().bufferedReader().readLine())
                    socket.getOutputStream().write("ack\n".toByteArray())
                    val output = java.util.concurrent.CompletableFuture.supplyAsync {
                        process.inputStream.bufferedReader().readLine()
                    }
                    assertEquals("https://app.invalid 8080", output.get(5, java.util.concurrent.TimeUnit.SECONDS))
                    val duplicate = builder.start()
                    try {
                        org.junit.Assert.assertTrue(duplicate.waitFor(3, java.util.concurrent.TimeUnit.SECONDS))
                        assertNotEquals(0, duplicate.exitValue())
                    } finally {
                        duplicate.destroyForcibly()
                    }
                }
                org.junit.Assert.assertTrue(process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS))
                val eof = java.util.concurrent.CompletableFuture.supplyAsync { process.inputStream.read() }
                assertEquals(-1, eof.get(5, java.util.concurrent.TimeUnit.SECONDS).toInt())
            } finally {
                process.destroyForcibly()
                temp.deleteRecursively()
            }
        }
    }
}
