package dev.aicore.app.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

internal class BatteryOptimizationAccess(
    private val readExemption: () -> Boolean?,
    private val openRequest: () -> Boolean,
    private val openSettings: () -> Boolean,
) {
    fun exempt(): Boolean? = readExemption()

    // Android returns no grant result for this intent. Re-read the platform when Control resumes.
    fun open(): Boolean = (exempt() == false && openRequest()) || openSettings()

    companion object {
        fun forApp(context: Context, launch: (Intent) -> Boolean) = BatteryOptimizationAccess(
            readExemption = {
                runCatching {
                    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName)
                }.getOrNull()
            },
            openRequest = {
                val app = Uri.fromParts("package", context.packageName, null)
                launch(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app))
            },
            openSettings = { launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
        )
    }
}
