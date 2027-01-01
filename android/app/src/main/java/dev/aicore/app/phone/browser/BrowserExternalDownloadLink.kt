package dev.aicore.app.phone.browser

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.graphics.drawable.Drawable
import dev.aicore.app.R

internal fun browserShareLinkIntent(address: String): Intent? =
    browserContextLinkAddress(address)?.let { link ->
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
    }

internal enum class BrowserDownloadEntry { WEBVIEW, CONTEXT_LINK }

/** A link menu already offers a distinct external handoff action. Its
 * built-in action must not reopen the WebView download-method chooser. */
internal fun routeBrowserDownloadMenu(entry: BrowserDownloadEntry, hasExternal: () -> Boolean,
    builtIn: () -> Unit, choose: () -> Unit) {
    if (entry == BrowserDownloadEntry.CONTEXT_LINK || !hasExternal()) builtIn() else choose()
}

/**
 * Android has no universal download-manager protocol. Discover actual compatible
 * activities, select one explicitly, review the exact URL and recheck the selected
 * activity before handoff. No cookies, authorization, referrer, user-agent or grants.
 */
internal class BrowserExternalDownloadLink private constructor(val reviewedAddress: String, private val mime: String,
    private val proposedName: String? = null) {
    internal enum class Protocol { TYPED_VIEW, URL_VIEW, TEXT_SEND }
    internal data class Target(val component: ComponentName, val label: String, val protocol: Protocol) {
        // Presentation only; launch admission never depends on a drawable.
        fun applicationIcon(context: Context): Drawable? =
            runCatching { context.packageManager.getApplicationIcon(component.packageName) }.getOrNull()
    }
    private var consumed = false

    companion object {
        // Used only for local resolution of broadly compatible download activities.
        fun installedTargets(context: Context) =
            BrowserExternalDownloadLink("https://example.invalid/download", "application/octet-stream").targets(context)

        fun from(request: BrowserDownloadRequest): BrowserExternalDownloadLink? {
            val address = browserContextLinkAddress(request.url.toASCIIString()) ?: return null
            return BrowserExternalDownloadLink(address, request.mimeType,
                request.name.takeUnless { it.isBlank() || it.equals("download", ignoreCase = true) })
        }
    }

    val hasQuery: Boolean get() = Uri.parse(reviewedAddress).encodedQuery != null
    fun reviewDetail(localizedWarning: String): String = "$reviewedAddress\n\n$localizedWarning"

    private fun intent(protocol: Protocol): Intent = when (protocol) {
        Protocol.TYPED_VIEW -> Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(reviewedAddress), mime)
        Protocol.URL_VIEW -> Intent(Intent.ACTION_VIEW, Uri.parse(reviewedAddress))
        Protocol.TEXT_SEND -> Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, reviewedAddress)
    }

    /** Only our compatible MyDL receiver defines EXTRA_TITLE as a suggested
     * download filename. Other apps still receive exactly the URL/MIME. */
    private fun selectedIntent(target: Target): Intent = intent(target.protocol).setComponent(target.component).apply {
        if (target.component.packageName == "app.itsmesamey.mydl" && proposedName != null)
            putExtra(Intent.EXTRA_TITLE, proposedName)
    }

    @Suppress("DEPRECATION")
    internal fun targets(context: Context): List<Target> {
        val manager = context.packageManager
        return Protocol.entries.flatMap { protocol ->
            runCatching { manager.queryIntentActivities(intent(protocol), PackageManager.MATCH_DEFAULT_ONLY) }
                .getOrDefault(emptyList()).mapNotNull { resolved ->
                    val info = resolved.activityInfo ?: return@mapNotNull null
                    if (info.packageName == context.packageName || info.packageName == "android" ||
                        !info.enabled || !info.exported || !info.applicationInfo.enabled ||
                        (info.permission != null && context.checkSelfPermission(info.permission) != PackageManager.PERMISSION_GRANTED))
                        return@mapNotNull null
                    val app = runCatching { info.applicationInfo.loadLabel(manager).toString() }
                        .getOrDefault(info.packageName)
                    Target(ComponentName(info.packageName, info.name), app, protocol)
                }
        }.distinctBy { it.component }.sortedWith(compareBy(
            { it.protocol.ordinal }, { it.label.lowercase(java.util.Locale.ROOT) }, { it.component.flattenToString() }))
    }

    @Synchronized
    internal fun reviewedIntent(context: Context, target: Target, exactDisplayedAddress: String, ownerAdmits: () -> Boolean): Intent? {
        if (consumed || exactDisplayedAddress != reviewedAddress) return null
        consumed = true
        if (!ownerAdmits() || targets(context).none { it.component == target.component && it.protocol == target.protocol } ||
            !ownerAdmits()) return null
        return selectedIntent(target)
    }

    internal enum class ConfiguredDispatch { STARTED, MISSING, RETIRED, FAILED }

    /** The explicit Settings choice is the authorization to send future links
     * to this exact component. Resolve from the real request now, not a stale
     * generic settings probe. No chooser, confirmation, or credential headers. */
    @Synchronized
    internal fun dispatchConfigured(context: Context, selected: ComponentName,
        ownerAdmits: () -> Boolean, launch: (Intent) -> Unit): ConfiguredDispatch {
        if (consumed || !ownerAdmits()) return ConfiguredDispatch.RETIRED
        val target = targets(context).firstOrNull { it.component == selected }
        if (!ownerAdmits()) return ConfiguredDispatch.RETIRED
        if (target == null) return ConfiguredDispatch.MISSING
        consumed = true
        return try {
            launch(selectedIntent(target))
            ConfiguredDispatch.STARTED
        } catch (_: android.content.ActivityNotFoundException) {
            ConfiguredDispatch.FAILED
        } catch (_: SecurityException) {
            ConfiguredDispatch.FAILED
        }
    }

    fun launchReviewed(activity: Activity, target: Target, exactDisplayedAddress: String, ownerAdmits: () -> Boolean): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        val intent = reviewedIntent(activity, target, exactDisplayedAddress, ownerAdmits) ?: return false
        return runCatching {
            activity.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}

/** A device-local choice. Never persist a download URL or silently substitute another activity. */
internal class BrowserDownloadPreference(private val preferences: SharedPreferences) {
    private val key = "browser_download_handler"
    val builtIn get() = preferences.getString(key, null) == "internal"
    val component get() = preferences.getString(key, null)?.let(ComponentName::unflattenFromString)
    fun ask() = preferences.edit().remove(key).apply()
    fun useControl() = preferences.edit().putString(key, "internal").apply()
    fun use(target: BrowserExternalDownloadLink.Target) =
        preferences.edit().putString(key, target.component.flattenToString()).apply()

    /** A saved package is insufficient: the exact compatible activity must still exist. */
    fun label(context: Context): String {
        if (builtIn) return context.getString(R.string.browser_download_builtin)
        if (component == null) return context.getString(R.string.browser_download_ask)
        return resolve(BrowserExternalDownloadLink.installedTargets(context))?.label
            ?: context.getString(R.string.browser_download_ask)
    }

    /** Reject a chooser row whose exact component/protocol disappeared after opening. */
    fun useInstalled(context: Context, chosen: BrowserExternalDownloadLink.Target): Boolean {
        val current = BrowserExternalDownloadLink.installedTargets(context).firstOrNull {
            it.component == chosen.component && it.protocol == chosen.protocol
        } ?: return false
        use(current)
        return true
    }

    fun resolve(targets: List<BrowserExternalDownloadLink.Target>): BrowserExternalDownloadLink.Target? {
        val saved = component ?: return null
        return targets.firstOrNull { it.component == saved }
    }
}
