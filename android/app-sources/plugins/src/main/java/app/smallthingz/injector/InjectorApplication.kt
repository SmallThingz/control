package app.smallthingz.injector

import android.app.Application

/** Standalone entry point; embedded applications install [PluginHost] themselves. */
class InjectorApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        PluginHost.installStandalone(this)
    }
}
