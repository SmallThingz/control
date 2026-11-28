package dev.aicore.app.phone

import android.app.Activity
import android.app.Application
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import org.junit.runner.RunWith
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Standalone retained-host control, outside app test source sets. Construct the actual owner;
 * read its worker without replacement. No approval/provider/root/device operation is invoked.
 * Run parent and candidate in separate JVMs using the retained isolation classes/runtime.
 * All timing is real: production keepalive, executor and task code are never modified.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = Application::class,
    shadows = [ActualPhoneActivityIsolation.NoPrivateBootstrap::class,
        ActualPhoneActivityIsolation.NoHostRootDiscovery::class,
        ActualPhoneActivityIsolation.NoServiceLaunch::class,
        ActualPhoneActivityIsolation.NativeBridgeFence::class])
@LooperMode(LooperMode.Mode.PAUSED)
class PhoneIntegrationApprovalWorkerControl {
    @Test fun actualOwnerDrainsExitsRestartsAndCloses() {
        bind(PhoneIntegrationApproval::class.java)
        bind(Class.forName("dev.aicore.app.phone.IdleSerialWorkerKt", false, javaClass.classLoader))
        bind(javaClass)
        val sandbox = Path.of(requireNotNull(System.getProperty("java.io.tmpdir"))).toRealPath()
        val app = RuntimeEnvironment.getApplication()
        assertTrue(app.dataDir.toPath().toRealPath().startsWith(sandbox))
        assertTrue(app.getSharedPreferences("android_mcp_integrations", 0).all.isEmpty())
        val isolation = ActualPhoneActivityIsolation()
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val owner = PhoneIntegrationApproval(controller.get()) { true }
        val field = PhoneIntegrationApproval::class.java.getDeclaredField("worker").apply { isAccessible = true }
        assertTrue(Modifier.isFinal(field.modifiers))
        assertFalse(Modifier.isStatic(field.modifiers))
        assertEquals(ExecutorService::class.java, field.type)
        val worker = field.get(owner) as ExecutorService
        val release = CountDownLatch(1)
        val closeRelease = CountDownLatch(1)
        val interrupted = AtomicBoolean(false)
        val order = Collections.synchronizedList(mutableListOf<String>())
        var aliveAfterIdle = true
        var freshRestart = false
        try {
            if (worker is ThreadPoolExecutor) {
                assertEquals(1, worker.corePoolSize)
                assertEquals(1, worker.maximumPoolSize)
                assertEquals(15L, worker.getKeepAliveTime(TimeUnit.SECONDS))
                assertTrue(worker.allowsCoreThreadTimeOut())
                assertEquals("Owner construction starts no thread", 0, worker.poolSize)
            }
            val entered = CountDownLatch(1)
            val active = worker.submit<Thread> {
                order += "active-start"
                entered.countDown()
                try {
                    assertTrue(release.await(50, TimeUnit.SECONDS))
                } catch (failure: InterruptedException) {
                    interrupted.set(true)
                    throw failure
                }
                order += "active-end"
                Thread.currentThread()
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val queuedOne = worker.submit<Thread> { order += "queued-one"; Thread.currentThread() }
            val queuedTwo = worker.submit<Thread> { order += "queued-two"; Thread.currentThread() }
            val heldAt = System.nanoTime()
            assertFalse(release.await(16, TimeUnit.SECONDS))
            val heldMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - heldAt)
            assertTrue(heldMillis >= 16_000)
            assertFalse(active.isDone)
            assertFalse(queuedOne.isDone)
            assertFalse(queuedTwo.isDone)
            assertFalse(interrupted.get())
            assertEquals(listOf("active-start"), order.toList())
            release.countDown()
            val first = active.get(5, TimeUnit.SECONDS)
            assertSame(first, queuedOne.get(5, TimeUnit.SECONDS))
            assertSame(first, queuedTwo.get(5, TimeUnit.SECONDS))
            assertEquals(listOf("active-start", "active-end", "queued-one", "queued-two"), order.toList())
            val drainedAt = System.nanoTime()
            first.join(22_000)
            val idleMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - drainedAt)
            aliveAfterIdle = first.isAlive
            assertFalse(worker.isShutdown)
            assertSame(worker, field.get(owner))
            val next = worker.submit<Thread> { order += "restart"; Thread.currentThread() }.get(5, TimeUnit.SECONDS)
            freshRestart = next !== first
            assertFalse(interrupted.get())
            assertEquals("restart", order.last())
            println("approval activeHeldMs=$heldMillis fifo=$order interrupted=${interrupted.get()} " +
                "idleObservedMs=$idleMillis aliveAfterIdle=$aliveAfterIdle freshRestart=$freshRestart")

            // Exercise the unchanged public owner's close(), not a test-side worker shutdown.
            val closingEntered = CountDownLatch(1)
            val closing = worker.submit<Boolean> {
                closingEntered.countDown()
                try { closeRelease.await(10, TimeUnit.SECONDS); false }
                catch (_: InterruptedException) { true }
            }
            assertTrue(closingEntered.await(5, TimeUnit.SECONDS))
            val queuedRan = AtomicBoolean(false)
            worker.execute { queuedRan.set(true) }
            owner.close()
            assertTrue("Public close interrupts active work", closing.get(5, TimeUnit.SECONDS))
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
            assertFalse("Public close discards queued work", queuedRan.get())
            assertThrows(RejectedExecutionException::class.java) { worker.execute {} }
            assertSame(worker, field.get(owner))
            println("approval closeInterrupted=true queuedDiscarded=true terminated=true newWorkRejected=true")
        } finally {
            release.countDown()
            closeRelease.countDown()
            owner.close()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
            controller.destroy()
            isolation.verifyIsolation()
            isolation.close()
        }
        // Parent reaches this same behavioral assertion after FIFO/restart/close observations.
        assertFalse("APPROVAL_IDLE_EXIT: actual owner's idle thread must naturally exit", aliveAfterIdle)
        assertTrue("The retained owner starts a new thread after idle expiry", freshRestart)
    }

    private fun bind(type: Class<*>) {
        val root = Path.of(requireNotNull(System.getProperty("approval.classes"))).toRealPath()
        val entry = type.name.replace('.', '/') + ".class"
        val resource = requireNotNull(type.getResource("/$entry"))
        assertEquals(root.resolve(entry).toUri().toURL(), resource)
        val expected = Files.readAllBytes(root.resolve(entry))
        val actual = resource.openStream().use { it.readBytes() }
        assertArrayEquals(expected, actual)
        println("BOUND ${type.name} $resource sha256=" +
            MessageDigest.getInstance("SHA-256").digest(actual).joinToString("") { "%02x".format(it) })
    }

    companion object {
        @JvmStatic fun main(args: Array<String>) {
            require(args.isEmpty()) { "One exact actual-owner method per fresh JVM" }
            var assumptions = 0
            val core = JUnitCore().apply {
                addListener(object : RunListener() {
                    override fun testAssumptionFailure(failure: Failure) { assumptions++ }
                })
            }
            val result = core.run(Request.method(PhoneIntegrationApprovalWorkerControl::class.java,
                "actualOwnerDrainsExitsRestartsAndCloses"))
            result.failures.forEach { System.err.println(it.trace) }
            println("RESULT run=${result.runCount} failures=${result.failureCount} " +
                "ignored=${result.ignoreCount} assumptions=$assumptions")
            kotlin.system.exitProcess(if (result.wasSuccessful() && result.runCount == 1 &&
                result.ignoreCount == 0 && assumptions == 0) 0 else 1)
        }
    }
}
