package app.smallthingz.injector

import android.content.Context
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.common.DropdownGroup
import smallthingz.ui.common.DropdownSelectionPolicy
import smallthingz.ui.components.NativeGroupLayout

/** Plugin admission and draft ownership around the same dropdown used by Reverb Settings. */
internal class PluginChoiceInput(
    context: Context,
    private val ui: InjectorAppearance,
    private val input: PluginInput,
    initial: Any,
    private val onChanged: ((Any?) -> Unit)?,
    private val restrictToDriver: Boolean = false,
) : AutoCloseable {
    var value: Any? = initial
        private set
    private var supported: Set<String>? = null
    private var driverUnsupported = false
    private var enabled = true
    private var closed = false
    private var lifecycle: Lifecycle? = null
    private val label = when {
        !restrictToDriver -> input.label
        input.id.endsWith("_governor") -> "Governor"
        else -> "Max. freq."
    }
    private val dropdowns = DropdownGroup(ui.controlTheme, {
        view.rootView.findViewById<View>(android.R.id.content) as? FrameLayout
    }, { !closed && enabled && (!restrictToDriver || !supported.isNullOrEmpty()) },
        DropdownSelectionPolicy.EXPLICIT)
    private val dropdownField = dropdowns.field(context, content(),
        inputRoot = { view.rootView.takeIf { view.isAttachedToWindow } }) { selected ->
        if (!closed && enabled && accepts(selected)) {
            // Retire the popup before publishing: a synchronous model update cannot replay selection.
            dropdowns.dismiss()
            value = selected
            render()
            onChanged?.invoke(selected)
        }
    }
    val view: View get() = dropdownField.view
    val fieldView: View = if (restrictToDriver) ui.defaults.groupSurfaces.settingsChoices.let { recipe ->
        recipe.create(context).apply {
            recipe.bindImmediately(this, ui.scheme)
            addRow(view, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    } else view
    internal val isPopupOpen: Boolean get() = dropdowns.isExpanded
    private val lifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) = retirePopup()
    }
    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            lifecycle = view.findViewTreeLifecycleOwner()?.lifecycle
            lifecycle?.addObserver(lifecycleObserver)
        }
        override fun onViewDetachedFromWindow(view: View) {
            lifecycle?.removeObserver(lifecycleObserver); lifecycle = null
            retirePopup()
        }
    }
    init { view.addOnAttachStateChangeListener(attachListener); render() }

    fun accepts(candidate: Any): Boolean = candidate is String && input.options.any { it.value == candidate } &&
        (!restrictToDriver || supported?.let { it.isNotEmpty() && (candidate == "system" || candidate in it) } == true)

    fun setSupportedChoices(options: Set<String>?) {
        if (supported == options) return
        supported = options
        if (options != null) driverUnsupported = options.isEmpty()
        retirePopup()
    }

    fun bindValue(value: Any) {
        if (closed || this.value == value) return
        this.value = value
        retirePopup()
    }

    private fun optionLabel(selected: String) =
        if (restrictToDriver && selected == "system") "System"
        else input.options.firstOrNull { it.value == selected }?.label.orEmpty()

    private fun content() = DropdownContent(label, value as? String ?: "\u0000",
        input.options.map { it.value }.let { options ->
            // Inconclusive driver reads disable editing but retain the field's layout/value.
            // The group admission guard still prevents opening these unconfirmed choices.
            if (restrictToDriver && supported == null) options else options.filter(::accepts)
        }, ::optionLabel)

    private fun render() {
        if (closed) return
        dropdownField.bind(content())
        if (restrictToDriver) {
            fieldView.visibility = if (driverUnsupported) View.GONE else view.visibility
        }
        val selectable = enabled && (!restrictToDriver || !supported.isNullOrEmpty())
        view.alpha = if (selectable) 1f else ui.defaults.joinedFields.fieldStyle.disabledContentAlpha
        view.isEnabled = selectable
        view.isFocusable = selectable
    }

    private fun retirePopup() { dropdowns.dismiss(); render() }
    fun setEnabled(value: Boolean) {
        if (closed || enabled == value) return
        enabled = value
        if (!value) retirePopup() else render()
    }
    override fun close() {
        if (closed) return
        closed = true
        lifecycle?.removeObserver(lifecycleObserver); lifecycle = null
        view.removeOnAttachStateChangeListener(attachListener)
        try { dropdowns.close() } finally { dropdownField.close() }
    }
}
