package app.smallthingz.injector

import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import smallthingz.ui.components.NativeLabeledTextField
import smallthingz.ui.components.NativeLabeledTextFieldStyle
import smallthingz.ui.injector.InjectDesign
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import smallthingz.ui.injector.InjectIcon
import smallthingz.ui.injector.InjectSheetActions
import smallthingz.ui.injector.InjectSheetButton
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.unit.Density
import smallthingz.ui.util.closePreservingPrimaryFailure

internal class CatalogAddSheet(
    private val opener: View,
    ui: InjectorAppearance,
    private val state: CatalogAddState,
    private val inputAllowed: () -> Boolean = { true },
    dismiss: (CatalogAddSheet) -> Unit,
) : AutoCloseable {
    private val context = opener.context
    private val density = Density(context)
    private val fonts = createFontFamilyResolver(context)
    private val theme = InjectDesign.windowTheme(density, fonts, ui.scheme)
    private val dialog = InjectDesign.actionSheet(opener, theme, "Add catalog", {
        if (admitted()) dismiss(this)
    })
    private val host = dialog.contentContext
    private val field = NativeLabeledTextField(context, ui.scheme.settingsControls, "Catalog URL",
        NativeLabeledTextFieldStyle(errorColor = ui.scheme.error))
    private val requests = NativeAndroidInteropRequests()
    private val body = object : FrameLayout(context) {
        override fun requestDisallowInterceptTouchEvent(disallow: Boolean) {
            requests.request(disallow)
            super.requestDisallowInterceptTouchEvent(disallow)
        }
    }.apply { addView(field) }
    private val fieldInput = NativeAndroidInteropNode(body, requests)
    private val cancel = InjectSheetButton(context, host, theme, false, "Cancel",
        { if (admitted()) host.requestAnimatedDismiss() }, leadingIcon = InjectIcon.Close)
    private val add = InjectSheetButton(context, host, theme, true, "Add",
        { if (admitted()) state.submit() }, leadingIcon = InjectIcon.Add)
    private val actions = InjectSheetActions(context, host, theme, listOf(cancel, add))
    private var closed = false
    private data class FocusReturn(val view: View, val root: View, val window: android.os.IBinder)
    private var focusCaptured = false
    private var returnFocus: FocusReturn? = null

    init {
        field.editor.apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_DONE
            setText(state.draft)
            setSelection(state.selectionStart.coerceIn(0, text.length), state.selectionEnd.coerceIn(0, text.length))
            doAfterTextChanged { if (admitted()) state.edit(it.toString()) }
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_DONE && admitted()) { state.submit(); true } else false
            }
        }
        dialog.setDismissalAdmission { admitted() && !state.pending }
        dialog.setContentWithPinnedActions(body, actions,
            bodyHitLayouts = listOf(host.hit(body, listOf(fieldInput))),
            actionHitLayouts = listOf(actions.hitLayout))
        render()
    }

    fun render() {
        if (closed) return
        val editor = field.editor
        val text = editor.text.toString()
        val start = editor.selectionStart
        val end = editor.selectionEnd
        dialog.refreshDismissalAdmission()
        field.setSupportingText(if (state.pending) "Adding…" else null)
        field.setError(state.error)
        field.setEditorEnabled(!state.pending)
        cancel.bind("Cancel", !state.pending) { if (admitted()) host.requestAnimatedDismiss() }
        add.bind("Add", !state.pending) { if (admitted()) state.submit() }
        // Disabling a focused EditText clears focus; Android can collapse its non-selectable
        // range to the text end. Busy feedback must not replace the user's retained draft range.
        if (editor.text.toString() == text && start in 0..text.length && end in 0..text.length)
            editor.setSelection(start, end)
    }

    fun show() {
        if (!admitted()) return
        if (!focusCaptured) {
            focusCaptured = true
            val root = opener.rootView
            val focus = root.findFocus()
            val window = root.windowToken
            if (focus != null && focus.isAttachedToWindow && window != null)
                returnFocus = FocusReturn(focus, root, window)
        }
        dialog.show()
        if (!state.pending && field.editor.requestFocus()) field.editor.post {
            if (admitted() && !state.pending && field.editor.isAttachedToWindow && field.editor.hasFocus())
                ViewCompat.getWindowInsetsController(field.editor)?.show(WindowInsetsCompat.Type.ime())
        }
    }

    private fun admitted() = !closed && inputAllowed()

    override fun close() {
        if (closed) return
        closed = true
        val focus = returnFocus
        returnFocus = null
        // Capture before window removal can change the editor's focus or selection.
        var failure = closePreservingPrimaryFailure(null) {
            state.retainSelection(field.editor.text.toString(), field.editor.selectionStart, field.editor.selectionEnd)
        }
        failure = closePreservingPrimaryFailure(failure, dialog::dismiss)
        failure = closePreservingPrimaryFailure(failure, fieldInput::close)
        failure = closePreservingPrimaryFailure(failure, actions::close)
        failure = closePreservingPrimaryFailure(failure) {
            // A semantic click need not focus its opener. Focusing it here can scroll the
            // underlying Settings page even though Cancel did not change its contents.
            if (focus != null && inputAllowed() && opener.isAttachedToWindow && !opener.isInTouchMode &&
                focus.view.isAttachedToWindow && opener.rootView === focus.root &&
                focus.view.rootView === focus.root && focus.root.windowToken === focus.window &&
                focus.view.windowToken === focus.window) focus.view.requestFocus()
        }
        failure?.let { throw it }
    }
}
