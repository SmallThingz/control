package dev.aicore.app.phone

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.UserManager
import android.provider.Settings
import java.io.IOException
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

/** Only the native listener and HTTP response are substituted. Service, storage, session and timers are real. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, shadows = [
    StableOpeningOwnerHostTest.Listener::class, StableOpeningOwnerHostTest.Hub::class,
])
@LooperMode(LooperMode.Mode.PAUSED)
class StableOpeningOwnerHostTest {
    private lateinit var app: Application
    private lateinit var grant: BackgroundRunGrant
    private var lifecycle: ServiceController<BridgeAvailabilityService>? = null
    private val main get() = shadowOf(Looper.getMainLooper())
    private val sessionWorker get() = ReflectionHelpers.getStaticField<ThreadPoolExecutor>(PhoneSession::class.java, "worker")

    @Before fun saveStableRun() {
        app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
        shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(false)
        val installed = shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName)
        installed.lastUpdateTime = 10_000
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 8)
        org.robolectric.shadows.ShadowProcess.setPid(10001)
        assertTrue(deviceStorage(app).getSharedPreferences("control.tunnel", Context.MODE_PRIVATE).edit()
            .putString("provider", TunnelProvider.CHATGPT.name).commit())
        val controller = RememberedControllerStore(app).save("Test controller", RememberedControllerKind.ON_DEVICE_MCP,
            null, "b".repeat(64)) as RememberedControllerRead.Ready
        val store = BackgroundRunStore(app)
        grant = requireNotNull(store.newGrant(UUID.randomUUID(), controller.value.id, setOf("android"), null))
        assertTrue(store.save(grant))
        installed.lastUpdateTime++
        Hub.requests.clear()
        Hub.acknowledge = false
        Listener.running = false
        Listener.beforeStop = null
    }

    private fun drain(worker: ThreadPoolExecutor) = worker.submit {}.get(10, TimeUnit.SECONDS)

    private fun startService(command: Intent?): PhoneSession {
        Hub.responseGate = CountDownLatch(1)
        val controller = Robolectric.buildService(BridgeAvailabilityService::class.java).create()
        lifecycle = controller
        val service = controller.get()
        assertEquals(Service.START_STICKY, service.onStartCommand(command, 0, 1))
        val worker = ReflectionHelpers.getField<ThreadPoolExecutor>(service, "worker")
        drain(worker) // Credential read.
        main.idle()
        drain(worker) // Standby listener ready.
        // Hold the response until the service's main-thread restore finishes. The test decides
        // when to dispatch the subsequent ACK/failure on main, including on a very fast host.
        try { main.idle() } finally { Hub.responseGate.countDown() }
        val owner = requireNotNull(BridgeAvailabilityService.currentSession()) { "No restored opening owner" }
        assertSame(owner, PhoneSession.current)
        assertNotEquals(grant.id, owner.stopId)
        drain(sessionWorker) // Initial HTTP response is waiting for main-thread delivery.
        assertTrue(Listener.running)
        return owner
    }

    private fun destroyService() {
        lifecycle?.let {
            val worker = ReflectionHelpers.getField<ThreadPoolExecutor>(it.get(), "worker")
            it.destroy()
            assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS))
        }
        lifecycle = null
        drain(sessionWorker)
        main.idle()
    }

    @After fun finish() {
        Hub.responseGate.countDown()
        Listener.beforeStop = null
        destroyService()
    }

    @Test fun stopWhileLostAckWaitsRemovesOwnerAndPreventsRepost() {
        val owner = startService(Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        main.idle()
        assertSame(owner, BridgeAvailabilityService.currentSession())
        assertEquals(listOf("session"), Hub.requests.toList())
        assertTrue(BridgeAvailabilityService.stopMatchingGrant(app, grant.id))
        main.idleFor(Duration.ofSeconds(47))
        drain(sessionWorker)
        main.idle()
        assertFalse(owner.active)
        assertNull(PhoneSession.current)
        assertNull(BridgeAvailabilityService.currentSession())
        assertFalse(BackgroundRunStore(app).hasUnrevokedGrant())
        assertEquals(listOf("session"), Hub.requests.toList())
    }

    @Test fun replacedServiceDoesNotRepostWithOldOwnerWhileSuccessorWaits() {
        val old = startService(Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        main.idle()
        main.idleFor(Duration.ofSeconds(2))
        destroyService()
        assertFalse(old.active)
        assertTrue(BackgroundRunStore(app).contains(grant.id))
        val next = startService(null)
        main.idle()
        assertNotSame(old, next)
        assertEquals(listOf("session", "session"), Hub.requests.toList())
        main.idleFor(Duration.ofSeconds(45)) // Old retry would have fired; successor's retry is still pending.
        drain(sessionWorker)
        main.idle()
        assertEquals(listOf("session", "session"), Hub.requests.toList())
        assertSame(next, BridgeAvailabilityService.currentSession())
    }

    @Test fun revisionWithdrawnWhileAckIsMissingRetiresListenerBeforeReleasingServiceSlot() {
        val owner = startService(Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        main.idle()
        val service = requireNotNull(lifecycle).get()
        val ownerAtRetirement = AtomicReference<PhoneSession?>()
        Listener.beforeStop = {
            ownerAtRetirement.set(ReflectionHelpers.getField<PhoneSession?>(service, "ownedSession"))
        }
        PhoneActivity.controllerStoreRevision++
        main.idleFor(Duration.ofSeconds(45))
        assertSame(owner, BridgeAvailabilityService.currentSession())
        main.idleFor(Duration.ofSeconds(1))
        drain(sessionWorker) // Retry rechecks the captured owner before posting to the Hub.
        main.idle()
        drain(sessionWorker)
        main.idle()
        assertSame("Service released the opening slot before retiring its listener", owner, ownerAtRetirement.get())
        assertEquals(listOf("session"), Hub.requests.toList())
        assertFalse(owner.active)
        assertNull(PhoneSession.current)
        assertNull(ReflectionHelpers.getField<PhoneSession?>(service, "ownedSession"))
        assertTrue(BackgroundRunStore(app).contains(grant.id))
    }

    @Test fun credentialRevisionAfterSuccessfulAckDisconnectsAndReleasesOnlyTheOpeningOwner() {
        Hub.acknowledge = true
        val owner = startService(Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertEquals(listOf("session"), Hub.requests.toList())
        assertFalse(owner.isConnectedForBackground())
        val revision = PhoneActivity.controllerStoreRevision
        val admission = requireNotNull(BridgeAvailabilityService.openingOwner(owner, revision, requireReady = true))
        assertTrue(admission())
        PhoneActivity.controllerStoreRevision++
        assertFalse(admission())
        main.idle()
        drain(sessionWorker)
        main.idle()
        assertFalse(owner.isConnectedForBackground())
        assertNull(PhoneSession.current)
        val service = requireNotNull(lifecycle).get()
        assertNull("Withdrawn opening still occupies the service slot",
            ReflectionHelpers.getField<PhoneSession?>(service, "ownedSession"))
        assertTrue(BridgeAvailabilityService.isRunning(app, grant.controller.toString()))
        assertTrue(BackgroundRunStore(app).contains(grant.id))
        assertEquals(listOf("session", "disconnect:$ACK_ID"), Hub.requests.toList())
    }

    @Implements(PhoneBridgeNative::class, isInAndroidSdk = false)
    internal class Listener {
        companion object {
            @Volatile var running = false
            @Volatile var beforeStop: (() -> Unit)? = null
            @JvmStatic @Implementation fun __staticInitializer__() {}
            @JvmStatic @Implementation fun startWithAuth(bearer: String, token: String, files: String, topics: Class<*>,
                mcpPort: Int, pairPort: Int, auth: String): Boolean { running = true; return true }
            @JvmStatic @Implementation fun isRunning() = running
            @JvmStatic @Implementation fun stop() {
                beforeStop?.invoke()
                running = false
            }
        }
    }

    @Implements(PhoneTransport::class, isInAndroidSdk = false)
    internal class Hub {
        @Implementation protected fun post(path: String, session: String?, id: String?, outcome: String?, content: JSONObject?,
            contentKey: String, targets: Set<String>?, appControl: Boolean, processModes: Set<String>, processGeneration: Long?,
            appControlSuspended: Boolean, appControlEpoch: Long?, processObservations: JSONArray?, commandAdmission: String?,
            cdpBackend: PhoneBrowserSelection?, userRequestsSupported: Boolean?, processStartFailure: ProcessStartFailure?,
            processIoFailure: ProcessIoFailure?, scriptHistoryLimit: Int?): JSONObject {
            check(Listener.running)
            requests.add(if (path == "disconnect") "$path:$session" else path)
            if (path == "session") {
                check(responseGate.await(10, TimeUnit.SECONDS))
                if (!acknowledge) throw IOException("Lost fixture opening response")
                return JSONObject().put("session", ACK_ID)
            }
            check(path == "disconnect")
            return JSONObject().put("ok", true)
        }

        companion object {
            val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
            @Volatile var acknowledge = false
            @Volatile var responseGate = CountDownLatch(0)
        }
    }

    private companion object { const val ACK_ID = "11223344556677889900aabbccddeeff" }
}
