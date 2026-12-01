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
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/** Actual supervisor, loopback health and host child lifetimes. No remote connector or credentials. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = Application::class,
    shadows = [PhoneOpenAiConnectorReconnectHostTest.InertConfig::class])
class PhoneOpenAiConnectorReconnectHostTest {
    @Test fun childExitReapsAndReplacesOnceWithoutResurrectingAfterStop() = Fixture().use { f ->
        val initial = f.connect()
        initial.process.destroyForcibly()
        assertTrue(initial.process.waitFor(2, TimeUnit.SECONDS))

        f.timer.runNext(10)
        assertEquals(PhoneTunnel.State.RETRYING, PhoneTunnel.state)
        assertFalse(initial.directory.exists())
        assertEquals(1, f.launchCount)

        f.timer.runNext(1)
        val replacement = f.running()
        f.awaitHealthFile(replacement)
        assertNotSame(initial.process, replacement.process)
        assertTrue(replacement.process.isAlive)
        assertEquals(2, f.launchCount)
        f.timer.runNext(2)
        assertEquals(PhoneTunnel.State.CONNECTED, PhoneTunnel.state)

        f.stopBeforeQueuedPoll(replacement)
    }

    @Test fun staleRemotePollReusesLiveChildUntilTimeoutThenReplaces() = Fixture().use { f ->
        val initial = f.connect()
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
        f.remotePollFresh = true
        f.timer.runNext(1)
        val replacement = f.running()
        f.awaitHealthFile(replacement)
        assertEquals(2, f.launchCount)
        f.timer.runNext(2)
        assertEquals(PhoneTunnel.State.CONNECTED, PhoneTunnel.state)
        f.stopBeforeQueuedPoll(replacement)
    }

    @Test fun liveRecoveringPollerKeepsItsChildPastTheRestartThreshold() = Fixture().use { f ->
        val initial = f.connect()
        f.remotePollFresh = false
        f.recovering = true
        f.timer.runNext(10)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        f.timer.runNext()
        assertTrue("Orderly remote retries must not kill a locally ready child", initial.process.isAlive)
        assertEquals(1, f.recoveryProbes.get())
        assertSame(initial.process, f.running().process)
        assertEquals(1, f.launchCount)

        f.remotePollFresh = true
        f.timer.runNext()
        assertEquals(PhoneTunnel.State.CONNECTED, PhoneTunnel.state)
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

    @org.robolectric.annotation.Implements(TunnelConfigStore::class, isInAndroidSdk = false)
    internal class InertConfig {
        @org.robolectric.annotation.Implementation protected fun seedPrivateChatGpt() = Unit
        @org.robolectric.annotation.Implementation protected fun chatGpt() =
            ChatGptTunnelConfig.fromFields("tunnel_fixture", "synthetic", null)
    }

    private class Fixture : AutoCloseable {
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
            shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            check(ReflectionHelpers.getField<Any?>(scheduler, "worker") == null)
            ReflectionHelpers.setField(scheduler, "worker", timer)
            app.applicationInfo.nativeLibraryDir = directory.path
            directory.resolve("librc_openai_tunnel.so").apply { writeText("unused fixture marker"); setExecutable(true) }
            directory.resolve("librc_tunnel_launcher.so").apply {
                writeText("""#!/bin/sh
printf x >> '${launches.path}'
while [ ! -e health-start ]; do /bin/sleep 0.01; done
printf '%s\n' 'http://127.0.0.1:${server.address.port}' > health.url
exec /bin/sleep 60
""")
                setExecutable(true)
            }
            PhoneTunnel.initialize(app)
        }

        fun connect(): Child {
            PhoneTunnel.listenerChanged("synthetic")
            timer.runNext(0)
            val child = running()
            awaitHealthFile(child)
            timer.runNext(2)
            assertEquals(PhoneTunnel.State.CONNECTED, PhoneTunnel.state)
            assertEquals(1, launchCount)
            return child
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
                launched.forEach { if (it.process.isAlive) it.process.destroyForcibly().waitFor(2, TimeUnit.SECONDS) }
                timer.shutdownNow()
                server.stop(0)
                directory.deleteRecursively()
            }
        }
    }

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
