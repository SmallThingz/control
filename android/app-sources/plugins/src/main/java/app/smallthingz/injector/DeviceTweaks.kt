package app.smallthingz.injector

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import java.util.concurrent.Executors

internal object DeviceTweaks {
    val worker = Executors.newSingleThreadExecutor()

    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("injector", Context.MODE_PRIVATE)

    fun controller(context: Context): Tweaks = Tweaks(object : SystemValues {
        override fun read(tweak: Tweak) = Settings.System.getString(context.contentResolver, tweak.key)
        override fun write(tweak: Tweak, value: String?): Boolean {
            check(Settings.System.canWrite(context)) { "System settings access is needed." }
            return Settings.System.putString(context.contentResolver, tweak.key, value)
        }
    }, object : ChangeJournal {
        private val preferences = prefs(context)

        override fun read(tweak: Tweak): Change? {
            val applied = preferences.getString("${tweak.key}.applied", null) ?: return null
            return Change(preferences.getString("${tweak.key}.before", null), applied)
        }

        override fun save(tweak: Tweak, change: Change?): Boolean = preferences.edit()
            .putString("${tweak.key}.before", change?.before)
            .putString("${tweak.key}.applied", change?.applied)
            .commit()
    })
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = DeviceTweaks.prefs(context)
        val pending = goAsync()
        DeviceTweaks.worker.execute {
            try {
                runCatching { PluginJobService.onBoot(context.applicationContext) }.onFailure {
                    android.util.Log.w("BootReceiver", "Could not schedule plugin boot triggers", it)
                }
                if (!prefs.getBoolean("boot_check", false)) return@execute
                val controller = DeviceTweaks.controller(context.applicationContext)
                val conflicts = Tweak.entries.count { controller.state(it).conflict }
                prefs.edit().putLong("last_boot_check", System.currentTimeMillis())
                    .putInt("last_boot_conflicts", conflicts).commit()
            } catch (_: SecurityException) {
                prefs.edit().putLong("last_boot_check", 0).apply()
            } finally {
                pending.finish()
            }
        }
    }
}
