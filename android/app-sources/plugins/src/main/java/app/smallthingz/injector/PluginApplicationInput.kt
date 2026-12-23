package app.smallthingz.injector

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import smallthingz.ui.components.NativeJoinedApplicationGridLayout
import android.widget.LinearLayout
import androidx.core.widget.doAfterTextChanged
import kotlinx.coroutines.*
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.components.applicationGrid
import kotlin.math.roundToInt

/** A staged grid: opening/cancelling never changes saved restrictions. */
internal class PluginApplicationInput(
    context: Context, private val ui: InjectorAppearance, private val label: String,
    private val filter: String, initial: String, private val rootAuthorized: () -> Boolean,
    private val changed: (String) -> Unit,
) : AutoCloseable {
    val view = ui.settingsRow()
    private val panels = InjectorPanels(view, ui)
    private val app = context.applicationContext
    private val gridRecipe = ui.defaults.applicationGrid
    var value = initial
        private set

    init { bind() }
    private fun bind() { view.bind(label, ApplicationSelection.countLabel(value), onClick = ::open) }
    fun bindValue(next: String) { if (value != next) { value = next; bind() } }
    fun setEnabled(enabled: Boolean) { if (!enabled) panels.close(); view.isEnabled = enabled }
    override fun close() = panels.close()

    private fun open() {
        if (!view.isEnabled) return
        panels.show(label, showClose = false) { column, dismiss, owned ->
            val scope = CoroutineScope(Dispatchers.Main.immediate)
            owned += AutoCloseable { scope.cancel() }
            val sharedPanels = InjectorPanels(view, ui)
            owned += sharedPanels
            val initial = ApplicationSelection.entries(value).toSet()
            val selected = initial.toMutableSet()
            val status = ui.paragraph("Loading apps…", NativeTypographyRole.BODY_SMALL).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            val search = ui.defaults.joinedFields.createField(column.context, ui.scheme, "Search apps")
            search.editor.setSingleLine(true)
            column.addView(search)
            column.addView(status)
            val content = LinearLayout(column.context).apply { orientation = LinearLayout.VERTICAL }
            column.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            val appRows = LinearLayout(column.context).apply { orientation = LinearLayout.VERTICAL }
            val pageStatus = ui.settingsRow()
            val previousPage = ui.settingsRow()
            val nextPage = ui.settingsRow()
            val clearUnavailable = ui.settingsRow()
            for (row in listOf(appRows, pageStatus, previousPage, nextPage, clearUnavailable)) {
                content.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            pageStatus.visibility = View.GONE
            previousPage.visibility = View.GONE
            nextPage.visibility = View.GONE
            clearUnavailable.visibility = View.GONE
            var actions: SettingsActionPair? = null
            val actionOwned = mutableListOf<AutoCloseable>()
            val tiles = mutableListOf<ApplicationGridTile>()
            val grids = mutableListOf<NativeJoinedApplicationGridLayout>()
            val icons = LruCache<String, Drawable>(80)
            var iconJob: Job? = null
            var renderGeneration = 0L
            var disposed = false
            owned += AutoCloseable { tiles.forEach { it.close() }; tiles.clear() }
            owned += AutoCloseable { actionOwned.forEach { it.close() } }
            owned += AutoCloseable {
                disposed = true
                renderGeneration++
                iconJob?.cancel()
                icons.evictAll()
            }
            fun setActions(title: String, icon: MaterialRoundedIcon, action: () -> Unit) {
                val current = actions
                if (current == null) {
                    actions = ui.dialogActions(actionOwned, title, dismiss, icon, action).also(column::setFooter)
                } else {
                    current.confirmButton.setLeadingIcon(ui.icon(icon))
                    current.confirmButton.bind(title, true, ui.scheme.buttonPalette, onClick = action)
                }
            }
            var catalog: ApplicationCatalog? = null
            var page = 0
            fun bindSelections() {
                // Selection leaves the focused checked View attached, including shared-UID changes.
                tiles.forEach { tile ->
                    val entry = tile.entry ?: return@forEach
                    tile.bindSelection(entry.sharedPackages.any(selected::contains))
                }
            }
            fun confirm() {
                val latest = ApplicationSelection.entries(value).toMutableSet()
                latest.removeAll(initial - selected)
                latest.addAll(selected - initial)
                val next = runCatching { ApplicationSelection.encode(latest) }.getOrElse {
                    status.visibility = View.VISIBLE; status.setText("Choose fewer applications."); return
                }
                dismiss()
                if (view.isEnabled && next != value) { value = next; bind(); changed(next) }
            }
            fun columns(): Int {
                val density = column.resources.displayMetrics.density
                val width = content.width.takeIf { it > 0 } ?:
                    ((column.resources.configuration.screenWidthDp - 2 * ui.spacing.HORIZONTAL_DP) * density).roundToInt()
                return gridRecipe.columns(column.context, width)
            }
            fun reflow() {
                if (disposed) return
                val count = columns()
                grids.forEach { grid ->
                    // The shared owner reflows retained controls without stretching short rows.
                    grid.columnCount = count
                }
            }
            fun render() {
                if (disposed) return
                val data = catalog ?: return
                val generation = ++renderGeneration
                iconJob?.cancel()
                tiles.forEach { it.close() }; tiles.clear()
                grids.clear()
                appRows.removeAllViews()
                val query = search.editor.text.toString().trim()
                val matches = data.apps.filter { it.label.contains(query, true) || it.packageName.contains(query, true) }
                val pageCount = maxOf(1, (matches.size + 47) / 48)
                page = page.coerceIn(0, pageCount - 1)
                val visible = matches.drop(page * 48).take(48)
                val missing = selected - data.apps.flatMap { it.sharedPackages }.toSet()
                val notice = listOfNotNull(data.notice,
                    if (matches.isEmpty()) "No matching applications." else null,
                    if (missing.isNotEmpty()) "${missing.size} selected apps are no longer eligible or available; clear them below." else null)
                    .joinToString(" ")
                status.setText(notice)
                status.visibility = if (notice.isBlank()) View.GONE else View.VISIBLE
                val columns = columns()
                val iconRequests = mutableListOf<Pair<ApplicationGridTile, String>>()
                for (system in listOf(false, true)) {
                    val section = visible.filter { it.system == system }
                    if (section.isEmpty()) continue
                    appRows.addView(ui.sectionTitle(if (system) "System apps" else "Installed apps"))
                    val grid = NativeJoinedApplicationGridLayout(column.context, ui.scheme, gridRecipe).apply { columnCount = columns }
                    grids += grid
                    appRows.addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                    section.forEachIndexed { index, entry ->
                        val checked = entry.sharedPackages.any(selected::contains)
                        val detail = if (entry.sharedPackages.size > 1) "Shared UID · ${entry.sharedPackages.size} apps" else ""
                        val tile = ApplicationGridTile(column.context, ui, filter = filter) {
                            if (entry.sharedPackages.size > 1) {
                                sharedPanels.show("Shared Android UID") { body, close, controls ->
                                    body.addView(ui.paragraph("This restriction affects all apps sharing this UID:\n" +
                                        entry.sharedPackages.joinToString("\n"), NativeTypographyRole.BODY_SMALL))
                                    body.addView(ui.dialogActions(controls,
                                        if (entry.sharedPackages.any(selected::contains)) "Deselect all" else "Select all", close,
                                        if (entry.sharedPackages.any(selected::contains)) MaterialRoundedIcon.Close else MaterialRoundedIcon.Check) {
                                        selected.clearAndAdd(ApplicationSelection.toggle(selected, entry.sharedPackages))
                                        close(); bindSelections()
                                    })
                                }
                            } else {
                                selected.clearAndAdd(ApplicationSelection.toggle(selected, entry.sharedPackages)); bindSelections()
                            }
                        }
                        tiles += tile
                        tile.bindEntry(entry)
                        val icon = icons.get(entry.packageName)
                        tile.bindIcon(icon)
                        if (icon == null) iconRequests += tile to entry.packageName
                        tile.bindSelection(checked, detail = detail)
                        grid.addView(tile)
                    }
                }
                val previousHadFocus = previousPage.hasFocus()
                val nextHadFocus = nextPage.hasFocus()
                val pageVisibility = if (pageCount > 1) View.VISIBLE else View.GONE
                pageStatus.visibility = pageVisibility
                previousPage.visibility = pageVisibility
                nextPage.visibility = pageVisibility
                pageStatus.bind("Page ${page + 1} of $pageCount")
                previousPage.bind("Previous", onClick = { if (page > 0) { page--; render() } })
                nextPage.bind("Next", onClick = { if (page + 1 < pageCount) { page++; render() } })
                previousPage.isEnabled = page > 0
                nextPage.isEnabled = page + 1 < pageCount
                if (previousHadFocus && !previousPage.isEnabled && nextPage.isEnabled) nextPage.requestFocus()
                if (nextHadFocus && !nextPage.isEnabled && previousPage.isEnabled) previousPage.requestFocus()
                clearUnavailable.visibility = if (missing.isNotEmpty()) View.VISIBLE else View.GONE
                clearUnavailable.bind("Clear unavailable selections", onClick = { selected.removeAll(missing); render() })
                iconJob = scope.launch {
                    for ((tile, packageName) in iconRequests) {
                        val icon = withContext(Dispatchers.IO) {
                            runCatching { app.packageManager.getApplicationIcon(packageName) }.getOrNull()
                        }
                        if (disposed || generation != renderGeneration || !column.isAttachedToWindow) return@launch
                        if (tile.entry?.packageName != packageName || !tile.isAttachedToWindow) continue
                        if (icon != null) icons.put(packageName, icon)
                        tile.bindIcon(icon)
                    }
                }
            }
            search.editor.doAfterTextChanged { page = 0; render() }
            content.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                if (right - left != oldRight - oldLeft) reflow()
            }
            fun load() {
                scope.launch {
                    try {
                        val authorized = rootAuthorized()
                        catalog = withContext(Dispatchers.IO) {
                            InstalledApplicationCatalog.load(app, filter, authorized) { completed, total ->
                                withContext(Dispatchers.Main) {
                                    status.setText("Checking sensor use: $completed of $total apps…")
                                }
                            }
                        }
                        render()
                        setActions("Done", MaterialRoundedIcon.Check, ::confirm)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { status.setText("Applications could not be read."); setActions("Retry", MaterialRoundedIcon.RestartAlt, ::load) }
                }
            }
            setActions("Done", MaterialRoundedIcon.Check, ::confirm)
            load()
        }
    }
}
private fun MutableSet<String>.clearAndAdd(next: Set<String>) { clear(); addAll(next) }
