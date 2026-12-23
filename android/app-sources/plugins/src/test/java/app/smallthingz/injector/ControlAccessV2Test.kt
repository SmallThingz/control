package app.smallthingz.injector

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.database.sqlite.SQLiteException
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow

/** Alpha cutover gates only. SDK issuance and revocation belong to the real Binder fixture. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class ControlAccessV2Test {
    private lateinit var app: Application
    private lateinit var caller: ControlAccess.Caller

    @Before fun installCaller() {
        app = RuntimeEnvironment.getApplication()
        val installed = PackageInfo().apply {
            packageName = "app.example.v2client"
            firstInstallTime = 1000L
            applicationInfo = ApplicationInfo().apply {
                packageName = "app.example.v2client"
                uid = 12346
                enabled = true
                nonLocalizedLabel = "V2 client"
            }
            signingInfo = Shadow.newInstanceOf(SigningInfo::class.java).also {
                shadowOf(it).setSignatures(arrayOf(Signature(byteArrayOf(1, 2, 3, 4))))
            }
        }
        shadowOf(app.packageManager).installPackage(installed)
        shadowOf(app.packageManager).setPackagesForUid(12346, installed.packageName)
        caller = requireNotNull(ControlAccess.caller(app, 12346))
    }

    @Test fun retiredConsentHelpersCannotIssueOrFinishApproval() {
        assertNull(ControlAccess.consent(app, caller))
        for (token in listOf(null, "", "old-consent-token")) {
            assertNull(ControlAccess.pendingCaller(app, token))
            assertFalse(ControlAccess.finish(app, token, ControlAccess.Scope.MANAGE))
            assertFalse(ControlAccess.finish(app, token, null))
        }
        assertFalse(ControlAccess.hasGrant(app, caller))
        assertNull(ControlAccess.dispatchManagement(app, caller) { fail("Retired consent authorized an effect") })
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun resolvedIdentityAndApprovalPresentationRowCannotDispatch() {
        // An app presentation row carries an opaque revocation key, never executable authority.
        // This does not construct an SDK approval or pretend that consent was granted.
        val row = ControlAccess.Client(
            caller.copy(approvalKey = "opaque-row-key"), "V2 client", ControlAccess.Scope.MANAGE,
            scopeNames = listOf(PluginTool.SETTINGS.wireName, PluginTool.SET_THEME.wireName),
        )
        for (identity in listOf(caller, row.caller)) {
            assertNull(identity.authorization)
            assertNull(ControlAccess.checkedScope(app, identity))
            assertFalse(ControlAccess.hasGrant(app, identity))
            assertNull(ControlAccess.dispatchManagement(app, identity) { fail("Identity authorized an effect") })
            assertFalse(ControlAccess.deliverIfGranted(app, identity) { fail("Identity authorized delivery") })
        }
    }

    @Test fun explicitGateIsRecheckedAtEachDispatchInsteadOfCachingScope() {
        // Exercise the app's explicit gate seam, not a fabricated McpCall or SDK approval.
        var allowed = true
        val events = mutableListOf<String>()
        val admitted = caller.copy(authorization = ControlAuthorization {
            events += "check"
            if (!allowed) throw SecurityException("Authorization retired")
        })
        assertEquals(ControlAccess.Scope.MANAGE, ControlAccess.checkedScope(app, admitted))
        allowed = false
        assertNull(ControlAccess.dispatchManagement(app, admitted) { events += "stale effect" })
        allowed = true
        assertEquals("completed", ControlAccess.dispatchManagement(app, admitted) {
            events += "effect"
            "completed"
        })
        allowed = false
        assertFalse(ControlAccess.deliverIfGranted(app, admitted) { events += "stale delivery" })
        assertEquals(listOf("check", "check", "check", "effect", "check"), events)
    }

    @Test fun authorizationStorageFailureNeverExecutesAnEffectOrDeliversAResult() {
        val failure = SQLiteException("Authorization storage unavailable")
        var checks = 0
        var effects = 0
        val admitted = caller.copy(authorization = ControlAuthorization {
            checks++
            throw failure
        })
        assertNull(ControlAccess.scope(app, admitted))
        assertFalse(ControlAccess.hasGrant(app, admitted))
        assertSame(failure, assertThrows(SQLiteException::class.java) {
            ControlAccess.checkedScope(app, admitted)
        })
        assertSame(failure, assertThrows(SQLiteException::class.java) {
            ControlAccess.dispatchManagement(app, admitted) { effects++ }
        })
        assertSame(failure, assertThrows(SQLiteException::class.java) {
            ControlAccess.deliverIfGranted(app, admitted) { effects++ }
        })
        assertEquals(5, checks)
        assertEquals(0, effects)
    }
}
