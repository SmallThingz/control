package dev.aicore.app.phone

import android.app.Application
import android.os.UserManager
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.concurrent.Delayed
import java.util.concurrent.FutureTask
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/** Actual supervisor, loopback health and host child lifetimes. No remote connector or credentials. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = Application::class,
    shadows = [PhoneOpenAiConnectorReconnectHostTest.InertConfig::class])
class PhoneOpenAiConnectorReconnectHostTest {
    @Test fun childExitReapsAndReplacesOnceWithoutResurrectingAfterStop() = Fixture(selfExit = true).use { f ->
        val initial = f.connect()
        // The child elects to exit. The watchdog and fixture parent send it no signal.
        assertTrue(initial.directory.resolve("exit-request").createNewFile())
        assertTrue(initial.process.waitFor(2, TimeUnit.SECONDS))
        assertEquals(23, initial.process.exitValue())

        val started = f.event("child-start", "listener_started")
        f.timer.runNext(10)
        assertEquals(PhoneTunnel.State.RETRYING, PhoneTunnel.state)
        assertFalse(initial.directory.exists())
        assertEquals(1, f.launchCount)
        assertFalse(f.hasEvent("child-close"))
        assertEquals(started.generation, f.event("child-exit", "unrequested_exit", exit = 23).generation)

        f.timer.runNext(1)
        val replacement = f.running()
        f.awaitHealthFile(replacement)
        assertNotSame(initial.process, replacement.process)
        assertTrue(replacement.process.isAlive)
        assertEquals(2, f.launchCount)
        assertTrue(f.event("child-start", "unrequested_exit").generation > started.generation)
        f.timer.runNext(2)
        assertEquals(PhoneTunnel.State.CONNECTED, PhoneTunnel.state)

        f.stopBeforeQueuedPoll(replacement)
    }

    @Test fun staleRemotePollReusesLiveChildUntilTimeoutThenReplaces() = Fixture().use { f ->
        val initial = f.connect()
        val started = f.event("child-start", "listener_started")
        f.remotePollFresh = false
        f.timer.runNext(10)
        assertEquals(PhoneTunnel.State.RETRYING, PhoneTunnel.state)
        assertSame(initial.process, f.running().process)
        assertTrue(initial.process.isAlive)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(59))
        f.timer.runNext(2)
        assertSame(initial.process, f.running().process)
        assertEquals(1, f.launchCount)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        f.timer.runNext(2)
        assertFalse(initial.process.isAlive)
        assertFalse(initial.directory.exists())
        assertEquals(1, f.launchCount)
        val timeout = f.event("health-timeout", "poll_stalled")
        val requested = f.event("child-close", "poll_stalled")
        val exited = f.event("child-exit", "poll_stalled", exit = initial.process.exitValue())
        assertEquals(started.generation, timeout.generation)
        assertEquals(started.generation, requested.generation)
        assertTrue("Timeout must precede the close request", timeout.index < requested.index)
        assertEquals(started.generation, exited.generation)
        assertTrue("Close request must precede exit observation", requested.index < exited.index)
        f.remotePollFresh = true
        f.timer.runNext(1)
        val replacement = f.running()
        f.awaitHealthFile(replacement)
        assertEquals(2, f.launchCount)
        assertTrue(f.event("child-start", "poll_stalled").generation > started.generation)
        f.timer.runNext(2)
        assertEquals(PhoneTunnel.State.CONNECTED, PhoneTunnel.state)
        f.stopBeforeQueuedPoll(replacement)
    }

    @Test fun liveRecoveringPollerKeepsItsChildPastTheRestartThreshold() = Fixture().use { f ->
        val initial = f.connect()
        val started = f.event("child-start", "listener_started")
        assertEquals(0, f.eventCount("child-retrying"))
        assertEquals(0, f.eventCount("child-recovered"))
        repeat(2) { episode ->
            f.remotePollFresh = false
            f.recovering = true
            f.timer.runNext(10)
            assertEquals("Unconfirmed retry stays silent", episode, f.eventCount("child-retrying"))
            assertEquals(episode, f.eventCount("child-recovered"))

            repeat(2) {
                ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
                f.timer.runNext(2)
                assertTrue("Confirmed recovery must keep the locally ready child", initial.process.isAlive)
                assertEquals(episode + 1, f.eventCount("child-retrying"))
                assertEquals(episode, f.eventCount("child-recovered"))
            }
            assertEquals(2 * (episode + 1), f.recoveryProbes.get())
            assertSame(initial.process, f.running().process)
            assertEquals(1, f.launchCount)
            assertFalse(f.hasEvent("health-timeout"))
            assertFalse(f.hasEvent("child-close"))
            assertFalse(f.hasEvent("child-exit"))
            val retry = f.event("child-retrying", "control_plane_recovering", count = episode + 1)

            f.remotePollFresh = true
            f.timer.runNext(2)
            assertEquals(PhoneTunnel.State.CONNECTED, PhoneTunnel.state)
            assertSame(initial.process, f.running().process)
            val restored = f.event("child-recovered", "control_plane_healthy", count = episode + 1)
            assertEquals(started.generation, retry.generation)
            assertEquals(started.generation, restored.generation)
            assertTrue(retry.index < restored.index)

            f.timer.runNext(10)
            assertEquals("Healthy polls do not repeat a restored-readiness event", episode + 1,
                f.eventCount("child-recovered"))
            assertEquals(episode + 1, f.eventCount("child-retrying"))
        }
        f.stopBeforeQueuedPoll(initial, expectedLaunches = 1)
    }

    @Test fun localReadinessFailureDoesNotTrustRecoveryHealth() = Fixture().use { f ->
        val initial = f.connect()
        f.localReady = false
        f.recovering = true
        f.timer.runNext(10)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        f.timer.runNext(2)

        assertEquals(0, f.recoveryProbes.get())
        assertFalse(initial.process.isAlive)
        assertFalse(initial.directory.exists())
        f.localReady = true
        f.timer.runNext(1)
        val replacement = f.running()
        f.awaitHealthFile(replacement)
        f.timer.runNext(2)
        assertEquals(PhoneTunnel.State.CONNECTED, PhoneTunnel.state)
        f.stopBeforeQueuedPoll(replacement)
    }

    private companion object {
        const val TUNNEL_ID = "tunnel_fixture_diagnostic_canary"
        const val API_KEY = "synthetic-api-key-diagnostic-canary"
        const val BEARER = "synthetic-bearer-diagnostic-canary"
        const val HEALTH_BODY = "synthetic-health-body-diagnostic-canary"
        const val CHILD_OUTPUT = "synthetic-child-output-diagnostic-canary"
    }

    @org.robolectric.annotation.Implements(TunnelConfigStore::class, isInAndroidSdk = false)
    internal class InertConfig {
        @org.robolectric.annotation.Implementation protected fun seedPrivateChatGpt() = Unit
        @org.robolectric.annotation.Implementation protected fun chatGpt() =
            ChatGptTunnelConfig.fromFields(TUNNEL_ID, API_KEY, null)
    }

    private class Fixture(selfExit: Boolean = false) : AutoCloseable {
        private val app = RuntimeEnvironment.getApplication()
        private val directory = Files.createTempDirectory(app.cacheDir.toPath(), "openai-reconnect-").toFile()
        private val scheduler = ReflectionHelpers.getStaticField<PhoneTunnelScheduler>(PhoneTunnel::class.java, "worker")
        val timer = ControlledTimer()
        private val launched = arrayListOf<Child>()
        private val launches = directory.resolve("launches")
        @Volatile var remotePollFresh = true
        @Volatile var recovering = false
        @Volatile var localReady = true
        val recoveryProbes = AtomicInteger()
        val launchCount get() = if (launches.exists()) launches.length().toInt() else 0
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/readyz") { exchange ->
                exchange.sendResponseHeaders(if (localReady) 200 else 503, -1)
                exchange.close()
            }
            createContext("/metrics") { exchange ->
                val timestamp = if (remotePollFresh) System.currentTimeMillis() / 1000L else 1L
                val bytes = "commands_poll_last_successful_timestamp_seconds $timestamp\n".toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            createContext("/health/control-plane") { exchange ->
                recoveryProbes.incrementAndGet()
                val now = Instant.now()
                val bytes = if (recovering) JSONObject()
                    .put("schema_version", 1).put("component", "control-plane")
                    .put("status", "degraded").put("state", "backoff").put("limited", false)
                    .put("fixture_canary", HEALTH_BODY)
                    .put("snapshot_at", now.toString()).put("observed_at", now.minusSeconds(1).toString())
                    .put("details", JSONObject()
                        .put("deadline_seconds", 60)
                        .put("next_retry", now.plusSeconds(10).toString()))
                    .toString().toByteArray() else byteArrayOf()
                exchange.sendResponseHeaders(if (bytes.isEmpty()) 404 else 200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            start()
        }

        init {
            ShadowLog.clear()
            shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            check(ReflectionHelpers.getField<Any?>(scheduler, "worker") == null)
            ReflectionHelpers.setField(scheduler, "worker", timer)
            app.applicationInfo.nativeLibraryDir = directory.path
            directory.resolve("librc_openai_tunnel.so").apply { writeText("unused fixture marker"); setExecutable(true) }
            directory.resolve("librc_tunnel_launcher.so").apply {
                writeText("""#!/bin/sh
printf x >> '${launches.path}'
printf '%s\n' '$CHILD_OUTPUT' >&2
while [ ! -e health-start ]; do /bin/sleep 0.01; done
printf '%s\n' 'http://127.0.0.1:${server.address.port}' > health.url
${if (selfExit) "while [ ! -e exit-request ]; do /bin/sleep 0.01; done; exit 23" else "exec /bin/sleep 60"}
""")
                setExecutable(true)
            }
            PhoneTunnel.initialize(app)
        }

        fun connect(): Child {
            PhoneTunnel.listenerChanged(BEARER)
            timer.runNext(0)
            val child = running()
            awaitHealthFile(child)
            timer.runNext(2)
            assertEquals(PhoneTunnel.State.CONNECTED, PhoneTunnel.state)
            assertEquals(1, launchCount)
            return child
        }

        fun hasEvent(stage: String): Boolean = eventCount(stage) > 0

        fun eventCount(stage: String): Int =
            ShadowLog.getLogsForTag("PhoneTunnel").count { it.msg.startsWith("stage=$stage ") }

        fun event(stage: String, reason: String, exit: Int? = null, count: Int = 1): Event {
            val records = ShadowLog.getLogsForTag("PhoneTunnel")
            val events = records.withIndex().filter { (_, item) ->
                item.msg.startsWith("stage=$stage ") && "reason=$reason" in item.msg.split(' ')
            }
            assertEquals("Unexpected $stage event count for $reason", count, events.size)
            val (index, item) = events.last()
            val fields = item.msg.split(' ').associate { entry -> entry.substringBefore('=') to entry.substringAfter('=') }
            val expectedFields = setOf("stage", "provider", "child_generation", "reason")
            assertTrue("Diagnostic includes an unexpected field", fields.keys ==
                if (exit == null) expectedFields else expectedFields + "exit")
            assertTrue("Unexpected provider field", fields["provider"] == "CHATGPT")
            assertTrue("Unexpected exit field", fields["exit"] == exit?.toString())
            val generation = requireNotNull(fields["child_generation"]?.toLongOrNull())
            assertTrue(generation > 0)
            println("Connector evidence stage=$stage provider=CHATGPT child_generation=$generation reason=$reason" +
                (exit?.let { " exit=$it" } ?: ""))
            return Event(index, generation)
        }

        fun running(): Child {
            val current = requireNotNull(ReflectionHelpers.getStaticField<Any?>(PhoneTunnel::class.java, "running"))
            val process = ReflectionHelpers.getField<Process>(current, "process")
            return launched.firstOrNull { it.process === process } ?: Child(process,
                ReflectionHelpers.getField(current, "directory")).also(launched::add)
        }

        fun awaitHealthFile(child: Child) {
            child.directory.resolve("health-start").createNewFile()
            val file = child.directory.resolve("health.url")
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (file.length() == 0L && child.process.isAlive && System.nanoTime() < deadline) Thread.sleep(5)
            assertTrue("fixture child wrote its loopback port", file.length() > 0L)
        }

        fun stopBeforeQueuedPoll(child: Child, expectedLaunches: Int = 2) {
            PhoneTunnel.listenerChanged(null)
            timer.runNext(0)
            assertEquals(PhoneTunnel.State.STOPPED, PhoneTunnel.state)
            assertFalse(child.process.isAlive)
            assertFalse(child.directory.exists())
            timer.runNext(10)
            assertEquals(expectedLaunches, launchCount)
            assertTrue(timer.isShutdown)
        }

        override fun close() {
            try {
                if (!timer.isShutdown) {
                    PhoneTunnel.listenerChanged(null)
                    timer.runNext(0)
                    while (!timer.isEmpty()) timer.runNext()
                }
            } finally {
                val forbidden = listOf(TUNNEL_ID, API_KEY, BEARER, HEALTH_BODY, CHILD_OUTPUT,
                    "http://127.0.0.1:", directory.path)
                val leaked = ShadowLog.getLogs().any { item ->
                    forbidden.any { token ->
                        item.msg.orEmpty().contains(token) || item.throwable?.message.orEmpty().contains(token)
                    }
                }
                launched.forEach { if (it.process.isAlive) it.process.destroyForcibly().waitFor(2, TimeUnit.SECONDS) }
                timer.shutdownNow()
                server.stop(0)
                directory.deleteRecursively()
                assertFalse("Diagnostics must not retain private fixture input", leaked)
            }
        }
    }

    private data class Event(val index: Int, val generation: Long)
    private data class Child(val process: Process, val directory: File)

    /** Virtualizes only timed dispatch. Every task still enters the real scheduler wrapper. */
    private class ControlledTimer : ScheduledThreadPoolExecutor(1) {
        private val queued = ArrayDeque<Task>()
        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
            check(!isShutdown)
            return Task(command, unit.toSeconds(delay)).also(queued::add)
        }

        fun runNext(seconds: Long? = null) {
            val task = queued.minBy { it.seconds }
            if (seconds != null) assertEquals(seconds, task.seconds)
            queued.remove(task)
            task.run()
            task.get()
        }

        fun isEmpty() = queued.isEmpty()

        private class Task(action: Runnable, val seconds: Long) :
            FutureTask<Unit>(action, Unit), ScheduledFuture<Unit> {
            override fun getDelay(unit: TimeUnit) = unit.convert(seconds, TimeUnit.SECONDS)
            override fun compareTo(other: Delayed) =
                getDelay(TimeUnit.NANOSECONDS).compareTo(other.getDelay(TimeUnit.NANOSECONDS))
        }
    }
}
