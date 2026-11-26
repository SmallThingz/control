package dev.aicore.app.phone

import android.app.Application

class ControlApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Observe the complete Activity lifetime before deciding that process UI is hidden.
        AgentRequestUiResources.installFromApplicationCreate(this)
    }
}
