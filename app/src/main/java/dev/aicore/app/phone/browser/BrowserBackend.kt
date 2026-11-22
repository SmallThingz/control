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

    fun isPackageName(value: String): Boolean = value.length <= 255 && value.matches(packagePattern)

    fun read(preferences: SharedPreferences): String = preferences.getString(KEY, BUILT_IN)
        ?.takeIf(::isPackageName) ?: BUILT_IN

    fun write(editor: SharedPreferences.Editor, packageName: String): SharedPreferences.Editor {
        require(packageName == BUILT_IN || isPackageName(packageName))
        return editor.putString(KEY, packageName)
    }

    fun installed(context: Context): List<InstalledBrowser> {
        val pm = context.packageManager
        val view = Intent(Intent.ACTION_VIEW, Uri.parse("https://browser-selection.invalid/"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        return pm.queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY)
            .asSequence()
            .map { it.activityInfo }
            .filter { it.exported && it.enabled && it.applicationInfo.enabled }
            .map { it.applicationInfo }
            .filter { it.packageName != context.packageName && isPackageName(it.packageName) }
            .distinctBy { it.packageName }
            .map { InstalledBrowser(it.packageName, it.loadLabel(pm).toString().ifBlank { it.packageName }) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { browser: InstalledBrowser -> browser.label }
                .thenBy { it.packageName })
            .toList()
    }
}
