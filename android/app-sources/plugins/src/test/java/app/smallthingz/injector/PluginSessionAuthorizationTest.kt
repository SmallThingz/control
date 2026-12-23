package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class PluginSessionAuthorizationTest {
    @Test fun revokedQueuedConfigNeverReachesPipeAndDoesNotStopExistingSession() {
        val id = UUID.randomUUID().toString()
        val script = """
            while IFS=' ' read -r command nonce seq fields; do
              [ "§nonce" = "§SID" ] || exit 3
              case "§command" in
                HEARTBEAT)
                  [ "§seq" != 1 ] || printf 'READY %s\n' "§SID"
                  printf 'ACK %s %s\n' "§SID" "§seq";;
                CONFIG)
                  [ "§seq" = 3 ] || exit 9
                  printf 'CONFIGURED %s %s\n' "§SID" "§seq";;
                STOP) printf 'RESTORED %s\n' "§SID"; exit 0;;
                *) exit 3;;
              esac
            done
            printf 'RESTORED %s\n' "§SID"
        """.trimIndent().replace('§', '$')
        val child = ProcessBuilder("/bin/sh", "-c", script).redirectErrorStream(true)
            .apply { environment()["SID"] = id }.start()
        val supervisor = PluginSessionSupervisor(child, id, timing = PluginSessionSupervisor.Timing(
            heartbeatMs = 100, acknowledgementMs = 3000, readyMs = 3000, stopMs = 3000, configurationMs = 3000))
        val entered = CountDownLatch(1)
        val continueCheck = CountDownLatch(1)
        val allowed = AtomicBoolean(true)
        try {
            supervisor.ready.get(3, TimeUnit.SECONDS)
            val rejected = supervisor.configure(mapOf("enabled" to true)) {
                assertTrue(Thread.currentThread().name.startsWith("plugin-session-write-"))
                entered.countDown()
                check(continueCheck.await(3, TimeUnit.SECONDS))
                if (!allowed.get()) throw SecurityException("Original grant revoked")
            }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            allowed.set(false)
            continueCheck.countDown()
            assertTrue(assertThrows(ExecutionException::class.java) {
                rejected.get(3, TimeUnit.SECONDS)
            }.cause is SecurityException)
            val unavailable = supervisor.configure(emptyMap()) { error("SDK storage unavailable") }
            assertTrue(assertThrows(ExecutionException::class.java) {
                unavailable.get(3, TimeUnit.SECONDS)
            }.cause is IllegalStateException)
            assertFalse(supervisor.terminal.isDone)
            // A subsequent ordinary UI command has no SDK gate and can still configure the owner.
            supervisor.configure(mapOf("enabled" to false)).get(3, TimeUnit.SECONDS)
            assertTrue(child.isAlive)
        } finally {
            continueCheck.countDown()
            // STOP/EOF restoration remains unconditional, even though the original check fails.
            assertTrue(supervisor.stop().get(4, TimeUnit.SECONDS).restored)
            child.destroyForcibly()
        }
    }
}
