package app.smallthingz.injector

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.Context
import org.json.JSONObject

/** Uses the same eligible launcher activities as activity-selection UI. */
internal fun readControlLauncherTargets(context: Context, args: JSONObject): JSONObject =
    readControlLauncherTargets(args) { context.launcherTargets() }

/** One inventory read per page; failures must not masquerade as an empty inventory. */
internal fun readControlLauncherTargets(
    args: JSONObject,
    load: () -> List<LauncherTarget>,
): JSONObject {
    val query = args.optString("query", "")
    val targets = load().sortedWith(
        compareBy(String.CASE_INSENSITIVE_ORDER) { target: LauncherTarget -> target.app.label }
            .thenBy { it.app.packageName }
            .thenBy { it.component.flattenToString() }
            .thenBy { it.app.label },
    ).distinctBy { it.component.flattenToString() }.filter {
        it.app.label.contains(query, ignoreCase = true) ||
            it.app.packageName.contains(query, ignoreCase = true) ||
            it.component.flattenToString().contains(query, ignoreCase = true)
    }
    return controlPage(targets, args) { target ->
        var label = target.app.label.take(512)
        if (label.lastOrNull()?.isHighSurrogate() == true) label = label.dropLast(1)
        JSONObject()
            .put("component", target.component.flattenToString())
            .put("package_name", target.app.packageName)
            .put("label", label)
            .put("label_truncated", label.length < target.app.label.length)
            .also {
                // controlPage admits its first row even above its soft byte budget. Keep that
                // row small enough for both MCP representations; never shorten an identity.
                check(it.toString().toByteArray(Charsets.UTF_8).size <= 12 * 1024) {
                    "Launcher target metadata is too large."
                }
            }
    }
}
internal data class LauncherApp(val packageName: String, val label: String)
private val packageNamePattern = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)*")

private fun validPackageName(name: String) = name.length in 1..255 && packageNamePattern.matches(name)

internal data class LauncherTarget(val app: LauncherApp, val component: ComponentName) {
    fun intent(): Intent = Intent.makeMainActivity(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

@Suppress("DEPRECATION")
internal fun Context.launcherTargets(packageName: String? = null): List<LauncherTarget> {
    val manager = packageManager
    val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName)
    return manager.queryIntentActivities(query, 0).mapNotNull { resolved ->
        val activity = resolved.activityInfo ?: return@mapNotNull null
        val target = activity.packageName
        val permission = activity.permission
        if (!validPackageName(target) || (packageName != null && target != packageName) ||
            !activity.exported || !activity.enabled || !activity.applicationInfo.enabled ||
            (permission != null && checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED)
        ) return@mapNotNull null
        LauncherTarget(LauncherApp(target, resolved.loadLabel(manager).toString()), ComponentName(target, activity.name))
    }
}
