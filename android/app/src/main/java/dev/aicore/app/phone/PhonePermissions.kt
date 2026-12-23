package dev.aicore.app.phone

import android.content.Context
import android.view.View
import dev.aicore.app.R
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.reverb.ReverbEnvironment
import smallthingz.ui.reverb.ReverbIcon
import smallthingz.ui.reverb.ReverbPermissionOnboardingKind
import smallthingz.ui.reverb.ReverbPermissionOnboardingScreen
import smallthingz.ui.reverb.ReverbPermissionOnboardingState
import smallthingz.ui.reverb.ReverbTextSurface
import smallthingz.ui.reverb.settings.ReverbSettingsPermissionReviewRow

/** A missing Settings permission is separate from the preference which needs it. */
internal class PhonePermissionCard(
    context: Context,
    style: PhoneStyle,
    titleResource: Int,
    descriptionResource: Int,
    request: () -> Unit,
) : AutoCloseable {
    private val environment = ReverbEnvironment(style.textDensity, style.fontResolver, style.colors).forSettings()
    private val recipe = environment.appearance.groupSurfaces.settingsWarning
    private val admission = PhonePermissionCardAdmission()
    val view = recipe.create(context, ReverbTextSurface::invalidate).also {
        recipe.bind(it, environment.palette)
        it.visibility = View.GONE
        it.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val row = ReverbSettingsPermissionReviewRow(context, environment, { view },
        ReverbIcon.BackgroundWarning, titleResource, smallthingz.ui.R.string.allow, descriptionResource,
        request = {
            admission.request(view.isAttachedToWindow, view.isShown, view.hasWindowFocus(), request)
        }, standaloneAccessibility = true)

    init {
        view.addRow(row)
        row.bind(environment, false, actionResource = R.string.rc_permission_unavailable)
    }

    /** Null means unknown, not missing. The caller owns observation and permission UI admission. */
    fun bind(allowed: Boolean?, canOpen: Boolean, shown: Boolean = true) {
        if (admission.isClosed) return
        admission.bind(allowed, canOpen, shown)
        row.bind(environment, admission.canRequest,
            actionResource = if (allowed == null) R.string.rc_permission_unavailable else smallthingz.ui.R.string.allow)
        view.visibility = if (admission.visible) View.VISIBLE else View.GONE
        view.requestLayout()
    }

    override fun close() {
        if (admission.isClosed) return
        admission.close()
        row.close()
        view.visibility = View.GONE
    }
}

/** Rechecked on action delivery, including when a previously enabled row loses its owner. */
internal class PhonePermissionCardAdmission : AutoCloseable {
    var isClosed = false
        private set
    private var allowed: Boolean? = null
    private var canOpen = false
    private var shown = false

    val visible: Boolean get() = !isClosed && shown && allowed != true
    val canRequest: Boolean get() = visible && allowed == false && canOpen

    fun bind(allowed: Boolean?, canOpen: Boolean, shown: Boolean = true) {
        if (isClosed) return
        this.allowed = allowed
        this.canOpen = canOpen
        this.shown = shown
    }

    fun request(attached: Boolean, visible: Boolean, focused: Boolean, request: () -> Unit) {
        if (canRequest && attached && visible && focused) request()
    }

    override fun close() {
        isClosed = true
        allowed = null
        canOpen = false
        shown = false
    }
}

internal class PhonePermissionRows(
    private val context: Context,
    style: PhoneStyle,
    openNotifications: () -> Unit,
    openAccessibility: () -> Unit,
    openBatteryOptimization: () -> Unit,
    @Suppress("UNUSED_PARAMETER") manageGranted: Boolean = false,
) : AutoCloseable {
    private val environment = ReverbEnvironment(style.textDensity, style.fontResolver, style.colors).forSettings()
    private val recipe = environment.appearance.groupSurfaces.settingsWarning
    val view = recipe.create(context, ReverbTextSurface::invalidate).also {
        recipe.bind(it, environment.palette)
        it.visibility = View.GONE
        it.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var closed = false
    private var shown = false
    private var states = emptyMap<ReverbPermissionOnboardingKind, ReverbPermissionOnboardingState>()
    private val request = permissionRequest(openNotifications, openAccessibility, openBatteryOptimization)
    private val rows = linkedMapOf(
        ReverbPermissionOnboardingKind.NOTIFICATIONS to row(ReverbPermissionOnboardingKind.NOTIFICATIONS,
            R.string.rc_notifications_permission, R.string.rc_cross_app_notification_settings),
        ReverbPermissionOnboardingKind.ACCESSIBILITY to row(ReverbPermissionOnboardingKind.ACCESSIBILITY,
            R.string.rc_accessibility_permission, R.string.rc_cross_app_accessibility_settings),
        ReverbPermissionOnboardingKind.BATTERY to row(ReverbPermissionOnboardingKind.BATTERY,
            R.string.rc_battery_optimization_exemption, R.string.rc_battery_optimization_exemption),
    )

    init {
        rows.values.forEach(view::addRow)
    }

    private fun row(kind: ReverbPermissionOnboardingKind, title: Int, description: Int) =
        ReverbSettingsPermissionReviewRow(context, environment, { view }, ReverbIcon.BackgroundWarning,
            title, smallthingz.ui.R.string.allow, description,
            request = {
                val current = states[kind]
                if (!closed && shown && current?.allowed == false && current.canRequest &&
                    view.isAttachedToWindow && view.isShown && view.hasWindowFocus()) request(kind)
            }, standaloneAccessibility = true)

    /** Each missing permission is an ordinary shared Settings row, with no nested viewport or expander. */
    fun noticeView(kind: ReverbPermissionOnboardingKind): View? = rows[kind]

    override fun close() {
        if (closed) return
        closed = true
        shown = false
        states = emptyMap()
        rows.values.forEach { it.close() }
        view.visibility = View.GONE
    }

    fun bind(notificationsAllowed: Boolean, accessibilityAllowed: Boolean?, batteryExempt: Boolean?,
        canOpen: Boolean, shown: Boolean = true) {
        if (closed) return
        this.shown = shown
        states = permissionStates(context, notificationsAllowed, accessibilityAllowed, batteryExempt, canOpen)
            .associateBy { it.kind }
        var precedingVisible = false
        rows.forEach { (kind, row) ->
            val state = states.getValue(kind)
            val visible = shown && state.allowed != true
            row.visibility = if (visible) View.VISIBLE else View.GONE
            row.bind(environment, visible && state.allowed == false && state.canRequest,
                actionResource = if (state.allowed == null) R.string.rc_permission_unavailable else smallthingz.ui.R.string.allow)
            (row.layoutParams as NativeGroupLayout.LayoutParams).dividerTop = visible && precedingVisible
            precedingVisible = precedingVisible || visible
        }
        view.visibility = if (precedingVisible) View.VISIBLE else View.GONE
        view.requestLayout()
    }
}

internal class PhonePermissionScreen(
    context: Context,
    style: PhoneStyle,
    openNotifications: () -> Unit,
    openAccessibility: () -> Unit,
    openBatteryOptimization: () -> Unit,
    finish: () -> Unit,
    openSharedFiles: (() -> Unit)?,
) : ReverbPermissionOnboardingScreen(context, style.reverbTheme,
    context.getString(R.string.rc_settings_access), context.getString(R.string.rc_onboarding_continue),
    context.getString(R.string.rc_cross_app_prerequisite_unavailable),
    permissionRequest(openNotifications, openAccessibility, openBatteryOptimization), finish, groupMissingPermissions = false) {
    constructor(context: Context, style: PhoneStyle, notifications: () -> Unit, accessibility: () -> Unit,
        battery: () -> Unit, finish: () -> Unit) : this(context, style, notifications, accessibility, battery, finish, null)

    private val sharedFiles = openSharedFiles?.let {
        PhonePermissionCard(context, style, R.string.rc_shared_files_access, R.string.rc_shared_files_access_detail, it)
    }

    init {
        useExternalFooter()
        sharedFiles?.let { (pageViewport.getChildAt(0) as android.widget.LinearLayout).addView(it.view) }
    }

    fun bindSharedFiles(granted: Boolean?, canOpen: Boolean) {
        sharedFiles?.bind(granted, canOpen)
    }

    fun closeSharedFiles() { sharedFiles?.close() }

    fun bind(notificationsAllowed: Boolean, accessibilityAllowed: Boolean?, batteryExempt: Boolean?,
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

private fun permissionStates(context: Context, notifications: Boolean, accessibility: Boolean?, battery: Boolean?,
    canRequest: Boolean): List<ReverbPermissionOnboardingState> {
    fun state(kind: ReverbPermissionOnboardingKind, title: Int, detail: Int, allowed: Boolean?): ReverbPermissionOnboardingState {
        val label = context.getString(title)
        return ReverbPermissionOnboardingState(kind, label,
            context.getString(if (allowed == null) R.string.rc_permission_unavailable else detail),
            context.getString(R.string.rc_manage_permission, label), allowed,
            if (allowed == null) "" else context.getString(if (allowed) R.string.rc_permission_allowed else R.string.rc_permission_required),
            canRequest && allowed != null)
    }
    return listOf(
        state(ReverbPermissionOnboardingKind.NOTIFICATIONS, R.string.rc_notifications_permission, R.string.rc_notifications_permission_detail, notifications),
        state(ReverbPermissionOnboardingKind.ACCESSIBILITY, R.string.rc_accessibility_permission, R.string.rc_accessibility_permission_detail, accessibility),
        state(ReverbPermissionOnboardingKind.BATTERY, R.string.rc_battery_optimization_exemption, R.string.rc_battery_optimization_exemption_detail, battery),
    )
}

internal fun takeInitialNotificationPrompt(ready: Boolean, granted: Boolean, takeAttempt: () -> Boolean): Boolean =
    ready && !granted && takeAttempt()
