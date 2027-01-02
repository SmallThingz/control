package dev.aicore.app.phone.browser

import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.view.autofill.AutofillManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSigningInfo
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, manifest = Config.NONE, sdk = [35])
class BrowserAutofillProviderSelectionTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val pm get() = context.packageManager
    private val current = ComponentName("app.itsmesamey.mypass", "dev.mypass.MyPassAutofillService")
    private val old = ComponentName("dev.mypass", "dev.mypass.MyPassAutofillService")
    private val same = Signature("0123456789abcdef")
    private val different = Signature("fedcba9876543210")
    private fun signing(vararg signatures: Signature): SigningInfo =
        Shadow.newInstanceOf(SigningInfo::class.java).also {
            Shadow.extract<ShadowSigningInfo>(it).setSignatures(arrayOf(*signatures))
        }
    private fun selectedProvider(): BrowserAutofillProvider? {
        val method = Class.forName("dev.aicore.app.phone.browser.BrowserAutofillWebViewKt")
            .getDeclaredMethod("currentTrustedAutofillProvider", Context::class.java)
        method.isAccessible = true
        return method.invoke(null, context) as BrowserAutofillProvider?
    }
    private fun ownSigning() {
        val info = pm.getPackageInfo(context.packageName, 0)
        info.signingInfo = signing(same)
        shadowOf(pm).installPackage(info)
        assertArrayEquals(arrayOf(same), pm.getPackageInfo(context.packageName,
            PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!.apkContentsSigners)
    }
    private fun install(component: ComponentName, signature: Signature = same, uid: Int = 23001,
                        enabled: Boolean = true) {
        val app = ApplicationInfo().apply { packageName = component.packageName; this.uid = uid; this.enabled = enabled }
        val service = ServiceInfo().apply {
            packageName = component.packageName; name = component.className
            this.enabled = true; exported = true; applicationInfo = app
            permission = "android.permission.BIND_AUTOFILL_SERVICE"
        }
        val pkg = PackageInfo().apply {
            packageName = component.packageName; applicationInfo = app
            signingInfo = signing(signature); services = arrayOf(service)
        }
        shadowOf(pm).installPackage(pkg)
    }
    private fun select(component: ComponentName?) {
        val manager = requireNotNull(context.getSystemService(AutofillManager::class.java))
        shadowOf(manager).setAutofillServiceComponentName(component)
        assertEquals(component, manager.autofillServiceComponentName)
    }

    @Test fun exactNewInstalledSelectedProviderOwnsCurrentIdentityAndOldIsRejected() {
        ownSigning(); install(current); install(old)
        select(current)
        val expected = MessageDigest.getInstance("SHA-256").digest(same.toByteArray()).toHexString()
        assertEquals(BrowserAutofillProvider(current.packageName,current.className,23001,expected),
            selectedProvider())
        select(old); assertNull(selectedProvider())
        select(ComponentName(current.packageName,"dev.mypass.OtherService")); assertNull(selectedProvider())
        select(null); assertNull(selectedProvider())
    }

    @Test fun oldPackageIsRejectedEvenWithExactServiceAndMatchingSigner() {
        ownSigning(); install(old); select(old)
        assertNull(selectedProvider())
    }

    @Test fun exactSelectedProviderWithWrongSignerOrDisabledServiceIsNotTrusted() {
        ownSigning(); install(current,different); select(current)
        assertNull(selectedProvider())
        install(current); assertNotNull(selectedProvider())
        pm.setComponentEnabledSetting(current, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        assertNull(selectedProvider())
        pm.setComponentEnabledSetting(current, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        assertNotNull(selectedProvider())
    }
}
