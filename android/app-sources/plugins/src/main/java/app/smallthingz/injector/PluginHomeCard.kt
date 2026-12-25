package app.smallthingz.injector

import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.components.NativeAccessoryForeground
import smallthingz.ui.components.NativeDividerLayout
import smallthingz.ui.components.NativeExpansionContent
import smallthingz.ui.components.NativeExpansionView
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeModalWindowRuntime
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSettingsRowStyle
import smallthingz.ui.reverb.ReverbGlyphView
import smallthingz.ui.reverb.ReverbIcon
import smallthingz.ui.text.NativeTypographyRole
import kotlin.math.roundToInt

internal fun pluginListRow(context: Context, ui: InjectorAppearance, minHeightDp: Float) =
    NativeSettingsRow(context, ui.scheme.settingsControls, NativeSettingsRowStyle(minHeightDp = minHeightDp))

/** The view belongs to a single installation. Its model also outlives this view. */
internal class PluginHomeCard(
    private val activity: MainActivity,
    private val ui: InjectorAppearance,
    private val installation: InstalledPlugin,
    private val model: PluginDetailModel,
    initiallyExpanded: Boolean,
    private val onExpanded: (Boolean) -> Unit,
    private val onRemoved: () -> Unit,
) : AutoCloseable {
    val pluginId: String get() = installation.manifest.id
    val sourcePin get() = installation.sourcePin
    val installationId: String get() = installation.installationId
    private val manifest = installation.manifest
    private val hasInputs = !manifest.ui?.inputs.isNullOrEmpty()
    private val hasControls = hasInputs || manifest.ui?.monitor == "cpu"
    private val accordion = manifest.ui?.layout == "accordion" && !manifest.hasApplicationPage()
    private val accordionDescription = manifest.presentation?.description
        ?.takeIf { accordion && !hasControls }
        ?.let { pluginDescription(manifest.name, it) }
    private var expanded = accordion && initiallyExpanded
    private var userToggledExpansion = false
    private var updateAvailable = false
    fun showUpdate(available: Boolean) {
        if (available == updateAvailable) return
        updateAvailable = available
        render()
    }

    private var monitorStarted = false
    private var foreground = false
    private var presentationPaused = false
    private var openingDetails = false
    private var editor: InlinePluginEditor? = null
    private val refreshRequest = PluginRefreshRequest()
    private var refreshApplicationsButton: ActionButton? = null
    private var bodyExpansion: NativeExpansionView? = null
    private val expansionRuntime = if (accordion) NativeModalWindowRuntime(activity) else null
    private val panels = InjectorPanels(activity.window.decorView, ui)
    private val density = activity.resources.displayMetrics.density
    private val bodySpacing = ui.defaults.settingsSelectors.retentionSection
    private val icon = activity.getDrawable(pluginIcon(manifest))

    val view = NativeDividerLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setDividerColor(ui.scheme.border)
    }
    private val versionPill = smallthingz.ui.inject.InjectPluginVersionPill(activity, ui)
    private val header = pluginListRow(activity, ui, 80f).apply { setDetailContent(versionPill) }
    private val toggle = PluginEnableControl(activity, ui, "${manifest.name} enabled", ::setEnabled)
    private val indicator = if (accordion)
        ReverbGlyphView(activity, ReverbIcon.ArrowDropDown, ui.scheme.ink) else null
    private val status = ui.paragraph("", NativeTypographyRole.BODY_SMALL).apply {
        setPaddingRelative(header.paddingStart, 0, header.paddingEnd, dp(bodySpacing.trailingInsetDp))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
    }
    private val settingsRecovery = PluginSettingsRecovery(activity, ui, panels, { model.state },
        { model.reload() }, { model.resetInputs() }).apply {
        view.setPaddingRelative(dp(bodySpacing.sideInsetDp), 0,
            dp(bodySpacing.sideInsetDp), dp(bodySpacing.trailingInsetDp))
    }
    private val bodyAction: () -> Unit = {
        if (foreground && !presentationPaused && !openingDetails) view.withScreenTransitionInput {
            if (accordion) {
                expanded = !expanded
                userToggledExpansion = true
                onExpanded(expanded)
                render()
                if (!expanded && manifest.ui?.monitor != "cpu") editor?.flush()
            } else showDetails()
        }
    }

    init {
        val actions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            indicator?.let { addView(it, LinearLayout.LayoutParams(dp(24), dp(24))) }
            addView(toggle, LinearLayout.LayoutParams(dp(64), dp(48)))
        }
        header.setAccessory(actions, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT),
            indicator?.let { glyph -> NativeAccessoryForeground(glyph::setTintImmediately) })
        header.setOnLongClickListener {
            showActions()
            true
        }
        ViewCompat.replaceAccessibilityAction(header,
            AccessibilityActionCompat.ACTION_LONG_CLICK,
            "Plugin actions") { view, _ -> view.performLongClick() }
        view.addView(header, row())
        view.addView(status, row())
        view.addView(settingsRecovery.view, row())
        render()
    }

    fun attach(reload: Boolean) {
        presentationPaused = false
        monitorStarted = true
        expansionRuntime?.setStarted(true)
        foreground = true
        openingDetails = false
        model.setForegroundActivity(activity)
        model.onChanged = ::render
        val hasState = model.state.installed != null || model.state.error
        model.open(pluginId, null, null)
        if (reload && hasState && !model.state.busy) model.reload()
        render()
    }

    fun pause() {
        // Home has already revoked input. Retain its outgoing pixels, including if flushing
        // an admitted edit synchronously publishes a model update before detach().
        presentationPaused = true
        refreshRequest.cancel()
        foreground = false
        panels.close()
        editor?.flush()
        model.setForegroundActivity(null)
        render()
    }

    fun detach() {
        refreshRequest.cancel()
        monitorStarted = false
        expansionRuntime?.setStarted(false)
        foreground = false
        editor?.setMonitorActive(false)
        model.onChanged = null
        model.setForegroundActivity(null)
    }

    private fun render() {
        if (presentationPaused) return
        val state = model.state
        if (state.removed) {
            refreshRequest.cancel()
            editor?.setMonitorActive(false)
            if (foreground) onRemoved()
            return
        }
        val installed = currentInstallation()
        val inputs = state.inputs
        val summary = if (state.inputs != null || !hasInputs)
            pluginCardSummary(manifest, state.inputs, activity.resources.configuration.locales[0])
        else null
        val showSummary = !accordion || !expanded
        versionPill.bind(manifest.version, updateAvailable, summary, showSummary)
        header.bind(manifest.name, installedCardSubtitle(manifest.version, updateAvailable, summary.takeIf { showSummary }),
            icon = icon, onClick = bodyAction)
        ViewCompat.replaceAccessibilityAction(header, AccessibilityActionCompat.ACTION_CLICK, when {
            !accordion -> "Open plugin"
            expanded -> "Collapse"
            else -> "Expand"
        }) { view, _ -> view.performClick() }
        if (accordion) ViewCompat.setStateDescription(header, if (expanded) "Expanded" else "Collapsed")
        indicator?.apply { rotation = if (expanded) 180f else 0f }
        val checked = isChecked(state, installed)
        val progress = pluginActionProgress(state.loading, state.receipt)
        toggle.bind(checked, canToggle(state, checked, installed), progress)

        val feedback = pluginSettingsFeedback(state, model.inputDrafts.isNotEmpty() || model.rawInputDrafts.isNotEmpty())
            .takeIf { progress == null }
        status.setText(feedback.orEmpty())
        status.setTextColor(if (state.error || state.inputError != null || state.receipt?.status in setOf("fail", "unknown"))
            ui.scheme.error else ui.scheme.muted)
        status.visibility = if (feedback == null) View.GONE else View.VISIBLE
        settingsRecovery.bind(state, accordion && expanded && foreground && !openingDetails, feedback == null)

        val controlsReady = hasControls && installed != null && state.loading == null && inputs != null
        if (accordion && foreground && !openingDetails && bodyExpansion == null &&
            (expanded || manifest.ui?.monitor == "cpu") &&
            (accordionDescription != null || controlsReady || !hasControls && manifest.supportsApplicationRefresh())) {
            val controls = if (hasControls && installed != null && inputs != null) {
                InlinePluginEditor(activity, ui, installed, inputs, model.inputDrafts, model.rawInputDrafts,
                    rootAuthorized = { model.cpuMonitorMayReadRoot(installed) }, showPresentation = false, embedded = true) {
                    model.saveInputs(it)
                }
            } else null
            editor = controls
            val refresh = if (manifest.supportsApplicationRefresh()) {
                ui.filledButton("Refresh applications", MaterialRoundedIcon.RestartAlt) {
                    refreshRequest.request(model.state, active = refreshActive()) { editor?.flush() }
                    dispatchPendingRefresh()
                }
            } else null
            refreshApplicationsButton = refresh
            val runtime = requireNotNull(expansionRuntime)
            val body = object : LinearLayout(activity), NativeExpansionContent {
                override val view: View get() = this
                override fun dispatchTouchEvent(event: MotionEvent): Boolean =
                    expanded && super.dispatchTouchEvent(event)
                override fun close() {
                    controls?.close()
                    refresh?.close()
                }
            }.apply {
                orientation = LinearLayout.VERTICAL
                setPaddingRelative(dp(bodySpacing.sideInsetDp), 0,
                    dp(bodySpacing.sideInsetDp), dp(bodySpacing.trailingInsetDp))
                accordionDescription?.let { addView(ui.paragraph(it, NativeTypographyRole.BODY_MEDIUM), row()) }
                controls?.let { addView(it.view, row()) }
                refresh?.let {
                    addView(it.view, row().apply {
                        topMargin = if (accordionDescription != null || controls != null)
                            dp(bodySpacing.stackedGapDp) else 0
                    })
                }
            }
            bodyExpansion = NativeExpansionView(activity, expanded && !userToggledExpansion, runtime.scope) { body }
                .apply {
                    retainContentOnCollapse()
                    view.addView(this, row(divider = true))
                }
        }
        refreshApplicationsButton?.view?.let {
            it.visibility = if (state.showsApplicationRefresh) View.VISIBLE else View.GONE
            it.button.bind("Refresh applications", refreshActive() && model.canRefreshApplications(),
                ui.scheme.buttonPalette)
        }
        editor?.bind(!state.corruptInputs, state.inputs, state.error || state.receipt?.status == "unknown")
        editor?.bindMonitorExecution(installed?.enabled == true, state.receipt)
        bodyExpansion?.let { reveal ->
            val body = reveal.content?.view as? ViewGroup
            if (body != null) {
                val transferFocus = !expanded && body.hasFocus()
                body.descendantFocusability = if (expanded) ViewGroup.FOCUS_AFTER_DESCENDANTS
                    else ViewGroup.FOCUS_BLOCK_DESCENDANTS
                body.importantForAccessibility = if (expanded) View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                if (transferFocus) {
                    hideEditorIme(body)
                    body.clearFocus()
                    header.requestFocus()
                }
            }
            reveal.visible(expanded)
        }
        editor?.setMonitorActive(monitorStarted && !openingDetails && installed != null)
        dispatchPendingRefresh()
    }

    private fun refreshActive() =
        accordion && expanded && foreground && !openingDetails && currentInstallation() != null

    private fun dispatchPendingRefresh() {
        refreshRequest.dispatch(model.state, active = refreshActive(), saving = model.hasPendingInputWork,
            ready = model.canRefreshApplications(), run = model::refreshApplications)
    }

    private fun currentInstallation() = model.state.installed?.takeIf { it.installationId == installationId }

    private fun isChecked(state: PluginDetailState, installed: InstalledPlugin?): Boolean {
        return state.switchChecked(installed ?: installation)
    }

    private fun canToggle(state: PluginDetailState, checked: Boolean, installed: InstalledPlugin?) =
        foreground && !openingDetails && installed != null && state.canToggle(checked) &&
            (checked || !hasInputs || (!state.corruptInputs && state.inputs != null))

    private fun setEnabled(enabled: Boolean) {
        val state = model.state
        val installed = currentInstallation() ?: return
        val checked = isChecked(state, installed)
        if (enabled == checked || !canToggle(state, checked, installed)) return
        if (!enabled) model.execute("disable")
        else {
            val controls = editor
            if (controls == null) model.saveInputs(emptyMap(), enable = true)
            else controls.submit { model.saveInputs(it, enable = true) }
        }
    }

    private fun deleteReason(): String? {
        val installed = currentInstallation() ?: return "Plugin installation is unavailable."
        val state = model.state
        return when {
            state.removed || !foreground -> "Plugin installation is unavailable."
            state.busy || state.waiting -> "Wait for the current operation to finish."
            state.receipt?.status == "unknown" -> "Check the plugin logs before deleting."
            installed.enabled -> "Disable the plugin before deleting it."
            else -> null
        }
    }

    private fun showActions() {
        if (!foreground || openingDetails) return
        showPluginActions(panels, ui, manifest, deleteReason(),
            onRestore = model.restoreAction(currentInstallation()?.installationId),
            onFiles = { showDetails(PluginActionPage.FILES) },
            onLogs = { showDetails(PluginActionPage.LOGS) },
            onAddTile = activity.tileMenuCallback(currentInstallation()),
            onDelete = {
                confirmPluginDelete(panels, ui, manifest) {
                    val reason = deleteReason()
                    if (reason == null) model.remove()
                    reason
                }
            })
    }

    private fun showDetails(action: PluginActionPage? = null) {
        if (!foreground || openingDetails) return
        openingDetails = true
        closeExpansion()
        val plugin = currentInstallation() ?: installation
        val intent = if (action == null) PluginDetailActivity.installedIntent(activity, plugin)
            else PluginDetailActivity.homeActionIntent(activity, plugin, action)
        activity.startActivity(intent)
    }

    private fun hideEditorIme(body: View) {
        activity.getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(body.windowToken, 0)
    }

    private fun closeExpansion() {
        refreshRequest.cancel()
        refreshApplicationsButton = null
        val reveal = bodyExpansion ?: return
        editor?.view?.let { if (it.hasFocus()) hideEditorIme(it) }
        editor = null
        bodyExpansion = null
        reveal.close()
        view.removeView(reveal)
    }

    override fun close() {
        panels.close()
        detach()
        closeExpansion()
        expansionRuntime?.close()
        toggle.close()
    }

    private fun dp(value: Int) = (value * density).roundToInt()
    private fun row(divider: Boolean = false) =
        NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { dividerTop = divider }
}
