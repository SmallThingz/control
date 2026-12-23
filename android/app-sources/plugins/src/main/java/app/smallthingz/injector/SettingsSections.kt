package app.smallthingz.injector

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.json.JSONException
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeThemeMode
import smallthingz.ui.controls.ControlStyle
import smallthingz.ui.injector.InjectThemeSelector
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.util.closePreservingPrimaryFailure
import java.io.IOException
import java.net.URISyntaxException

internal class SettingsSections(
    private val activity: ComponentActivity,
    private val ui: InjectorAppearance,
    private val content: LinearLayout,
    catalogAdd: CatalogAddState?,
) : AutoCloseable {
    private val context = activity.applicationContext
    private val catalogAdd = if (PluginHost.isHosted(context)) null else catalogAdd
    private val catalog = if (this.catalogAdd == null) null else PluginCatalog(context)
    private val style = ControlStyle(activity, ui.scheme.pageControls)
    // Hosted packages do not own Injector's control provider or its approvals store.
    private val clients: InlineList<ControlAccess.Client>? = if (PluginHost.isHosted(context)) null else
        InlineList("approved apps", { ControlAccess.approvedClients(context) },
            "No approved apps.", ::clientCard)
    private val catalogs = catalog?.let {
        InlineList("catalogs", it::sources,
            "", ::catalogCard, initial = listOf(PluginCatalog.DEFAULT_CATALOG))
    }
    private val panels = InjectorPanels(content, ui)
    private var addSheet: CatalogAddSheet? = null
    private var detaching = false
    private var active = true
    private var inputActive = true
    private var visit = 0L
    private var restoredAddDialog = false
    private val theme = ui.theme
    private val themeOwner = PluginHost.themeController(context)
    private val themeSelector = themeOwner?.let {
        InjectThemeSelector(activity, theme, InjectorThemePreferences.read(activity),
            inputAllowed = { inputAllowed() && content.isAttachedToWindow },
            onSelectionRequest = ::selectTheme)
    }
    private val themeFailureScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var themeFailureJob: Job? = null
    private var clientChangesJob: Job? = null
    private var themeFeedback: NativeSettingsRow? = null
    private val themeLifecycle = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            observeThemeFailure()
            observeClientChanges()
        }
        override fun onStop(owner: LifecycleOwner) {
            themeFailureJob?.cancel()
            themeFailureJob = null
            clientChangesJob?.cancel()
            clientChangesJob = null
        }
    }
    private val catalogChanged: (Boolean) -> Unit = { saved ->
        if (admitted()) {
            if (saved) {
                closeAddSheet()
                catalogs?.refresh()
            } else addSheet?.render()
        }
    }

    private fun admitted(owner: Long = visit) = active && !detaching && owner == visit &&
        !activity.isFinishing && !activity.isDestroyed &&
        (activity as? InjectorActivity)?.entryAdmitted != false
    private fun inputAllowed(owner: Long = visit) = admitted(owner) && inputActive

    val hasOpenPanel: Boolean get() = addSheet != null || panels.isShowing

    fun setActive(value: Boolean, allowInput: Boolean = value) {
        if (detaching || active == value && inputActive == allowInput) return
        if (active != value) {
            ++visit
            restoredAddDialog = false
            themeFailureJob?.cancel()
            themeFailureJob = null
            clientChangesJob?.cancel()
            clientChangesJob = null
        }
        active = value
        inputActive = value && allowInput
        if (value) {
            clients?.publish()
            catalogs?.publish()
            observeThemeFailure()
            observeClientChanges()
        }
        if (inputActive) restoreAddDialog() else {
            restoredAddDialog = false
            // The model owns the draft/save. Leaving Settings only releases its windows.
            var failure = closePreservingPrimaryFailure(null, ::closeAddSheet)
            failure = closePreservingPrimaryFailure(failure, panels::close)
            failure?.let { throw it }
        }
    }

    private fun observeClientChanges() {
        val clients = clients ?: return
        if (!admitted() || clientChangesJob != null ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val owner = visit
        // Dispatch collection: authorization persistence never calls UI rendering inline.
        clientChangesJob = themeFailureScope.launch(Dispatchers.Main) {
            ControlAccess.clientChangesRevision.collect { if (admitted(owner)) clients.invalidate() }
        }
    }

    private fun observeThemeFailure() {
        val themeOwner = themeOwner ?: return
        if (!admitted() || themeFailureJob != null ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val owner = visit
        themeFailureJob = themeFailureScope.launch {
            themeOwner.failure.collect { if (admitted(owner)) bindThemeFailure(it) }
        }
    }
    private val toggle = this.catalogAdd?.let {
        iconButton(R.drawable.ic_catalog_add, "Add catalog") { showAddCatalog() }
    }
    // Expose the direct content child so the activity can scroll to its actual offset.
    val catalogsHeading = toggle?.let { toggle ->
        LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ui.sectionTitle("Catalogs"), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(toggle, LinearLayout.LayoutParams(style.dp(48), style.dp(48)))
        }
    }

    init {
        this.catalogAdd?.onChanged = catalogChanged
        // InjectThemeSelector owns NativeScreenSpacing.HORIZONTAL_DP inside its measured width.
        // Cancel only the host's identical gutter (start/end also cover RTL), so narrow layouts
        // receive the full available width and can use the shared row's stacked layout.
        themeSelector?.let { selector ->
            content.addView(selector.view, 0, item().apply {
                marginStart = -style.dp(ui.spacing.HORIZONTAL_DP)
                marginEnd = -style.dp(ui.spacing.HORIZONTAL_DP)
            })
        }
        activity.lifecycle.addObserver(themeLifecycle)
        clients?.let {
            content.addView(ui.sectionTitle("Integrations"), item(8))
            content.addView(it.view, item(16))
        }
        catalogsHeading?.let { content.addView(it, item(8)) }
        catalogs?.let { content.addView(it.view, item()) }
    }

    fun refresh(afterLoad: () -> Unit) {
        if (!admitted()) return
        themeSelector?.bind(InjectorThemePreferences.read(activity), theme)
        clients?.refresh(automatic = true)
        if (catalogs != null) catalogs.refresh(afterLoad, automatic = true) else afterLoad()
    }

    private fun selectTheme(mode: NativeThemeMode): Boolean {
        if (themeOwner == null || !inputAllowed()) return false
        InjectorThemePreferences.write(activity, mode)
        // The shared selector requests changes; only its owner publishes the accepted selection.
        themeSelector?.bind(InjectorThemePreferences.read(activity), theme)
        return true
    }

    private fun bindThemeFailure(failure: InjectorThemeSaveFailure?) {
        val themeOwner = themeOwner ?: return
        if (!admitted()) return
        val owner = visit
        if (failure == null) {
            themeFeedback?.visibility = View.GONE
            return
        }
        val feedback = themeFeedback ?: ui.settingsRow().apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            titleView.maxLines = Int.MAX_VALUE
            titleView.ellipsize = null
        }.also {
            // Keep the error immediately after the selector without building it on normal startup.
            content.addView(it, 1, item(8))
            themeFeedback = it
        }
        feedback.bind(injectorThemeSaveError(failure, activity.getString(failure.requested.labelRes)),
            value = "Retry", onClick = {
                if (inputAllowed(owner) && content.isAttachedToWindow &&
                    activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    if (themeOwner.retry(failure)) themeSelector?.bind(themeOwner.mode, theme)
                }
            })
        feedback.visibility = View.VISIBLE
    }

    private fun clientCard(client: ControlAccess.Client): View = integrationRow(activity, ui, client) {
        val clients = clients
        if (clients != null && inputAllowed() && !clients.saving) {
            val owner = visit
            panels.confirmIntegrationRevoke(ui, client) {
                if (inputAllowed(owner)) clients.change("Could not revoke access for ${client.label}.", {
                    check(ControlAccess.revoke(context, client.caller))
                })
            }
        }
    }

    private fun catalogCard(source: CatalogSource): View =
        NativeSettingsRow(activity, ui.scheme.settingsControls).apply {
            bind(source.url, onClick = { openCatalog(source.url) })
            titleView.maxLines = 2
            titleView.ellipsize = TextUtils.TruncateAt.END
            contentDescription = "Open catalog ${source.url}"
            if (!source.builtin && source.url != PluginCatalog.DEFAULT_CATALOG.url) {
                setAccessory(iconButton(R.drawable.ic_catalog_trash, "Remove catalog ${source.url}") {
                    val catalog = catalog ?: return@iconButton
                    val catalogAdd = catalogAdd ?: return@iconButton
                    if (inputAllowed() && !catalogAdd.pending) catalogs?.change("Could not remove ${source.url}.", { catalog.removeSource(source.url) })
                }, FrameLayout.LayoutParams(this@SettingsSections.style.dp(48), this@SettingsSections.style.dp(48)))
            }
        }

    private fun openCatalog(url: String) {
        val catalogs = catalogs ?: return
        if (!inputAllowed()) return
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            catalogs.showRetry("No browser is available.") { openCatalog(url) }
        }
    }

    private fun iconButton(icon: Int, label: String, action: () -> Unit) =
        ui.semanticIconAction(label, if (icon == R.drawable.ic_catalog_trash)
            smallthingz.ui.icons.MaterialRoundedIcon.Delete else smallthingz.ui.icons.MaterialRoundedIcon.Add, action)

    fun restoreAddDialog() {
        val catalogAdd = catalogAdd ?: return
        if (!inputAllowed() || restoredAddDialog) return
        restoredAddDialog = true
        val owner = visit
        if (catalogAdd.draft != null) content.post {
            if (inputAllowed(owner) && content.isAttachedToWindow) {
                if (catalogAdd.draft != null) showAddCatalog()
            }
        }
    }

    private fun showAddCatalog() {
        val catalogAdd = catalogAdd ?: return
        val catalogs = catalogs ?: return
        val toggle = toggle ?: return
        if (!inputAllowed() || catalogs.saving || addSheet != null) return
        val owner = visit
        catalogAdd.open()
        val sheet = CatalogAddSheet(toggle, ui, catalogAdd, inputAllowed = { inputAllowed(owner) }) { sheet ->
            if (inputAllowed(owner) && addSheet === sheet && catalogAdd.cancel()) closeAddSheet()
        }
        addSheet = sheet
        try {
            sheet.show()
        } catch (failure: Throwable) {
            if (addSheet === sheet) {
                addSheet = null
                closePreservingPrimaryFailure(failure, sheet::close)
            }
            throw failure
        }
    }

    private fun closeAddSheet() {
        val sheet = addSheet ?: return
        addSheet = null
        sheet.close()
    }

    override fun close() {
        if (detaching) return
        detaching = true
        activity.lifecycle.removeObserver(themeLifecycle)
        themeFailureScope.cancel()
        if (catalogAdd != null && catalogAdd.onChanged === catalogChanged) catalogAdd.onChanged = null
        val sheet = addSheet
        addSheet = null
        var failure = closePreservingPrimaryFailure(null) { sheet?.close() }
        failure = closePreservingPrimaryFailure(failure) { themeSelector?.close() }
        failure = closePreservingPrimaryFailure(failure, panels::close)
        failure?.let { throw it }
    }

    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private fun item(bottom: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        bottomMargin = style.dp(bottom)
    }

    private fun <T> work(action: () -> T, complete: (Result<T>) -> Unit) {
        DeviceTweaks.worker.execute {
            val result = try { Result.success(action()) } catch (error: Exception) { Result.failure(error) }
            activity.runOnUiThread { if (!detaching && !activity.isFinishing && !activity.isDestroyed) complete(result) }
        }
    }

    private data class ListProblem(val message: String, val retry: () -> Unit, val retainedWrite: Boolean = false)

    private inner class InlineList<T>(
        private val name: String,
        private val read: () -> List<T>,
        private val emptyMessage: String,
        private val card: (T) -> View,
        initial: List<T>? = null,
    ) {
        private val entries = column()
        private val feedback = ui.settingsRow().apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            titleView.maxLines = 3
            titleView.ellipsize = TextUtils.TruncateAt.END
        }
        val view = column().apply {
            addView(feedback, item(8))
            addView(entries, item())
        }
        // Operation state outlives a visible visit; only publish() touches its feedback/views.
        private var items: List<T>? = initial
        private var displayed: List<T>? = null
        private var renderedGroup: NativeGroupLayout? = null
        private var renderedRows = emptyList<Pair<T, View>>()
        private var hasSuccessfulRead = false
        private var loading = false
        private var showLoading = false
        private var problem: ListProblem? = null
        var saving = false
            private set
        private var generation = 0
        private var invalidatedWhileSaving = false

        init { initial?.let(::render) }

        private fun render(items: List<T>) {
            entries.visibility = View.VISIBLE
            if (displayed == items) return
            if (items.isEmpty()) {
                entries.removeAllViews()
                renderedGroup = null
                renderedRows = emptyList()
                if (emptyMessage.isNotBlank()) entries.addView(
                    ui.paragraph(emptyMessage, NativeTypographyRole.BODY_MEDIUM, ui.scheme.muted), item())
            } else {
                val group = renderedGroup ?: ui.group().also {
                    entries.removeAllViews()
                    entries.addView(it, item())
                    renderedGroup = it
                }
                val unused = renderedRows.toMutableList()
                // Full value equality retains all callback inputs; each duplicate is consumed once.
                val next = items.map { value ->
                    val index = unused.indexOfFirst { it.first == value }
                    if (index >= 0) unused.removeAt(index)
                    else value to card(value).also {
                        group.addRow(it, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                    }
                }
                unused.forEach { group.removeRow(it.second) }
                // Reorder the retained rows without detaching their focus/input owners.
                next.forEach { (_, row) -> row.bringToFront() }
                next.forEachIndexed { index, (_, row) ->
                    val params = row.layoutParams as NativeGroupLayout.LayoutParams
                    val dividerTop = index > 0
                    if (params.dividerTop != dividerTop) {
                        row.layoutParams = params.apply { this.dividerTop = dividerTop }
                    }
                }
                group.requestLayout()
                renderedRows = next
            }
            displayed = items
        }

        fun publish() {
            if (!admitted()) return
            items?.let(::render)
            val failure = problem
            when {
                saving -> feedback.bind("Saving…")
                failure != null -> {
                    val owner = visit
                    feedback.bind(failure.message, value = "Retry", onClick = {
                        if (inputAllowed(owner) && !saving && problem === failure) {
                            problem = null
                            failure.retry()
                        }
                    })
                }
                loading && showLoading -> feedback.bind("Loading $name…")
            }
            feedback.visibility = if (saving || failure != null || loading && showLoading) View.VISIBLE else View.GONE
            if (feedback.visibility == View.VISIBLE && items.isNullOrEmpty()) entries.visibility = View.GONE
        }

        fun invalidate() {
            if (!admitted()) return
            if (saving) invalidatedWhileSaving = true else refresh(automatic = true)
        }

        fun refresh(afterLoad: () -> Unit = {}, automatic: Boolean = false) {
            if (!admitted()) return
            if (saving) { publish(); return }
            load(afterLoad, automatic)
        }

        private fun load(afterLoad: () -> Unit = {}, automatic: Boolean = false) {
            val request = ++generation
            val owner = visit
            // Keep verified content stable on ordinary revisit. The constructor's default
            // catalog is only a placeholder; Retry and post-write reconciliation stay explicit.
            // A revisit must also preserve an already visible explicit read's progress.
            showLoading = !automatic || !hasSuccessfulRead || (loading && showLoading)
            loading = true
            publish()
            work(read) { result ->
                if (saving || request != generation) return@work
                loading = false
                showLoading = false
                result.fold(onSuccess = {
                    items = it
                    hasSuccessfulRead = true
                    if (problem?.retainedWrite != true) problem = null
                }, onFailure = { error ->
                    // A reconciliation read must not erase the failure of an admitted write.
                    if (problem?.retainedWrite != true)
                        problem = ListProblem(uiFailureReason(error, "Could not load $name."), { refresh() })
                })
                publish()
                if (admitted(owner)) afterLoad()
            }
        }

        fun change(message: String, write: () -> Unit) {
            if (!inputAllowed() || saving) return
            saving = true
            loading = false
            showLoading = false
            problem = null
            ++generation
            publish()
            work(write) { result ->
                // Always settle, including on hidden Home. No retry is dispatched by re-entry.
                saving = false
                val reconcile = invalidatedWhileSaving
                invalidatedWhileSaving = false
                result.fold(onSuccess = { load() }, onFailure = { error ->
                    problem = ListProblem(uiFailureReason(error, message), { change(message, write) }, retainedWrite = true)
                    if (reconcile) load(automatic = true) else publish()
                })
            }
        }

        fun showRetry(message: String, retry: () -> Unit) {
            problem = ListProblem(message, retry)
            publish()
        }
    }
}

internal fun catalogError(error: Throwable): String {
    // URI input is already in the field; its reason is the missing fact.
    if (error is URISyntaxException) return error.reason
    return uiFailureReason(error, when (error) {
        is JSONException -> "Invalid catalog JSON."
        is IOException -> "Could not download the catalog."
        is IllegalArgumentException, is IllegalStateException -> "Invalid catalog or release pin."
        else -> "Could not add this catalog."
    })
}
