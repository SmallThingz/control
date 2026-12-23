package dev.aicore.app.phone

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.content.IntentSender
import android.os.Looper
import android.os.UserManager
import dev.aicore.app.phone.mcp.AndroidMcpApprovalClient
import dev.aicore.app.phone.mcp.AndroidMcpEnableRequest
import dev.aicore.app.phone.mcp.AndroidMcpException
import dev.aicore.app.phone.mcp.AndroidMcpIntegration
import dev.aicore.app.phone.mcp.AndroidMcpSelection
import java.nio.file.Path
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Two additions to PhoneProviderConsentFlowTest, retaining its real owner/Activity fixture.
 * Only the claimed-offer callback and AndroidMcpApprovalClient boundary are substituted.
 * No target Activity, provider/Binder/root operation, private Attempt access or installed-app claim.
 * Lifecycle and window focus are delivered by the framework ActivityController. The worker
 * field is read only for the existing FIFO barrier/termination proof, never changed.
 * Each method requires a fresh JVM and the current raw-producer RuntimeGate binding.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = Application::class,
    shadows = [ActualPhoneActivityIsolation.NoPrivateBootstrap::class,
        ActualPhoneActivityIsolation.NoHostRootDiscovery::class,
        ActualPhoneActivityIsolation.NoServiceLaunch::class,
        ActualPhoneActivityIsolation.NativeBridgeFence::class])
@LooperMode(LooperMode.Mode.PAUSED)
class PhoneProviderConsentLifecycleHostTest {
    @Before fun bindActualOwnerAndIsolatedData() {
        RuntimeGate.verify()
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val sandbox = Path.of(requireNotNull(System.getProperty("control.actualActivity.sandboxRoot"))).toRealPath()
        assertTrue(app.dataDir.toPath().toRealPath().startsWith(sandbox))
        assertTrue(app.getSharedPreferences("android_mcp_integrations", 0).all.isEmpty())
    }

    class Host : Activity() {
        val launches = mutableListOf<Pair<IntentSender, Int>>()
        override fun startIntentSenderForResult(intent: IntentSender, requestCode: Int, fillInIntent: Intent?,
            flagsMask: Int, flagsValues: Int, extraFlags: Int) {
            launches += intent to requestCode
        }
    }

    @Test fun consentOkWhilePausedAndUnfocusedCommitsOnceOnlyAfterFocusRefresh() = Fixture().use { f ->
        f.refresh()
        f.drain()
        val request = f.client.requests.single()
        val code = f.host.launches.single().second
        assertEquals(request.consent!!.intentSender, f.host.launches.single().first)
        assertEquals(1, f.claims)
        assertEquals(1, f.holds)

        f.controller.windowFocusChanged(false)
        f.visible = false
        f.owner.pause()
        f.controller.pause()
        f.resumed = false
        assertFalse(f.host.hasWindowFocus())
        shadowOf(Looper.getMainLooper()).idleFor(24, TimeUnit.HOURS)
        assertTrue("Target consent pause must retain the pending attempt", f.receipts.isEmpty())
        f.client.granted = true
        assertTrue(f.owner.onActivityResult(code, Activity.RESULT_OK))
        f.drain()
        f.refresh()
        f.drain()
        assertEquals("No verification while paused/unfocused", 0, f.client.commits)
        assertEquals(0, f.client.saves)
        assertTrue(f.receipts.isEmpty())
        assertTrue(f.client.retired.isEmpty())

        f.controller.resume().visible().windowFocusChanged(false)
        f.resumed = true
        f.visible = true
        assertFalse(f.host.hasWindowFocus())
        f.refresh()
        f.drain()
        assertEquals("Resume alone does not replace window focus", 0, f.client.commits)
        assertTrue(f.receipts.isEmpty())
        f.controller.windowFocusChanged(true)
        assertTrue(f.host.hasWindowFocus())
        f.drain()
        assertEquals("Focus alone cannot invent the missing refresh delivery", 0, f.client.commits)
        assertTrue(f.receipts.isEmpty())
        f.refresh()
        f.drain()
        assertEquals(listOf(f.original to null), f.receipts)
        assertEquals(listOf(request), f.client.committed)
        assertEquals(listOf(request), f.client.retired)
        assertEquals(1, f.client.saves)
        assertTrue(f.owner.onActivityResult(code, Activity.RESULT_OK))
        f.refresh()
        f.drain()
        assertEquals("Late duplicate result cannot commit twice", 1, f.client.commits)
        assertEquals(1, f.client.saves)
        assertEquals(1, f.receipts.size)
        assertEquals(1, f.client.retired.size)
        assertEquals(1, f.host.launches.size)
        assertEquals(1, f.claims)
        assertEquals(1, f.holds)
    }

