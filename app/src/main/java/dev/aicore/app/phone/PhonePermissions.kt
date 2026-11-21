package dev.aicore.app.phone

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import dev.aicore.app.R
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow

internal class PhonePermissionRows(
    private val context: Context,
    private val style: PhoneStyle,
    openNotifications: () -> Unit,
    openAccessibility: () -> Unit,
) {
    private val notifications = PermissionRow(
        R.string.rc_notifications_permission, R.string.rc_notifications_permission_detail,
        R.drawable.rc_notifications, openNotifications,
    )
    private val accessibility = PermissionRow(
        R.string.rc_accessibility_permission, R.string.rc_accessibility_permission_detail,
        R.drawable.rc_app_control, openAccessibility,
    )
    val view = style.settingsGroup().apply {
        addRow(notifications.view, NativeGroupLayout.LayoutParams(-1, -2))
        addRow(accessibility.view, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = true })
    }

    fun bind(notificationsAllowed: Boolean, accessibilityAllowed: Boolean, canOpen: Boolean, manageGranted: Boolean = false) {
        notifications.bind(notificationsAllowed, canOpen && (!notificationsAllowed || manageGranted))
        accessibility.bind(accessibilityAllowed, canOpen && (!accessibilityAllowed || manageGranted))
    }

    private inner class PermissionRow(
        title: Int,
        detail: Int,
        icon: Int,
        private val request: () -> Unit,
    ) {
        private val titleText = context.getString(title)
        private val detailText = context.getString(detail)
        private val leading = context.getDrawable(icon)
        private val indicator = ImageView(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        val view = NativeSettingsRow(context, style.componentPalette).apply {
            filterTouchesWhenObscured = true
            val size = this@PhonePermissionRows.style.dp(24)
            setAccessory(indicator, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        }
        private var lastAllowed: Boolean? = null
        private var lastCanOpen: Boolean? = null

        fun bind(allowed: Boolean, canOpen: Boolean) {
            if (lastAllowed == allowed && lastCanOpen == canOpen) return
            lastAllowed = allowed
            lastCanOpen = canOpen
            indicator.setImageResource(if (allowed) R.drawable.rc_permission_checked else R.drawable.rc_permission_unchecked)
            indicator.imageTintList = ColorStateList.valueOf(if (allowed) style.componentPalette.accent else style.componentPalette.muted)
            val action = request.takeIf { canOpen }
            view.bind(titleText, detailText, icon = leading, onClick = action)
            val status = context.getString(if (allowed) R.string.rc_permission_allowed else R.string.rc_permission_required)
            ViewCompat.setStateDescription(view, status.takeIf { action != null })
            ViewCompat.setStateDescription(view.titleView, status.takeIf { action == null })
        }
    }
}

internal class PhonePermissionScreen(
    context: Context,
    private val style: PhoneStyle,
    openNotifications: () -> Unit,
    openAccessibility: () -> Unit,
    finish: () -> Unit,
) : LinearLayout(context) {
    private val permissions = PhonePermissionRows(context, style, openNotifications, openAccessibility)
    private val unavailable = style.text(context.getString(R.string.rc_cross_app_prerequisite_unavailable), secondary = true).apply {
        visibility = GONE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val done = style.button(context.getString(R.string.rc_onboarding_continue), primary = true, action = finish).apply {
        filterTouchesWhenObscured = true
    }

    init {
        orientation = VERTICAL
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            setPaddingRelative(style.dp(16), style.dp(16), style.dp(16), style.dp(16))
            addView(style.text(context.getString(R.string.rc_settings_access), heading = true))
            addView(permissions.view, LayoutParams(-1, -2).apply { topMargin = style.dp(12) })
            addView(unavailable, LayoutParams(-1, -2).apply { topMargin = style.dp(8) })
        }
        addView(ScrollView(context).apply { addView(content, FrameLayout.LayoutParams(-1, -2)) }, LayoutParams(-1, 0, 1f))
        addView(done, LayoutParams(-2, -2).apply {
            gravity = Gravity.END
            setMargins(style.dp(16), style.dp(8), style.dp(16), style.dp(16))
        })
    }

    fun bind(notificationsAllowed: Boolean, accessibilityAllowed: Boolean, canRequest: Boolean, canContinue: Boolean) {
        permissions.bind(notificationsAllowed, accessibilityAllowed, canRequest)
        style.bindButton(done, canContinue, primary = true)
    }

    fun showUnavailable() {
        unavailable.visibility = VISIBLE
    }
}

internal fun takeInitialNotificationPrompt(ready: Boolean, granted: Boolean, takeAttempt: () -> Boolean): Boolean =
    ready && !granted && takeAttempt()
