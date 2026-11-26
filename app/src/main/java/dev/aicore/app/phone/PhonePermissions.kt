package dev.aicore.app.phone

import android.content.Context
import dev.aicore.app.R
import smallthingz.ui.reverb.ReverbPermissionOnboardingKind
import smallthingz.ui.reverb.ReverbPermissionNotices
import smallthingz.ui.reverb.ReverbPermissionOnboardingScreen
import smallthingz.ui.reverb.ReverbPermissionOnboardingState

internal class PhonePermissionRows(
    private val context: Context,
    style: PhoneStyle,
    openNotifications: () -> Unit,
    openAccessibility: () -> Unit,
    openBatteryOptimization: () -> Unit,
    @Suppress("UNUSED_PARAMETER") manageGranted: Boolean = false,
) : AutoCloseable {
    private val permissions = ReverbPermissionNotices(context, style.reverbTheme,
        permissionRequest(openNotifications, openAccessibility, openBatteryOptimization))
    val view get() = permissions.view

    override fun close() = permissions.close()

    fun bind(notificationsAllowed: Boolean, accessibilityAllowed: Boolean, batteryExempt: Boolean?,
        canOpen: Boolean, shown: Boolean = true) {
        permissions.bind(permissionStates(context, notificationsAllowed, accessibilityAllowed, batteryExempt, canOpen), shown)
    }
}

internal class PhonePermissionScreen(
    context: Context,
    style: PhoneStyle,
    openNotifications: () -> Unit,
    openAccessibility: () -> Unit,
    openBatteryOptimization: () -> Unit,
    finish: () -> Unit,
) : ReverbPermissionOnboardingScreen(context, style.reverbTheme,
    context.getString(R.string.rc_settings_access), context.getString(R.string.rc_onboarding_continue),
    context.getString(R.string.rc_cross_app_prerequisite_unavailable),
    permissionRequest(openNotifications, openAccessibility, openBatteryOptimization), finish, groupMissingPermissions = true) {
    fun bind(notificationsAllowed: Boolean, accessibilityAllowed: Boolean, batteryExempt: Boolean?,
        canRequest: Boolean, canContinue: Boolean) {
        bindPermissions(permissionStates(context, notificationsAllowed, accessibilityAllowed, batteryExempt, canRequest), canContinue)
    }

    /** A permission UI launch succeeded; this says nothing about whether access was granted. */
    fun permissionUiOpened() = clearUnavailable()
}

private fun permissionRequest(notifications: () -> Unit, accessibility: () -> Unit, battery: () -> Unit):
    (ReverbPermissionOnboardingKind) -> Unit = { kind ->
        when (kind) {
            ReverbPermissionOnboardingKind.NOTIFICATIONS -> notifications()
            ReverbPermissionOnboardingKind.ACCESSIBILITY -> accessibility()
            ReverbPermissionOnboardingKind.BATTERY -> battery()
        }
    }

private fun permissionStates(context: Context, notifications: Boolean, accessibility: Boolean, battery: Boolean?,
    canRequest: Boolean): List<ReverbPermissionOnboardingState> {
    fun state(kind: ReverbPermissionOnboardingKind, title: Int, detail: Int, allowed: Boolean?): ReverbPermissionOnboardingState {
        val label = context.getString(title)
        return ReverbPermissionOnboardingState(kind, label,
            context.getString(if (allowed == null) R.string.rc_permission_unavailable else detail),
            context.getString(R.string.rc_manage_permission, label), allowed,
            if (allowed == null) "" else context.getString(if (allowed) R.string.rc_permission_allowed else R.string.rc_permission_required),
            canRequest)
    }
    return listOf(
        state(ReverbPermissionOnboardingKind.NOTIFICATIONS, R.string.rc_notifications_permission, R.string.rc_notifications_permission_detail, notifications),
        state(ReverbPermissionOnboardingKind.ACCESSIBILITY, R.string.rc_accessibility_permission, R.string.rc_accessibility_permission_detail, accessibility),
        state(ReverbPermissionOnboardingKind.BATTERY, R.string.rc_battery_optimization_exemption, R.string.rc_battery_optimization_exemption_detail, battery),
    )
}

internal fun takeInitialNotificationPrompt(ready: Boolean, granted: Boolean, takeAttempt: () -> Boolean): Boolean =
    ready && !granted && takeAttempt()
