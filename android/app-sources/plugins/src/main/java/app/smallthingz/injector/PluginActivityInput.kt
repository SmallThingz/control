package app.smallthingz.injector

import android.content.Context
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import smallthingz.ui.reverb.ReverbCheckedSettingsRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.text.NativeTypographyRole

internal class PluginActivityInput(
    context: Context,
    private val ui: InjectorAppearance,
    private val label: String,
    initial: String,
    private val changed: (String) -> Unit,
) : AutoCloseable {
    val view = ui.settingsRow()
    private val panels = InjectorPanels(view, ui)
    private val app = context.applicationContext
    var value = initial
        private set

    init { bind() }

    private fun bind() {
        view.bind(label, ActivitySelection.countLabel(value), onClick = ::open)
    }

    fun bindValue(value: String) {
        if (this.value == value) return
        this.value = value
        bind()
    }

    private fun open() {
        panels.show(label, showClose = false) { column, dismiss, owned ->
            val scope = CoroutineScope(Dispatchers.Main.immediate)
            owned += AutoCloseable { scope.cancel() }
            val status = ui.paragraph("Loading apps…", NativeTypographyRole.BODY_SMALL).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            val initialSelection = ActivitySelection.entries(value).mapTo(linkedSetOf(), ActivitySelection::key)
            val selected = initialSelection.toMutableSet()
            column.addView(status)
            // The shared sheet owns body scrolling and keeps its separate footer reachable.
            val list = FrameLayout(column.context)
            column.addView(list, android.widget.LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            fun confirm() {
                if (selected == initialSelection) {
                    dismiss()
                    return
                }
                val updated = ActivitySelection.entries(value).mapTo(linkedSetOf(), ActivitySelection::key)
                updated.removeAll(initialSelection - selected)
                updated.addAll(selected - initialSelection)
                val next = ActivitySelection.encode(value, updated)
                if (!ActivitySelection.valid(next)) {
                    status.setText("Choose fewer apps. The selection exceeds 8192 characters.")
                    status.visibility = View.VISIBLE
                    return
                }
                dismiss()
                if (view.isEnabled && next != value) {
                    value = next
                    bind()
                    changed(next)
                }
            }
            val actionControls = mutableListOf<AutoCloseable>()
            val actions = ui.dialogActions(actionControls, "Done", dismiss, MaterialRoundedIcon.Check, ::confirm)
            column.setFooter(actions)
            owned += AutoCloseable { actionControls.forEach { it.close() } }
            fun setActions(title: String, icon: MaterialRoundedIcon, action: () -> Unit) {
                actions.confirmButton.setLeadingIcon(ui.icon(icon))
                actions.confirmButton.bind(title, true, ui.scheme.buttonPalette, onClick = action)
                actions.confirmButton.visibility = View.VISIBLE
            }
            fun load() {
                actions.confirmButton.visibility = View.GONE
                status.setText("Loading apps…")
                scope.launch {
                    val labels = try {
                        withContext(Dispatchers.IO) {
                            app.launcherTargets().associate { it.component.flattenToString() to it.app.label }
                                .filterKeys(ActivitySelection::validComponent)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: RuntimeException) {
                        status.setText("Installed apps could not be read.")
                        setActions("Retry", MaterialRoundedIcon.RestartAlt, ::load)
                        return@launch
                    }
                    val ids = (labels.keys + selected).sortedWith(
                        compareBy(String.CASE_INSENSITIVE_ORDER) { id: String -> labels[id].orEmpty() }.thenBy { it })
                    val duplicates = labels.values.groupingBy { it.lowercase() }.eachCount()
                    status.visibility = if (ids.isEmpty()) View.VISIBLE else View.GONE
                    if (ids.isEmpty()) status.setText("No launcher apps available.")
                    val group = ui.group()
                    if (ids.isNotEmpty()) list.addView(group)
                    ids.forEachIndexed { index, id ->
                        val name = labels[id]
                        val title = name?.takeIf(String::isNotBlank) ?: id.substringBefore('/')
                        val detail = when {
                            name == null -> "Unavailable · " + id.substringAfter('/')
                            duplicates[name.lowercase()] != 1 -> id
                            else -> null
                        }
                        lateinit var row: ReverbCheckedSettingsRow
                        fun render() {
                            row.bind(title, detail, id in selected, enabled = true, theme = ui.theme)
                        }
                        row = ReverbCheckedSettingsRow(column.context, ui.theme) { checked ->
                            if (checked) selected.add(id) else selected.remove(id)
                            render()
                        }
                        owned += row
                        render()
                        group.addRow(row, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { dividerTop = index > 0 })
                    }
                    setActions("Done", MaterialRoundedIcon.Check, ::confirm)
                }
            }
            load()
        }
    }

    fun setEnabled(enabled: Boolean) {
        if (!enabled) panels.close()
        view.isEnabled = enabled
    }

    override fun close() = panels.close()
}
