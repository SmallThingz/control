package dev.aicore.app.phone

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.InputFilter
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeChoiceSemantics
import smallthingz.ui.components.NativeSegmentedChoice
import smallthingz.ui.components.NativeBoundedDialogContentLayout
import smallthingz.ui.components.NativeFloatingPanelSurface
import dev.aicore.app.R
import smallthingz.ui.components.NativePermissionDialog
import smallthingz.ui.components.NativeThemeMode
import smallthingz.ui.reverb.ReverbRequestWindowPlacement
import smallthingz.ui.reverb.ReverbScreenTransition
import smallthingz.ui.reverb.createReverbRequestPermissionDialog

private data class QuestionSelection(val text: String, val start: Int, val end: Int)

/** Fixed question content, not an agent-controlled layout or renderer. */
private class AgentQuestionContent(
    context: Context,
    private val item: AgentRequestSnapshot,
    private val readDraft: () -> AgentRequestAnswer,
    selection: QuestionSelection?,
    private val inputAllowed: () -> Boolean,
    private val save: (AgentRequestAnswer) -> Unit,
) : AutoCloseable {
    private val style = PhoneStyle(context)
    private var closed = false
    private var binding = false
    private var focused = false
    private val initial = readDraft()
    private var selected = initial.optionId
    private val options = item.spec.options.map { NativeChoice(it.id, it.label, semantics = NativeChoiceSemantics.RADIO) }
    // One full-width row per option. Native choices retain wrapping text and radio semantics.
    private val choices = if (options.isEmpty()) null else NativeSegmentedChoice(context,
        style.settingsSelectionPalette, style.appearance.settingsSelectors.segmented.choiceStyle,
        maxColumns = 1, fixedColumns = 1, activateOnFocusNavigation = false)
    private val editor = style.input().apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setSingleLine(false)
        setText(initial.text.orEmpty())
        if (selection != null && selection.text == text.toString()) setSelection(selection.start, selection.end)
        else setSelection(text.length)
        filters = arrayOf(InputFilter { source, start, end, dest, dstart, dend ->
            if (binding) return@InputFilter null
            val candidate = dest.subSequence(0, dstart).toString() + source.subSequence(start, end) + dest.subSequence(dend, dest.length)
            if (!canEdit()) dest.subSequence(dstart, dend)
            else if (item.permitsAnswerEdit(AgentRequestAnswer(selected, dest.toString()), AgentRequestAnswer(selected, candidate))) null
            else {
                this@AgentQuestionContent.error.visibility = View.VISIBLE
                dest.subSequence(dstart, dend)
            }
        })
        filterTouchesWhenObscured = true
        isSaveEnabled = false
    }
    private val error = style.text(context.getString(R.string.rc_diag_invalid_request), secondary = true).apply {
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    val view: LinearLayout = object : smallthingz.ui.reverb.ReverbColumn(context) {
        override fun dispatchWindowFocusChanged(hasFocus: Boolean) {
            focusChanged(hasFocus)
            super.dispatchWindowFocusChanged(hasFocus)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            focusChanged(hasWindowFocus())
        }

        override fun onDetachedFromWindow() {
            focused = false
            super.onDetachedFromWindow()
        }
    }.apply {
        addView(style.text(item.spec.message))
        choices?.let { addView(it) }
        addView(style.labeledInput(context.getString(R.string.agent_requests_reply_hint), editor))
        addView(error)
    }
    private val watcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            if (canEdit()) {
                error.visibility = View.GONE
                save(answer())
            }
        }
        override fun afterTextChanged(s: Editable?) = Unit
    }
    init {
        choices?.apply {
            bind(options, selected)
            onSelectionRequest = { id ->
                if (!canEdit()) false else {
                    selected = if (selected == id) null else id
                    bind(options, selected)
                    error.visibility = View.GONE
                    save(answer())
                    true
                }
            }
        }
        editor.addTextChangedListener(watcher)
    }
    private fun focusChanged(hasFocus: Boolean) {
        focused = false
        if (!hasFocus || closed) return
        val current = readDraft()
        if (closed) return
        binding = true
        try {
            if (selected != current.optionId) {
                selected = current.optionId
                choices?.bind(options, selected)
                error.visibility = View.GONE
            }
            val text = current.text.orEmpty()
            if (editor.text.toString() != text) {
                editor.setText(text)
                editor.setSelection(text.length)
                error.visibility = View.GONE
            }
        } finally {
            binding = false
        }
        focused = true
    }
    private fun canEdit(): Boolean = !closed && focused && !binding &&
        editor.isAttachedToWindow && editor.isShown && editor.hasWindowFocus() && inputAllowed()
    fun selection(): QuestionSelection? {
        val start = editor.selectionStart
        val end = editor.selectionEnd
        return if (start in 0..editor.length() && end in 0..editor.length())
            QuestionSelection(editor.text.toString(), start, end) else null
    }
    private fun answer() = AgentRequestAnswer(selected, editor.text.toString())
    fun validatedAnswer(): AgentRequestAnswer? = if (!canEdit()) null else answer().takeIf { item.accepts(it) }.also {
        if (it == null) error.visibility = View.VISIBLE
    }
    override fun close() {
        closed = true
        editor.removeTextChangedListener(watcher)
        choices?.close()
    }
}

