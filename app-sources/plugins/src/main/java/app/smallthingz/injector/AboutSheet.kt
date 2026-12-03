package app.smallthingz.injector

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import smallthingz.ui.injector.InjectAboutDetails
import smallthingz.ui.injector.InjectProductTopBar
import smallthingz.ui.injector.InjectTheme

/** Supplies Inject's content and link action; the shared header owns the top panel's lifetime. */
internal fun showAboutSheet(topBar: InjectProductTopBar, theme: InjectTheme,
    restoredScrollPosition: Int = 0): Boolean {
    val context = topBar.context
    val appName = context.getString(R.string.injector_app_name)
    val paneLabel = context.getString(R.string.about_sheet_title, appName)
    val details = InjectAboutDetails(
        name = appName,
        version = context.getString(R.string.about_sheet_version, installedVersionName(context).orEmpty()),
        repositoryTitle = context.getString(R.string.about_sheet_repository),
        repositoryLabel = context.getString(R.string.about_sheet_repository_detail),
        repositoryError = "No browser is available to open GitHub.",
        paneLabel = paneLabel,
    )
    return topBar.openAbout(
        theme = theme,
        details = details,
        paneLabel = paneLabel,
        openRepository = {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/SmallThingz/Injector")))
                true
            } catch (_: ActivityNotFoundException) {
                false
            }
        },
        restoredScrollPosition = restoredScrollPosition,
    )
}

private fun installedVersionName(context: Context): String? = if (Build.VERSION.SDK_INT >= 33) {
    context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0)).versionName
} else {
    @Suppress("DEPRECATION")
    context.packageManager.getPackageInfo(context.packageName, 0).versionName
}
