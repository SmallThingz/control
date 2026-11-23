package dev.aicore.app.phone.browser

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri

internal data class InstalledBrowser(val packageName: String, val label: String)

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
    )

    private val chromiumActivities = setOf(
        "org.chromium.chrome.browser.ChromeTabbedActivity",
        "org.chromium.chrome.browser.document.ChromeLauncherActivity",
    )

    fun isChromiumCandidate(packageName: String, activityName: String?, targetActivity: String? = null): Boolean {
        if (!isPackageName(packageName)) return false
        // Opera's Android browser socket and browser-level CDP compatibility are unverified.
        if (packageName == "com.opera" || packageName.startsWith("com.opera.")) return false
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

    fun chromiumCandidates(context: Context): List<InstalledBrowser> = installed(context, chromiumOnly = true)

    private fun installed(context: Context, chromiumOnly: Boolean): List<InstalledBrowser> {
        val pm = context.packageManager
        val probe = if (chromiumOnly) Uri.fromParts("https", "", null)
            else Uri.parse("https://browser-selection.invalid/")
        val view = Intent(Intent.ACTION_VIEW, probe)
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
            .map { InstalledBrowser(it.packageName, it.loadLabel(pm).toString().ifBlank { it.packageName }) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { browser: InstalledBrowser -> browser.label }
                .thenBy { it.packageName })
            .toList()
    }
}
