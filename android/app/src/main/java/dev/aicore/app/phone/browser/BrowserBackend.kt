package dev.aicore.app.phone.browser

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri

internal data class InstalledBrowser(val packageName: String, val label: String) {
    fun icon(context: Context): Drawable? = runCatching {
        context.packageManager.getApplicationIcon(packageName)
    }.getOrNull()
}

internal object BrowserBackend {
    const val BUILT_IN = ""
    private const val KEY = "browser_backend_package"
    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)+")

    private val chromiumPackages = setOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "com.google.android.apps.chrome",
        "org.chromium.chrome",
        "com.brave.browser",
        "com.brave.browser_beta",
        "com.brave.browser_nightly",
        // Microsoft documents Android Edge CDP; attachment still verifies the package and endpoint.
        "com.microsoft.emmx",
        "com.microsoft.emmx.beta",
        "com.microsoft.emmx.dev",
        "com.microsoft.emmx.canary",
    )

    private val chromiumActivities = setOf(
        "org.chromium.chrome.browser.ChromeTabbedActivity",
        "org.chromium.chrome.browser.document.ChromeLauncherActivity",
    )

    fun isChromiumCandidate(packageName: String, activityName: String?, targetActivity: String? = null): Boolean {
        if (!isPackageName(packageName)) return false
        // Upstream browser activities identify Chromium forks with a different application ID.
        // The selected package must still expose a verified CDP browser endpoint at attachment.
        return packageName in chromiumPackages || activityName in chromiumActivities || targetActivity in chromiumActivities
    }

    fun isPackageName(value: String): Boolean = value.length <= 255 && value.matches(packagePattern)

    fun read(preferences: SharedPreferences): String = preferences.getString(KEY, BUILT_IN)
        ?.takeIf(::isPackageName) ?: BUILT_IN

    fun write(editor: SharedPreferences.Editor, packageName: String): SharedPreferences.Editor {
        require(packageName == BUILT_IN || isPackageName(packageName))
        return editor.putString(KEY, packageName)
    }

    fun installed(context: Context): List<InstalledBrowser> = installed(context, chromiumOnly = false)

    /** Package-change advisory only. The original owner checks its last
     * accepted catalog/selected package first; a newly eligible external
     * HTTPS handler can then be recognized without a global catalog scan.
     * null means lookup failed; the owner may request an actual fresh catalog. */
    fun publicBrowserPackage(context: Context, packageName: String): Boolean? {
        if (!isPackageName(packageName) || packageName == context.packageName) return false
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://browser-selection.invalid/"))
            .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(packageName)
        return runCatching {
            context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).any {
                val a = it.activityInfo
                a != null && a.packageName == packageName && a.exported && a.enabled && a.applicationInfo.enabled
            }
        }.getOrNull()
    }

    fun openPublicHttps(activity: Activity, packageName: String?, address: String, admitted: () -> Boolean): Boolean {
        if (packageName == null || !isPackageName(packageName) || packageName == activity.packageName) return false
        val url = runCatching { java.net.URI(address) }.getOrNull() ?: return false
        if (url.scheme != "https" || url.host == null || url.rawUserInfo != null) return false
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage(packageName)
        return runCatching {
            openResolvedBrowser(packageName, admitted, resolve = {
                if (installed(activity).none { it.packageName == packageName }) return@openResolvedBrowser null
                val handler = activity.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
                handler?.takeIf { it.exported && it.enabled && it.applicationInfo.enabled }?.let {
                    if (it.packageName == packageName) intent.setClassName(packageName, it.name)
                    it.packageName
                }
            }, open = { activity.startActivity(intent) })
        }.getOrDefault(false)
    }

    fun chromiumCandidates(context: Context): List<InstalledBrowser> = installed(context, chromiumOnly = true)

    private fun installed(context: Context, chromiumOnly: Boolean): List<InstalledBrowser> {
        val pm = context.packageManager
        val view = Intent(Intent.ACTION_VIEW, Uri.parse("https://browser-selection.invalid/"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        return pm.queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY)
            .asSequence()
            .mapNotNull { it.activityInfo }
            .filter { it.exported && it.enabled && it.applicationInfo.enabled }
            .filter {
                it.packageName != context.packageName && isPackageName(it.packageName) &&
                    (!chromiumOnly || isChromiumCandidate(it.packageName, it.name, it.targetActivity))
            }
            .map { it.applicationInfo }
            .distinctBy { it.packageName }
            .map { InstalledBrowser(it.packageName,
                runCatching { it.loadLabel(pm).toString() }.getOrDefault(it.packageName).ifBlank { it.packageName }) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { browser: InstalledBrowser -> browser.label }
                .thenBy { it.packageName })
            .toList()
    }
}

/** Resolve and launch synchronously from the focused Activity; recheck authority after package lookup. */
internal fun openResolvedBrowser(packageName: String, admitted: () -> Boolean, resolve: () -> String?, open: () -> Unit): Boolean {
    if (!admitted() || resolve() != packageName || !admitted()) return false
    open()
    return true
}
