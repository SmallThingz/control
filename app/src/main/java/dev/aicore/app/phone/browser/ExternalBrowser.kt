package dev.aicore.app.phone.browser

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import dev.aicore.app.R

internal fun openInExternalBrowser(context: Context, address: String): Boolean {
    val url = BrowserAddress.navigationUri(address)?.toASCIIString() ?: return false
    // A hostless web intent finds general browsers without selecting a site-specific app link.
    val probe = Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
    val browsers = context.packageManager.queryIntentActivities(probe,
        PackageManager.MATCH_ALL or PackageManager.MATCH_DEFAULT_ONLY)
        .mapNotNull { it.activityInfo }
        .filter { it.exported && it.packageName != context.packageName }
        .distinctBy { it.packageName }
        .map { ComponentName(it.packageName, it.name) }
    val target = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
    val choices = browsers.map { Intent(target).setComponent(it) }
    val firstChoice = choices.firstOrNull() ?: return false
    val launch = if (choices.size == 1) firstChoice else {
        Intent.createChooser(firstChoice, context.getString(R.string.browser_open_in_another_browser))
            .putExtra(Intent.EXTRA_ALTERNATE_INTENTS, choices.drop(1).toTypedArray())
    }
    return try {
        context.startActivity(launch)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