private interface AgentPanel : AutoCloseable {
    val surface: View
    fun selection(): QuestionSelection? = null
}

private class AgentRequestPanel(
    context: Context,
    item: AgentRequestSnapshot,
    respond: (String) -> Unit,
) : AgentPanel {
    private val approval = item.spec.kind == "approval"
    private val panel = smallthingz.ui.reverb.ReverbRequestPanel(context, PhoneStyle(context).reverbTheme,
        context.getString(R.string.agent_requests_title), item.spec.title, item.spec.message,
        context.getString(R.string.agent_requests_reply_hint),
        context.getString(if (approval) R.string.agent_requests_reject else R.string.agent_requests_acknowledge),
        if (approval) context.getString(R.string.agent_requests_approve) else null,
        onDismiss = { respond(if (approval) "rejected" else "acknowledged") },
        onConfirm = { respond("accepted") })
    override val surface: View get() = panel.view
    override fun close() = panel.close()
}

private class AgentQuestionPanel(
    context: Context,
    item: AgentRequestSnapshot,
    readDraft: () -> AgentRequestAnswer,
    selection: QuestionSelection?,
    inputAllowed: () -> Boolean,
    save: (AgentRequestAnswer) -> Unit,
    respond: (String, AgentRequestAnswer?) -> Unit,
) : AgentPanel {
    private val style = PhoneStyle(context)
    private var closed = false
    private val content = AgentQuestionContent(context, item, readDraft, selection, inputAllowed, save)
    private val deny = style.button(context.getString(R.string.rc_main_cancel)) {
        if (!closed && inputAllowed()) respond("dismissed", null)
    }
    private val allow = style.button(context.getString(R.string.agent_requests_send), primary = true) {
        if (!closed && inputAllowed()) {
            // Validate before the overlay's one-shot callback ownership transition.
            content.validatedAnswer()?.let { respond("answered", it) }
        }
    }
    private val body = smallthingz.ui.reverb.ReverbColumn(context).apply {
        addView(style.text(context.getString(R.string.agent_requests_title), secondary = true))
        addView(style.text(item.spec.title, heading = true))
        addView(content.view)
    }
    override val surface = object : NativeFloatingPanelSurface(context, style.textDensity.density,
        style.appearance.modals.floating, style.colors) {
        init {
            setPanelViewport(NativeBoundedDialogContentLayout(context, body, style.actionPair(deny, allow),
                style.appearance.modals.permissionDialog.contentInsetDp,
                availableHeight = { Rect().also(::getWindowVisibleDisplayFrame).height() }))
        }
    }
    override fun selection() = content.selection()
    override fun close() {
        closed = true
        try { content.close() } finally {
            try { deny.close() } finally { allow.close() }
        }
    }
}

