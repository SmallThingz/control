package app.smallthingz.injector

import android.content.Context
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import smallthingz.ui.common.NativeSurfaceInputAdmission
import smallthingz.ui.components.NativeChip
import smallthingz.ui.injector.InjectApplicationChoiceTile
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.util.closePreservingPrimaryFailure

/** Model admission and explanation lifetime around the shared application choice surface. */
internal class ApplicationGridTile(
    context: Context, private val ui: InjectorAppearance,
    private val filter: String = "internet",
    private val sessionUnavailable: () -> ApplicationUnavailableReason? = { null },
    private val onUnavailable: ((SelectableApplication, ApplicationUnavailableReason) -> Unit)? = null,
    sensorDetails: Boolean = false,
    onSelect: (SelectableApplication) -> Unit,
) : InjectApplicationChoiceTile(context, ui) {
    var entry: SelectableApplication? = null
        private set
    private var selectionDetail = ""
    private var closed = false
    private var boundReason: ApplicationUnavailableReason? = null
    private val panels = InjectorPanels(this, ui)
    private val supportsSensorDetails = sensorDetails && filter == "sensors"
    private var sensorExplanation: SensorApplicationDetails? = null
    private var sensorDetailsBound = false

    init {
        onSelectionRequest = activate@{
            val app = entry?.takeUnless { closed } ?: return@activate false
            val reason = unavailableReason(app)
            if (reason != null) explain(app, reason) else onSelect(app)
            true
        }
        onExplanationRequest = activate@{
            val app = entry?.takeUnless { closed } ?: return@activate false
            // A stale explanation never turns into selection when admission changes.
            val reason = unavailableReason(app) ?: return@activate false
            explain(app, reason)
            true
        }
    }

    fun bindEntry(value: SelectableApplication) {
        if (closed) return
        unbindEntry()
        entry = value
    }
    fun unbindEntry() {
        // Revoke the binding before any disposal callback can fail or re-enter input.
        entry = null
        boundReason = null
        selectionDetail = ""
        val revoked = closePreservingPrimaryFailure(null) { bindSensorDetails(false) }
        val failure = closePreservingPrimaryFailure(revoked, ::clearBinding)
        val panelFailure = closePreservingPrimaryFailure(failure, panels::close)
        closePreservingPrimaryFailure(panelFailure) { sensorExplanation?.dismiss() }?.let { throw it }
    }
    fun bindState(state: ApplicationTileState, pluginEnabled: Boolean) {
        val app = entry ?: return
        val description = when {
            state.pending && state.selected -> "Blocking"
            state.pending -> "Unblocking"
            state.blocked -> "Blocked"
            state.selected && !pluginEnabled -> "Paused"
            else -> "Allowed"
        }
        bindChoice(state.selected, state.pending, description +
            if (app.sharedPackages.size > 1) ", shared by ${app.sharedPackages.size} apps" else "")
    }

    /** Staged selection has no blocking/pending claim until its owner confirms. */
    fun bindSelection(selected: Boolean, detail: String = selectionDetail) {
        selectionDetail = detail
        // Metadata describes the app; the checkbox supplies its changing checked state.
        bindChoice(selected, pending = false, description = null, detail = detail)
    }

    private fun bindChoice(selected: Boolean, pending: Boolean, description: String?, detail: String = "") {
        val app = entry ?: return
        if (closed) return
        val reason = unavailableReason(app)
        if (boundReason != reason) dismissExplanation()
        boundReason = reason
        super.bindChoice(
            label = app.label,
            description = listOf(app.label, app.packageName, detail).filter(String::isNotBlank).joinToString(", "),
            selected = selected,
            pending = pending,
            stateDescription = description,
            unavailableDescription = reason?.message,
            explanationDescription = listOf(app.label, app.packageName, "Why unavailable", detail)
                .filter(String::isNotBlank).joinToString(", "),
        )
        bindSensorDetails(supportsSensorDetails)
    }

    /** Control's retained shared tile exposes native choice Views, without the newer helper. */
    private fun bindSensorDetails(enabled: Boolean) {
        if (sensorDetailsBound == enabled) return
        sensorDetailsBound = enabled
        for (index in 0 until childCount) {
            val choice = getChildAt(index) as? NativeChip ?: continue
            choice.cancelPendingInputEvents()
            choice.setOnLongClickListener(if (enabled) View.OnLongClickListener {
                generateSequence(choice.parent as? View) { it.parent as? View }
                    .filterIsInstance<NativeSurfaceInputAdmission>()
                    .all { it.admitsSurfaceInput(choice) } && explainSensors()
            } else null)
            choice.isLongClickable = enabled
            val action = AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK
            if (enabled) ViewCompat.replaceAccessibilityAction(choice, action, "Sensor details") { view, _ ->
                view.performLongClick()
            } else ViewCompat.removeAccessibilityAction(choice, action.id)
        }
    }

    private fun unavailableReason(app: SelectableApplication) =
        coreApplicationUnavailableReason(app, filter) ?: sessionUnavailable()

    private fun explain(app: SelectableApplication, reason: ApplicationUnavailableReason) {
        if (closed || entry !== app) return
        sensorExplanation?.dismiss()
        if (onUnavailable != null) onUnavailable.invoke(app, reason)
        else panels.show(app.label) { body, dismiss, owned ->
            body.addView(ui.paragraph(reason.message, NativeTypographyRole.BODY_SMALL))
            val close = ui.textButton("Close", smallthingz.ui.icons.MaterialRoundedIcon.Close, dismiss::cancel)
            owned += close
            body.setFooter(close.view)
        }
    }

    /** Secondary action only; selection remains owned by onSelectionRequest. */
    fun explainSensors(): Boolean {
        val app = entry?.takeUnless { closed } ?: return false
        if (!supportsSensorDetails) return false
        val explanation = sensorExplanation ?: SensorApplicationDetails(this, ui).also { sensorExplanation = it }
        panels.close()
        explanation.show(app, unavailableReason(app))
        return true
    }

    fun dismissExplanation() {
        val failure = closePreservingPrimaryFailure(null, panels::close)
        closePreservingPrimaryFailure(failure) { sensorExplanation?.dismiss() }?.let { throw it }
    }

    override fun onDetachedFromWindow() {
        try { dismissExplanation() } finally { super.onDetachedFromWindow() }
    }

    override fun close() {
        if (closed) return
        closed = true
        val failure = closePreservingPrimaryFailure(null, ::unbindEntry)
        val detailFailure = closePreservingPrimaryFailure(failure) { sensorExplanation?.close() }
        closePreservingPrimaryFailure(detailFailure) { super.close() }?.let { throw it }
    }
}
