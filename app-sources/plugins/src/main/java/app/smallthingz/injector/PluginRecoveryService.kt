package app.smallthingz.injector

import android.app.Service
import android.content.Intent

/** Transient package-update bootstrap. Existing session services own any lasting foreground work. */
class PluginRecoveryService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (PluginRecoveryCoordinator.stop(this, intent)) {
            if (!PluginRecoveryCoordinator.recovering(this)) stopSelf()
            return if (PluginRecoveryCoordinator.recovering(this)) START_STICKY else START_NOT_STICKY
        }
        if (intent != null && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            if (PluginRecoveryCoordinator.recovering(this)) return START_STICKY
            stopSelf(startId)
            return START_NOT_STICKY
        }
        PluginRecoveryCoordinator.begin(this) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return if (PluginRecoveryCoordinator.recovering(this)) START_STICKY else START_NOT_STICKY
    }
    override fun onDestroy() {
        PluginRecoveryCoordinator.detached(this)
        super.onDestroy()
    }
    override fun onBind(intent: Intent?) = null
}
