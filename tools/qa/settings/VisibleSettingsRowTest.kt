package dev.aicore.app.phone

import app.smallthingz.mcp.android.v1.IAndroidMcpCallback
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider
import android.content.ComponentName
import android.os.Binder
import org.robolectric.shadows.ShadowBinder
import android.app.Activity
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
    private fun installProvider(activity: Activity) {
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
        pm.installPackage(pkg)
        pm.setPackagesForUid(pkg.applicationInfo!!.uid, pkg.packageName)
        val info = ResolveInfo().apply {
            serviceInfo = ServiceInfo().also {
                it.applicationInfo = pkg.applicationInfo
                it.packageName = pkg.packageName
                it.name = pkg.packageName + ".Provider"
                it.exported = true
            }
        }
        val discovery = Intent(AndroidMcpProtocol.DISCOVERY_ACTION)
        pm.addResolveInfoForIntent(discovery, info)
        pm.addResolveInfoForIntent(Intent(discovery).setPackage(pkg.packageName), info)
        val component = ComponentName(pkg.packageName, info.serviceInfo.name)
        val binder = object : IAndroidMcpProvider.Stub() {
            override fun getAccess(callback: IAndroidMcpCallback) {
                val previous = Binder.getCallingUid()
                ShadowBinder.setCallingUid(pkg.applicationInfo!!.uid)
                try {
                    callback.complete(AndroidMcpProtocol.OK, null, null)
                } finally {
                    ShadowBinder.setCallingUid(previous)
                }
            }
            override fun requestConsent(callback: IAndroidMcpCallback) = error("Unexpected consent launch")
            override fun rpc(message: String, callback: IAndroidMcpCallback) = error("Unexpected RPC")
            override fun getAccessState(callback: IAndroidMcpCallback) = error("Unexpected access-state query")
            override fun revokeAccess(revision: String, callback: IAndroidMcpCallback) = error("Unexpected revocation")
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

    private fun assertSwitchUpdates(commit: (AndroidMcpClient, String, String) -> Unit) {
        // Each method receives a fresh Robolectric Application, while the process singleton survives.
        org.robolectric.util.ReflectionHelpers.setStaticField(AndroidMcpClient::class.java, "instance", null)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val host = controller.get()
        controller.windowFocusChanged(true)
        shadowOf(host.getSystemService(UserManager::class.java)!!).setUserUnlocked(true)
        installProvider(host)
        val client = AndroidMcpClient.get(host.applicationContext)
        val initial = client.providers().single()
        val identity = requireNotNull(initial.installationIdentity)
        assertFalse(initial.enabled)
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
            worker.submit {
                commit(client, initial.id, identity)
            }.get(5, TimeUnit.SECONDS)
            assertEquals(identity, client.currentOptIns(setOf(initial.id))[initial.id])
            assertTrue(client.providers().single().enabled)
            awaitUi("Durable opt-in committed and discovery reports enabled, but the visible switch stayed unchecked") {
                switches(owner.view).singleOrNull()?.checkedForPaint() == true
            }
        } finally {
            owner.close()
            worker.shutdownNow()
            controller.pause().stop().destroy()
        }
    }
}
