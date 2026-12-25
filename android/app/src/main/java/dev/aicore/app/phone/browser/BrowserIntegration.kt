package dev.aicore.app.phone.browser

import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import dev.aicore.app.phone.PhoneActivity

/** Accept web links only. Do not pass through caller grants, extras, selectors or components. */
class BrowserLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == Intent.ACTION_VIEW) {
            browserLink(intent.dataString)?.let { address ->
                startActivity(Intent(this, PhoneActivity::class.java)
                    .setAction(Intent.ACTION_VIEW).setData(Uri.parse(address))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        }
        finish()
    }
}

internal fun browserLink(raw: String?): String? {
    if (raw == null || raw.length > BrowserAddress.MAX_RETAINED_ADDRESS_CHARS || raw.any(Char::isISOControl)) return null
    // Control's renderer never sends cleartext requests.
    val url = if (raw.startsWith("http://", true)) "https://" + raw.substring(7) else raw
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

internal fun Activity.chooseBrowserCredentials(): Boolean {
    val target = Uri.fromParts("package", packageName, null)
    return listOf(
        Intent("android.settings.CREDENTIAL_PROVIDER", target),
        Intent("android.settings.CREDENTIAL_PROVIDER"),
        Intent(Settings.ACTION_SYNC_SETTINGS),
    ).any { runCatching { startActivity(it) }.isSuccess }
}
