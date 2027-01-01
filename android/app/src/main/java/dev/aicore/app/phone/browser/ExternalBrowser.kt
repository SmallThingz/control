package dev.aicore.app.phone.browser

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import dev.aicore.app.R

/** Preserve the ACTION_VIEW shortcut semantics without copying any raw
 * unsupported/sensitive Intent data, extras, ClipData, or selector. */
internal fun retainedBrowserIntent(incoming: Intent, normalized: String?, retainedResponse: Boolean = false): Intent =
    if (BrowserIncomingLink.mayRetainOrdinaryIntent(incoming.dataString, normalized, retainedResponse)) incoming
    else Intent(Intent.ACTION_VIEW)

internal fun openInExternalBrowser(context: Context, address: String): Boolean {
    val url = BrowserAddress.navigationUri(address)?.toASCIIString() ?: return false
    return launchInExternalBrowser(context, url)
}

/** Exact one-shot authorization entry from the explicit user review. */
internal fun openGoogleAuthorizationInExternalBrowser(context: Context, address: String): Boolean {
    if (!validGoogleOAuthAuthorizationEntry(address)) return false
    return launchInExternalBrowser(context, address)
}

private fun externalBrowserChoices(context: Context, url: String): List<Intent> {
    // A hostless web intent finds general browsers without selecting a site-specific app link.
    val probe = Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
    val browsers = context.packageManager.queryIntentActivities(probe,
        PackageManager.MATCH_ALL or PackageManager.MATCH_DEFAULT_ONLY)
        .mapNotNull { it.activityInfo }
        .filter { it.exported && it.packageName != context.packageName }
        .distinctBy { it.packageName }
        .map { ComponentName(it.packageName, it.name) }
    val target = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
    return browsers.map { Intent(target).setComponent(it) }
}

/** One Share affordance also offers explicit external browsers. */
internal fun browserPageShareChooser(context: Context, address: String): Intent? {
    val share = browserShareLinkIntent(address) ?: return null
    val url = BrowserAddress.navigationUri(address)?.toASCIIString() ?: return null
    val choices = externalBrowserChoices(context, url)
    return Intent.createChooser(share, context.getString(R.string.browser_download_share_link)).apply {
        if (choices.isNotEmpty()) putExtra(Intent.EXTRA_ALTERNATE_INTENTS, choices.toTypedArray())
    }
}

private fun launchInExternalBrowser(context: Context, url: String): Boolean {
    val choices = externalBrowserChoices(context, url)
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

internal fun browserExternalLink(address: String): BrowserExternalLink? {
    if (address.length > 16384 || address.any(Char::isISOControl)) return null
    val parsed = if (address.startsWith("intent://")) {
        try {
            Intent.parseUri(address, Intent.URI_INTENT_SCHEME)
        } catch (_: java.net.URISyntaxException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
    } else return browserExternalTarget(Intent.ACTION_VIEW, address, null)?.let { BrowserExternalLink(it, playStoreFallback(it.address)) }

    val target = browserExternalTarget(parsed.action ?: Intent.ACTION_VIEW, parsed.dataString, parsed.getPackage())
    val fallback = browserExternalFallback(parsed.getStringExtra("browser_fallback_url"))
        ?: playStoreFallback(target?.address)
    return BrowserExternalLink(target, fallback).takeIf { target != null || fallback != null }
}

internal enum class BrowserExternalLaunch { OPENED, NO_APP, PERMISSION_DENIED }

internal fun openExternalLink(context: Context, target: BrowserExternalTarget): BrowserExternalLaunch {
    // Rebuild rather than forwarding parsed flags, extras, components, categories, or selectors.
    val intent = Intent(target.action, Uri.parse(target.address)).addCategory(Intent.CATEGORY_BROWSABLE)
        .setPackage(target.packageName)
    return try {
        context.startActivity(intent)
        BrowserExternalLaunch.OPENED
    } catch (_: ActivityNotFoundException) {
        BrowserExternalLaunch.NO_APP
    } catch (_: SecurityException) {
        BrowserExternalLaunch.PERMISSION_DENIED
    }
}
