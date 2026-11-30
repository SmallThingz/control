package dev.aicore.app.phone.mcp

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Bundle
import android.os.UserManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = Application::class)
class AndroidMcpProviderEligibilityHostTest {
    @Test fun losingServiceV2HidesSavedOptInAndBlocksDirectResolutionWithoutClearingPendingOff() {
        val app: Application = RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(UserManager::class.java)!!).setUserUnlocked(true)
        val pm = shadowOf(app.packageManager)
        val pkg = PackageInfo().apply {
            packageName = "fixture.synthetic.provider"
            applicationInfo = ApplicationInfo().also {
                it.packageName = packageName
                it.uid = 17321
                it.nonLocalizedLabel = "Test provider"
            }
            signingInfo = SigningInfo().also {
                shadowOf(it).setSignatures(arrayOf(Signature(byteArrayOf(1, 2, 3))))
            }
        }
        pm.installPackage(pkg)
        pm.setPackagesForUid(pkg.applicationInfo!!.uid, pkg.packageName)
        val component = ComponentName(pkg.packageName, pkg.packageName + ".Provider")
        val id = component.flattenToString()
        fun advertise(metadata: Bundle?) {
            val info = ResolveInfo().apply {
                serviceInfo = ServiceInfo().also {
                    it.applicationInfo = pkg.applicationInfo
                    it.packageName = pkg.packageName
                    it.name = component.className
                    it.exported = true
                    it.metaData = metadata
                }
            }
            for (filter in listOf(null, pkg.packageName)) {
                val query = Intent(AndroidMcpProtocol.DISCOVERY_ACTION).setPackage(filter)
                pm.removeResolveInfosForIntent(query, pkg.packageName)
                pm.addResolveInfoForIntent(query, info)
            }
        }
        val key = AndroidMcpProtocol.ACCESS_CONTROL_METADATA
        val modern = Bundle().apply { putInt(key, 2) }
        advertise(modern)
        val client = AndroidMcpClient.get(app)
        val integration = requireNotNull(client.integrationForApproval(id))
        assertEquals(id, client.providers().single().id)
        client.writeSettingsOptIns(mapOf(id to integration.identity))

        val off = app.getSharedPreferences("android_mcp_revocations", Context.MODE_PRIVATE)
        for (unsupported in listOf(null, Bundle().apply { putString(key, "2") },
                Bundle().apply { putInt(key, 1) }, Bundle().apply { putInt(key, 3) })) {
            advertise(unsupported)
            assertTrue(client.providers().isEmpty())
            assertTrue(client.authorizedProviders { true }.isEmpty())
            assertTrue(client.inactiveProviders { true }.isEmpty())
            assertNull(client.integrationForApproval(id))
            assertEquals("provider_unavailable", assertThrows(AndroidMcpException::class.java) {
                client.verifyExistingEnable(integration) { true }
            }.code)
            assertEquals("provider_unavailable", assertThrows(AndroidMcpException::class.java) {
                client.verifySettingsOptIns(mapOf(id to integration.identity))
            }.code)
            assertEquals(integration.identity, client.currentOptIns(setOf(id))[id])
        }

        // Simulate a previous Control version's unresolved, identity-only OFF record.
        assertTrue(off.edit().putString(id, integration.identity).commit())
        assertEquals("provider_unavailable", assertThrows(AndroidMcpException::class.java) {
            client.prepareEnable(integration) { true }
        }.code)
        assertEquals(integration.identity, off.getString(id, null))
        advertise(modern)
        assertEquals(integration.identity, client.providers().single().installationIdentity)
        assertFalse(client.providers().single().enabled)
        assertTrue(client.authorizedProviders { true }.isEmpty())
        assertEquals(id, client.inactiveProviders { true }.single().id)
        assertEquals(integration.identity, off.getString(id, null))
        assertTrue(shadowOf(app).boundServiceConnections.isEmpty())
    }
}
