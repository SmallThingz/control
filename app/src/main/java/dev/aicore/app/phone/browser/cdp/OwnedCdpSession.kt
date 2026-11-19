package dev.aicore.app.phone.browser.cdp

import android.app.Activity
import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.webkit.WebView
import dev.aicore.app.phone.browser.PhoneBrowserView
import java.util.concurrent.Executors
import org.json.JSONObject
import rikka.shizuku.Shizuku

/** Owned by the visible phone controls; all lifecycle methods are called on their main thread. */
internal class OwnedCdpSession(private val activity: Activity, private val onDetached: () -> Unit) {
    private var connection: Attachment? = null
    private var remote: IBinder? = null
    private var view: PhoneBrowserView? = null
    private val main = Handler(Looper.getMainLooper())
    private val args = Shizuku.UserServiceArgs(ComponentName(activity, OwnedCdpUserService::class.java))
        .tag("rc-owned-webview-v1-${activity.applicationInfo.uid}")
        .processNameSuffix("owned_webview_debug")
        .daemon(false)
        .version(1)

    val isEnabled: Boolean get() = connection != null
    val shizukuUid: Int? get() = runCatching {
        if (Shizuku.pingBinder() && Shizuku.getVersion() >= 13) Shizuku.getUid().takeIf { it >= 0 } else null
    }.getOrNull()

    fun enable(view: PhoneBrowserView, onResult: (Boolean) -> Unit) {
        if (active != null || !visible(view) || !shellAvailable()) {
            onResult(false)
            return
        }
        if (!granted()) {
            runCatching { Shizuku.requestPermission(permissionRequest) }
            onResult(false)
            return
        }
        val opening = Attachment(onResult)
        if (!view.prepareCdpPage(::disable)) {
            onResult(false)
            return
        }
        active = this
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
        connection = null
        old.cancelled = true
        if (active === this) {
            WebView.setWebContentsDebuggingEnabled(false)
            active = null
        }
        view?.releaseCdpPage()
        view = null
        remote = null
        main.removeCallbacks(old.timeout)
        main.removeCallbacks(old.checkGrant)
        Shizuku.removeBinderDeadListener(old.dead)
        runCatching { Shizuku.unbindUserService(args, old, true) }
        runCatching { Shizuku.unbindUserService(args, old, false) }
        old.finish(false)
        if (wasReady) onDetached()
    }

    fun execute(action: String, url: String, onResult: (String, JSONObject?) -> Unit) {
        if (isEnabled && (!granted() || view?.let(::visible) != true)) disable()
        val session = connection
        val binder = remote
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
            val success = !session.cancelled && granted() && runCatching {
                OwnedCdpUserService.call(binder, OwnedCdpUserService.ACTION, operation, url)
            }.getOrDefault(false)
            main.post {
                val outcome = when {
                    connection !== session -> "cancelled"
                    success -> "completed"
                    else -> "unavailable"
                }
                onResult(outcome, null)
            }
        }
    }

    private fun visible(view: PhoneBrowserView): Boolean = view.isAttachedToWindow && view.isShown &&
        activity.hasWindowFocus() && !activity.isInMultiWindowMode && !activity.isFinishing

    private fun shellAvailable(): Boolean = shizukuUid == OwnedCdpUserService.SHELL_UID

    private fun granted(): Boolean = shellAvailable() && runCatching {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private inner class Attachment(private var onResult: ((Boolean) -> Unit)?) : ServiceConnection {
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
                        OwnedCdpUserService.call(service, OwnedCdpUserService.ATTACH)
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
        private const val permissionRequest = 7318
        private val worker = Executors.newSingleThreadExecutor()
        private var active: OwnedCdpSession? = null
    }
}
