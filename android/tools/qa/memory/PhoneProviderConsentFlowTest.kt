package dev.aicore.app.phone

import android.app.Activity
import android.app.ActivityOptions
import android.app.Dialog
import android.app.KeyguardManager
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.content.IntentSender
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.UserManager
import android.view.MotionEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import dev.aicore.app.R
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import smallthingz.ui.components.NativeMaterialButtonView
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
@Config(sdk = [36], qualifiers = "w411dp-h891dp-mdpi", manifest = Config.NONE, application = Application::class)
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
            flagsMask: Int, flagsValues: Int, extraFlags: Int, options: Bundle?) {
            launches += intent to requestCode
            super.startIntentSenderForResult(intent, requestCode, fillInIntent, flagsMask, flagsValues, extraFlags, options)
        }
    }

    @Test @Config(sdk = [34, 36]) fun onlyTheExactLocalReviewContributesSenderOptions() {
        for (reviewed in listOf(false, true)) Fixture().use { f ->
            val stale = PhoneIntegrationOffer(f.original.action, f.original.provider)
            f.refresh(stale)
            assertEquals(0, f.claims)
            f.refresh(f.original.takeIf { reviewed })
            f.drain()
            f.refresh(f.original)
            f.drain()
            val sent = requireNotNull(shadowOf(f.host).lastIntentSenderRequest)
            assertEquals(f.client.consent.intentSender, sent.intentSender)
            assertTrue(PhoneProviderConsentRequestCodes.isApproval(sent.requestCode))
            assertEquals(sent.requestCode, shadowOf(f.host).nextStartedActivityForResult.requestCode)
            if (reviewed) {
                val mode = if (Build.VERSION.SDK_INT >= 36) ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
                else ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                val expected = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(mode).toBundle()
                val baseline = ActivityOptions.makeBasic().toBundle()
                val changed = expected.keySet().filter { expected.get(it) != baseline.get(it) }
                assertTrue(changed.isNotEmpty())
                changed.forEach { assertEquals(expected.get(it), sent.options.get(it)) }
            } else assertNull(sent.options)
            assertEquals(1, f.host.launches.size)
            assertEquals(1, f.claims)
            assertEquals(0, f.client.saves)
        }
    }

    @Test @Config(sdk = [34, 36]) fun reviewedLaunchRechecksForegroundAfterProviderPreparation() {
        for (loss in listOf("pause", "focus", "lock")) Fixture().use { f ->
            f.refresh(f.original) {
                // The session holds the claim immediately before the framework send.
                when (loss) {
                    "pause" -> f.visible = false
                    "focus" -> f.controller.windowFocusChanged(false)
                    "lock" -> shadowOf(requireNotNull(f.host.getSystemService(KeyguardManager::class.java))).setIsDeviceLocked(true)
                }
            }
            f.drain()
            assertTrue(loss, f.host.launches.isEmpty())
            assertEquals(loss, listOf("provider_forbidden"), f.receipts)
            assertEquals(loss, 0, f.client.saves)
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

    @Test fun longPausedConsentResultCommitsOnceAfterFocusedRefresh() = Fixture().use { f ->
        f.refresh()
        f.drain()
        val (sender, code) = f.host.launches.single()
        assertEquals(f.client.consent.intentSender, sender)
        f.controller.windowFocusChanged(false)
        f.visible = false
        f.owner.pause()
        f.controller.pause()
        try {
            assertFalse(f.host.hasWindowFocus())
            shadowOf(Looper.getMainLooper()).idleFor(24, TimeUnit.HOURS)
            f.client.granted = true
            assertTrue(f.owner.onActivityResult(code, Activity.RESULT_OK))
            f.refresh()
            f.drain()
            assertEquals(0, f.client.commits)
            assertEquals(0, f.client.saves)
            assertEquals(0, f.client.retirements)
            assertTrue(f.receipts.isEmpty())
        } finally {
            f.controller.resume().visible().windowFocusChanged(false)
            f.visible = true
        }
        assertFalse(f.host.hasWindowFocus())
        f.refresh()
        f.drain()
        assertEquals(0, f.client.commits)
        assertTrue(f.receipts.isEmpty())
        f.controller.windowFocusChanged(true)
        assertTrue(f.host.hasWindowFocus())
        f.drain()
        assertEquals(0, f.client.commits)
        f.refresh()
        f.drain()
        assertEquals(listOf<String?>(null), f.receipts)
        assertTrue(f.owner.onActivityResult(code, Activity.RESULT_OK))
        f.refresh()
        f.drain()
        assertEquals(1, f.claims)
        assertEquals(1, f.holds)
        assertEquals(1, f.host.launches.size)
        assertEquals(1, f.client.commits)
        assertEquals(1, f.client.saves)
        assertEquals(1, f.client.retirements)
        assertEquals(listOf<String?>(null), f.receipts)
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

    @Test fun delayedEnableClaimAfterCancelIsRejectedOnceAndNextClaimSurvivesPause() = Fixture().use { f ->
        lateinit var cancelledClaim: PhoneProviderConsentPreparation
        f.owner.refresh(f.original) { _, prepare -> cancelledClaim = prepare }
        f.owner.cancel()
        repeat(2) {
            cancelledClaim({ true }, { fail("Cancelled claim held provider consent") }) { f.receipts += it }
        }
        f.drain()
        assertEquals(listOf("provider_forbidden"), f.receipts)
        assertEquals(0, f.client.verifications)
        assertEquals(0, f.client.preparations)
        assertTrue(f.host.launches.isEmpty())

        val next = PhoneIntegrationOffer(f.original.action.copy(id = "abcdef0123456789abcdef0123456789"),
            f.original.provider)
        lateinit var nextClaim: PhoneProviderConsentPreparation
        f.owner.refresh(next) { _, prepare -> nextClaim = prepare }
        f.owner.pause()
        nextClaim({ true }, { f.holds++ }) { f.receipts += it }
        f.drain()
        val (sender, code) = f.host.launches.single()
        assertEquals(f.client.consent.intentSender, sender)
        assertEquals(1, f.holds)
        f.client.granted = true
        assertTrue(f.owner.onActivityResult(code, Activity.RESULT_OK))
        f.drain()
        assertEquals(1, f.client.saves)
        assertEquals(listOf("provider_forbidden", null), f.receipts)
    }

    @Test fun staleDisableClaimCannotOpenDialogAfterHostRecovers() {
        for (withdraw in listOf("pause", "focus", "cancel", "close")) Fixture().use { f ->
            val provider = f.client.integration
            val offer = PhoneIntegrationOffer(f.original.action.copy(providerRequest =
                PhoneMcpProviderRequest.RequestDisable(provider.id, routeRef)),
                provider)
            lateinit var claimed: PhoneProviderConsentPreparation
            f.owner.refresh(offer) { _, prepare -> claimed = prepare }
            when (withdraw) {
                "pause" -> f.owner.pause()
                "focus" -> {
                    f.controller.windowFocusChanged(false)
                    f.owner.refresh(null)
                    f.controller.windowFocusChanged(true)
                }
                "cancel" -> f.owner.cancel()
                "close" -> f.owner.close()
            }
            repeat(2) { claimed({ true }, { fail("Unexpected provider consent") }) { f.receipts += it } }
            assertEquals(listOf("provider_forbidden"), f.receipts)
            assertFalse(f.owner.respondAsAgent(offer, true))
            assertTrue(f.host.launches.isEmpty())

            if (withdraw != "close") {
                f.client.existing = true
                f.refresh()
                f.drain()
                assertEquals(listOf("provider_forbidden", null), f.receipts)
            }
        }
    }

    private fun nodes(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) repeat(view.childCount) { yieldAll(nodes(view.getChildAt(it))) }
    }

    private fun Dialog.focus(focused: Boolean) {
        val root = View::class.java.getMethod("getViewRootImpl").invoke(window!!.decorView)
        if (focused) {
            // Deliver the window manager visibility event for this separate dialog root.
            root.javaClass.getMethod("dispatchAppVisibility", Boolean::class.javaPrimitiveType).invoke(root, true)
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
        }
        Shadow.extract<ShadowViewRootImpl>(root).apply { callDispatchResized(); callWindowFocusChanged(focused) }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun Fixture.showDisable(): Dialog {
        controller.windowFocusChanged(true)
        val provider = client.integration
        val selected = PhoneIntegrationOffer(original.action.copy(providerRequest =
            PhoneMcpProviderRequest.RequestDisable(provider.id, routeRef)), provider)
        owner.refresh(selected) { _, prepare -> prepare({ allowed }, { holds++ }) { receipts += it } }
        assertFalse(owner.respondAsAgent(selected, true))
        val dialog = requireNotNull(ShadowDialog.getLatestDialog())
        assertTrue("Prompt must remain visible: $receipts", dialog.isShowing)
        controller.windowFocusChanged(false)
        owner.refresh(null)
        dialog.focus(true)
        val window = requireNotNull(dialog.window)
        assertEquals(Gravity.BOTTOM, window.attributes.gravity and Gravity.VERTICAL_GRAVITY_MASK)
        val decor = window.decorView
        val metrics = host.resources.displayMetrics
        val width = window.attributes.width.takeIf { it > 0 } ?: metrics.widthPixels
        decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.AT_MOST))
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        assertEquals("Dialog window visibility", View.VISIBLE, decor.windowVisibility)
        assertFalse(host.hasWindowFocus())
        assertTrue(dialog.window!!.decorView.hasWindowFocus())
        return dialog
    }

    private fun Dialog.button(label: String): NativeMaterialButtonView =
        nodes(window!!.decorView).filterIsInstance<NativeMaterialButtonView>().single { it.label.getText() == label }

    private fun Dialog.tap(allow: View, flag: Int) {
        val xy = IntArray(2)
        allow.getLocationInWindow(xy)
        val downTime = android.os.SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(), action, 1, arrayOf(MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }), arrayOf(MotionEvent.PointerCoords().apply {
                x = xy[0] + allow.width / 2f
                y = xy[1] + allow.height / 2f
                pressure = 1f
            }), 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, flag)
            try { assertTrue(dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun unobscuredTapAtTheSamePointActivatesAllowOnce() = Fixture().use { f ->
        val dialog = f.showDisable()
        dialog.tap(dialog.button("Allow"), 0)
        assertEquals(1, f.client.disables.size)
        assertFalse(dialog.isShowing)
    }

    @Test fun renderedAllowUsesDialogFocusAndDispatchesExactlyOnce() = Fixture().use { f ->
        val dialog = f.showDisable()
        val body = nodes(dialog.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }.toList()
        assertTrue(body.toString(), body.containsAll(listOf("Provider", "example.provider",
            f.host.getString(R.string.integration_disable_effect))))
        val allow = dialog.button("Allow")
        val info = requireNotNull(allow.createAccessibilityNodeInfo())
        assertTrue(info.isClickable)
        assertTrue(listOf(info.text, info.contentDescription).any { it?.toString() == "Allow" })
        for (flag in listOf(MotionEvent.FLAG_WINDOW_IS_OBSCURED, MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)) {
            dialog.tap(allow, flag)
        }
        assertTrue(f.client.disables.isEmpty())
        assertTrue(allow.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        allow.performClick()
        assertEquals(listOf(Triple(f.client.integration.id, f.client.integration.identity, routeRef)), f.client.disables)
        f.client.finished!!(Result.success(Unit))
        f.client.finished!!(Result.success(Unit))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf<String?>(null), f.receipts)
        assertFalse(dialog.isShowing)
    }

    @Test fun claimedDisableKeepsDelayedTargetReceiptAfterFocusLossPauseAndClose() {
        for (result in listOf(Result.success(Unit), Result.failure(AndroidMcpException("provider_changed")))) {
            Fixture().use { f ->
                val dialog = f.showDisable()
                assertTrue(dialog.button("Allow").performClick())
                assertFalse(dialog.isShowing)
                assertEquals(1, f.holds)
                assertEquals(1, f.client.disables.size)
                f.controller.windowFocusChanged(false)
                f.visible = false
                f.owner.pause()
                f.owner.close()
                assertTrue(f.receipts.isEmpty())
                f.client.finished!!(result)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(listOf(if (result.isSuccess) null else "provider_changed"), f.receipts)
                assertFalse(dialog.isShowing)
            }
        }
    }

    @Test @Config(qualifiers = "de-w411dp-h891dp-mdpi")
    fun renderedDenyAndBackAreExplicitAndNextOfferOpens() = Fixture().use { f ->
        repeat(3) { index ->
            val dialog = f.showDisable()
            dialog.button("Genehmigen")
            assertEquals("Diese Integration ausschalten?", f.host.getString(R.string.integration_disable_title))
            val deny = dialog.button("Ablehnen")
            when (index) {
                0 -> dialog.tap(deny, 0)
                1 -> {
                    val info = requireNotNull(deny.createAccessibilityNodeInfo())
                    assertTrue(info.isClickable)
                    assertTrue(listOf(info.text, info.contentDescription).any { it?.toString() == "Ablehnen" })
                    assertTrue(deny.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
                }
                else -> dialog.cancel()
            }
            assertFalse(dialog.isShowing)
        }
        assertEquals(List(3) { "provider_denied" }, f.receipts)
        assertTrue(f.client.disables.isEmpty())
    }

    @Test fun renderedApprovalWithdrawsOnLockFocusPauseCancelCloseOrLostAdmission() {
        for (loss in listOf("focus", "pause", "cancel", "close", "lock", "admission")) Fixture().use { f ->
            val dialog = f.showDisable()
            val allow = dialog.button("Allow")
            when (loss) {
                "focus" -> dialog.focus(false)
                "pause" -> f.owner.pause()
                "cancel" -> f.owner.cancel()
                "close" -> f.owner.close()
                "lock" -> {
                    shadowOf(requireNotNull(f.host.getSystemService(KeyguardManager::class.java))).setIsDeviceLocked(true)
                    allow.performClick()
                }
                "admission" -> { f.allowed = false; allow.performClick() }
            }
            assertFalse(allow.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            allow.performClick()
            assertEquals(loss, listOf("provider_forbidden"), f.receipts)
            assertTrue(loss, f.client.disables.isEmpty())
            assertFalse(loss, dialog.isShowing)
        }
    }

    private companion object { const val routeRef = "00000000000040008000000000000001" }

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
            client.integration, 1L,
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
            shadowOf(requireNotNull(host.getSystemService(KeyguardManager::class.java))).setIsDeviceLocked(false)
            shadowOf(requireNotNull(host.getSystemService(UserManager::class.java))).setUserUnlocked(true)
            controller.windowFocusChanged(true)
            assertTrue(host.phoneActionUnlocked())
        }

        fun refresh(reviewed: PhoneIntegrationOffer? = null, onHold: () -> Unit = {}) = owner.refresh(offer, reviewed) { selected, prepare ->
            assertSame(original, selected)
            claims++
            offer = null
            prepare({ allowed }, { holds++; onHold() }) { receipts += it }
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
        val disables = mutableListOf<Triple<String, String, String>>()
        var finished: ((Result<Unit>) -> Unit)? = null
        override fun disableApprovedRoute(providerId: String, identity: String, routeRef: String,
            admitted: () -> Boolean, finished: (Result<Unit>) -> Unit) {
            check(admitted())
            disables += Triple(providerId, identity, routeRef)
            this.finished = finished
        }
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
