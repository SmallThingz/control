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
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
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

/** SDK36 host tests: actual controller, with only the session claim and provider boundary substituted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class PhoneProviderConsentFlowTest {
    @Before fun bindActualControllerAndTestClasses() {
        val configured = requireNotNull(System.getProperty("control.providerConsent.classes")) {
            "control.providerConsent.classes must identify the qualified class directory"
        }
        require(configured.isNotBlank()) { "control.providerConsent.classes must not be blank" }
        val root = Path.of(configured).toRealPath()
        assertTrue("Qualified classes must be a directory", Files.isDirectory(root))
        for (type in listOf(PhoneIntegrationApproval::class.java, PhoneIntegrationOffer::class.java,
            PhoneIntegrationPreparation::class.java, javaClass)) {
            val entry = type.name.replace('.', '/') + ".class"
            val resource = requireNotNull(type.getResource("/$entry")) { "Missing loaded resource: $entry" }
            val expected = root.resolve(entry)
            assertEquals("Loaded class origin: ${type.name}", expected.toUri().toURL(), resource)
            val actual = resource.openStream().use { it.readBytes() }
            assertArrayEquals("Loaded class bytes: ${type.name}", Files.readAllBytes(expected), actual)
            val sha256 = MessageDigest.getInstance("SHA-256").digest(actual)
                .joinToString("") { "%02x".format(it) }
            println("BOUND ${type.name} $resource sha256=$sha256")
        }
    }

    class Host : Activity() {
        val launches = mutableListOf<Pair<IntentSender, Int>>()
        override fun startIntentSenderForResult(intent: IntentSender, requestCode: Int, fillInIntent: Intent?,
            flagsMask: Int, flagsValues: Int, extraFlags: Int) {
            launches += intent to requestCode
        }
    }

    @Test fun foregroundFocusedOfferStartsWithoutControlPromptAndExistingGrantCompletesOnce() = Fixture().use { f ->
        f.client.existing = true
        f.visible = false
        f.refresh()
        assertEquals(0, f.claims)
        f.visible = true
        f.controller.windowFocusChanged(false)
        f.refresh()
        assertEquals(0, f.claims)
        f.controller.windowFocusChanged(true)
        f.refresh()
        f.drain()
        f.refresh()
        f.drain()
        assertEquals(1, f.claims)
        assertEquals(1, f.client.verifications)
        assertEquals(0, f.client.preparations)
        assertEquals(0, f.client.commits)
        assertTrue(f.host.launches.isEmpty())
        assertEquals(listOf<String?>(null), f.receipts)
        assertFalse(f.owner.canRespondAsAgent(f.original))
        assertFalse(f.owner.respondAsAgent(f.original, true))
    }

    @Test fun providerPendingIntentIsSoleConsentAndResultOkStillRequiresCurrentGrant() {
        for (grant in listOf(false, true)) Fixture().use { f ->
            f.refresh()
            f.drain()
            assertEquals(1, f.claims)
            assertEquals(1, f.client.preparations)
            assertEquals(1, f.host.launches.size)
            assertEquals(f.client.consent.intentSender, f.host.launches.single().first)
            assertEquals(1, f.holds)
            assertEquals(0, f.client.commits)
            assertEquals(0, f.client.saves)
            assertTrue(f.receipts.isEmpty())
            f.client.granted = grant
            assertTrue(f.owner.onActivityResult(f.host.launches.single().second, Activity.RESULT_OK))
            f.drain()
            assertEquals(1, f.client.commits)
            assertEquals(if (grant) 1 else 0, f.client.saves)
            assertEquals(listOf(if (grant) null else "provider_denied"), f.receipts)
            assertEquals(1, f.client.retirements)
            f.owner.onActivityResult(f.host.launches.single().second, Activity.RESULT_OK)
            f.drain()
            assertEquals(1, f.client.commits)
            assertEquals(1, f.receipts.size)
        }
    }

    @Test fun cancelledProviderConsentRejectsLateSuccessWithoutOptIn() = Fixture().use { f ->
        f.refresh()
        f.drain()
        val code = f.host.launches.single().second
        assertTrue(f.owner.onActivityResult(code, Activity.RESULT_CANCELED))
        f.client.granted = true
        assertTrue(f.owner.onActivityResult(code, Activity.RESULT_OK))
        f.drain()
        assertEquals(listOf("provider_denied"), f.receipts)
        assertEquals(0, f.client.commits)
        assertEquals(0, f.client.saves)
        assertEquals(1, f.client.retirements)
    }

    @Test fun providerActivityPauseRetainsAttemptButWithdrawalOrReplacementCannotCommit() {
        for (withdraw in listOf(false, true)) Fixture().use { f ->
            f.refresh()
            f.drain()
            f.owner.pause()
            assertTrue(f.receipts.isEmpty())
            f.client.granted = true
            if (withdraw) f.allowed = false else f.client.sameInstallation = false
            f.owner.onActivityResult(f.host.launches.single().second, Activity.RESULT_OK)
            f.drain()
            assertEquals(0, f.client.saves)
            assertEquals(listOf(if (withdraw) "provider_forbidden" else "provider_changed"), f.receipts)
            assertEquals(1, f.client.retirements)
        }
    }

    @Test fun offAfterPreparationBeforeMainDeliveryRetiresWithoutLaunchingConsent() = Fixture().use { f ->
        f.refresh()
        f.awaitPreparation()
        assertEquals(1, f.claims)
        assertEquals(1, f.client.preparations)
        assertTrue(f.allowed)
        assertTrue(f.host.launches.isEmpty())
        assertTrue(f.receipts.isEmpty())
        // Preparation finished while current; OFF retires it before the queued UI callback.
        f.client.currentSelection = false
        f.drain()
        f.refresh()
        f.drain()
        assertEquals(0, f.host.launches.size)
        assertEquals(0, f.holds)
        assertEquals(0, f.client.commits)
        assertEquals(0, f.client.saves)
        assertEquals(1, f.client.retirements)
        assertEquals(listOf("provider_disabled"), f.receipts)
    }

    private class Fixture : AutoCloseable {
        val controller = Robolectric.buildActivity(Host::class.java).setup()
        val host = controller.get()
        val client = Provider(host)
        var visible = true
        var allowed = true
        val owner = PhoneIntegrationApproval(host, client) { visible }
        val original = PhoneIntegrationOffer(
            PhoneAction("0123456789abcdef0123456789abcdef", "android", "mcp_provider",
                providerRequest = PhoneMcpProviderRequest.RequestEnable(client.integration.id)),
            client.integration, Long.MAX_VALUE, 1L,
        )
        var offer: PhoneIntegrationOffer? = original
        val receipts = mutableListOf<String?>()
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

        fun refresh() = owner.refresh(offer) { selected, prepare ->
            assertSame(original, selected)
            claims++
            offer = null
            prepare({ allowed }, { holds++ }) { receipts += it }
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
            controller.pause().stop().destroy()
        }
    }

    private class Provider(host: Activity) : AndroidMcpApprovalClient {
        val integration = AndroidMcpIntegration("example.provider/.Service", "Provider", "installation")
        val consent: PendingIntent = PendingIntent.getActivity(host, 1, Intent(host, Host::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
        var existing = false
        var granted = false
        var sameInstallation = true
        var currentSelection = true
        var verifications = 0
        var preparations = 0
        var commits = 0
        var saves = 0
        var retirements = 0
        override fun verifyExistingEnable(integration: AndroidMcpIntegration, admitted: () -> Boolean): Boolean {
            check(integration === this.integration && admitted())
            verifications++
            return existing
        }
        override fun prepareEnable(integration: AndroidMcpIntegration, admitted: () -> Boolean): AndroidMcpEnableRequest {
            check(integration === this.integration && admitted())
            preparations++
            return AndroidMcpEnableRequest(AndroidMcpSelection(integration.id, integration.identity, 1L), consent)
        }
        override fun isCurrentEnable(request: AndroidMcpEnableRequest): Boolean = currentSelection
        override fun commitApprovedEnable(request: AndroidMcpEnableRequest, admitted: () -> Boolean, claimWrite: () -> Boolean) {
            commits++
            if (!admitted()) throw AndroidMcpException("provider_forbidden")
            if (!sameInstallation) throw AndroidMcpException("provider_changed")
            if (!granted) throw AndroidMcpException("provider_denied")
            if (!claimWrite()) throw AndroidMcpException("provider_forbidden")
            saves++
        }
        override fun retireEnable(request: AndroidMcpEnableRequest) { retirements++ }
    }
}
