package app.smallthingz.injector

import android.app.Application
import android.content.Context
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import androidx.core.view.doOnNextLayout
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.reverb.ReverbLibraryLayout
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeChoiceSemantics
import smallthingz.ui.components.applicationGrid
import smallthingz.ui.components.NativeJoinedApplicationRecyclerView
import smallthingz.ui.text.NativeTypographyRole
import java.io.Closeable
import kotlin.math.roundToInt

/** A destination, not a staged picker. Tiles stay interactive while their accepted edits settle. */
internal class PluginApplicationPage(
    context: Context, private val ui: InjectorAppearance, private val plugin: InstalledPlugin,
    inputRoot: View, saved: Bundle? = null,
    private val iconDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AutoCloseable {
    private val density = context.resources.displayMetrics.density
    private val gridRecipe = ui.defaults.applicationGrid
    private val app = context.applicationContext
    private val sensors = plugin.manifest.ui!!.inputs.single().applicationFilter == "sensors"
    private val session = ApplicationAccessSession.get(app as Application, plugin)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val panels = InjectorPanels(inputRoot, ui)
    private var observation: Closeable? = null
    private var catalog: ApplicationCatalog? = null
    private var section = saved?.getString("section")?.takeIf { it == "system" } ?: "installed"
    private var loadFailure: String? = null
    private var loading = "Loading apps…"
    private var catalogLoading = true
    private var catalogJob: Job? = null
    private val scrollRestoration = PendingApplicationScroll(saved?.getParcelable<android.os.Parcelable>("grid"))
    private var restoringScroll: android.os.Parcelable? = null
    private var query = saved?.getString("query").orEmpty()
    private var querySelectionStart = saved?.getInt("querySelectionStart", query.length) ?: query.length
    private var querySelectionEnd = saved?.getInt("querySelectionEnd", query.length) ?: query.length
    private var searchFocused = saved?.getBoolean("searchFocused") == true
    private var closed = false
    private val headerHolders = linkedSetOf<HeaderHolder>()
    private var headerOwner: HeaderHolder? = null
    private var focusTree: ViewTreeObserver? = null
    private val focusObserver: ViewTreeObserver.OnGlobalFocusChangeListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, next ->
        if (next != null && next !== grid && next !== view && headerOwner?.ownsEditorFocus(next) != true) {
            searchFocused = false
            headerHolders.forEach { it.cancelFocusRestore() }
        }
    }
    private val holderSet = linkedSetOf<Holder>()
    private val iconCache = android.util.LruCache<String, Drawable>(80)
    private var iconCacheStarted = false
    private var iconCacheGeneration = 0L
    val view = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(ui.spacing.HORIZONTAL_DP), dp(ui.spacing.SECTION_VERTICAL_DP), dp(ui.spacing.HORIZONTAL_DP), 0)
    }
    private val manager = GridLayoutManager(context, 4).apply {
        spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = if (position == 0) spanCount else 1
        }
    }
    private val adapter = AppAdapter()
    private val headerAdapter = object : RecyclerView.Adapter<HeaderHolder>() {
        override fun getItemCount() = 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            HeaderHolder(parent.context).also { headerHolders += it }
        override fun onBindViewHolder(holder: HeaderHolder, position: Int) = holder.bind()
        override fun onViewAttachedToWindow(holder: HeaderHolder) = holder.restoreFocusWhenAttached()
        override fun onViewDetachedFromWindow(holder: HeaderHolder) = holder.detach()
        override fun onViewRecycled(holder: HeaderHolder) = holder.recycle()
    }
    private val grid: RecyclerView = object : NativeJoinedApplicationRecyclerView(context, ui.scheme, gridRecipe) {
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            focusTree = rootView.viewTreeObserver.also { it.addOnGlobalFocusChangeListener(focusObserver) }
        }
        override fun onDetachedFromWindow() {
            stopObservingFocus()
            super.onDetachedFromWindow()
        }
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val count = gridRecipe.columns(context, w)
            if (manager.spanCount != count) manager.spanCount = count
        }
    }.apply {
        headerItemCount = 1
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        edgeEffectFactory = object : RecyclerView.EdgeEffectFactory() {
            override fun createEdgeEffect(view: RecyclerView, direction: Int) =
                super.createEdgeEffect(view, direction).apply {
                    color = ReverbLibraryLayout.overscrollGlowColor(ui.scheme)
                }
        }
        layoutManager = manager
        adapter = ConcatAdapter(headerAdapter, this@PluginApplicationPage.adapter)
        itemAnimator = null // State payloads never cross-fade/recreate the whole grid.
        clipToPadding = false
        setPadding(0, dp(ui.spacing.CONTROL_GAP_DP / 2), 0, dp(ui.spacing.BOTTOM_DP))
        addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) abandonScrollRestoration()
            }
        })
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> restoreScrollWhenReady() }
    }

    init {
        // Search and recovery share the grid's viewport instead of consuming its remaining height.
        view.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        renderCatalog()
        observation = session.observe(::bindState)
        loadCatalog()
    }

    fun onStart() {
        if (closed || iconCacheStarted) return
        iconCacheStarted = true
        holderSet.forEach { it.loadIcon() }
    }

    fun onStop() {
        iconCacheStarted = false
        ++iconCacheGeneration
        // Retire artwork without rebinding choices, editors or accepted application edits.
        holderSet.forEach {
            it.cancelIcon()
            it.tile.bindIcon(null)
        }
        iconCache.evictAll()
    }

    fun pause() {
        headerHolders.forEach { it.detach() }
        holderSet.forEach { it.tile.dismissExplanation() }
        panels.close()
    }

    fun setEnabled(enabled: Boolean) = session.model.execute(if (enabled) "enable" else "disable")

    fun save(): Bundle = Bundle().apply {
        headerHolders.filter { it.itemView.isAttachedToWindow }.forEach { it.captureEditor() }
        putString("query", query); putString("section", section)
        putInt("querySelectionStart", querySelectionStart); putInt("querySelectionEnd", querySelectionEnd)
        putBoolean("searchFocused", searchFocused)
        putParcelable("grid", scrollRestoration.savedOr { manager.onSaveInstanceState() })
    }

    private fun loadCatalog() {
        catalogJob?.cancel()
        loadFailure = null
        val inventory = InstalledApplicationCatalog.observe(app, if (sensors) "sensors" else "internet")
        catalogJob = scope.launch {
            inventory.collect { state ->
                loadFailure = state.error
                catalogLoading = state.loading
                val changed = catalog != state.catalog
                catalog = state.catalog
                if (changed) {
                    renderCatalog()
                }
                restoreScrollWhenReady()
                bindState()
            }
        }
    }

    private fun restoreScrollWhenReady() {
        if (closed || grid.height <= grid.paddingTop + grid.paddingBottom) return
        val pending = scrollRestoration.candidate(catalogLoading, loadFailure != null, catalog != null) ?: return
        if (restoringScroll === pending) return
        val headerOnly = adapter.itemCount == 0
        restoringScroll = pending
        grid.doOnNextLayout {
            if (!closed && restoringScroll === pending) {
                val position = manager.findFirstVisibleItemPosition()
                val placed = !catalogLoading && loadFailure == null && catalog != null &&
                    grid.height > grid.paddingTop + grid.paddingBottom &&
                    !grid.hasPendingAdapterUpdates() && position != RecyclerView.NO_POSITION &&
                    (!headerOnly || adapter.itemCount == 0 && position == 0)
                scrollRestoration.placed(pending, placed)
                restoringScroll = null
                if (placed) headerOwner?.restoreFocusWhenAttached()
            }
        }
        // A successful empty result has no app anchor; settle the searchable header instead.
        if (headerOnly) manager.scrollToPositionWithOffset(0, 0) else manager.onRestoreInstanceState(pending)
    }

    private fun abandonScrollRestoration() {
        scrollRestoration.cancel()
        if (restoringScroll != null) {
            // Revoke a submitted LayoutManager anchor as well as our retained snapshot.
            val position = manager.findFirstVisibleItemPosition().coerceAtLeast(0)
            val offset = manager.findViewByPosition(position)?.let { manager.getDecoratedTop(it) - grid.paddingTop } ?: 0
            manager.scrollToPositionWithOffset(position, offset)
            restoringScroll = null
        }
    }

    private fun stopObservingFocus() {
        focusTree?.takeIf { it.isAlive }?.removeOnGlobalFocusChangeListener(focusObserver)
        focusTree = null
    }

    private fun renderCatalog() {
        val data = catalog
        val filterQuery = query.trim()
        adapter.submit(data?.apps.orEmpty().filter {
            it.system == (section == "system") &&
                (it.label.contains(filterQuery, true) || it.packageName.contains(filterQuery, true))
        })
        bindStatus()
    }

    private fun bindStatus() {
        headerHolders.forEach { it.bindPresentation() }
    }

    private fun headerStatus(): ApplicationPageStatus {
        val state = session.state
        val settingsFeedback = applicationPageSettingsFeedback(state, session.error,
            session.model.inputDrafts.isNotEmpty())
        val fallback = when {
            catalog == null -> loading
            catalogLoading && adapter.items.isEmpty() -> "Checking apps…"
            adapter.items.isEmpty() -> "No matching apps."
            state.installed?.enabled != true && session.selected.isNotEmpty() && !session.working ->
                "Paused. Selecting an app resumes blocking."
            else -> null
        }
        return applicationPageStatus(settingsFeedback, loadFailure, fallback)
    }

    private fun unavailableSelections() = applicationPageUnavailableSelections(
        session.selected, catalog, catalogLoading, loadFailure != null)

    private inner class HeaderHolder(context: Context) : RecyclerView.ViewHolder(
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = RecyclerView.LayoutParams(-1, -2)
        },
    ) {
        private val search = ui.defaults.joinedFields.createField(context, ui.scheme, "Search apps")
        private val tabs = ui.defaults.settingsSelectors.createSegmentedControl(context, ui.scheme.settingsControls)
        private val status = ui.paragraph("", NativeTypographyRole.BODY_SMALL, ui.scheme.muted).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        private val notice = ui.paragraph("", NativeTypographyRole.LABEL_SMALL, ui.scheme.muted)
        private val retry = ui.textButton("Retry apps", MaterialRoundedIcon.RestartAlt, ::loadCatalog)
        private val clearUnavailable = ui.settingsRow()
        private var bound = false
        private var binding = false
        // Application pages own a retained session model; recover that model, not the Activity's editor.
        private val settingsRecovery = PluginSettingsRecovery(context, ui, panels, { session.state },
            { if (bound && !closed) session.model.reload() },
            { if (bound && !closed) session.model.resetInputs() })
        private val restoreFocus = Runnable {
            if (!closed && bound && headerOwner === this && itemView.isAttachedToWindow &&
                scrollRestoration.canRestoreSearchFocus(searchFocused)) {
                val current = itemView.rootView.findFocus()
                if (current == null || current === grid || current === view || current === search.editor) {
                    search.editor.requestFocus()
                    restoreSelection()
                } else searchFocused = false
            }
        }

        init {
            val header = itemView as LinearLayout
            header.addView(ui.paragraph(plugin.manifest.name, NativeTypographyRole.TITLE_LARGE).apply {
                isAccessibilityHeading = true
            }, row(ui.spacing.SECTION_VERTICAL_DP))
            header.addView(search, row(ui.spacing.CONTROL_GAP_DP))
            header.addView(tabs, row(ui.spacing.CONTROL_GAP_DP))
            header.addView(status, row(ui.spacing.CONTROL_GAP_DP))
            header.addView(settingsRecovery.view, row(ui.spacing.CONTROL_GAP_DP))
            header.addView(retry.view, row(ui.spacing.CONTROL_GAP_DP))
            header.addView(notice, row(ui.spacing.CONTROL_GAP_DP))
            header.addView(clearUnavailable, row(ui.spacing.CONTROL_GAP_DP))
            search.editor.setSingleLine(true)
            search.editor.onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
                if (bound && headerOwner === this && !binding) {
                    captureEditor()
                    // Layout removal is not a request to abandon the editor's focus state.
                    if (focused || itemView.isAttachedToWindow && !grid.isComputingLayout) searchFocused = focused
                }
            }
            search.editor.doAfterTextChanged {
                if (bound && headerOwner === this && !binding && !closed) {
                    query = it.toString()
                    captureEditor()
                    abandonScrollRestoration()
                    renderCatalog()
                }
            }
            tabs.onSelectionRequest = {
                if (it != section) {
                    section = it
                    abandonScrollRestoration()
                    renderCatalog()
                    grid.scrollToPosition(0)
                }
                true
            }
        }

        fun bind() {
            if (headerOwner === this && search.editor.hasFocus()) captureEditor()
            headerOwner = this
            binding = true
            try {
                bound = true
                if (search.editor.text.toString() != query) search.editor.setText(query)
                restoreSelection()
                bindPresentation()
            } finally { binding = false }
        }

        private fun restoreSelection() {
            val length = search.editor.length()
            search.editor.setSelection(querySelectionStart.coerceIn(0, length), querySelectionEnd.coerceIn(0, length))
        }

        fun captureEditor() {
            if (!bound || headerOwner !== this) return
            querySelectionStart = search.editor.selectionStart.coerceAtLeast(0)
            querySelectionEnd = search.editor.selectionEnd.coerceAtLeast(0)
            if (search.editor.hasFocus()) searchFocused = true
        }

        fun bindPresentation() {
            if (!bound || closed) return
            tabs.bind(listOf(
                NativeChoice("installed", "Installed", semantics = NativeChoiceSemantics.TAB),
                NativeChoice("system", "System", semantics = NativeChoiceSemantics.TAB)),
                section, ui.scheme.settingsControls)
            val feedback = headerStatus()
            status.setText(feedback.message.orEmpty())
            status.setTextColor(if (feedback.failure) ui.scheme.error else ui.scheme.muted)
            status.visibility = if (feedback.message == null) View.GONE else View.VISIBLE
            settingsRecovery.bind(session.state, visible = true, showMessage = false)
            retry.view.visibility = if (feedback.retryCatalog) View.VISIBLE else View.GONE
            notice.setText(catalog?.notice.orEmpty())
            notice.visibility = if (catalog?.notice.isNullOrBlank()) View.GONE else View.VISIBLE
            val missing = unavailableSelections()
            clearUnavailable.visibility = if (missing.isEmpty()) View.GONE else View.VISIBLE
            clearUnavailable.bind("Clear unavailable selections", missing.sorted().joinToString("\n"),
                onClick = if (session.available && missing.isNotEmpty()) ({
                    if (bound && !closed && session.available) {
                        // Only remove selections offered by this row that are still unavailable.
                        // A refreshed catalog or newer selection must not broaden the action.
                        clearUnavailableApplicationSelections(missing, session.available,
                            unavailableSelections(), session::toggle)
                    }
                }) else null)
        }

        fun restoreFocusWhenAttached() { itemView.removeCallbacks(restoreFocus); itemView.post(restoreFocus) }
        fun ownsEditorFocus(candidate: View) = candidate === search.editor
        fun cancelFocusRestore() { itemView.removeCallbacks(restoreFocus) }
        fun detach() { captureEditor(); itemView.removeCallbacks(restoreFocus) }
        fun recycle() { detach(); bound = false }
        fun close() { recycle(); tabs.close(); retry.close() }
    }

    private fun bindState() {
        bindStatus()
        if (adapter.itemCount > 0) adapter.notifyItemRangeChanged(0, adapter.itemCount, "state")
    }

    private fun select(entry: SelectableApplication) {
        if (closed || !session.available || coreApplicationUnavailableReason(entry, if (sensors) "sensors" else "internet") != null) return
        if (entry.sharedPackages.size == 1) session.toggle(entry.sharedPackages)
        else panels.show("Shared Android UID") { body, dismiss, owned ->
            body.addView(ui.paragraph("This changes all apps sharing this UID:\n" +
                entry.sharedPackages.joinToString("\n"), NativeTypographyRole.BODY_SMALL))
            body.addView(ui.dialogActions(owned,
                if (entry.sharedPackages.any(session.selected::contains)) "Unblock all" else "Block all", dismiss,
                MaterialRoundedIcon.Check) {
                dismiss()
                session.toggle(entry.sharedPackages)
            })
        }
    }

    private inner class Holder(val tile: ApplicationGridTile) : RecyclerView.ViewHolder(tile) {
        var iconJob: Job? = null
        private var iconRequest = 0L

        fun cancelIcon() {
            ++iconRequest
            iconJob?.cancel()
            iconJob = null
        }

        fun loadIcon() {
            cancelIcon()
            val entry = tile.entry ?: return
            if (closed || !iconCacheStarted) return
            val cached = iconCache.get(entry.packageName)
            if (cached != null) {
                tile.bindIcon(cached)
                return
            }
            val generation = iconCacheGeneration
            val request = iconRequest
            // Install ownership before starting, even if an injected dispatcher runs inline.
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val icon = withContext(iconDispatcher) {
                        runCatching { app.packageManager.getApplicationIcon(entry.packageName) }.getOrNull()
                    }
                    if (closed || !iconCacheStarted || generation != iconCacheGeneration ||
                        request != iconRequest || tile.entry !== entry) return@launch
                    if (icon != null) iconCache.put(entry.packageName, icon)
                    tile.bindIcon(icon)
                } finally {
                    if (request == iconRequest) iconJob = null
                }
            }
            iconJob = job
            job.start()
        }

        fun bindState() {
            val entry = tile.entry ?: return
            tile.bindState(applicationTileState(entry.sharedPackages, session.selected, session.committed,
                session.state.installed?.enabled == true, session.working),
                session.state.installed?.enabled == true)
        }
    }

    private inner class AppAdapter : RecyclerView.Adapter<Holder>() {
        var items = emptyList<SelectableApplication>()
            private set
        fun submit(next: List<SelectableApplication>) {
            val previous = items
            if (previous == next) return
            val changes = applicationCatalogChanges(previous, next)
            items = next
            changes.dispatchUpdatesTo(this)
        }
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): Holder =
            Holder(ApplicationGridTile(parent.context, ui, filter = if (sensors) "sensors" else "internet",
                sessionUnavailable = { applicationSessionUnavailableReason(session.state, session.installationId) },
                sensorDetails = sensors,
                onSelect = ::select).apply {
                layoutParams = RecyclerView.LayoutParams(-1, gridRecipe.heightPx(parent.context)).apply {
                    val gap = (gridRecipe.cellMarginDp * density).roundToInt()
                    setMargins(gap, gap, gap, gap)
                }
            }).also { holderSet += it }
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = items[position]
            holder.cancelIcon()
            holder.tile.bindEntry(entry)
            holder.bindState()
            holder.loadIcon()
        }
        override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty()) onBindViewHolder(holder, position) else holder.bindState()
        }
        override fun onViewRecycled(holder: Holder) { holder.cancelIcon(); holder.tile.unbindEntry() }
    }

    override fun close() {
        if (closed) return
        closed = true
        observation?.close(); observation = null
        scope.cancel(); panels.close()
        stopObservingFocus()
        grid.adapter = null
        headerHolders.forEach { it.close() }; headerHolders.clear()
        headerOwner = null
        holderSet.forEach { it.cancelIcon(); it.tile.close() }; holderSet.clear()
        iconCache.evictAll()
    }
    private fun dp(value: Int) = (value * density).roundToInt()
    private fun row(bottom: Int) = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(bottom) }
}

