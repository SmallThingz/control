package dev.aicore.app.phone.browser

import android.content.Context
import android.view.View
import androidx.annotation.StringRes
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneStyle
import smallthingz.ui.common.ToggleState
import smallthingz.ui.reverb.*

internal class BrowserDropdown<T>(
    context: Context, style: PhoneStyle, title: String,
    values: List<T>, private val current: () -> T,
    private val label: (T) -> String, select: (T) -> Unit,
) : AutoCloseable {
    private val description = ReverbBrowserPanelSetting(title, icon = context.getDrawable(R.drawable.rc_material_expand_more), actionId = "choose")
    val row: ReverbBrowserPanelSettingRow
    private var popup: ReverbBrowserChromePopup? = null

    init {
        row = ReverbBrowserPanelSettingRow(context, style.reverbTheme, description) {
            if (popup != null) return@ReverbBrowserPanelSettingRow
            val anchor = anchor()
            val items = values.mapIndexed { index, item ->
                ReverbBrowserChromeRow(index.toString(), label(item), enabled = item != current())
            }
            val menu = ReverbBrowserChromePopup(anchor, style.reverbTheme, ReverbBrowserChromeMenuKind.NAVIGATION,
                ReverbBrowserChromeMenuContent(title, rows = items),
                canUse = { anchor.isShown && anchor.isEnabled },
                onAction = { id -> select(values[id.toInt()]); bind() },
                onRetired = { popup = null })
            popup = menu
            if (!menu.show()) popup = null
        }
        bind()
    }
    private fun anchor() = row.view
    fun bind() = row.bindContent(description.copy(value = label(current())))
    override fun close() {
        popup?.close()
        popup = null
        row.close()
    }
}

internal fun searchDropdown(context: Context, style: PhoneStyle, current: () -> BrowserSearchEngine,
                            select: (BrowserSearchEngine) -> Unit) =
    BrowserDropdown(context, style, context.getString(R.string.browser_search_engine),
        BrowserSearchEngine.entries, current, { engine ->
            when (engine) {
                BrowserSearchEngine.BRAVE -> "Brave"
                BrowserSearchEngine.DUCKDUCKGO -> context.getString(R.string.browser_search_duckduckgo)
                BrowserSearchEngine.GOOGLE -> context.getString(R.string.browser_search_google)
            }
        }, select)


internal data class BrowserSiteIdentity(val origin: String?, val verifiedOrigin: String?) {
    fun canEdit(currentOrigin: String?): Boolean =
        verifiedOrigin != null && verifiedOrigin == currentOrigin
}

internal fun browserSiteIdentityRow(context: Context, style: PhoneStyle, identity: BrowserSiteIdentity) =
    reverbBrowserPanelSiteIdentity(context, style.reverbTheme,
        identity.origin ?: context.getString(R.string.browser_no_site),
        identity.origin?.let { context.getString(if (identity.verifiedOrigin != null)
            R.string.browser_secure_connection else R.string.browser_unverified_connection) },
        context.getDrawable(if (identity.verifiedOrigin != null) BrowserSymbol.LOCK.drawable else BrowserSymbol.WEB.drawable))

