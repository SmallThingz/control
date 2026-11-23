package dev.aicore.app.phone

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.aicore.app.R
import smallthingz.ui.components.NativeDialogEdge
import smallthingz.ui.components.NativePermissionDialog
import smallthingz.ui.components.NativeFloatingPanelSurface
import smallthingz.ui.components.NativeRequestContent
import smallthingz.ui.components.NativeModalWindowRuntime
import smallthingz.ui.components.createNativeDialogDragHandle

private class AgentRequestPanel(
    context: Context,
    item: AgentRequestSnapshot,
    respond: (String) -> Unit,
) : AutoCloseable {
    private val style = PhoneStyle(context)
    private val panel = style.appearance.modals.floating
    private val handleRuntime = NativeModalWindowRuntime(context)
    private val handle = createNativeDialogDragHandle(context, style.colors, style.appearance, handleRuntime) {
        respond("dismissed")
    }
    private val first = style.button(context.getString(if (item.spec.kind == "approval")
        R.string.agent_requests_reject else R.string.agent_requests_acknowledge)) {
        respond(if (item.spec.kind == "approval") "rejected" else "acknowledged")
    }.apply { filterTouchesWhenObscured = true }
    private val accept = if (item.spec.kind == "approval")
        style.button(context.getString(R.string.agent_requests_approve), primary = true) { respond("accepted") }
            .apply { filterTouchesWhenObscured = true } else null

    private val content = NativeRequestContent(
        context = context,
        colors = style.colors,
        title = item.spec.title,
        body = item.spec.message,
        footer = accept?.let { style.actionPair(first, it) } ?: first,
        header = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(handle, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
            addView(style.text(context.getString(R.string.agent_requests_title), secondary = true),
                LinearLayout.LayoutParams(-1, -2))
        },
        hint = context.getString(R.string.agent_requests_reply_hint),
        appearance = style.appearance,
        dispose = {
            first.close()
            accept?.close()
        },
    )

    private val contentViewport = FrameLayout(context).apply {
        setPaddingRelative(style.dp(panel.horizontalPaddingDp), 0,
            style.dp(panel.horizontalPaddingDp), style.dp(panel.bottomPaddingDp))
        addView(content.view, FrameLayout.LayoutParams(-1, -2))
    }

    val surface: View = object : NativeFloatingPanelSurface(context, style.textDensity.density, panel, style.colors) {
        private var blockedGesture = false
        init { setPanelViewport(contentViewport) }
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) blockedGesture = false
            val obscured = event.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED != 0 ||
                (Build.VERSION.SDK_INT >= 29 && event.flags and MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED != 0)
            if (obscured) {
                blockedGesture = true
                first.cancelInput()
                accept?.cancelInput()
            }
            return if (blockedGesture) true else super.dispatchTouchEvent(event)
        }
    }.apply {
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = handleRuntime.setStarted(true)
            override fun onViewDetachedFromWindow(view: View) = handleRuntime.setStarted(false)
        })
        ViewCompat.setAccessibilityPaneTitle(this, context.getString(R.string.agent_requests_title))
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            setContentInsets(edges.left, edges.top, edges.right, edges.bottom)
            insets
        }
    }

    override fun close() = handleRuntime.use { content.close() }
}

/** Opened only by the user's notification tap; remote requests never launch an Activity. */
class AgentRequestActivity : Activity() {
    private var dialog: NativePermissionDialog? = null
    private var observation: AutoCloseable? = null
    private var visibility: AutoCloseable? = null
    private var requestId: String? = null
    private var responseToken: String? = null

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(PhoneTheme.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(AgentRequests.EXTRA_ID)
        val token = intent.getStringExtra(AgentRequests.EXTRA_TOKEN)
        if (id == null || token == null || !AgentRequestStore.ID.matches(id)) { finish(); return }
        requestId = id
        responseToken = token
        val requests = AgentRequests.get(this)
        val item = requests.forUi(id, token)
        if (item == null) { finish(); return }
        val anchor = FrameLayout(this)
        setContentView(anchor)
        observation = requests.observe(id) { if (requests.forUi(id, token) == null) finish() }
        anchor.post {
            if (isFinishing || isDestroyed || requests.forUi(id, token) == null) { finish(); return@post }
            val style = PhoneStyle(this)
            fun reply(response: String) {
                requests.respondFromDialog(id, token, response)
                finish()
            }
            val scope = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(style.text(item.spec.message), LinearLayout.LayoutParams(-1, -2))
                addView(style.text(getString(R.string.agent_requests_reply_hint), secondary = true).apply {
                    setPaddingRelative(0, style.dp(8), 0, 0)
                }, LinearLayout.LayoutParams(-1, -2))
            }
            dialog = NativePermissionDialog(this, style.colors,
                getDrawable(R.drawable.rc_notifications)?.mutate()?.apply { setTint(style.colors.ink) },
                getString(R.string.agent_requests_title), item.spec.title,
                getString(if (item.spec.kind == "approval") R.string.agent_requests_reject else R.string.agent_requests_dismiss),
                getString(if (item.spec.kind == "approval") R.string.agent_requests_approve else R.string.agent_requests_acknowledge),
                scope,
                onDeny = { reply(if (item.spec.kind == "approval") "rejected" else "dismissed") },
                onAllow = { reply(if (item.spec.kind == "approval") "accepted" else "acknowledged") },
                onCancel = { reply("dismissed") },
                appearance = style.appearance,
                showDragHandle = true).also { it.showAtEdge(NativeDialogEdge.BOTTOM) }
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
        super.onDestroy()
    }
}

/** Optional TYPE_APPLICATION_OVERLAY, using the same NativeUI panel as the notification dialog. */
internal class AgentRequestOverlay(
    context: Context,
    private val request: AgentRequestSnapshot,
    token: String,
    resolve: (String, String, String) -> Unit,
) : AutoCloseable {
    val id get() = request.id
    private val app = PhoneTheme.wrap(context.applicationContext)
    private val windows = requireNotNull(app.getSystemService(WindowManager::class.java))
    private val panel = AgentRequestPanel(app, request) { resolve(request.id, token, it) }
    private var attached = false

    fun show() {
        check(!attached)
        val width = (app.resources.displayMetrics.widthPixels * .92f).toInt()
            .coerceAtMost((360 * app.resources.displayMetrics.density).toInt())
        val params = WindowManager.LayoutParams(width, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (24 * app.resources.displayMetrics.density).toInt()
            title = app.getString(R.string.agent_requests_title)
        }
        try {
            windows.addView(panel.surface, params)
            attached = true
        } catch (failure: RuntimeException) {
            panel.close()
            throw failure
        }
    }

    override fun close() {
        if (attached) {
            attached = false
            runCatching { windows.removeViewImmediate(panel.surface) }
        }
        panel.close()
    }
}
