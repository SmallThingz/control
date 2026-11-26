package dev.aicore.app.phone

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import dev.aicore.app.R
import smallthingz.ui.components.NativePermissionDialog
import smallthingz.ui.components.NativeThemeMode
import smallthingz.ui.reverb.ReverbRequestWindowPlacement
import smallthingz.ui.reverb.ReverbScreenTransition
import smallthingz.ui.reverb.createReverbRequestPermissionDialog

private class AgentRequestPanel(
    context: Context,
    item: AgentRequestSnapshot,
    respond: (String) -> Unit,
) : AutoCloseable {
    private val approval = item.spec.kind == "approval"
    private val panel = smallthingz.ui.reverb.ReverbRequestPanel(context, PhoneStyle(context).reverbTheme,
        context.getString(R.string.agent_requests_title), item.spec.title, item.spec.message,
        context.getString(R.string.agent_requests_reply_hint),
        context.getString(if (approval) R.string.agent_requests_reject else R.string.agent_requests_acknowledge),
        if (approval) context.getString(R.string.agent_requests_approve) else null,
        onDismiss = { respond(if (approval) "rejected" else "acknowledged") },
        onConfirm = { respond("accepted") })
    val surface: View get() = panel.view
    override fun close() = panel.close()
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
            dialog = createReverbRequestPermissionDialog(this, style.reverbTheme,
                getDrawable(R.drawable.rc_notifications),
                getString(R.string.agent_requests_title), item.spec.title,
                item.spec.message, getString(R.string.agent_requests_reply_hint),
                getString(if (item.spec.kind == "approval") R.string.agent_requests_reject else R.string.agent_requests_dismiss),
                getString(if (item.spec.kind == "approval") R.string.agent_requests_approve else R.string.agent_requests_acknowledge),
                onDeny = { reply(if (item.spec.kind == "approval") "rejected" else "dismissed") },
                onAllow = { reply(if (item.spec.kind == "approval") "accepted" else "acknowledged") },
                onCancel = { reply("dismissed") }).also { it.show() }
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

/** Optional TYPE_APPLICATION_OVERLAY. The window survives reconstruction of its themed content. */
internal class AgentRequestOverlay(
    context: Context,
    private val request: AgentRequestSnapshot,
    private val token: String,
    private val resolve: (String, String, String) -> Unit,
) : AutoCloseable {
    private data class Appearance(
        val mode: NativeThemeMode,
        val configuration: Configuration,
        val widthPixels: Int,
        val density: Float,
    )

    val id get() = request.id
    private val app = context.applicationContext
    private val windows = requireNotNull(app.getSystemService(WindowManager::class.java))
    private fun appearance() = Appearance(PhoneTheme.mode(app), Configuration(app.resources.configuration),
        app.resources.displayMetrics.widthPixels, app.resources.displayMetrics.density)
    private val lifetime = AgentRequestOverlayLifetime(appearance())
    // This unstyled holder has no constructor-bound text, palette or density. Never replace its window.
    private val holder = FrameLayout(app)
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

    private fun createPanel(context: Context, generation: Long) = AgentRequestPanel(context, request) { response ->
        lifetime.respond(generation) { resolve(request.id, token, response) }
    }

    fun matches(pending: AgentRequestSnapshot?, currentToken: String?) =
        agentRequestOverlayMatches(request, pending, token, currentToken)

    private fun parameters(context: Context): WindowManager.LayoutParams {
        val placement = ReverbRequestWindowPlacement.forAvailableWidth(
            context.resources.displayMetrics.widthPixels, context.resources.displayMetrics.density)
        return placement.windowParameters(
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            title = context.getString(R.string.agent_requests_title)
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
            val next = appearance()
            lifetime.refresh(next, retire = {
                retirePanel()
                holder.removeAllViews()
            }, install = { generation ->
                // ReverbRequestPanel has no complete palette/metrics bind. Reconstruct its content
                // with the committed mode and current resources; retain request, expiry and window.
                val themed = PhoneTheme.wrap(app, next.mode)
                windows.updateViewLayout(holder, parameters(themed))
                panel = createPanel(themed, generation)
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