    @Test fun cancelAThenLateResultCannotCommitOrRetireReplacementB() = Fixture().use { f ->
        f.refresh()
        f.drain()
        val requestA = f.client.requests.single()
        val codeA = f.host.launches.single().second
        f.owner.cancel()
        assertEquals(listOf(f.original to "provider_forbidden"), f.receipts)
        assertEquals(listOf(requestA), f.client.retired)

        val offerB = f.newOffer("1123456789abcdef0123456789abcdef")
        f.offer = offerB
        f.refresh()
        f.drain()
        val requestB = f.client.requests[1]
        val codeB = f.host.launches[1].second
        assertNotEquals("Distinct real owner request codes", codeA, codeB)
        assertNotEquals(requestA.selection.revision, requestB.selection.revision)
        assertTrue(f.client.isCurrentEnable(requestB))
        f.client.granted = true
        assertTrue(f.owner.onActivityResult(codeA, Activity.RESULT_OK))
        f.refresh()
        f.drain()
        assertEquals("Late A must not verify or commit B", 0, f.client.commits)
        assertEquals(0, f.client.saves)
        assertEquals(listOf(f.original to "provider_forbidden"), f.receipts)
        assertEquals("Retiring A must not retire B", listOf(requestA), f.client.retired)
        assertTrue(f.client.isCurrentEnable(requestB))

        assertTrue(f.owner.onActivityResult(codeB, Activity.RESULT_OK))
        f.drain()
        assertEquals(listOf(f.original to "provider_forbidden", offerB to null), f.receipts)
        assertEquals(listOf(requestB), f.client.committed)
        assertEquals(listOf(requestA, requestB), f.client.retired)
        assertEquals(1, f.client.saves)
        assertTrue(f.owner.onActivityResult(codeA, Activity.RESULT_CANCELED))
        assertTrue(f.owner.onActivityResult(codeB, Activity.RESULT_OK))
        f.refresh()
        f.drain()
        assertEquals(1, f.client.commits)
        assertEquals(1, f.client.saves)
        assertEquals(2, f.receipts.size)
        assertEquals(2, f.client.retired.size)
        assertEquals(2, f.host.launches.size)
        assertEquals(2, f.claims)
        assertEquals(2, f.holds)
    }

    private class Fixture : AutoCloseable {
        val controller = Robolectric.buildActivity(Host::class.java).setup()
        val host = controller.get()
        val client = Provider(host)
        var visible = true
        var allowed = true
        val owner = PhoneIntegrationApproval(host, client) { visible }
        val original = newOffer("0123456789abcdef0123456789abcdef")
        fun newOffer(id: String) = PhoneIntegrationOffer(
            PhoneAction(id, "android", "mcp_provider",
                providerRequest = PhoneMcpProviderRequest.RequestEnable(client.integration.id)),
            client.integration, 1L,
        )
        var offer: PhoneIntegrationOffer? = original
        val receipts = mutableListOf<Pair<PhoneIntegrationOffer, String?>>()
        var resumed = true
        var claims = 0
        var holds = 0
        private val main = shadowOf(Looper.getMainLooper())
        private val worker = PhoneIntegrationApproval::class.java.getDeclaredField("worker").let {
            it.isAccessible = true
            it.get(owner) as ExecutorService
        }

        init {
            shadowOf(requireNotNull(host.getSystemService(UserManager::class.java))).setUserUnlocked(true)
            controller.windowFocusChanged(true)
            assertTrue(host.phoneActionUnlocked())
        }

        fun refresh() {
            val offered = offer
            owner.refresh(offered) { selected, prepare ->
                assertSame(offered, selected)
                claims++
                offer = null
                prepare({ allowed }, { holds++ }) { receipts += selected to it }
            }
        }

        fun awaitPreparation() { worker.submit {}.get(5, TimeUnit.SECONDS) }

        fun drain() {
            // Preparation posts to main, which may enqueue grant verification on the same worker.
            repeat(2) {
                worker.submit {}.get(5, TimeUnit.SECONDS)
                main.idle()
            }
        }

        override fun close() {
            owner.close()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
            main.idle()
            if (resumed) controller.pause()
            controller.stop().destroy()
            ActualPhoneActivityIsolation().verifyIsolation()
            assertTrue(org.robolectric.RuntimeEnvironment.getApplication()
                .getSharedPreferences("android_mcp_integrations", 0).all.isEmpty())
            println("OWNED_APPROVAL_WORKER_TERMINATED=true")
        }
    }

    private class Provider(host: Activity) : AndroidMcpApprovalClient {
        val integration = AndroidMcpIntegration("example.provider/.Service", "Provider", "installation")
        val consent: PendingIntent = PendingIntent.getActivity(host, 1, Intent(host, Host::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
        var existing = false
        var granted = false
        var sameInstallation = true
        private var current: AndroidMcpEnableRequest? = null
        val requests = mutableListOf<AndroidMcpEnableRequest>()
        val committed = mutableListOf<AndroidMcpEnableRequest>()
        val retired = mutableListOf<AndroidMcpEnableRequest>()
        var verifications = 0
        var preparations = 0
        var commits = 0
        var saves = 0
        override fun verifyExistingEnable(integration: AndroidMcpIntegration, admitted: () -> Boolean): Boolean {
            check(integration === this.integration && admitted())
            verifications++
            return existing
        }
        override fun prepareEnable(integration: AndroidMcpIntegration, admitted: () -> Boolean): AndroidMcpEnableRequest {
            check(integration === this.integration && admitted())
            preparations++
            return AndroidMcpEnableRequest(AndroidMcpSelection(integration.id, integration.identity, preparations.toLong()), consent)
                .also { requests += it; current = it }
        }
        override fun disableApprovedRoute(providerId: String, identity: String, routeRef: String,
            admitted: () -> Boolean, finished: (Result<Unit>) -> Unit) = error("Unexpected disable request")

        override fun isCurrentEnable(request: AndroidMcpEnableRequest): Boolean = current === request
        override fun commitApprovedEnable(request: AndroidMcpEnableRequest, admitted: () -> Boolean, claimWrite: () -> Boolean) {
            commits++
            if (!admitted()) throw AndroidMcpException("provider_forbidden")
            if (!isCurrentEnable(request)) throw AndroidMcpException("provider_disabled")
            if (!sameInstallation) throw AndroidMcpException("provider_changed")
            if (!granted) throw AndroidMcpException("provider_denied")
            if (!claimWrite()) throw AndroidMcpException("provider_forbidden")
            committed += request
            saves++
        }
        override fun retireEnable(request: AndroidMcpEnableRequest) {
            retired += request
            if (current === request) current = null
        }
    }
}
