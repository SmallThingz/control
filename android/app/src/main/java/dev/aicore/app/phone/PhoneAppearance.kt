package dev.aicore.app.phone

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import androidx.core.view.descendants
import androidx.core.view.doOnLayout
import dev.aicore.app.R
import smallthingz.ui.components.NativeThemeMode

/** Window-local resources. Preview never writes preferences or the application's configuration. */
internal class PhoneAppearance(base: Context, initialMode: NativeThemeMode) : ContextWrapper(base) {
    var mode = initialMode
        private set
    private var hostConfiguration = Configuration(base.resources.configuration)
    private var themed = themedContext()
    private val inflater by lazy { LayoutInflater.from(base).cloneInContext(this) }

    private fun themedContext() = ContextThemeWrapper(PhoneTheme.wrap(baseContext, mode), R.style.Theme_RC_Phone)

    fun select(next: NativeThemeMode): Boolean {
        val current = baseContext.resources.configuration
        if (mode == next && hostConfiguration == current) return false
        mode = next
        hostConfiguration = Configuration(current)
        themed = themedContext()
        return true
    }

    override fun getResources() = themed.resources
    override fun getAssets() = themed.assets
    override fun getTheme() = themed.theme
    override fun setTheme(resid: Int) = themed.setTheme(resid)
    override fun getSystemService(name: String): Any? =
        if (name == Context.LAYOUT_INFLATER_SERVICE) inflater else super.getSystemService(name)
}

/** Keep viewport/editor selection while rebuilding only native presentation; never retains text. */
internal class PhoneAppearanceViewport private constructor(
    private val x: Int,
    private val y: Int,
    private val selections: List<List<Selection>>,
) {
    private data class Selection(val start: Int, val end: Int, val focused: Boolean)

    fun restore(scroll: View, vararg forms: View, isCurrent: () -> Boolean = { true }) {
        scroll.doOnLayout {
            if (!isCurrent() || !scroll.isAttachedToWindow || forms.any { !it.isAttachedToWindow }) return@doOnLayout
            forms.forEachIndexed { index, form ->
                val editors = editors(form)
                val saved = selections.getOrNull(index) ?: return@forEachIndexed
                if (editors.size != saved.size) return@forEachIndexed
                editors.zip(saved).forEach { (editor, selection) ->
                    if (selection.focused) editor.requestFocus()
                    if (selection.start >= 0 && selection.end >= 0) {
                        val length = editor.text.length
                        editor.setSelection(selection.start.coerceAtMost(length), selection.end.coerceAtMost(length))
                    }
                }
            }
            scroll.scrollTo(x, y)
        }
    }

    companion object {
        private fun editors(view: View): List<EditText> = when (view) {
            is EditText -> listOf(view)
            is android.view.ViewGroup -> view.descendants.filterIsInstance<EditText>().toList()
            else -> emptyList()
        }

        fun capture(scroll: View, vararg forms: View) = PhoneAppearanceViewport(
            scroll.scrollX, scroll.scrollY,
            forms.map { form -> editors(form).map { Selection(it.selectionStart, it.selectionEnd, it.hasFocus()) } },
        )
    }
}
