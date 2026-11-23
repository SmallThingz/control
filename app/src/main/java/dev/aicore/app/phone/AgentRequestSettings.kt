package dev.aicore.app.phone

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import org.json.JSONObject

internal data class AgentRequestPreferences(
    val enabled: Boolean = false,
    val overlayEnabled: Boolean = DEFAULT_AGENT_REQUEST_OVERLAY,
)

internal const val DEFAULT_AGENT_REQUEST_OVERLAY = true

internal class AgentRequestSettings(context: Context) {
    private val app = context.applicationContext
    private val preferences get() = app.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun snapshot(): AgentRequestPreferences = readCommittedAgentRequestPreferences(app) {
        AgentRequestPreferences(
            enabled = preferences.getBoolean(ENABLED, false),
            overlayEnabled = preferences.getBoolean(OVERLAY, DEFAULT_AGENT_REQUEST_OVERLAY),
        )
    }

    fun apply(value: AgentRequestPreferences): Boolean {
        val committed = CommittedPhoneSettings.access {
            preferences.edit().putBoolean(ENABLED, value.enabled).putBoolean(OVERLAY, value.overlayEnabled).commit()
        }
        if (committed) reconcile()
        return committed
    }

    /** Call after the outer settings transaction commits or restores its snapshot. */
    fun reconcile() = AgentRequests.reconcile(app)

    companion object {
        const val PREFERENCES = "control.agent-requests"
        const val ENABLED = "enabled"
        const val OVERLAY = "overlay"

        fun overlayPermissionIntent(context: Context): Intent =
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))

        fun overlayAvailable(context: Context): Boolean = Settings.canDrawOverlays(context)
        fun notificationsAvailable(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return false
            if (!manager.areNotificationsEnabled()) return false
            return manager.getNotificationChannel(AgentRequests.CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }
    }
}

internal sealed interface AgentRequestCommand {
    val op: String
    data class Show(val spec: AgentRequestSpec) : AgentRequestCommand { override val op = "show" }
    data class Status(val id: String) : AgentRequestCommand { override val op = "status" }
    data class Cancel(val id: String) : AgentRequestCommand { override val op = "cancel" }

    companion object {
        fun parse(value: JSONObject): AgentRequestCommand {
            require(agentRequestEncodedSize(value.toString()) <= 8192)
            val keys = value.keys().asSequence().toSet()
            return when (value.getString("op")) {
                "show" -> {
                    require(keys == setOf("op", "title", "message", "kind", "delivery", "timeout_seconds"))
                    val seconds = when (val n = value.get("timeout_seconds")) {
                        is Int -> n
                        is Long -> n.takeIf { it in 30L..3600L }?.toInt() ?: error("Invalid timeout")
                        else -> error("Invalid timeout")
                    }
                    fun string(key: String) = value.get(key) as? String ?: error("Invalid request text")
                    Show(AgentRequestSpec(string("title"), string("message"), string("kind"), string("delivery"), seconds))
                }
                "status", "cancel" -> {
                    require(keys == setOf("op", "request_id"))
                    val id = value.get("request_id") as? String ?: error("Invalid request ID")
                    require(AgentRequestStore.ID.matches(id))
                    if (value.getString("op") == "status") Status(id) else Cancel(id)
                }
                else -> error("Invalid request operation")
            }
        }
    }
}