internal data class ApplicationPageStatus(val message: String?, val failure: Boolean, val retryCatalog: Boolean)

/** Settings and inventory fail independently; neither may hide the other's recovery path. */
internal fun applicationPageStatus(settingsFeedback: Pair<String?, Boolean>, catalogFailure: String?,
    fallback: String?): ApplicationPageStatus {
    val messages = listOfNotNull(settingsFeedback.first, catalogFailure).distinct()
    return ApplicationPageStatus(
        message = if (messages.isEmpty()) fallback else messages.joinToString("\n"),
        failure = settingsFeedback.second || catalogFailure != null,
        retryCatalog = catalogFailure != null,
    )
}

/** Only a complete inventory can establish absence; search and section filters are irrelevant. */
internal fun applicationPageUnavailableSelections(selected: Set<String>, catalog: ApplicationCatalog?,
    loading: Boolean, failed: Boolean): Set<String> {
    if (catalog == null || loading || failed) return emptySet()
    return selected - catalog.apps.flatMap { it.sharedPackages }.toSet()
}

/** Called synchronously on the UI thread with fresh admission and inventory state at activation. */
internal fun clearUnavailableApplicationSelections(offered: Set<String>, available: Boolean,
    currentlyUnavailable: Set<String>, toggle: (Set<String>) -> Unit) {
    if (!available) return
    val removal = offered.intersect(currentlyUnavailable)
    // Every member is still selected. The session's synchronous toggle therefore only removes.
    if (removal.isNotEmpty()) toggle(removal)
}