/** Opened only by the user's notification tap; remote requests never launch an Activity. */
class AgentRequestActivity : Activity() {
    private var dialog: NativePermissionDialog? = null
    private var observation: AutoCloseable? = null
    private var visibility: AutoCloseable? = null
    private var requestId: String? = null
    private var responseToken: String? = null
    private var question: AgentQuestionContent? = null

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(PhoneTheme.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val retainedQuestionSelection = lastNonConfigurationInstance as? QuestionSelection
        val id = intent.getStringExtra(AgentRequests.EXTRA_ID)
        val token = intent.getStringExtra(AgentRequests.EXTRA_TOKEN)
        if (id == null || token == null || !AgentRequestStore.ID.matches(id)) { finish(); return }
        requestId = id
        responseToken = token
        val requests = AgentRequests.get(this)
        val item = requests.forUi(id, token)
        if (item == null) { finish(); return }
        val anchor = smallthingz.ui.reverb.ReverbContentHost(this)
        setContentView(anchor)
        observation = requests.observe(id) { if (requests.forUi(id, token) == null) finish() }
        anchor.post {
            if (isFinishing || isDestroyed || requests.forUi(id, token) == null) { finish(); return@post }
            val style = PhoneStyle(this)
            fun reply(response: String, answer: AgentRequestAnswer? = null) {
                val disposition = requests.respondFromDialog(id, token, response, answer)
                if (disposition != AgentRequestCommit.RETRYABLE) finish()
                else dialog?.setBusy(false)
            }
            dialog = if (item.spec.kind == "question") {
                val content = AgentQuestionContent(this, item, { requests.draft(id, token) },
                    retainedQuestionSelection,
                    { visibility != null && requests.forUi(id, token) != null },
                    { requests.saveDraft(id, token, it) }).also { question = it }
                NativePermissionDialog(this, style.reverbTheme.controlTheme,
                    style.requestIcon(),
                    getString(R.string.agent_requests_title), item.spec.title,
                    getString(R.string.rc_main_cancel), getString(R.string.agent_requests_send),
                    scopeBody = content.view,
                    onDeny = { reply("dismissed") },
                    onAllow = {
                        val answer = content.validatedAnswer()
                        if (answer == null) dialog?.setBusy(false) else reply("answered", answer)
                    }, onCancel = { reply("dismissed") })
            } else createReverbRequestPermissionDialog(this, style.reverbTheme,
                getDrawable(R.drawable.rc_notifications),
                getString(R.string.agent_requests_title), item.spec.title,
                item.spec.message, getString(R.string.agent_requests_reply_hint),
                getString(if (item.spec.kind == "approval") R.string.agent_requests_reject else R.string.agent_requests_dismiss),
                getString(if (item.spec.kind == "approval") R.string.agent_requests_approve else R.string.agent_requests_acknowledge),
                onDeny = { reply(if (item.spec.kind == "approval") "rejected" else "dismissed") },
                onAllow = { reply(if (item.spec.kind == "approval") "accepted" else "acknowledged") },
                onCancel = { reply("dismissed") })
            dialog?.show()
        }
    }

    override fun onStart() {
        super.onStart()
        val id = requestId ?: return
        val token = responseToken ?: return
        visibility = AgentRequests.get(this).visibleDialog(id, token)
        if (visibility == null) finish()
    }

    override fun onResume() {
        super.onResume()
        val id = requestId ?: return
        val token = responseToken ?: return
        if (AgentRequests.get(this).forUi(id, token) == null) finish()
    }

    override fun onRetainNonConfigurationInstance(): Any? = question?.selection()

    override fun onStop() {
        visibility?.close()
        visibility = null
        super.onStop()
    }

    override fun onDestroy() {
        observation?.close()
        observation = null
        visibility?.close()
        visibility = null
        dialog?.dismiss()
        dialog = null
        question?.close()
        question = null
        super.onDestroy()
    }
}

