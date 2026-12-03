package dev.aicore.app.phone

import android.app.Application
import android.content.Context
import android.webkit.WebView
import app.smallthingz.injector.PluginHost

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
        if (getProcessName() != packageName) return
        IntegrationReviewNotifications.initialize(this)
        // Observe the complete Activity lifetime before deciding that process UI is hidden.
        AgentRequestUiResources.installFromApplicationCreate(this)
        PersonalAppsNative.installReviewLifetime(this)
        PluginHost.install(this, PhoneTheme::mode) { activity ->
            // Admission runs during onCreate, before the candidate window can own focus.
            LocalApps.isEnabled(this) && activity.phoneActionUnlocked()
        }
    }
}
