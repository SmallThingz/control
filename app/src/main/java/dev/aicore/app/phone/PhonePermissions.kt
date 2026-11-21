package dev.aicore.app.phone

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Path
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.aicore.app.R
import smallthingz.ui.components.CachedPathIconDrawable
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeDetailCardMarker
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativePathIconMask
import smallthingz.ui.components.NativePermissionRow
import smallthingz.ui.text.NativeTypographyRole

internal class PhonePermissionRows(
    private val context: Context,
    private val style: PhoneStyle,
    openNotifications: () -> Unit,
    openAccessibility: () -> Unit,
    openBatteryOptimization: () -> Unit,
    private val manageGranted: Boolean = false,
) {
    private val cards = style.appearance.detailCards
    private val typography = style.appearance.typography
    private val notifications = PermissionRow(
        R.string.rc_notifications_permission, R.string.rc_notifications_permission_detail,
        R.drawable.rc_notifications, openNotifications,
    )
    private val accessibility = PermissionRow(
        R.string.rc_accessibility_permission, R.string.rc_accessibility_permission_detail,
        R.drawable.rc_material_accessibility_new, openAccessibility,
    )
    private val battery = PermissionRow(
        R.string.rc_battery_optimization_exemption, R.string.rc_battery_optimization_exemption_detail,
        R.drawable.rc_battery, openBatteryOptimization,
    )
    val view = cards.createGroup(context).apply {
        setPalette(style.colors.field, style.colors.border)
        addRow(notifications.view, NativeGroupLayout.LayoutParams(-1, -2))
        addRow(accessibility.view, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = true })
        addRow(battery.view, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = true })
    }

    fun bind(notificationsAllowed: Boolean, accessibilityAllowed: Boolean, batteryExempt: Boolean?, canOpen: Boolean) {
        notifications.bind(notificationsAllowed, canOpen)
        accessibility.bind(accessibilityAllowed, canOpen)
        battery.bind(batteryExempt, canOpen)
    }

    private inner class PermissionRow(
        title: Int,
        detail: Int,
        icon: Int,
        private val request: () -> Unit,
    ) {
        private val titleText = context.getString(title)
        private val detailText = context.getString(detail)
        private val manageLabel = context.getString(R.string.rc_manage_permission, titleText)
        private val leading = ImageView(context).apply {
            setImageResource(icon)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val marker = NativeDetailCardMarker(context, typography[NativeTypographyRole.TITLE_MEDIUM],
            style.textDensity, style.fontResolver, cards, glyph = leading, onGlyphTint = leading::setColorFilter)
        private val indicator = ImageView(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        private val manage = if (manageGranted) style.icon(null, manageLabel, request).apply {
            setLeadingView(indicator)
        } else null
        val view = NativePermissionRow(context, typography[NativeTypographyRole.TITLE_MEDIUM],
            typography[NativeTypographyRole.BODY_MEDIUM], style.textDensity, style.fontResolver,
            marker, manage ?: indicator, independentAccessory = manage != null, style = cards).apply {
            filterTouchesWhenObscured = true
        }
        private var lastAllowed: Boolean? = null
        private var lastCanOpen: Boolean? = null

        fun bind(allowed: Boolean?, canOpen: Boolean) {
            if (lastAllowed == allowed && lastCanOpen == canOpen) return
            lastAllowed = allowed
            lastCanOpen = canOpen
            val granted = allowed == true
            val available = allowed != null
            val status = context.getString(if (granted) R.string.rc_permission_allowed else R.string.rc_permission_required)
            val open = canOpen
            val ink = if (granted) style.colors.primary else style.colors.muted
            val visibility = if (available || open) View.VISIBLE else View.INVISIBLE
            indicator.visibility = visibility
            indicator.setImageResource(when {
                !available -> R.drawable.rc_settings
                granted -> R.drawable.rc_permission_checked
                else -> R.drawable.rc_permission_unchecked
            })
            indicator.imageTintList = ColorStateList.valueOf(ink)
            if (manage != null) {
                manage.visibility = visibility
                style.bindButton(manage, open)
                manage.setLeadingImageTint(ink)
            }
            val detail = if (available) detailText else context.getString(R.string.rc_permission_unavailable)
            view.bindPermission(titleText, detail, granted, if (available) status else "", style.colors,
                requestEnabled = open, requestLabel = manageLabel, onRequest = request.takeIf { manage == null })
        }
    }
}

internal class PhonePermissionScreen(
    context: Context,
    private val style: PhoneStyle,
    openNotifications: () -> Unit,
    openAccessibility: () -> Unit,
    openBatteryOptimization: () -> Unit,
    finish: () -> Unit,
) : LinearLayout(context) {
    private val permissions = PhonePermissionRows(context, style, openNotifications, openAccessibility, openBatteryOptimization)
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
            val hero = ImageView(context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                scaleType = ImageView.ScaleType.FIT_XY
                setImageDrawable(CachedPathIconDrawable(
                    pathMask = { onboardingPermissionsIcon },
                    density = resources.displayMetrics.density,
                    tint = style.colors.primary,
                ))
            }
            addView(hero, LayoutParams(style.dp(40), style.dp(40)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = style.dp(16)
            })
            addView(permissions.view, LayoutParams(-1, -2).apply { topMargin = style.dp(24) })
            addView(unavailable, LayoutParams(-1, -2).apply { topMargin = style.dp(8) })
        }
        addView(ScrollView(context).apply { addView(content, FrameLayout.LayoutParams(-1, -2)) }, LayoutParams(-1, 0, 1f))
        addView(NativeButtonTouchTarget(done), LayoutParams(-2, -2).apply {
            gravity = Gravity.END
            setMargins(style.dp(16), style.dp(8), style.dp(16), style.dp(16))
        })
    }

    fun bind(
        notificationsAllowed: Boolean, accessibilityAllowed: Boolean, batteryExempt: Boolean?,
        canRequest: Boolean, canContinue: Boolean,
    ) {
        permissions.bind(notificationsAllowed, accessibilityAllowed, batteryExempt, canRequest)
        style.bindButton(done, canContinue, primary = true)
    }

    fun showUnavailable() {
        unavailable.visibility = VISIBLE
    }
}

internal fun takeInitialNotificationPrompt(ready: Boolean, granted: Boolean, takeAttempt: () -> Boolean): Boolean =
    ready && !granted && takeAttempt()