/** Optional TYPE_APPLICATION_OVERLAY. The window survives reconstruction of its themed content. */
internal class AgentRequestOverlay(
    context: Context,
    private val request: AgentRequestSnapshot,
    private val token: String,
    private val resolve: (String, String, String, AgentRequestAnswer?) -> AgentRequestCommit,
    private val readDraft: () -> AgentRequestAnswer,
    private val saveDraft: (AgentRequestAnswer) -> Unit,
) : AutoCloseable {
    val id get() = request.id
    private val app = context.applicationContext
    private val windows = requireNotNull(app.getSystemService(WindowManager::class.java))
    private fun appearance() = AgentRequestAppearance(PhoneTheme.mode(app), Configuration(app.resources.configuration),
        app.resources.displayMetrics.widthPixels, app.resources.displayMetrics.density)
    private val lifetime = AgentRequestOverlayLifetime(appearance())
    // This unstyled holder has no constructor-bound text, palette or density. Never replace its window.
    private val holder = object : smallthingz.ui.reverb.ReverbContentHost(app) {
        private var blockedGesture = true
        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            if (request.spec.kind == "question") {
                blockedGesture = true
                cancelPendingInputEvents()
            }
            super.onWindowFocusChanged(hasWindowFocus)
        }
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (!lifetime.active || !isAttachedToWindow || !isShown) return true
            if (event.actionMasked == MotionEvent.ACTION_DOWN) blockedGesture = false
            val obscured = event.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED != 0 ||
                (android.os.Build.VERSION.SDK_INT >= 29 &&
                    event.flags and MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED != 0)
            if (obscured) {
                blockedGesture = true
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            }
            return if (blockedGesture) true else super.dispatchTouchEvent(event)
        }
    }
    private var panel = createPanel(PhoneTheme.wrap(app, lifetime.appearance.mode), lifetime.generation)
    private var entryMotion: ReverbScreenTransition? = ReverbScreenTransition(panel.surface).also { it.transitionTo("pending") }
    private val entryAttachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            view.removeOnAttachStateChangeListener(this)
            entryMotion?.transitionTo("opened")
        }
        override fun onViewDetachedFromWindow(view: View) = Unit
    }
    val isActive get() = lifetime.active
    val canRespond get() = lifetime.canRespond
    val windowReleased get() = lifetime.windowReleased

    init {
        panel.surface.addOnAttachStateChangeListener(entryAttachment)
        holder.addView(panel.surface, ReverbRequestWindowPlacement.contentParameters())
    }

    private fun createPanel(context: Context, generation: Long, selection: QuestionSelection? = null): AgentPanel {
        fun admitted() = lifetime.active && lifetime.generation == generation
        fun respond(response: String, answer: AgentRequestAnswer? = null) {
            lifetime.submit(generation) { resolve(request.id, token, response, answer) }
        }
        return if (request.spec.kind == "question") AgentQuestionPanel(context, request, readDraft, selection,
            { admitted() && holder.hasWindowFocus() },
            { if (admitted()) saveDraft(it) }, ::respond)
        else AgentRequestPanel(context, request) { respond(it) }
    }

    fun matches(pending: AgentRequestSnapshot?, currentToken: String?) =
        agentRequestOverlayMatches(request, pending, token, currentToken)

    private fun parameters(context: Context): WindowManager.LayoutParams {
        val placement = ReverbRequestWindowPlacement.forAvailableWidth(
            context.resources.displayMetrics.widthPixels, context.resources.displayMetrics.density)
        return placement.windowParameters(
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                (if (request.spec.kind == "question") 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE),
            PixelFormat.TRANSLUCENT).apply {
            title = context.getString(R.string.agent_requests_title)
            if (request.spec.kind == "question") softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        }
    }

    fun show() {
        val params = parameters(PhoneTheme.wrap(app, lifetime.appearance.mode))
        lifetime.addingWindow()
        try {
            windows.addView(holder, params)
            lifetime.windowAdded()
        } catch (failure: RuntimeException) {
            close()
            throw failure
        }
    }

    /** Called only after current request/owner/token/settings/unlock/delivery admission on main. */
    fun reconcileAppearance() {
        try {
            // Compare the current resource values to the owned snapshot first;
            // the 1s permission monitor normally sees no visual change.
            val resources = app.resources
            val metrics = resources.displayMetrics
            val next = lifetime.appearance.replacement(PhoneTheme.mode(app), resources.configuration,
                metrics.widthPixels, metrics.density) { Configuration(it) } ?: return
            val selection = if (next != lifetime.appearance) panel.selection() else null
            lifetime.refresh(next, retire = {
                retirePanel()
                holder.removeAllViews()
            }, install = { generation ->
                // ReverbRequestPanel has no complete palette/metrics bind. Reconstruct its content
                // with the committed mode and current resources; retain request, expiry and window.
                val themed = PhoneTheme.wrap(app, next.mode)
                windows.updateViewLayout(holder, parameters(themed))
                panel = createPanel(themed, generation, selection)
                holder.addView(panel.surface, ReverbRequestWindowPlacement.contentParameters())
                panel.surface.requestApplyInsets()
            })
        } catch (_: RuntimeException) {
            // Retire input and try immediate removal. Unknown removal retains the occupied slot.
            close()
        }
    }

    private fun retirePanel() {
        panel.surface.removeOnAttachStateChangeListener(entryAttachment)
        val motion = entryMotion
        entryMotion = null
        try { panel.close() } finally { motion?.close() }
    }

    override fun close() {
        lifetime.close(retire = {
            // Marked closed before cleanup: even a failing shared close cannot authorize callbacks.
            runCatching { retirePanel() }
            runCatching { holder.visibility = View.GONE }
        }, removeWindow = {
            runCatching { windows.removeViewImmediate(holder) }.isSuccess
        })
    }
}
