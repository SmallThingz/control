package app.smallthingz.injector

import android.view.View
import android.widget.LinearLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.text.NativeTypographyRole
import kotlin.math.roundToInt

/** The tile owns this shared sheet: rebinding, detach, pause and close revoke its presentation. */
internal class SensorApplicationDetails(private val anchor: View, private val ui: InjectorAppearance) : AutoCloseable {
    private val panels = InjectorPanels(anchor, ui)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var closed = false

    fun show(app: SelectableApplication, unavailable: ApplicationUnavailableReason?) {
        if (closed) return
        panels.show(app.label) { body, dismiss, owned ->
            fun section(parent: LinearLayout, title: String, text: String) {
                parent.addView(ui.paragraph(title, NativeTypographyRole.LABEL_LARGE).apply { isAccessibilityHeading = true },
                    LinearLayout.LayoutParams(-1, -2).apply {
                        topMargin = (ui.spacing.CONTROL_GAP_DP * anchor.resources.displayMetrics.density).roundToInt()
                    })
                parent.addView(ui.paragraph(text, NativeTypographyRole.BODY_SMALL))
            }
            body.addView(ui.paragraph(app.packageName, NativeTypographyRole.BODY_SMALL, ui.scheme.muted))
            unavailable?.let { section(body, "Unavailable", it.message) }
            body.addView(ui.paragraph(sensorApplicationEvidence(app.evidence), NativeTypographyRole.BODY_SMALL))
            val declarations = LinearLayout(anchor.context).apply { orientation = LinearLayout.VERTICAL }
            declarations.addView(ui.paragraph("Loading app declarations…", NativeTypographyRole.BODY_SMALL).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
            body.addView(declarations)
            section(body, "Blocking scope", SENSOR_APPLICATION_BLOCKING_SCOPE)
            if (app.sharedPackages.size > 1) section(body, "Apps sharing access",
                "Android groups these apps together. Blocking affects all of them:\n" +
                    app.sharedPackages.sorted().joinToString("\n") +
                    if (app.evidence == SensorEvidence.OBSERVED) "\n\nThe observed use may belong to any app in this group." else "")
            val close = ui.textButton("Close", MaterialRoundedIcon.Close, dismiss::cancel)
            owned += close
            body.setFooter(close.view)
            val request = SensorApplicationDetailsRequest(scope,
                lookup = SensorApplicationDetailsReader.read(anchor.context, app.packageName, app.uid),
                publish = { result, failure ->
                    declarations.removeAllViews()
                    if (result != null) sensorApplicationDeclarationSections(result).forEach { section(declarations, it.title, it.text) }
                    else declarations.addView(ui.paragraph(failure.orEmpty(), NativeTypographyRole.BODY_SMALL).apply {
                        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                    })
                })
            owned += request
            request.start()
        }
    }

    fun dismiss() = panels.close()

    override fun close() {
        if (closed) return
        closed = true
        try { panels.close() } finally { scope.cancel() }
    }
}
