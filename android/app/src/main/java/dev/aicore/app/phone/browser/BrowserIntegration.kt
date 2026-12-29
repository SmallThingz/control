package dev.aicore.app.phone.browser

import android.app.Activity
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneActivity

/** Accept web links only. Do not pass through caller grants, extras, selectors or components. */
class BrowserLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == Intent.ACTION_VIEW) {
            val incoming = intent
            val raw = incoming.dataString
            val address = browserLink(raw)
            setIntent(retainedBrowserIntent(incoming, address))
            if (address != null) {
                startActivity(Intent(this, PhoneActivity::class.java)
                    .setAction(Intent.ACTION_VIEW).setData(Uri.parse(address))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            } else if (BrowserIncomingLink.redactIntent(raw)) {
                Toast.makeText(this, R.string.browser_incoming_auth_link_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
        finish()
    }
}

internal fun browserLink(raw: String?): String? {
    if (raw == null || raw.length > BrowserAddress.MAX_RETAINED_ADDRESS_CHARS || raw.any(Char::isISOControl)) return null
    // An incoming browser action must never deliver a local authorization
    // callback. In particular don't transform it into an ordinary HTTPS URL.
    if (incomingLocalOAuthCallback(raw)) return null
    // Preserve existing ordinary HTTPS upgrade, but do not silently rewrite
    // the provider's authorization request.
    val url = if (raw.startsWith("http://", true)) "https://" + raw.substring(7) else raw
    if (raw != url && (incomingGoogleAuthorizationEndpoint(raw) ||
            explicitOAuthAuthorizationEndpoint(url) || genericLoopbackAuthorization(url))) return null
    return BrowserAddress.restorableUrl(url)
}

internal fun Activity.chooseDefaultBrowser(): Boolean {
    if (Build.VERSION.SDK_INT >= 29) {
        val roles = getSystemService(RoleManager::class.java)
        if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_BROWSER) &&
            !roles.isRoleHeld(RoleManager.ROLE_BROWSER) &&
            runCatching { startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_BROWSER), 4851) }.isSuccess
        ) return true
    }
    return runCatching { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }.isSuccess
}

private const val CREDENTIAL_PROVIDER_SETTINGS = "android.settings.CREDENTIAL_PROVIDER"

// Some Android versions accept only the unscoped credential-provider settings
// action. Account sync settings is unrelated and must not report false success.
internal fun openCredentialProviderSettings(
    packageName: String,
    launch: (action: String, targetPackage: String?) -> Boolean,
): Boolean = launch(CREDENTIAL_PROVIDER_SETTINGS, packageName) ||
    launch(CREDENTIAL_PROVIDER_SETTINGS, null)

internal fun Activity.chooseBrowserCredentials(): Boolean =
    openCredentialProviderSettings(packageName) { action, targetPackage ->
        val intent = Intent(action)
        if (targetPackage != null) intent.data = Uri.fromParts("package", targetPackage, null)
        try {
            startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
