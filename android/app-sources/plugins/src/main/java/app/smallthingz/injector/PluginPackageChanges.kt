package app.smallthingz.injector

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import java.lang.ref.WeakReference

/** Hints only: the plugin's full current-user inventory remains authoritative. */
internal object PluginPackageChanges {
    private val registeredApplications = ArrayList<WeakReference<Context>>()

    fun register(context: Context) {
        val app = context.applicationContext
        synchronized(registeredApplications) {
            registeredApplications.removeAll { it.get() == null }
            if (registeredApplications.any { it.get() === app }) return
            registerApplication(app)
            // A failed platform registration must remain retryable. Never retain an application here.
            registeredApplications.add(WeakReference(app))
        }
    }

    private fun registerApplication(app: Context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (!acceptsPackageHint(intent.action, intent.data?.scheme, intent.data?.schemeSpecificPart,
                        intent.getBooleanExtra(Intent.EXTRA_REPLACING, false))) return
                val pending = goAsync()
                DeviceTweaks.worker.execute {
                    try { catchUp(app) } finally { pending.finish() }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(receiver, filter)
    }

    fun catchUp(context: Context) {
        try {
            for (plugin in PluginStore(context).list()) reconcile(context, plugin)
        } catch (error: Exception) {
            android.util.Log.w("PluginPackageChanges", "Could not schedule package refresh", error)
        }
    }

    /** Call after publication, outside runtime/grant locks. Scheduling failure cannot undo publication. */
    fun reconcile(context: Context, plugin: InstalledPlugin) {
        try {
            val store = PluginStore(context)
            val current = store.get(plugin.manifest.id)?.takeIf { it.manifest.triggers.packageChanges &&
                store.allowsRefresh(it, plugin.installationId) } ?: return
            schedulePackageRefreshes(listOf(current), oneShot = { PluginJobService.packageChanged(context, it) }, periodic = { before ->
                // Re-read after scheduling: an old receiver snapshot must not replace a new generation's job.
                store.get(before.manifest.id)?.takeIf { it.manifest.triggers.packageChanges &&
                    store.allowsRefresh(it, before.installationId) }?.let { PluginJobService.ensureInterval(context, it) }
            }, failed = { android.util.Log.w("PluginPackageChanges", "Could not schedule plugin refresh", it) })
        } catch (error: Exception) {
            android.util.Log.w("PluginPackageChanges", "Could not reconcile plugin refresh", error)
        }
    }
}
