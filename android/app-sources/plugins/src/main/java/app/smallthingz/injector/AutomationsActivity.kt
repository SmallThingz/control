package app.smallthingz.injector

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import smallthingz.ui.common.SegmentOption
import smallthingz.ui.common.SegmentedSelector
import smallthingz.ui.components.NativeDecorativeIconView
import smallthingz.ui.components.NativeForeground
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMenuChoices
import smallthingz.ui.components.NativeMenuIcons
import smallthingz.ui.components.NativeModalWindowRuntime
import smallthingz.ui.components.NativePopupMenu
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.icons.MaterialRoundedIconDrawable
import smallthingz.ui.scroll.NativeVerticalScrollState
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.text.view.ParagraphView
import smallthingz.ui.unit.Density
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

class AutomationsActivity : InjectorActivity() {
    private var contentCreated = false
    private val model by lazy { Automations(this) }
    private val ui by lazy { InjectorAppearance(this) }
    private lateinit var root: LinearLayout
    private lateinit var entries: LinearLayout
    private lateinit var notice: ParagraphView
    private lateinit var addButton: ActionButton
    private lateinit var panels: InjectorPanels
    private var apps = emptyList<LauncherApp>()
    private var busy = false
    private var listFailure = false
    private var pendingResult: AutomationResult? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!entryAdmitted) return
        contentCreated = true
        WindowCompat.setDecorFitsSystemWindows(window, false)
        root = column(this).apply { background = ui.defaults.backdrops.pageBackground(ui.scheme) }
        panels = InjectorPanels(root, ui)
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(safeInsets)
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        val back = ui.semanticIconAction({ root }, getString(R.string.workflow_back), MaterialRoundedIcon.ArrowBack) { finish() }
        root.addView(ui.centeredToolbar(back, getString(R.string.workflow_title)), item())
        val content = column(this).apply { setPadding(dp(ui.spacing.HORIZONTAL_DP.toFloat()), dp(ui.spacing.SECTION_VERTICAL_DP.toFloat()), dp(ui.spacing.HORIZONTAL_DP.toFloat()), dp(ui.spacing.BOTTOM_DP.toFloat())) }
        root.addView(ScrollView(this).apply { ui.bindScrollAppearance(this); addView(content) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addButton = ui.filledButton(getString(R.string.workflow_add), MaterialRoundedIcon.Add) { if (!busy) showAdd() }
        bindAdd(false)
        content.addView(addButton.view, actionItem(ui.spacing.SECTION_VERTICAL_DP))
        notice = body(R.string.workflow_loading).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        content.addView(notice, item(ui.spacing.CONTROL_GAP_DP))
        entries = column(this)
        content.addView(entries, item())
    }

    override fun onResume() {
        super.onResume()
        if (!contentCreated || !entryAdmitted) return
        refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (!contentCreated || !entryAdmitted) return
        if (requestCode == CapabilityAccess.NOTIFICATION_REQUEST) refresh()
    }

    private fun refresh(): Unit = onWorker({ model.list() to model.launcherApps() }) { result ->
        entries.removeAllViews()
        result.fold(onSuccess = { (workflows, launcherApps) ->
            apps = launcherApps
            bindAdd(workflows.size < MAX_AUTOMATIONS)
            if (notice.getText() == getString(R.string.workflow_loading) ||
                listFailure
            ) showNotice(null)
            listFailure = false
            pendingResult?.let { result ->
                showNotice(automationResultNotice(result, workflows.mapNotNull { it.lastResult }))
                pendingResult = null
            }
            if (workflows.isEmpty()) entries.addView(
                ui.paragraph("No workflows yet.", NativeTypographyRole.BODY_MEDIUM, ui.scheme.muted), item())
            if (workflows.size >= MAX_AUTOMATIONS) entries.addView(
                ui.paragraph("Workflow limit reached.", NativeTypographyRole.BODY_MEDIUM, ui.scheme.muted), item(ui.spacing.SECTION_VERTICAL_DP))
            showPermissionActions(workflows)
            workflows.forEach { entries.addView(workflowCard(it), item(ui.spacing.SECTION_VERTICAL_DP)) }
        }, onFailure = { error ->
            bindAdd(false)
            listFailure = true
            showNotice(uiFailureReason(error, getString(R.string.workflow_list_error)))
            entries.addView(ui.group { row(R.string.workflow_retry, onClick = ::refresh) }, item())
        })
    }

    private fun workflowCard(status: AutomationStatus) = ui.group {
        val workflow = status.automation
        val title = actionLabel(workflow.action)
        val interval = getString(R.string.workflow_cadence, workflow.intervalMinutes)
        val last = status.lastResult
        val detail = if (last == null) getString(R.string.workflow_never_run, interval) else {
            val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(last.timestampMillis))
            getString(R.string.workflow_last_result, interval, time, last.message)
        }
        // Enable/disable controls already express the current schedule state.
        addRow(ui.settingsRow().apply { bind(title, detail) }, rowParams(false))
        row(R.string.workflow_run_now) {
            if (!busy) {
                busy = true
                model.runNow(this@AutomationsActivity, workflow.id, ::showResult)
            }
        }
        row(if (workflow.enabled) R.string.workflow_disable else R.string.workflow_enable) {
            change { model.setEnabled(workflow.id, !workflow.enabled) }
        }
        if (status.schedule == AutomationSchedule.NOT_SCHEDULED) {
            row(R.string.workflow_retry_schedule) { change { model.setEnabled(workflow.id, true) } }
        }
        if (workflow.action !is AutomationAction.LaunchApp && !workflow.enabled) {
            row(R.string.workflow_restore) {
                if (!busy) {
                    busy = true
                    model.restore(workflow.id, ::showResult)
                }
            }
        }
        row(R.string.workflow_delete) { if (!busy) confirmDelete(workflow, title) }
    }

    private fun showPermissionActions(workflows: List<AutomationStatus>) {
        val notifications = getSystemService(NotificationManager::class.java)
        val hasLaunch = workflows.any {
            it.automation.enabled && it.automation.action is AutomationAction.LaunchApp
        }
        val notificationAction = launchNotificationRecovery(
            hasLaunch,
            notifications?.areNotificationsEnabled() == true,
            notifications?.getNotificationChannel(LAUNCH_CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE,
        )
        val needsSettings = workflows.any { it.automation.action !is AutomationAction.LaunchApp } &&
            !Settings.System.canWrite(this)
        if (notificationAction == LaunchNotificationRecovery.NONE && !needsSettings) return
        entries.addView(ui.group {
            if (notificationAction == LaunchNotificationRecovery.APP) {
                row(R.string.workflow_allow_notifications, getString(R.string.workflow_allow_notifications_detail)) {
                    openPermission(Capability.POST_NOTIFICATIONS)
                }
            }
            if (notificationAction == LaunchNotificationRecovery.CHANNEL) {
                row("Open notification settings") { openLaunchChannelSettings() }
            }
            if (needsSettings) row(R.string.grant_write_settings) { openPermission(Capability.WRITE_SETTINGS) }
        }, item(ui.spacing.SECTION_VERTICAL_DP))
    }

    private fun openLaunchChannelSettings() {
        try {
            startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, LAUNCH_CHANNEL_ID))
        } catch (_: RuntimeException) {
            showNotice(getString(R.string.workflow_permission_unavailable))
        }
    }

    private fun openPermission(capability: Capability) {
        if (!CapabilityAccess.openSettings(this, capability)) showNotice(getString(R.string.workflow_permission_unavailable))
    }

    private fun showAdd() = panels.show(getString(R.string.workflow_add)) { content, close, resources ->
        val runtime = NativeModalWindowRuntime(content.context)
        val observer = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = runtime.setStarted(entryAdmitted)
            override fun onStop(owner: LifecycleOwner) = runtime.setStarted(false)
        }
        lifecycle.addObserver(observer)
        resources += AutoCloseable {
            lifecycle.removeObserver(observer)
            runtime.close()
        }
        val choices = apps
        val byPackage = choices.associateBy { it.packageName }
        val duplicateLabels = choices.groupingBy { it.label }.eachCount()
        var kind = WorkflowKind.APP
        var minutes = 15
        var seconds = 60
        var haptics = false
        var selectedPackage: String? = null
        var menu: NativePopupMenu<MaterialRoundedIcon>? = null
        var submitted = false
        val error = ui.paragraph(getString(R.string.workflow_picker_error), NativeTypographyRole.BODY_MEDIUM,
            ui.scheme.error).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        fun closeMenu() {
            val current = menu
            menu = null
            current?.close()
        }
        resources += AutoCloseable(::closeMenu)

        val appRow = ui.settingsRow()
        val appGroup = ui.group { addRow(appRow, rowParams(false)) }
        val timeout = selector(content.context, R.string.workflow_timeout, listOf(30, 60, 120, 300).map {
            it to if (it < 60) getString(R.string.workflow_timeout_value, it) else getString(R.string.workflow_minutes, it / 60)
        }, seconds, resources, showLabel = false) { seconds = it }
        val hapticsSelector = selector(content.context, R.string.workflow_haptics,
            listOf(false to getString(R.string.workflow_off), true to getString(R.string.workflow_on)), haptics, resources,
            showLabel = false) {
            haptics = it
        }
        val actions = ui.dialogActions(resources, getString(R.string.workflow_add), close, MaterialRoundedIcon.Add) {
            val action = when (kind) {
                WorkflowKind.APP -> selectedPackage?.let { AutomationAction.LaunchApp(it) }
                WorkflowKind.TIMEOUT -> AutomationAction.ScreenTimeout(seconds)
                WorkflowKind.HAPTICS -> AutomationAction.Haptics(haptics)
            }
            if (action != null && !busy && !submitted) {
                submitted = true
                close()
                change { model.add(action, minutes) }
            }
        }
        val save = actions.confirmButton
        fun showFields() {
            appGroup.visibility = if (kind == WorkflowKind.APP) View.VISIBLE else View.GONE
            timeout.visibility = if (kind == WorkflowKind.TIMEOUT) View.VISIBLE else View.GONE
            hapticsSelector.visibility = if (kind == WorkflowKind.HAPTICS) View.VISIBLE else View.GONE
            save.bind(getString(R.string.workflow_add), kind != WorkflowKind.APP || selectedPackage != null, ui.scheme.buttonPalette)
        }
        fun bindPicker() {
            appRow.bind(getString(R.string.workflow_choose_app),
                detail = if (choices.isEmpty()) getString(R.string.workflow_no_apps) else null,
                value = selectedPackage?.let { byPackage.getValue(it).label },
                onClick = if (choices.isEmpty()) null else ({
                    if (menu == null) {
                        val recipe = ui.defaults.modals.anchoredPanel
                        val popup = NativePopupMenu(appRow, Density(content.context), ui.defaults.typography,
                            createFontFamilyResolver(content.context), ui.scheme, NativeVerticalScrollState(), runtime.frames, runtime.scope,
                            AppPickerIcons, recipe, onDismissRequest = { menu?.expanded(false) }, onTerminal = ::closeMenu)
                        menu = popup
                        popup.bindChoices(NativeMenuChoices<String?>(selectedPackage, choices.map { it.packageName }) { name ->
                            val app = name?.let(byPackage::getValue)
                            if (app == null) "" else if (duplicateLabels.getValue(app.label) > 1 && app.label != app.packageName) {
                                getString(R.string.workflow_app_with_package, app.label, app.packageName)
                            } else app.label
                        }) { name ->
                            selectedPackage = name
                            bindPicker()
                            showFields()
                            popup.expanded(false)
                        }
                        try {
                            popup.show()
                            error.visibility = View.GONE
                        } catch (_: RuntimeException) {
                            closeMenu()
                            error.visibility = View.VISIBLE
                        }
                    }
                }))
        }
        content.addView(selector(content.context, R.string.workflow_action,
            WorkflowKind.entries.map { it to getString(it.label) }, kind, resources) { kind = it; showFields() }, item(ui.spacing.SECTION_VERTICAL_DP))
        content.addView(appGroup, item(ui.spacing.SECTION_VERTICAL_DP))
        content.addView(timeout, item(ui.spacing.SECTION_VERTICAL_DP))
        content.addView(hapticsSelector, item(ui.spacing.SECTION_VERTICAL_DP))
        content.addView(selector(content.context, R.string.workflow_interval, listOf(15, 30, 60).map {
            it to getString(R.string.workflow_minutes, it)
        }, minutes, resources) { minutes = it }, item(ui.spacing.SECTION_VERTICAL_DP))
        content.addView(body(R.string.workflow_intro), item(ui.spacing.CONTROL_GAP_DP))
        content.addView(body(R.string.workflow_starts_disabled), item(ui.spacing.CONTROL_GAP_DP))
        content.addView(error, item(ui.spacing.CONTROL_GAP_DP))
        content.addView(actions, item())
        bindPicker()
        showFields()
    }

    private fun confirmDelete(workflow: Automation, title: String) = panels.show(getString(R.string.workflow_delete)) { content, close, resources ->
        val message = "Cancel future runs of $title?" + if (workflow.action is AutomationAction.LaunchApp) "" else
            " Restore the original setting first if you want to undo the change."
        content.addView(ui.paragraph(message, NativeTypographyRole.BODY_MEDIUM), item(ui.spacing.SECTION_VERTICAL_DP))
        var submitted = false
        val actions = ui.dialogActions(resources, getString(R.string.workflow_delete), close, MaterialRoundedIcon.Delete) {
            if (!busy && !submitted) {
                submitted = true
                close()
                change { model.remove(workflow.id) }
            }
        }
        content.addView(actions, item())
    }

    private fun <T : Any> selector(
        context: Context, label: Int, values: List<Pair<T, String>>, selected: T,
        resources: MutableList<AutoCloseable>, showLabel: Boolean = true, onSelect: (T) -> Unit,
    ): View {
        val options = values.map { (value, text) -> SegmentOption(value, text) }
        lateinit var control: SegmentedSelector<T>
        control = SegmentedSelector(context, ui.controlTheme, options, selected) { value ->
            onSelect(value)
            control.bind(options, value, ui.controlTheme)
            true
        }
        if (!showLabel) control.view.contentDescription = getString(label)
        resources += control
        return column(context).apply {
            if (showLabel) addView(ui.sectionTitle(getString(label)), item(ui.spacing.CONTROL_GAP_DP))
            addView(control.view, item())
        }
    }

    private fun actionLabel(action: AutomationAction) = when (action) {
        is AutomationAction.LaunchApp -> getString(R.string.workflow_app_named,
            apps.firstOrNull { it.packageName == action.packageName }?.label ?: action.packageName)
        is AutomationAction.ScreenTimeout -> getString(R.string.workflow_timeout_state, action.seconds)
        is AutomationAction.Haptics -> getString(R.string.workflow_haptics_state, getString(if (action.enabled) R.string.workflow_on else R.string.workflow_off))
    }

    private fun <T> change(operation: () -> T) {
        if (busy) return
        busy = true
        onWorker(operation) { outcome ->
            busy = false
            showNotice(outcome.fold(onSuccess = { null },
                onFailure = { uiFailureReason(it, getString(R.string.workflow_change_error)) }))
            refresh()
        }
    }

    private fun showResult(result: AutomationResult) {
        if (isDestroyed) return
        busy = false
        pendingResult = result
        refresh()
    }

    private fun <T> onWorker(work: () -> T, complete: (Result<T>) -> Unit) {
        if (!contentCreated || !entryAdmitted || isFinishing) return
        DeviceTweaks.worker.execute {
            val outcome = runCatching(work)
            runOnUiThread { if (entryAdmitted && !isDestroyed && !isFinishing) complete(outcome) }
        }
    }

    private fun bindAdd(enabled: Boolean) =
        addButton.view.button.bind(getString(R.string.workflow_add), enabled, ui.scheme.buttonPalette)

    private fun showNotice(message: String?) {
        notice.setText(message.orEmpty())
        notice.visibility = if (message == null) View.GONE else View.VISIBLE
    }

    private fun NativeGroupLayout.row(label: Int, detail: String? = null, onClick: (() -> Unit)? = null) {
        addRow(ui.settingsRow().apply { bind(getString(label), detail, onClick = onClick) }, rowParams(childCount > 0))
    }

    private fun NativeGroupLayout.row(label: String, onClick: () -> Unit) {
        addRow(ui.settingsRow().apply { bind(label, onClick = onClick) }, rowParams(childCount > 0))
    }

    private fun rowParams(divider: Boolean) = NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { dividerTop = divider }
    private fun body(label: Int) = ui.paragraph(getString(label), NativeTypographyRole.BODY_MEDIUM, ui.scheme.muted)
    private fun column(context: Context) = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun item(bottom: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(bottom.toFloat()) }
    private fun actionItem(bottom: Int = 0) = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
        gravity = Gravity.START
        bottomMargin = dp(bottom.toFloat())
    }
    private fun dp(value: Float) = (value * resources.displayMetrics.density).roundToInt()
    private val safeInsets get() = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()

    override fun onDestroy() {
        if (!contentCreated) { super.onDestroy(); return }
        panels.close()
        if (::addButton.isInitialized) addButton.close()
        super.onDestroy()
    }

    private enum class WorkflowKind(val label: Int) {
        APP(R.string.workflow_app), TIMEOUT(R.string.workflow_timeout), HAPTICS(R.string.workflow_haptics),
    }
}

