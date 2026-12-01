package dev.aicore.app.phone

import android.app.Application
import android.content.Context
import android.webkit.WebView

class ControlApplication : Application() {
    private var browserAppsProcess = false

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        browserAppsProcess = getProcessName() == "${base.packageName}:browser_apps"
        // Choose the WebView profile before Android initializes any content providers.
        if (browserAppsProcess) WebView.setDataDirectorySuffix("browser_apps")
    }

    override fun onCreate() {
        super.onCreate()
        // Only the primary process owns the session and its review notifications.
        if (browserAppsProcess) return
        IntegrationReviewNotifications.initialize(this)
        // Observe the complete Activity lifetime before deciding that process UI is hidden.
        AgentRequestUiResources.installFromApplicationCreate(this)
    }
}
