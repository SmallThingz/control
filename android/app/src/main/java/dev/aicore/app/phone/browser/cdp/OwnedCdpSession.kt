package dev.aicore.app.phone.browser.cdp

import android.app.Activity
import android.content.ComponentName
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.webkit.WebView
import dev.aicore.app.phone.browser.BrowserBackend
import dev.aicore.app.phone.browser.PhoneBrowserView
import dev.aicore.app.phone.newIdleSerialWorker
import java.util.concurrent.ExecutorService
import org.json.JSONObject
import rikka.shizuku.Shizuku

/** Owned by the visible phone controls; all lifecycle methods are called on their main thread. */
internal class OwnedCdpSession(
    private val activity: Activity,
    private val canAuthorize: () -> Boolean,
    private val isAuthorized: () -> Boolean,
    private val requestAuthorization: () -> Unit,
    private val currentBackend: () -> String = { BrowserBackend.BUILT_IN },
    private val onDetached: () -> Unit,
) {
    private val ownershipToken = Any()
    private var connection: Attachment? = null
    private var remote: IBinder? = null
    private var view: PhoneBrowserView? = null
    private val main = Handler(Looper.getMainLooper())
    private val args = Shizuku.UserServiceArgs(ComponentName(activity, OwnedCdpUserService::class.java))
        .tag("rc-owned-webview-v3-${activity.applicationInfo.uid}")
        .processNameSuffix("owned_webview_debug")
        .daemon(false)
        .version(3)

    val isEnabled: Boolean get() = connection != null
    fun refreshBackend() {
        if (currentBackend() != BrowserBackend.BUILT_IN) disable()
    }

    fun enable(view: PhoneBrowserView, onPrepared: () -> Unit = {}, onResult: (Boolean) -> Unit) {
        val shizukuBinder = Shizuku.getBinder()
        if (currentBackend() != BrowserBackend.BUILT_IN || activeToken != null || !visible(view) || shizukuBinder == null || !canAuthorize()) {
            onResult(false)
            return
        }
        if (!granted(shizukuBinder)) {
            if (Shizuku.getBinder() === shizukuBinder) {
                runCatching(requestAuthorization)
            }
            onResult(false)
            return
        }
        val opening = Attachment(shizukuBinder, onResult)
        if (!view.prepareCdpPage(::disable)) {
            onResult(false)
            return
        }
        // Capture this attempt's result owner after its own renderer creation, before any service result.
        onPrepared()
        activeToken = ownershipToken
        this.view = view
        connection = opening
        Shizuku.addBinderDeadListener(opening.dead)
        main.postDelayed(opening.timeout, 6000)
        main.postDelayed(opening.checkGrant, 1000)
        runCatching { Shizuku.bindUserService(args, opening) }.onFailure { disable() }
    }

    fun disable() {
        val old = connection ?: return
        val wasReady = remote != null
        val oldView = view
        connection = null
        view = null
        remote = null
        old.cancelled = true
        var failure: Throwable? = null
        fun retire(action: () -> Unit) {
            try { action() } catch (error: Throwable) {
                val first = failure
                if (first == null) failure = error
                else if (first !== error) first.addSuppressed(error)
            }
        }
        retire {
            if (activeToken === ownershipToken) {
                WebView.setWebContentsDebuggingEnabled(false)
                // Failed shutdown keeps exclusivity closed without retaining an Activity.
                activeToken = null
            }
        }
        retire { oldView?.releaseCdpPage() }
        retire { main.removeCallbacks(old.timeout) }
        retire { main.removeCallbacks(old.checkGrant) }
        retire { Shizuku.removeBinderDeadListener(old.dead) }
        runCatching { Shizuku.unbindUserService(args, old, true) }
        runCatching { Shizuku.unbindUserService(args, old, false) }
        retire { old.finish(false) }
        if (wasReady) retire(onDetached)
        failure?.let { throw it }
    }

    fun execute(action: String, url: String, onResult: (String, JSONObject?) -> Unit) {
        val opening = connection
        if (opening != null && (!opening.granted() || view?.let(::visible) != true)) disable()
        val session = connection
        val binder = remote
        if (currentBackend() != BrowserBackend.BUILT_IN) {
            onResult("unavailable", null)
            return
        }
        if (action == "cdp_status" && url.isEmpty()) {
            onResult("completed", JSONObject().put("enabled", session != null).put("ready", binder != null)
                .put("adapter", "rc_webview"))
            return
        }
        val operation = OwnedCdpAction.entries.find { it.wire == action }
        if (session == null || binder == null || operation == null || !operation.accepts(url)) {
            onResult("unavailable", null)
            return
        }
        worker.execute {
            val success = !session.cancelled && session.granted() && runCatching {
                OwnedCdpUserService.call(
                    binder, OwnedCdpUserService.ACTION, BrowserBackend.BUILT_IN, operation.wire, url,
                ) != null
            }.getOrDefault(false)
            main.post {
                val outcome = when {
                    connection !== session -> "cancelled"
                    !session.granted() -> { disable(); "cancelled" }
                    success -> "completed"
                    else -> "unavailable"
                }
                onResult(outcome, null)
            }
        }
    }

    private fun visible(view: PhoneBrowserView): Boolean = view.isAttachedToWindow && view.isShown &&
        activity.hasWindowFocus() && !activity.isInMultiWindowMode && !activity.isFinishing

    private fun granted(binder: IBinder): Boolean = Shizuku.getBinder() === binder &&
        isAuthorized() && Shizuku.getBinder() === binder

    private inner class Attachment(
        private val shizukuBinder: IBinder,
        private var onResult: ((Boolean) -> Unit)?,
    ) : ServiceConnection {
        fun granted(): Boolean = cdpBackendAuthorized(BrowserBackend.BUILT_IN, currentBackend(), cancelled) {
            this@OwnedCdpSession.granted(shizukuBinder)
        }
        @Volatile var cancelled = false
        val timeout = Runnable { if (connection === this) disable() }
        val dead = Shizuku.OnBinderDeadListener { main.post { if (connection === this) disable() } }
        val checkGrant = object : Runnable {
            override fun run() {
                if (connection !== this@Attachment) return
                if (!granted() || view?.let(::visible) != true || remote?.pingBinder() == false) disable()
                else main.postDelayed(this, 1000)
            }
        }

        override fun onServiceConnected(name: ComponentName, service: IBinder) = onMain {
            if (connection !== this) return@onMain
            if (!granted() || view?.let(::visible) != true) {
                disable()
                return@onMain
            }
            WebView.setWebContentsDebuggingEnabled(true)
            worker.execute {
                var attached = false
                // WebView posts server startup to Chromium's browser thread.
                for (attempt in 0 until 8) {
                    if (cancelled || !granted()) break
                    attached = runCatching {
                        OwnedCdpUserService.call(service, OwnedCdpUserService.ATTACH, BrowserBackend.BUILT_IN) != null
                    }.getOrDefault(false)
                    if (attached) break
                    Thread.sleep(75)
                }
                main.post {
                    if (connection !== this) return@post
                    if (!attached || !granted() || view?.let(::visible) != true) disable()
                    else {
                        remote = service
                        main.removeCallbacks(timeout)
                        finish(true)
                    }
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) = onMain {
            if (connection === this) disable()
        }

        override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
        override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)

        fun finish(success: Boolean) {
            val callback = onResult
            onResult = null
            callback?.invoke(success)
        }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    companion object {
        private val worker: ExecutorService = newIdleSerialWorker()
        // Process-wide exclusivity needs identity only, never the Activity-owning session.
        private var activeToken: Any? = null
    }
}