/** Browser state and resource adapter; all panel presentation belongs to the shared library. */
internal class BrowserSettings(
    context: Context,
    private val style: PhoneStyle,
    @StringRes titleId: Int,
    onBack: () -> Unit,
) : ReverbBrowserPanelSettings(context, style.reverbTheme, context.getString(titleId),
    context.getString(R.string.browser_back_to_browser), context.getString(R.string.rc_settings_undo),
    context.getString(R.string.rc_settings_apply)) {
    private var undoDraft: () -> Unit = {}
    private var applyDraft: () -> Unit = {}
    private val draftBindings = mutableListOf<() -> Unit>()
    private val permissionBindings = mutableListOf<() -> Unit>()
    private val rows = mutableMapOf<View, ReverbBrowserPanelRow>()
    private var nextId = 0
    private fun rowId() = (++nextId).toString()

    init {
        onPanelAction = { action ->
            when (action) {
                ReverbBrowserPanelSettingsAction.BACK -> onBack()
                ReverbBrowserPanelSettingsAction.UNDO -> undoDraft()
                ReverbBrowserPanelSettingsAction.APPLY -> applyDraft()
            }
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && !panelClosed) permissionBindings.forEach { it() }
    }

    fun bindDraft(dirty: Boolean, onUndo: () -> Unit, onApply: () -> Unit) {
        if (panelClosed) return
        undoDraft = onUndo
        applyDraft = onApply
        bindPendingActions(dirty)
        draftBindings.forEach { it() }
    }

    fun group(@StringRes label: Int?, vararg rows: View) {
        addGroup(label?.let(context::getString), rows.map {
            this.rows[it] ?: (it as? ReverbBrowserPanelRow)
                ?: error("Browser Settings requires a shared semantic row")
        })
    }

    fun toggle(
        @StringRes label: Int,
        checked: () -> Boolean,
        enabled: Boolean = true,
        detail: ((Boolean) -> Int)? = null,
        changed: (Boolean) -> Unit,
    ): View {
        fun state(): ToggleState {
            val value = checked()
            return ToggleState(context.getString(label), value, enabled, detail?.let { context.getString(it(value)) })
        }
        lateinit var row: ReverbBrowserPanelToggle
        row = createToggle(rowId(), state()) { _, value ->
            changed(value)
            row.bind(state())
        }
        rows[row.view] = row
        draftBindings.add { row.bind(state()) }
        return row.view
    }

    private var engineMenu: BrowserDropdown<BrowserSearchEngine>? = null
    fun searchEngine(current: () -> BrowserSearchEngine, select: (BrowserSearchEngine) -> Unit): View {
        val menu = searchDropdown(context, style, current, select)
        engineMenu = menu
        draftBindings.add(menu::bind)
        return menu.row
    }

    fun permission(
        permission: BrowserSitePermission,
        current: () -> BrowserPermissionChoice,
        openAndroidSettings: (BrowserPermissionRecovery) -> Unit,
        select: (BrowserPermissionChoice) -> Boolean,
    ): View {
        val title = context.getString(permission.label)
        val choices = BrowserPermissionChoice.entries.map {
            val label = context.getString(it.label)
            ReverbBrowserPanelOption(it.name, label,
                context.getString(R.string.browser_permission_choice_description, title, label))
        }
        val recoveryId = rowId()
        lateinit var selector: ReverbBrowserPanelChoice
        fun bind() {
            if (panelClosed) return
            val choice = current()
            val recovery = permission.androidRecovery(context).takeUnless { choice == BrowserPermissionChoice.BLOCK }
            selector.bind(choices, choice.name, recovery?.let {
                ReverbBrowserPanelSetting(context.getString(it.action), context.getString(it.reason),
                    icon = context.getDrawable(BrowserSymbol.SETTINGS.drawable), actionId = recoveryId)
            })
        }
        selector = createChoice(rowId(), title, choices, current().name,
            onSelect = { _, id ->
                val requested = BrowserPermissionChoice.valueOf(id)
                val accepted = select(requested)
                val appliedAsRequested = accepted && current() == requested
                if (appliedAsRequested) bind()
                else if (accepted) selector.post { if (!panelClosed && selector.isAttachedToWindow) bind() }
                appliedAsRequested
            },
            onAction = { id ->
                if (id == recoveryId && current() != BrowserPermissionChoice.BLOCK) {
                    permission.androidRecovery(context)?.let(openAndroidSettings)
                    bind()
                }
            })
        rows[selector.view] = selector
        permissionBindings.add(::bind)
        bind()
        return selector.view
    }

    fun setting(
        @StringRes title: Int,
        @StringRes value: Int? = null,
        @StringRes detail: Int? = null,
        action: (() -> Unit)? = null,
    ): ReverbBrowserPanelSettingRow {
        val id = action?.let { rowId() }
        return createSetting(ReverbBrowserPanelSetting(context.getString(title), detail?.let(context::getString),
            value?.let(context::getString), actionId = id)) { requested ->
            if (requested == id) action.invoke()
        }.also { rows[it] = it }
    }

    override fun close() {
        if (panelClosed) return
        engineMenu?.close()
        super.close()
        undoDraft = {}; applyDraft = {}
        draftBindings.clear(); permissionBindings.clear(); rows.clear()
    }
}
