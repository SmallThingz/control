package app.smallthingz.injector

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Register non-exported for the system's protected MY_PACKAGE_REPLACED broadcast only. */
class PluginRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        try {
            if (PluginRecoveryCoordinator.hasDesiredSessions(context)) {
                // Request synchronously while the broadcast's FGS exception is valid.
                context.startForegroundService(Intent(context, PluginRecoveryService::class.java)
                    .setAction(Intent.ACTION_MY_PACKAGE_REPLACED))
            }
            // Periodic-only plugins already have persisted JobScheduler jobs. No keepalive is
            // installed for them, and zero enabled/desired plugins need no background service.
        } catch (failure: Exception) {
            Log.w("InjectorRecovery", "Package recovery could not start", failure)
        }
    }
}
