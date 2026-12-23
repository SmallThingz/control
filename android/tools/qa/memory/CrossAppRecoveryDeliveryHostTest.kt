package dev.aicore.app.phone.crossapp

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import dev.aicore.app.phone.BridgeAvailabilityService
import java.util.UUID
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
import org.robolectric.shadows.ShadowAccessibilityService
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.util.ReflectionHelpers

/** Supply the framework binding info normally furnished by Android's accessibility manager. */
@Implements(AccessibilityService::class)
class BoundAccessibilityShadow : ShadowAccessibilityService() {
    private val info = AccessibilityServiceInfo().also {
        ReflectionHelpers.setField(it, "mCapabilities", AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT)
    }

    @Implementation
    protected fun getServiceInfo(): AccessibilityServiceInfo = info
}

/** Make a screen transition deterministic on the service thread, independent of accessibility workers. */
@Implements(PowerManager::class)
class ReopeningScreenShadow : ShadowPowerManager() {
    companion object {
        val firstReadOff = ThreadLocal<Boolean>()
    }

    @Implementation
    override fun isInteractive(): Boolean {
        if (firstReadOff.get() != true) return super.isInteractive()
        firstReadOff.remove()
        return false
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, shadows = [BoundAccessibilityShadow::class, ReopeningScreenShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class CrossAppRecoveryDeliveryHostTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private lateinit var binding: ServiceController<CrossAppAccessibilityService>
    private lateinit var service: ServiceController<CrossAppSessionService>
    private val transport = RecordingTransport()
    private var admitted = true
    private val power get() = app.getSystemService(PowerManager::class.java)

    private class RecordingTransport : CrossAppTransport {
        val closes = mutableListOf<CrossAppClose>()
        var claims = 0
        var receipts = 0
        var listener: ((CrossAppTransportEvent) -> Unit)? = null

        override fun start(onEvent: (CrossAppTransportEvent) -> Unit) {
            check(listener == null)
            listener = onEvent
        }
        override fun close(reason: CrossAppClose) { closes += reason }
        override fun claim(id: String, complete: (CrossAppClaim) -> Unit) { claims++ }
        override fun finish(id: String, receipt: CrossAppReceipt) { receipts++ }
    }

    @Before fun setUp() {
        val component = ComponentName(app, CrossAppAccessibilityService::class.java)
        Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, component.flattenToString())
        Settings.Secure.putInt(app.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
        shadowOf(power).setIsInteractive(true)
        binding = Robolectric.buildService(CrossAppAccessibilityService::class.java).create()
        ReflectionHelpers.callInstanceMethod<Unit>(binding.get(), "onServiceConnected")
        assertSame(binding.get(), CrossAppAccessibilityService.connected)
        service = Robolectric.buildService(CrossAppSessionService::class.java).create()
        assertTrue(app.crossAppScreenOpen())
    }

    @After fun tearDown() {
        ReopeningScreenShadow.firstReadOff.remove()
        service.destroy()
        binding.destroy()
    }

    private fun stage(): Intent {
        val grant = UUID.randomUUID()
        // Only attach the Bridge context. Its listener, worker and connector are unnecessary for delivery.
        val bridge = Robolectric.buildService(BridgeAvailabilityService::class.java).get()
        assertTrue(CrossAppSessionService.restoreFromBackground(bridge, transport, grant) { admitted })
        assertEquals(CrossAppStatus.STARTING, CrossAppSessionService.status)
        assertTrue(CrossAppSessionService.ownsSession)
        assertNull(transport.listener)
        assertTrue(transport.closes.isEmpty())
        val command = requireNotNull(shadowOf(app).nextStartedService)
        assertEquals(ComponentName(app, CrossAppSessionService::class.java), command.component)
        assertEquals(grant.toString(), command.data?.lastPathSegment)
        return command
    }

    private fun deliver(command: Intent, id: Int = 1) {
        assertEquals(Service.START_NOT_STICKY, service.get().onStartCommand(command, 0, id))
    }

    private fun assertClosed(reason: CrossAppClose) {
        assertEquals(CrossAppStatus.INACTIVE, CrossAppSessionService.status)
        assertFalse(CrossAppSessionService.ownsSession)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        assertEquals(0, transport.claims)
        assertEquals(0, transport.receipts)
        val accessibility = shadowOf(binding.get())
        assertTrue(accessibility.globalActionsPerformed.isEmpty())
        assertTrue(accessibility.gesturesDispatched.isEmpty())
        assertEquals(listOf(reason), transport.closes)
    }

    private fun rejectDelivery(command: Intent, reason: CrossAppClose) {
        deliver(command)
        assertNull(transport.listener)
        assertClosed(reason)
    }

    @Test fun lostAdmissionWhileScreenOpenClosesOnlyRecoveredScope() {
        val command = stage()
        admitted = false
        assertTrue(app.crossAppScreenOpen())
        rejectDelivery(command, CrossAppClose.SERVICE_LOST)
    }

    @Test fun lostAdmissionWhileScreenShutClosesForScreenOff() {
        val command = stage()
        admitted = false
        shadowOf(power).setIsInteractive(false)
        rejectDelivery(command, CrossAppClose.SCREEN_OFF)
    }

    @Test fun screenReopensDuringAdmittedDeliveryKeepsScreenOffReason() {
        val command = stage()
        ReopeningScreenShadow.firstReadOff.set(true)
        rejectDelivery(command, CrossAppClose.SCREEN_OFF)
        assertTrue(app.crossAppScreenOpen())
    }

    @Test fun explicitStopBeforeDeliveryClosesExactlyOnce() {
        val command = stage()
        CrossAppSessionService.stop()
        assertEquals(listOf(CrossAppClose.END_SESSION), transport.closes)
        rejectDelivery(command, CrossAppClose.END_SESSION)
    }

    @Test fun suspendBeforeDeliveryClosesExactlyOnce() {
        val command = stage()
        CrossAppSessionService.suspend()
        assertEquals(listOf(CrossAppClose.SCREEN_OFF), transport.closes)
        rejectDelivery(command, CrossAppClose.SCREEN_OFF)
    }

    private fun connect(): (CrossAppTransportEvent) -> Unit {
        deliver(stage())
        val listener = requireNotNull(transport.listener)
        listener(CrossAppTransportEvent.Connected)
        assertTrue(CrossAppSessionService.ownsConnectedTransport(transport))
        return listener
    }

    private val request = CrossAppTransportEvent.Requested(CrossAppRequest("host-request", CrossAppOperation.BACK, "host-ref"))

    @Test fun screenReopensDuringRequestKeepsScreenOffReason() {
        val listener = connect()
        ReopeningScreenShadow.firstReadOff.set(true)
        listener(request)
        assertClosed(CrossAppClose.SCREEN_OFF)
        assertTrue(app.crossAppScreenOpen())
    }

    @Test fun notificationStopRejectsLateRequestAndKeepsExplicitEnd() {
        val listener = connect()
        val stop = shadowOf(service.get()).lastForegroundNotification.actions.single().actionIntent
        deliver(shadowOf(stop).savedIntent, 2)
        listener(request)
        assertClosed(CrossAppClose.END_SESSION)
    }
}
