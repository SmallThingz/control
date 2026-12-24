package app.smallthingz.injector

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.ComponentActivity
import androidx.core.view.doOnPreDraw
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.controls.ControlStyle
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView

/**
 * Ordinary Settings presentation in the host's existing root; the host owns insets and permission policy.
 * The tree belongs to the Activity; publication tokens belong to one admitted visit.
 */
internal class SettingsContent(
    private val activity: ComponentActivity,
    private val ui: InjectorAppearance,
    val view: LinearLayout,
    catalogAdd: CatalogAddState?,
    services: List<Capability>,
    androidPermissions: List<Capability>,
    onBack: () -> Unit,
    private val onRecovery: () -> Unit,
    private val onRequest: (Capability) -> Unit,
    buildStep: (Int) -> Unit = {},
) : AutoCloseable {
    private val style = ControlStyle(activity, ui.scheme.pageControls)
    private val rows = linkedMapOf<Capability, CapabilityRow>()
    val capabilities: List<Capability> = services + androidPermissions
    private var closed = false
    private var active = true
    private var inputActive = true
    private var visit = 0L
    private lateinit var notice: ParagraphView
    private val pendingRecovery: Lazy<View>
    private var recoveryRow: NativeSettingsRow? = null
    private val sections: SettingsSections
    private val scroll: ScrollView

    init {
        val back = ui.semanticIconAction({ view }, "Back", MaterialRoundedIcon.ArrowBack) {
            if (inputAllowed()) onBack()
        }
        val title = if (PluginHost.isHosted(activity)) activity.intent.getStringExtra(android.content.Intent.EXTRA_TITLE) else null
        view.addView(ui.centeredToolbar(back, title ?: "Settings"), item())
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(style.dp(ui.spacing.HORIZONTAL_DP), 0,
                style.dp(ui.spacing.HORIZONTAL_DP), style.dp(ui.spacing.BOTTOM_DP))
        }
        buildStep(1)
        content.addView(ui.sectionTitle("Privileged access"), item(8))
        content.addView(capabilityGroup(services), item(ui.spacing.SECTION_VERTICAL_DP))
        content.addView(ui.sectionTitle("Android permissions"), item(8))
        content.addView(capabilityGroup(androidPermissions), item(ui.spacing.SECTION_VERTICAL_DP))
        buildStep(2)
        pendingRecovery = lazy(LazyThreadSafetyMode.NONE) {
            val recovery = ui.settingsRow().also { recoveryRow = it }
            ui.group {
                addRow(recovery, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }.apply { visibility = View.GONE }.also {
                content.addView(it, content.indexOfChild(notice), item(ui.spacing.SECTION_VERTICAL_DP))
            }
        }
        notice = ui.paragraph("", NativeTypographyRole.BODY_MEDIUM, ui.scheme.muted).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        content.addView(notice, item())
        buildStep(3)
        sections = SettingsSections(activity, ui, content, catalogAdd)
        buildStep(4)
        scroll = ScrollView(activity).apply {
            ui.bindScrollAppearance(this)
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            id = android.R.id.list
            isFillViewport = true
            addView(content)
        }
        view.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        buildStep(5)
    }

    private fun capabilityGroup(capabilities: List<Capability>) = ui.group {
        capabilities.forEachIndexed { index, capability ->
            val row = CapabilityRow(activity, ui, capability) { this@SettingsContent.view }
            rows[capability] = row
            addRow(row, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { dividerTop = index > 0 })
        }
    }

    fun bindCapability(capability: Capability, state: CapabilityState, busy: Boolean, enabled: Boolean) {
        if (!admitted()) return
        val owner = visit
        rows.getValue(capability).bind(state, busy, enabled) { if (inputAllowed(owner)) onRequest(capability) }
    }

    fun showRecovery(show: Boolean) {
        if (!admitted()) return
        if (show) {
            pendingRecovery.value.visibility = View.VISIBLE
            val owner = visit
            recoveryRow?.bind("Continue setup", "Previous request is unconfirmed. Check its provider before continuing.",
                onClick = { if (inputAllowed(owner)) onRecovery() })
        }
        else if (pendingRecovery.isInitialized()) pendingRecovery.value.visibility = View.GONE
    }

    fun showNotice(text: String?) {
        if (!admitted()) return
        // Row updates can retain the same failure/action reason; do not reannounce it.
        val value = text.orEmpty()
        if (notice.getText().toString() != value) notice.setText(value)
        notice.visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    fun refreshSections(afterLoad: () -> Unit) {
        if (!admitted()) return
        val owner = visit
        sections.restoreAddDialog()
        sections.refresh { if (admitted(owner)) afterLoad() }
    }

    fun scrollToCatalogs() {
        if (!admitted()) return
        val heading = sections.catalogsHeading ?: return
        val owner = visit
        scroll.doOnPreDraw { if (admitted(owner)) scroll.scrollTo(0, heading.top) }
    }

    private fun admitted(owner: Long = visit) = !closed && active && owner == visit
    private fun inputAllowed(owner: Long = visit) = admitted(owner) && inputActive

    /** Bind before reveal while the host's transition fence still owns pointer/key dispatch. */
    fun preparePresentation(): Presentation {
        setPresentation(active = true, allowInput = false)
        return presentation()
    }

    /** Revoke before outgoing motion. Temporary host pause is not a new visit. */
    fun setActive(value: Boolean) {
        setPresentation(active = value, allowInput = value)
    }

    private fun setPresentation(active: Boolean, allowInput: Boolean) {
        if (closed || this.active == active && inputActive == allowInput) return
        if (this.active != active) ++visit
        this.active = active
        inputActive = allowInput
        view.importantForAccessibility = if (allowInput) {
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        sections.setActive(active, allowInput)
    }

    val hasOpenPanel: Boolean get() = sections.hasOpenPanel
    val scrollPosition: Int get() = scroll.scrollY

    fun restoreScrollPosition(position: Int) {
        if (!admitted()) return
        val owner = visit
        scroll.doOnPreDraw { if (admitted(owner)) scroll.scrollTo(0, position.coerceAtLeast(0)) }
    }

    /** Capture once when preparing/opening a visit, never look up a token in an async completion. */
    fun presentation() = Presentation(visit)

    inner class Presentation internal constructor(private val owner: Long) {
        // Publication admission includes preparation; actions have separate input admission.
        val isActive: Boolean get() = admitted(owner)
        fun bindCapability(capability: Capability, state: CapabilityState, busy: Boolean, enabled: Boolean) {
            if (isActive) this@SettingsContent.bindCapability(capability, state, busy, enabled)
        }
        fun showRecovery(show: Boolean) { if (isActive) this@SettingsContent.showRecovery(show) }
        fun showNotice(text: String?) { if (isActive) this@SettingsContent.showNotice(text) }
        fun refreshSections(afterLoad: () -> Unit) { if (isActive) this@SettingsContent.refreshSections(afterLoad) }
        fun scrollToCatalogs() { if (isActive) this@SettingsContent.scrollToCatalogs() }
    }

    override fun close() {
        if (closed) return
        closed = true
        sections.close()
    }

    private fun item(bottom: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        bottomMargin = style.dp(bottom)
    }
}