// Keep this ID aligned with the scheduler's notification channel.
private const val LAUNCH_CHANNEL_ID = "automation_launches"

internal enum class LaunchNotificationRecovery { NONE, APP, CHANNEL }

internal fun launchNotificationRecovery(hasLaunch: Boolean, appEnabled: Boolean, channelBlocked: Boolean) = when {
    !hasLaunch -> LaunchNotificationRecovery.NONE
    !appEnabled -> LaunchNotificationRecovery.APP
    channelBlocked -> LaunchNotificationRecovery.CHANNEL
    else -> LaunchNotificationRecovery.NONE
}

/** Persisted results belong to their card; a failed-to-save result still needs a notice. */
internal fun automationResultNotice(result: AutomationResult, saved: List<AutomationResult>): String? =
    result.takeUnless { it in saved }?.message

private object AppPickerIcons : NativeMenuIcons<MaterialRoundedIcon> {
    override val check = MaterialRoundedIcon.Check
    override fun create(context: Context, icon: MaterialRoundedIcon, color: Int): View =
        NativeDecorativeIconView(context,
            MaterialRoundedIconDrawable(icon, context.resources.displayMetrics.density, color), color)
    override fun bind(view: View, icon: MaterialRoundedIcon, color: Int) =
        (view as NativeDecorativeIconView).setColor(color)
}
