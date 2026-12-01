package dev.aicore.app.phone

import app.smallthingz.mcp.android.v1.IAndroidMcpCallback
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider
import android.content.Context
import android.content.ComponentName
import android.os.Binder
import org.robolectric.shadows.ShadowBinder
import android.app.Activity
import android.app.KeyguardManager
import android.app.PendingIntent
import android.os.Bundle
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import dev.aicore.app.phone.mcp.AndroidMcpPendingRevocation
import dev.aicore.app.phone.mcp.AndroidMcpException
import android.app.Application
import android.content.Intent
import android.content.pm.*
import android.os.Looper
import android.os.UserManager
import android.view.View
import smallthingz.ui.components.NativeMaterialSwitchView
import android.view.ViewGroup
import dev.aicore.app.phone.mcp.AndroidMcpClient
import dev.aicore.app.phone.mcp.AndroidMcpProtocol
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class VisibleSettingsRowTest {
    private class Target {
        @Volatile var granted = true
        val consentRequests = AtomicInteger()
        val rpcCalls = AtomicInteger()
        val withheldAck = AtomicReference<(() -> Unit)?>(null)

        fun state() = """{"revision":"1","revoked_through":"${if (granted) 0 else 1}","granted":$granted}"""
    }

    private fun installProvider(activity: Activity, target: Target) {
        val pm = shadowOf(activity.packageManager)
        val pkg = PackageInfo().apply {
            packageName = "fixture.synthetic.integration"
            applicationInfo = ApplicationInfo().also {
                it.packageName = packageName
                it.uid = 17321
                it.nonLocalizedLabel = "Synthetic integration"
            }
            signingInfo = SigningInfo().also {
                shadowOf(it).setSignatures(arrayOf(Signature(byteArrayOf(1, 2, 3))))
            }
        }
        val caller = activity.packageManager.getPackageInfo(activity.packageName,
            PackageManager.GET_SIGNING_CERTIFICATES)
        caller.signingInfo = pkg.signingInfo
        caller.applicationInfo!!.uid = android.os.Process.myUid()
        pm.installPackage(caller)
        pm.installPackage(pkg)
        pm.setPackagesForUid(pkg.applicationInfo!!.uid, pkg.packageName)
        val info = ResolveInfo().apply {
            serviceInfo = ServiceInfo().also {
                it.applicationInfo = pkg.applicationInfo
                it.packageName = pkg.packageName
                it.name = pkg.packageName + ".Provider"
                it.exported = true
                it.metaData = Bundle().apply {
                    putInt(AndroidMcpProtocol.ACCESS_CONTROL_METADATA, AndroidMcpProtocol.ACCESS_CONTROL_VERSION)
                }
            }
        }
        val discovery = Intent(AndroidMcpProtocol.DISCOVERY_ACTION)
        pm.addResolveInfoForIntent(discovery, info)
        pm.addResolveInfoForIntent(Intent(discovery).setPackage(pkg.packageName), info)
        val component = ComponentName(pkg.packageName, info.serviceInfo.name)
        val binder = object : IAndroidMcpProvider.Stub() {
            private fun reply(callback: IAndroidMcpCallback, status: Int = AndroidMcpProtocol.OK,
                message: String? = null, consent: PendingIntent? = null) {
                val previous = Binder.getCallingUid()
                ShadowBinder.setCallingUid(pkg.applicationInfo!!.uid)
                try {
                    callback.complete(status, message, consent)
                } finally {
                    ShadowBinder.setCallingUid(previous)
                }
            }
            override fun getAccess(callback: IAndroidMcpCallback) =
                reply(callback, if (!target.granted) AndroidMcpProtocol.CONSENT_REQUIRED else AndroidMcpProtocol.OK)

            override fun requestConsent(callback: IAndroidMcpCallback) {
                target.consentRequests.incrementAndGet()
                val intent = PendingIntent.getActivity(activity, 0, Intent().setComponent(
                    ComponentName(pkg.packageName, pkg.packageName + ".Consent")), PendingIntent.FLAG_IMMUTABLE)
                shadowOf(intent).setCreatorPackage(pkg.packageName)
                shadowOf(intent).setCreatorUid(pkg.applicationInfo!!.uid)
                reply(callback, consent = intent)
            }

            override fun rpc(message: String, callback: IAndroidMcpCallback) {
                target.rpcCalls.incrementAndGet()
                error("Unexpected RPC")
            }

            override fun getAccessState(callback: IAndroidMcpCallback) =
                reply(callback, message = target.state())

            override fun revokeAccess(revision: String, callback: IAndroidMcpCallback) {
                check(revision == "1" && target.granted)
                check(target.withheldAck.compareAndSet(null) {
                    target.granted = false
                    reply(callback, message = target.state())
                })
            }
        }
        shadowOf(activity.application).apply {
            setBindServiceCallsOnServiceConnectedDirectly(true)
            setComponentNameAndServiceForBindServiceForIntent(
                Intent(AndroidMcpProtocol.DISCOVERY_ACTION).setComponent(component), component, binder)
        }
    }

    private fun switches(view: View): List<NativeMaterialSwitchView> = buildList {
        if (view is NativeMaterialSwitchView) add(view)
        if (view is ViewGroup) repeat(view.childCount) { addAll(switches(view.getChildAt(it))) }
    }

    // Read the actual switch paint state. The group owns the virtual accessibility nodes.
    private fun NativeMaterialSwitchView.checkedForPaint(): Boolean =
        NativeMaterialSwitchView::class.java.getDeclaredField("checked").let { field ->
            field.isAccessible = true
            field.getBoolean(this)
        }

    private fun awaitUi(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        fail(message)
    }

    @Test fun settingsTransactionChecksVisibleSwitch() = assertSwitchUpdates { client, id, identity ->
        client.writeSettingsOptIns(mapOf(id to identity))
    }

    @Test fun approvedAgentEnableChecksVisibleSwitch() = assertSwitchUpdates { client, id, _ ->
        val integration = requireNotNull(client.integrationForApproval(id))
        val request = client.prepareEnable(integration) { true }
        try {
            assertNull(request.consent)
            client.commitApprovedEnable(request, { true }, { true })
        } finally {
            client.retireEnable(request)
        }
    }

    @Test fun visibleOffRetiresRouteBeforeTargetAcknowledges() {
        val target = Target()
        assertSwitchUpdates(target, afterEnabled = { client, row, id, worker ->
            val authorized = worker.submit<dev.aicore.app.phone.mcp.AndroidMcpAuthorizedProvider> {
                client.authorizedProviders { true }.single()
            }.get(5, TimeUnit.SECONDS)
            val route = client.route(id, authorized.routeRef)
            assertTrue(client.isCurrent(route))
            val switchRow = row.parent as View
            val revocations = row.context.applicationContext.getSharedPreferences(
                "android_mcp_revocations", Context.MODE_PRIVATE)
            assertTrue(switchRow.performClick())
            assertFalse(client.isCurrent(route))
            assertEquals("provider_disabled", assertThrows(AndroidMcpException::class.java) {
                client.tools(route) { true }
            }.code)
            assertEquals(0, target.rpcCalls.get())
            assertFalse(row.checkedForPaint())
            awaitUi("Target did not receive revoke") { target.withheldAck.get() != null }
            assertFalse(switchRow.isEnabled)
            val pending = AndroidMcpPendingRevocation.decode(requireNotNull(revocations.getString(id, null)))
            assertEquals(1L, pending.throughRevision)
            assertTrue(target.granted)
            target.withheldAck.getAndSet(null)!!.invoke()
            assertFalse(target.granted)
            awaitUi("Switch row stayed disabled after acknowledgement") { switchRow.isEnabled }
            assertFalse("OFF left a pending revocation before prepareEnable", revocations.contains(id))
            assertEquals(0, target.consentRequests.get())
            val request = worker.submit<dev.aicore.app.phone.mcp.AndroidMcpEnableRequest> {
                client.prepareEnable(id)
            }.get(5, TimeUnit.SECONDS)
            try {
                assertNotNull(request.consent)
                assertEquals(1, target.consentRequests.get())
                assertFalse(target.granted)
            } finally {
                client.retireEnable(request)
            }
        }) { client, id, identity -> client.writeSettingsOptIns(mapOf(id to identity)) }
    }

    @Test fun approvedRouteOffUpdatesVisibleSwitchBeforeTargetAcknowledges() {
        val target = Target()
        assertSwitchUpdates(target, afterEnabled = { client, row, id, worker ->
            val authorized = worker.submit<dev.aicore.app.phone.mcp.AndroidMcpAuthorizedProvider> {
                client.authorizedProviders { true }.single()
            }.get(5, TimeUnit.SECONDS)
            assertEquals(id, authorized.id)
            val route = client.route(id, authorized.routeRef)
            val revocations = row.context.getSharedPreferences("android_mcp_revocations", Context.MODE_PRIVATE)
            val root = row.rootView
            val denied = mutableListOf<Result<Unit>>()
            client.disableApprovedRoute(id, route.identity, authorized.routeRef, { false }) { denied.add(it) }
            assertEquals("provider_forbidden", (denied.single().exceptionOrNull() as AndroidMcpException).code)
            assertTrue(client.isCurrent(route))
            assertEquals(route.identity, client.currentOptIns(setOf(id))[id])
            assertFalse(revocations.contains(id))
            assertNull(target.withheldAck.get())
            assertTrue(row.checkedForPaint())

            val receipts = java.util.concurrent.CopyOnWriteArrayList<Result<Unit>>()
            client.disableApprovedRoute(id, route.identity, authorized.routeRef, { true }) { receipts.add(it) }
            assertNull(client.currentOptIns(setOf(id))[id])
            assertFalse(client.isCurrent(route))
            assertEquals("provider_disabled", assertThrows(AndroidMcpException::class.java) {
                client.route(id, authorized.routeRef)
            }.code)
            awaitUi("Settings switch stayed checked while target acknowledgement was withheld") {
                switches(root).singleOrNull()?.checkedForPaint() == false
            }
            awaitUi("Target did not receive the approved revoke") { target.withheldAck.get() != null }
            assertEquals(1L, AndroidMcpPendingRevocation.decode(requireNotNull(revocations.getString(id, null))).throughRevision)
            assertTrue(target.granted)
            assertTrue(receipts.isEmpty())

            val acknowledge = requireNotNull(target.withheldAck.getAndSet(null))
            acknowledge()
            acknowledge() // A duplicate binder reply must not deliver a second approval receipt.
            awaitUi("Approved OFF did not complete after acknowledgement") { receipts.isNotEmpty() }
            receipts.single().getOrThrow()
            assertFalse(target.granted)
            assertFalse(revocations.contains(id))
            assertEquals(0, target.consentRequests.get())
            assertEquals(0, target.rpcCalls.get())
        }) { client, id, identity -> client.writeSettingsOptIns(mapOf(id to identity)) }
    }

    @Test @Config(sdk = [34, 36]) fun settingsEnableTapLaunchesVerifiedProviderForResult() {
        val target = Target().apply { granted = false }
        withVisibleSettings(target) { host, owner, _ ->
            assertTrue((switches(owner.view).single().parent as View).performClick())
            awaitUi("Provider consent did not launch after the Settings tap") {
                shadowOf(host).lastIntentSenderRequest != null
            }
            val request = shadowOf(host).lastIntentSenderRequest
            assertNotNull(request.options)
            assertTrue(PhoneProviderConsentRequestCodes.isSettings(request.requestCode))
            val launch = shadowOf(host).nextStartedActivityForResult
            assertEquals(ComponentName("fixture.synthetic.integration", "fixture.synthetic.integration.Consent"),
                launch.intent.component)
            assertEquals(request.requestCode, launch.requestCode)
            assertEquals(1, target.consentRequests.get())
            assertTrue(owner.onActivityResult(request.requestCode, Activity.RESULT_CANCELED))
            assertFalse(AndroidMcpClient.get(host.applicationContext).providers().single().enabled)
        }
    }

    private fun assertSwitchUpdates(target: Target = Target(),
        afterEnabled: (AndroidMcpClient, NativeMaterialSwitchView, String, java.util.concurrent.ExecutorService) -> Unit = { _, _, _, _ -> },
        commit: (AndroidMcpClient, String, String) -> Unit) = withVisibleSettings(target) { host, owner, worker ->
        val client = AndroidMcpClient.get(host.applicationContext)
        val initial = client.providers().single()
        val identity = requireNotNull(initial.installationIdentity)
        assertFalse(initial.enabled)
        worker.submit {
            commit(client, initial.id, identity)
        }.get(5, TimeUnit.SECONDS)
        assertEquals(identity, client.currentOptIns(setOf(initial.id))[initial.id])
        assertTrue(client.providers().single().enabled)
        awaitUi("Durable opt-in committed and discovery reports enabled, but the visible switch stayed unchecked") {
            switches(owner.view).singleOrNull()?.checkedForPaint() == true
        }
        afterEnabled(client, switches(owner.view).single(), initial.id, worker)
    }

    private fun withVisibleSettings(target: Target, exercise: (Activity, PhoneMcpProviderSettings, ExecutorService) -> Unit) {
        // Each method receives a fresh Robolectric Application, while the process singleton survives.
        org.robolectric.util.ReflectionHelpers.setStaticField(AndroidMcpClient::class.java, "instance", null)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val host = controller.get()
        controller.windowFocusChanged(true)
        shadowOf(host.getSystemService(UserManager::class.java)!!).setUserUnlocked(true)
        shadowOf(host.getSystemService(KeyguardManager::class.java)!!).setIsDeviceLocked(false)
        installProvider(host, target)
        val worker = Executors.newSingleThreadExecutor()
        lateinit var owner: PhoneMcpProviderSettings
        owner = PhoneMcpProviderSettings(host, PhoneStyle(host), worker, { true }, host::hasWindowFocus,
            { owner.render() }, {}, {})
        try {
            host.setContentView(owner.view)
            owner.render()
            awaitUi("Initial discovery did not present the integration switch") { switches(owner.view).isNotEmpty() }
            val row = switches(owner.view).single()
            assertFalse(row.checkedForPaint())
            assertTrue(row.isShown && row.isAttachedToWindow && row.hasWindowFocus())
            exercise(host, owner, worker)
        } finally {
            owner.close()
            worker.shutdownNow()
            controller.pause().stop().destroy()
        }
    }
}