/** Missing inputs during a read are loading, while explicit failures retain their recovery feedback. */
internal fun applicationPageSettingsFeedback(state: PluginDetailState, selectionError: String?,
    hasDrafts: Boolean): Pair<String?, Boolean> = when {
    selectionError != null -> selectionError to true
    state.inputError != null -> state.inputError to true
    state.corruptInputs -> "Could not read plugin settings." to true
    state.inputs == null && (state.busy || state.waiting || state.installed == null && !state.error) ->
        "Loading settings…" to false
    state.error -> pluginSettingsFeedback(state, hasDrafts) to true
    needsPluginSettingsRecovery(state) -> "Could not read plugin settings." to true
    else -> null to false
}

/** Package identity keeps shared-UID apps distinct while content changes still refresh their tiles. */
internal fun applicationCatalogChanges(previous: List<SelectableApplication>, next: List<SelectableApplication>): DiffUtil.DiffResult =
    DiffUtil.calculateDiff(object : DiffUtil.Callback() {
        override fun getOldListSize() = previous.size
        override fun getNewListSize() = next.size
        override fun areItemsTheSame(old: Int, new: Int) = previous[old].packageName == next[new].packageName
        override fun areContentsTheSame(old: Int, new: Int) = previous[old] == next[new]
    })

/** Preserve an unplaced anchor across partial catalogs and another Activity recreation. */
internal class PendingApplicationScroll<T>(private var pending: T?) {
    val isPending: Boolean get() = pending != null
    fun candidate(loading: Boolean, failed: Boolean, hasCatalog: Boolean): T? =
        pending.takeIf { !loading && !failed && hasCatalog }

    fun canRestoreSearchFocus(requested: Boolean): Boolean = requested && !isPending

    fun savedOr(current: () -> T?): T? = pending ?: current()

    fun placed(candidate: T, valid: Boolean) {
        if (valid && pending === candidate) pending = null
    }

    fun cancel() { pending = null }
}
