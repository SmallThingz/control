package dev.aicore.app.phone

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.UserManager
import dev.aicore.app.phone.mcp.AndroidMcpApprovalClient
import dev.aicore.app.phone.mcp.AndroidMcpEnableRequest
import dev.aicore.app.phone.mcp.AndroidMcpException
import dev.aicore.app.phone.mcp.AndroidMcpIntegration
import dev.aicore.app.phone.mcp.AndroidMcpSelection
import dev.aicore.app.phone.mcp.AndroidMcpState
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Standalone retained-host controls outside app test source sets. The idle test uses the
 * production worker. The approval cases enter through the claimed-offer continuation and
 * substitute only the provider boundary.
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
        val field = workerField()
        assertTrue(Modifier.isFinal(field.modifiers))
        assertFalse(Modifier.isStatic(field.modifiers))
        assertTrue(ExecutorService::class.java.isAssignableFrom(field.type))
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

    @Test fun acceptedOfferWithdrawalAfterAdmissionCheckWinsBeforeWriteClaim() {
        for (withdraw in withdrawals) ApprovalFixture().use { f ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val leftHold = AtomicBoolean(false)
            f.client.beforeWriteClaim = {
                entered.countDown()
                try { check(release.await(5, TimeUnit.SECONDS)) }
                finally { leftHold.set(true) }
            }
            try {
                f.accept()
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                withdraw(f.owner)
                assertEquals(listOf("provider_forbidden"), f.receipts)
                assertFalse("Withdrawal returned while the selection lock was still held", leftHold.get())
            } finally {
                release.countDown()
            }
            f.deliver()
            f.client.awaitRetirement()
            assertEquals(0, f.client.saveCount)
            assertFalse(f.client.enabled())
            assertEquals(listOf("provider_forbidden"), f.receipts)
        }
    }

    @Test fun acceptedOfferCloseRetiresSelectionFromUndeliveredPreparation() = ApprovalFixture().use { f ->
        f.accept(deliverPreparation = false)
        assertTrue(f.client.selectionCurrent())
        assertTrue(f.receipts.isEmpty())
        f.owner.close()
        assertEquals(listOf("provider_forbidden"), f.receipts)
        assertTrue(f.client.selectionCurrent())
        assertTrue(f.worker.awaitTermination(5, TimeUnit.SECONDS))
        f.main.idle()
        f.client.awaitRetirement()
        assertFalse(f.client.selectionCurrent())
        assertEquals(0, f.client.saveCount)
        assertEquals(listOf("provider_forbidden"), f.receipts)
    }

    @Test fun acceptedOfferCommittedBeforeMainDeliverySurvivesWithdrawal() {
        for (withdraw in withdrawals) ApprovalFixture().use { f ->
            val saving = CountDownLatch(1)
            val release = CountDownLatch(1)
            f.client.save = {
                saving.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                true
            }
            try {
                f.accept()
                assertTrue(saving.await(5, TimeUnit.SECONDS))
            } finally {
                release.countDown()
            }
            f.awaitWorker()
            assertTrue(f.client.enabled())
            assertTrue(f.receipts.isEmpty())
            withdraw(f.owner)
            assertTrue(f.receipts.isEmpty())
            f.deliver()
            assertEquals(1, f.client.saveCount)
            assertTrue(f.client.enabled())
            assertEquals(listOf<String?>(null), f.receipts)
        }
    }

    @Test fun acceptedOfferCloseSettlesOnlyTheClaimedWrite() {
        for (saveSucceeds in listOf(true, false)) ApprovalFixture().use { f ->
            val saving = CountDownLatch(1)
            val release = CountDownLatch(1)
            f.client.save = {
                saving.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                saveSucceeds
            }
            try {
                f.accept()
                assertTrue(saving.await(5, TimeUnit.SECONDS))
                val unrelatedRan = AtomicBoolean(false)
                val unrelated = f.worker.submit { unrelatedRan.set(true) }
                f.owner.close()
                assertTrue(unrelated.isCancelled)
                assertFalse(unrelatedRan.get())
                assertThrows(RejectedExecutionException::class.java) { f.worker.execute {} }
                assertTrue(f.receipts.isEmpty())
            } finally {
                release.countDown()
            }
            assertTrue(f.worker.awaitTermination(5, TimeUnit.SECONDS))
            f.main.idle()
            assertEquals(1, f.client.saveCount)
            assertEquals(saveSucceeds, f.client.enabled())
            assertEquals(listOf(if (saveSucceeds) null else "provider_forbidden"), f.receipts)
            f.owner.prepare(f.offer, { true }, { error("Closed owner") }) {
                assertEquals("provider_forbidden", it)
            }
            assertEquals(1, f.client.saveCount)
        }
    }

    @Test fun acceptedOfferCloseAfterWriteInterruptsUnrelatedRunningWork() = ApprovalFixture().use { f ->
        val releaseSave = CountDownLatch(1)
        val unrelatedStarted = CountDownLatch(1)
        val releaseUnrelated = CountDownLatch(1)
        f.client.save = {
            check(releaseSave.await(5, TimeUnit.SECONDS))
            true
        }
        try {
            f.accept()
            releaseSave.countDown()
            val unrelated = f.worker.submit<Boolean> {
                unrelatedStarted.countDown()
                try { releaseUnrelated.await(10, TimeUnit.SECONDS); false }
                catch (_: InterruptedException) { true }
            }
            assertTrue(unrelatedStarted.await(5, TimeUnit.SECONDS))
            assertTrue(f.client.enabled())
            assertTrue(f.receipts.isEmpty())
            f.owner.close()
            assertTrue(unrelated.get(5, TimeUnit.SECONDS))
            assertTrue(f.worker.awaitTermination(5, TimeUnit.SECONDS))
            f.main.idle()
            assertEquals(1, f.client.saveCount)
            assertTrue(f.client.enabled())
            assertEquals(listOf<String?>(null), f.receipts)
        } finally {
            releaseSave.countDown()
            releaseUnrelated.countDown()
        }
    }

    private val withdrawals = listOf(PhoneIntegrationApproval::pause, PhoneIntegrationApproval::cancel)

    private class ApprovalFixture : AutoCloseable {
        val main = shadowOf(Looper.getMainLooper())
        private val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val client = MemoryApprovalClient()
        val offer = PhoneIntegrationOffer(
            PhoneAction("0123456789abcdef0123456789abcdef", "android", "mcp_provider",
                providerRequest = PhoneMcpProviderRequest.RequestEnable(client.provider.id)),
            client.provider, Long.MAX_VALUE,
        )
        val receipts = mutableListOf<String?>()
        val owner = PhoneIntegrationApproval(controller.get(), client) { true }
        val worker = workerField().get(owner) as ExecutorService

        init {
            val activity = controller.get()
            shadowOf(requireNotNull(activity.getSystemService(UserManager::class.java))).setUserUnlocked(true)
            controller.windowFocusChanged(true)
            assertTrue(activity.hasWindowFocus())
            assertTrue(activity.phoneActionUnlocked())
        }

        fun accept(deliverPreparation: Boolean = true) {
            owner.prepare(offer, { true }, { error("No target-app activity in this fixture") }) {
                receipts += it
            }
            awaitWorker()
            if (deliverPreparation) main.idle()
        }

        fun awaitWorker() { worker.submit {}.get(5, TimeUnit.SECONDS) }

        fun deliver() {
            awaitWorker()
            main.idle()
        }

        override fun close() {
            owner.close()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
            main.idle()
            controller.pause().stop().destroy()
        }
    }

    private class MemoryApprovalClient : AndroidMcpApprovalClient {
        val provider = AndroidMcpIntegration("example.provider/.Service", "Provider", "installation")
        var beforeWriteClaim: () -> Unit = {}
        var save: () -> Boolean = { true }
        var saveCount = 0
            private set
        private lateinit var selection: AndroidMcpSelection
        private lateinit var retirement: Future<*>
        private var identity: String? = null
        private val state = AndroidMcpState(
            load = { identity },
            save = { _, value ->
                saveCount++
                save().also { if (it) identity = value }
            },
            newReference = { "test-reference" },
        )

        fun enabled() = state.isEnabled(provider.id, provider.identity)
        fun selectionCurrent() = state.isCurrent(selection)
        fun awaitRetirement() { retirement.get(5, TimeUnit.SECONDS) }

        override fun disableApprovedRoute(providerId: String, identity: String, routeRef: String,
            admitted: () -> Boolean, finished: (Result<Unit>) -> Unit) = error("Unexpected disable request")

        override fun isCurrentEnable(request: AndroidMcpEnableRequest): Boolean = state.isCurrent(request.selection)

        override fun verifyExistingEnable(integration: AndroidMcpIntegration, admitted: () -> Boolean): Boolean {
            check(integration == provider && admitted())
            return false
        }

        override fun prepareEnable(integration: AndroidMcpIntegration, admitted: () -> Boolean): AndroidMcpEnableRequest {
            check(integration == provider && admitted())
            selection = state.beginEnable(integration.id, integration.identity)
            return AndroidMcpEnableRequest(selection, null)
        }

        override fun commitApprovedEnable(request: AndroidMcpEnableRequest, admitted: () -> Boolean,
            claimWrite: () -> Boolean) {
            check(admitted())
            if (!state.completeEnable(request.selection) {
                if (!admitted()) false else {
                    beforeWriteClaim()
                    claimWrite()
                }
            }) {
                throw AndroidMcpException("provider_unavailable")
            }
        }

        override fun retireEnable(request: AndroidMcpEnableRequest) {
            retirement = state.retireEnable(request.selection)
        }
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
        private fun workerField() =
            PhoneIntegrationApproval::class.java.getDeclaredField("worker").apply { isAccessible = true }

        @JvmStatic fun main(args: Array<String>) {
            require(args.size <= 1) { "One exact actual-owner method per fresh JVM" }
            val method = args.singleOrNull() ?: "actualOwnerDrainsExitsRestartsAndCloses"
            var assumptions = 0
            val core = JUnitCore().apply {
                addListener(object : RunListener() {
                    override fun testAssumptionFailure(failure: Failure) { assumptions++ }
                })
            }
            val result = core.run(Request.method(PhoneIntegrationApprovalWorkerControl::class.java, method))
            result.failures.forEach { System.err.println(it.trace) }
            println("RESULT run=${result.runCount} failures=${result.failureCount} " +
                "ignored=${result.ignoreCount} assumptions=$assumptions")
            kotlin.system.exitProcess(if (result.wasSuccessful() && result.runCount == 1 &&
                result.ignoreCount == 0 && assumptions == 0) 0 else 1)
        }
    }
}
