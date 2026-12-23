package dev.aicore.app.phone.browser

import android.content.Context
import android.graphics.Bitmap
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneStyle
import smallthingz.ui.reverb.ReverbBrowserPanelTab
import smallthingz.ui.reverb.ReverbBrowserPanelTabAction
import smallthingz.ui.reverb.ReverbBrowserPanelTabs

/** Owns tab callbacks and preview references; the library owns overview presentation. */
internal class BrowserTabOverview(
    context: Context,
    style: PhoneStyle,
    onBack: () -> Unit,
    onNewTab: () -> Unit,
    onMove: (key: Any, targetKey: Any) -> Unit,
) : ReverbBrowserPanelTabs<Long>(context, style.reverbTheme, context.getString(R.string.rc_browser_tabs),
    context.getString(R.string.rc_browser_back_to_browser), context.getString(R.string.rc_browser_new_tab)) {
    data class Entry(
        val key: Any,
        val title: String,
        val origin: String?,
        val hasPage: Boolean,
        val preview: Bitmap?,
        val current: Boolean,
        val select: () -> Unit,
        val close: () -> Unit,
    )

    private val entries = linkedMapOf<Long, Entry>()
    private val identities = mutableMapOf<Any, Long>()
    private var nextIdentity = 0L
    init {
        onTabMove = move@{ key, targetKey ->
            if (panelClosed || key == targetKey) return@move
            val source = entries[key] ?: return@move
            val target = entries[targetKey] ?: return@move
            onMove(source.key, target.key)
        }
        onTabAction = { key, action ->
            when (action) {
                ReverbBrowserPanelTabAction.BACK -> onBack()
                ReverbBrowserPanelTabAction.NEW -> onNewTab()
                ReverbBrowserPanelTabAction.SELECT -> entries[key]?.select?.invoke()
                ReverbBrowserPanelTabAction.CLOSE -> entries[key]?.close?.invoke()
            }
        }
    }

    fun bind(entries: List<Entry>) {
        if (panelClosed) return
        require(entries.map { it.key }.toSet().size == entries.size) { "Tab keys must be unique" }
        val keys = entries.map { it.key }.toSet()
        identities.keys.retainAll(keys)
        this.entries.clear()
        entries.forEach { this.entries[identities.getOrPut(it.key) { ++nextIdentity }] = it }
        bindTabs(resources.getQuantityString(R.plurals.rc_browser_tab_count, entries.size, entries.size),
            entries.mapIndexed { index, entry -> content(index, entry) })
    }

    fun update(entry: Entry) {
        if (panelClosed) return
        val id = identities[entry.key] ?: return
        entries[id] = entry
        updateTab(content(entries.keys.indexOf(id), entry))
    }

    /**
     * Release entry, library card and drawable references in place. updateTab replaces the card's
     * snapshot and binds its fallback icon, retaining keyed views, callbacks, order and scroll.
     * Rendering may still hold a preview; the browser must not recycle published bitmaps.
     */
    fun clearPreviews() {
        if (panelClosed) return
        entries.values.toList().forEach { entry ->
            if (entry.preview != null) update(entry.copy(preview = null))
        }
    }

    private fun content(index: Int, entry: Entry) = ReverbBrowserPanelTab(identities.getValue(entry.key), entry.title, entry.origin,
        entry.preview, context.getDrawable(if (entry.hasPage) BrowserSymbol.WEB.drawable else BrowserSymbol.TABS.drawable),
        entry.current, context.getString(R.string.rc_browser_current_tab),
        context.getString(R.string.rc_browser_close_tab_description, index + 1, entry.title))

    override fun close() {
        if (panelClosed) return
        onTabMove = null
        super.close()
        entries.clear()
        identities.clear()
    }
}

internal fun browserTabColumns(widthDp: Float): Int = ReverbBrowserPanelTabs.columnCount(widthDp)
