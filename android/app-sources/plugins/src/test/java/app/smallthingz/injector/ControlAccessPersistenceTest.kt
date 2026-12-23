package app.smallthingz.injector

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow

/** Legacy preferences remain evidence only: alpha cutover never imports them as SDK authority. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class ControlAccessPersistenceTest {
    private lateinit var app: Application
    private lateinit var preferences: SharedPreferences
    private lateinit var grantPreferences: SharedPreferences
    private lateinit var caller: ControlAccess.Caller

    @Before fun installExactCaller() {
        app = RuntimeEnvironment.getApplication()
        val packageName = "app.example.fullaccess"
        val uid = 12345
        val signer = Shadow.newInstanceOf(SigningInfo::class.java).also {
            shadowOf(it).setSignatures(arrayOf(Signature(byteArrayOf(1, 2, 3, 4))))
        }
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            this.packageName = packageName
            firstInstallTime = 1000L
            applicationInfo = ApplicationInfo().apply {
                this.packageName = packageName
                this.uid = uid
                enabled = true
                nonLocalizedLabel = "Current client"
            }
            signingInfo = signer
        })
        shadowOf(app.packageManager).setPackagesForUid(uid, packageName)
        caller = requireNotNull(ControlAccess.caller(app, uid))
        preferences = app.getSharedPreferences("integration_clients", Context.MODE_PRIVATE)
        grantPreferences = app.getSharedPreferences(ControlGrantStore.unitName(caller.installationKey),
            Context.MODE_PRIVATE)
        assertTrue(preferences.edit().clear().commit())
        assertTrue(grantPreferences.edit().clear().commit())
    }

    @Test fun legacyV2ApprovalRevocationAndOutstandingIssueRemainStoredWithoutAuthority() {
        // issued > approved represents an outstanding old offer; legacy pending tickets were
        // process-local. An old token passed to the retired helpers must remain inert as well.
        for ((issued, approved, revokedThrough) in listOf(
            Triple("7", "7", "3"),
            Triple("7", "0", "7"),
            Triple("9", "7", "3"),
            Triple("9", "0", "7"),
        )) {
            val record = JSONObject().put("identity", caller.installationKey)
                .put("version", 2).put("scope", "MANAGE")
                .put("issued", issued).put("approved", approved).put("revoked_through", revokedThrough)
                .toString()
            assertTrue(grantPreferences.edit().putString("record", record).commit())
            // Opaque leftovers are preserved, not interpreted as a restorable pending format.
            assertTrue(preferences.edit()
                .putString(caller.key, """{ "label" : "Saved client", "scope" : "MANAGE" }""")
                .putString("pending", "old-consent-token")
                .putLong("pending_revision", issued.toLong())
                .commit())
            assertLegacyStateIsInertAndUnchanged()
            assertEquals(record, grantPreferences.getString("record", null))
        }
    }

    @Test fun legacyLabelsAndMalformedRecordsAreNeitherImportedNorRewritten() {
        for (value in listOf(
            """{ "label" : "Saved client", "scope" : "MANAGE", "retained" : 7 }""",
            """{"label":"Legacy client","scope":"READ"}""",
            """{"scope":"UNKNOWN"}""",
            """{"scope":"manage"}""",
            """{"scope":null}""",
            "not JSON",
        )) {
            assertTrue(preferences.edit().putString(caller.key, value).commit())
            assertTrue(grantPreferences.edit().putString("record", value).commit())
            assertLegacyStateIsInertAndUnchanged()
            assertEquals(value, preferences.getString(caller.key, null))
            assertEquals(value, grantPreferences.getString("record", null))
        }
    }

    private fun assertLegacyStateIsInertAndUnchanged() {
        val oldClients = preferences.all.toMap()
        val oldGrant = grantPreferences.all.toMap()
        assertNull(ControlAccess.checkedScope(app, caller))
        assertNull(ControlAccess.scope(app, caller))
        assertFalse(ControlAccess.hasGrant(app, caller))
        assertFalse(ControlAccess.deliverIfGranted(app, caller) { fail("Legacy approval authorized delivery") })
        assertNull(ControlAccess.dispatchManagement(app, caller) { fail("Legacy approval authorized an effect") })
        assertNull(ControlAccess.consent(app, caller))
        assertNull(ControlAccess.pendingCaller(app, "old-consent-token"))
        assertFalse(ControlAccess.finish(app, "old-consent-token", ControlAccess.Scope.MANAGE))
        assertFalse(ControlAccess.finish(app, "old-consent-token", null))
        assertFalse(ControlAccess.revoke(app, caller))
        assertFalse(ControlAccess.hasGrant(app, caller))
        assertEquals("Cutover must preserve old client and pending values", oldClients, preferences.all)
        assertEquals("Cutover must preserve old approval and revocation bytes", oldGrant, grantPreferences.all)
    }
}
