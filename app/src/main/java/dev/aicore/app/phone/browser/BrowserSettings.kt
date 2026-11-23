package dev.aicore.app.phone.browser

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneStyle
import smallthingz.ui.components.NativeCenteredTopBarLayout
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSegmentedControl
import smallthingz.ui.components.NativeToggleRow

internal data class BrowserSiteIdentity(val origin: String?, val verifiedOrigin: String?) {
    fun canEdit(currentOrigin: String?): Boolean =
        verifiedOrigin != null && verifiedOrigin == currentOrigin
}

internal fun browserSiteIdentityRow(context: Context, style: PhoneStyle, identity: BrowserSiteIdentity) =
    NativeSettingsRow(context, style.settingsSelectionPalette).apply {
        val verified = identity.verifiedOrigin != null
        val connection = if (verified) R.string.browser_secure_connection else R.string.browser_unverified_connection
        val symbol = if (verified) BrowserSymbol.LOCK else BrowserSymbol.WEB
        bind(identity.origin ?: context.getString(R.string.browser_no_site),
            detail = identity.origin?.let { context.getString(connection) },
            icon = context.getDrawable(symbol.drawable))
        titleView.textDirection = View.TEXT_DIRECTION_LTR
    }

internal class BrowserSettings(
    context: Context,
    private val style: PhoneStyle,
    @StringRes titleId: Int,
    onBack: () -> Unit,
) : LinearLayout(context), AutoCloseable {
    private val back = style.icon(BrowserSymbol.BACK.drawable, context.getString(R.string.browser_back_to_browser), onBack)
    private var undoDraft: () -> Unit = {}
    private var applyDraft: () -> Unit = {}
    private val undo = style.toolbarIcon(R.drawable.rc_material_undo, context.getString(R.string.rc_settings_undo)) {
        undoDraft()
    }
    private val apply = style.toolbarIcon(R.drawable.rc_material_check, context.getString(R.string.rc_settings_apply)) {
        applyDraft()
    }
    private val draftActions = LinearLayout(context).apply {
        orientation = HORIZONTAL
        addView(undo.apply { visibility = View.GONE })
        addView(apply.apply { visibility = View.GONE })
    }
    private val draftBindings = mutableListOf<() -> Unit>()
    private val groups = LinearLayout(context).apply {
        orientation = VERTICAL
        setPaddingRelative(style.dp(16), style.dp(12), style.dp(16), style.dp(16))
    }
    private val feedback = style.text(secondary = true).apply {
        setPaddingRelative(style.dp(16), style.dp(8), style.dp(16), 0)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
    }
    private val toggles = mutableListOf<NativeToggleRow>()
    private val selectors = mutableListOf<NativeSegmentedControl>()
    private val permissionBindings = mutableListOf<() -> Unit>()

    init {
        orientation = VERTICAL
        isFocusableInTouchMode = true
        background = style.background()
        val title = context.getString(titleId)
        ViewCompat.setAccessibilityPaneTitle(this, title)
        val heading = style.text(title, heading = true, role = style.appearance.toolbars.centeredTitleRole)
        addView(NativeCenteredTopBarLayout(context, style.textDensity.density, back, heading, draftActions,
            style.appearance.toolbars).apply { background = style.background(topBar = true) },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(feedback, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(ScrollView(context).apply {
            isFillViewport = true
            addView(groups, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) permissionBindings.forEach { it() }
    }

    fun bindDraft(dirty: Boolean, onUndo: () -> Unit, onApply: () -> Unit) {
        undoDraft = onUndo
        applyDraft = onApply
        if (!dirty && draftActions.hasFocus()) focusBackAction()
        undo.visibility = if (dirty) View.VISIBLE else View.GONE
        apply.visibility = undo.visibility
        draftBindings.forEach { it() }
    }

    fun focusBackAction() {
        if (!back.requestFocus()) requestFocus()
    }

    fun showFeedback(message: String) {
        feedback.text = message
        feedback.visibility = View.VISIBLE
    }

    fun clearFeedback(message: String) {
        if (!message.contentEquals(feedback.text)) return
        feedback.text = ""
        feedback.visibility = View.GONE
    }

    fun group(@StringRes label: Int?, vararg rows: View) {
        label?.let { groups.addView(style.sectionLabel(it, topInset = groups.childCount > 0)) }
        val surface = style.settingsGroup().apply {
            rows.forEachIndexed { index, row ->
                addRow(row, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    dividerTop = index > 0
                })
            }
        }
        groups.addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun toggle(
        @StringRes label: Int,
        checked: () -> Boolean,
        enabled: Boolean = true,
        detail: ((Boolean) -> Int)? = null,
        changed: (Boolean) -> Unit,
    ): NativeToggleRow {
        val secondary = detail?.let { style.text(secondary = true) }
        lateinit var row: NativeToggleRow
        fun bind() {
            val value = checked()
            if (detail != null) secondary?.setText(detail(value))
            style.bindToggle(row, value, enabled)
        }
        row = style.toggle(style.text(context.getString(label)), secondary) { value ->
            changed(value)
            bind()
        }
        toggles.add(row)
        draftBindings.add(::bind)
        bind()
        return row
    }

    fun searchEngine(current: () -> BrowserSearchEngine, select: (BrowserSearchEngine) -> Unit): View {
        val selector = style.settingsSegments { true }.apply { filterTouchesWhenObscured = true }
        val choices = listOf(
            NativeChoice(BrowserSearchEngine.DUCKDUCKGO.name, context.getString(R.string.browser_search_duckduckgo)),
            NativeChoice(BrowserSearchEngine.GOOGLE.name, context.getString(R.string.browser_search_google)),
        )
        fun bind() = selector.bind(choices, current().name, style.settingsSelectionPalette)
        selector.onSelectionRequest = { id ->
            select(BrowserSearchEngine.valueOf(id))
            current().name == id
        }
        selectors.add(selector)
        draftBindings.add(::bind)
        bind()
        return selector
    }

    fun permission(
        permission: BrowserSitePermission,
        current: () -> BrowserPermissionChoice,
        openAndroidSettings: (BrowserPermissionRecovery) -> Unit,
        select: (BrowserPermissionChoice) -> Boolean,
    ): View {
        val title = context.getString(permission.label)
        val recoveryRow = NativeSettingsRow(context, style.settingsSelectionPalette).apply {
            filterTouchesWhenObscured = true
        }
        val selector = style.settingsSegments { true }.apply { filterTouchesWhenObscured = true }
        val choices = BrowserPermissionChoice.entries.map { choice ->
            val label = context.getString(choice.label)
            NativeChoice(choice.name, label,
                contentDescription = context.getString(R.string.browser_permission_choice_description, title, label))
        }
        fun bind() {
            val choice = current()
            selector.bind(choices, choice.name, style.settingsSelectionPalette)
            val recovery = permission.androidRecovery(context).takeUnless { choice == BrowserPermissionChoice.BLOCK }
            recoveryRow.visibility = if (recovery == null) View.GONE else View.VISIBLE
            if (recovery != null) {
                recoveryRow.bind(
                    context.getString(recovery.action),
                    detail = context.getString(recovery.reason),
                    icon = context.getDrawable(BrowserSymbol.SETTINGS.drawable),
                    onClick = {
                        permission.androidRecovery(context)?.let(openAndroidSettings)
                        bind()
                    },
                )
            }
        }
        selector.onSelectionRequest = { id ->
            val requested = BrowserPermissionChoice.valueOf(id)
            val accepted = select(requested)
            val appliedAsRequested = accepted && current() == requested
            if (appliedAsRequested) bind()
            else if (accepted) selector.post { if (selector.isAttachedToWindow) bind() }
            appliedAsRequested
        }
        selectors.add(selector)
        permissionBindings.add(::bind)
        bind()
        return LinearLayout(context).apply {
            orientation = VERTICAL
            setPaddingRelative(0, style.dp(8), 0, style.dp(8))
            addView(style.selectorRow(title, selector), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(recoveryRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    fun setting(
        @StringRes title: Int,
        @StringRes value: Int? = null,
        @StringRes detail: Int? = null,
        action: (() -> Unit)? = null,
    ) = NativeSettingsRow(context, style.settingsSelectionPalette).apply {
        bind(context.getString(title), detail?.let(context::getString), value = value?.let(context::getString), onClick = action)
        filterTouchesWhenObscured = true
    }

    override fun close() {
        back.close()
        undoDraft = {}
        applyDraft = {}
        draftBindings.clear()
        toggles.forEach { it.close() }
        selectors.forEach { it.close() }
        permissionBindings.clear()
    }
}
