package dev.aicore.app.phone.browser.cdp

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import dev.aicore.app.phone.browser.BrowserBackend
import java.util.concurrent.Executors
import moe.shizuku.server.IShizukuService
import org.json.JSONObject
import rikka.shizuku.Shizuku

/**
 * Owned by the active Control session. Entry points and callbacks run on the main thread.
 * The current-backend and active-state checks can also run on the worker.
 */
internal class InstalledCdpSession(
    context: Context,
    private val currentBackend: () -> String,
    private val isActive: () -> Boolean,
    private val onChanged: () -> Unit = {},
) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val args = Shizuku.UserServiceArgs(ComponentName(app, OwnedCdpUserService::class.java))
        .tag("rc-installed-browser-v3-${app.applicationInfo.uid}")
        .processNameSuffix("installed_browser_debug")
        .daemon(false)
        .version(3)
    private var attachment: Attachment? = null

    val isEnabled: Boolean get() = attachment != null

    fun readyFor(packageName: String): Boolean = attachment?.let {
        it.packageName == packageName && it.remote != null && isUsable(it)
    } == true

    fun refreshBackend() {
        if (attachment?.let { !isUsable(it) } == true) disable()
    }

    fun enable(onResult: (Boolean) -> Unit = {}) {
        refreshBackend()
        val opening = attachment
        if (opening != null) {
            if (opening.remote != null) onResult(true)
            else if (opening.waiters.size < 8) opening.waiters.add(onResult)
            else onResult(false)
            return
        }
        val packageName = currentBackend()
        val shizukuBinder = Shizuku.getBinder()
        if (!isActive() || !BrowserBackend.isPackageName(packageName) || shizukuBinder == null ||
            !granted(shizukuBinder) || BrowserBackend.installed(app).none { it.packageName == packageName }
        ) {
            onResult(false)
            return
        }
        val candidate = Attachment(packageName, shizukuBinder, onResult)
        attachment = candidate
        Shizuku.addBinderDeadListener(candidate.dead)
        main.postDelayed(candidate.timeout, 6000)
        main.postDelayed(candidate.checkState, 1000)
        runCatching { Shizuku.bindUserService(args, candidate) }.onFailure { disable() }
    }

    fun disable() {
        val previous = attachment ?: return
        attachment = null
        previous.cancelled = true
        main.removeCallbacks(previous.timeout)
        main.removeCallbacks(previous.checkState)
        Shizuku.removeBinderDeadListener(previous.dead)
        runCatching { Shizuku.unbindUserService(args, previous, true) }
        runCatching { Shizuku.unbindUserService(args, previous, false) }
        previous.complete(false)
        if (previous.remote != null) onChanged()
    }

    fun execute(
        action: String,
        argument: String,
        text: String? = null,
        admitted: () -> Boolean = { true },
        onResult: (String, JSONObject?) -> Unit,
    ) {
        if (!admitted()) {
            onResult("cancelled", null)
            return
        }
        val packageName = currentBackend()
        if (!isActive() || !BrowserBackend.isPackageName(packageName) ||
            !OwnedCdpUserService.validAction(packageName, action, argument, text)
        ) {
            onResult("unavailable", null)
            return
        }
        val isStatus = action == "cdp_status"
        val mutates = !isStatus && action != "cdp_tabs" && action != "cdp_snapshot"
        enable { connected ->
            if (!admitted() || !isActive() || currentBackend() != packageName) {
                onResult("cancelled", null)
                return@enable
            }
            val session = attachment
            val binder = session?.remote
            if (!connected || session == null || binder == null) {
                if (isStatus) onResult("completed", status(packageName))
                else onResult("unavailable", null)
                return@enable
            }
            worker.execute {
                var dispatched = false
                val permitted = admitted()
                val response = if (permitted) {
                    session.call(binder, action, argument, text, admitted) { dispatched = true }
                } else null
                main.post {
                    val unknown = mutates && dispatched
                    if (attachment !== session || !isUsable(session)) {
                        if (attachment === session) disable()
                        onResult(if (unknown) "unknown" else "cancelled", null)
                    } else if (!permitted || !admitted()) {
                        onResult(if (unknown) "unknown" else "cancelled", null)
                    } else if (response == null) {
                        disable()
                        if (isStatus) onResult("completed", status(packageName))
                        else onResult(if (unknown) "unknown" else "unavailable", null)
                    } else if (isStatus) {
                        onResult("completed", status(packageName, response))
                    } else if (response.optBoolean("unavailable")) {
                        onResult("unavailable", null)
                    } else if (response.optBoolean("unknown")) {
                        onResult("unknown", null)
                    } else {
                        onResult("completed", response.takeIf { it.length() > 0 })
                    }
                }
            }
        }
    }

    private fun status(packageName: String, result: JSONObject = JSONObject()): JSONObject =
        result.put("enabled", attachment?.packageName == packageName)
            .put("ready", readyFor(packageName))
            .put("adapter", "android_installed_browser")
            .put("package_name", packageName)

    private fun isUsable(candidate: Attachment): Boolean = candidate.authorized()

    private fun granted(binder: IBinder): Boolean = runCatching {
        // The Shizuku SDK caches permission, which can be revoked while the same broker stays alive.
        Shizuku.getBinder() === binder && !Shizuku.isPreV11() && Shizuku.getVersion() >= 13 &&
            isCdpBrokerUid(Shizuku.getUid()) && IShizukuService.Stub.asInterface(binder).checkSelfPermission() &&
            Shizuku.getBinder() === binder
    }.getOrDefault(false)

    private inner class Attachment(
        val packageName: String,
        private val shizukuBinder: IBinder,
        onResult: (Boolean) -> Unit,
    ) : ServiceConnection {
        val waiters = mutableListOf(onResult)
        var remote: IBinder? = null
        @Volatile var cancelled = false
        val timeout = Runnable { if (attachment === this) disable() }
        val dead = Shizuku.OnBinderDeadListener { main.post { if (attachment === this) disable() } }
        val checkState = object : Runnable {
            private var checkingEndpoint = false
            private var ticks = 0

            override fun run() {
                if (attachment !== this@Attachment) return
                val binder = remote
                if (!isUsable(this@Attachment) || binder?.pingBinder() == false) {
                    disable()
                    return
                }
                if (binder != null && ++ticks % 3 == 0 && !checkingEndpoint) {
                    checkingEndpoint = true
                    worker.execute {
                        val available = call(binder, "cdp_status", "") != null
                        main.post {
                            checkingEndpoint = false
                            if (attachment === this@Attachment && !available) disable()
                        }
                    }
                }
                main.postDelayed(this, 1000)
            }
        }

        fun authorized(): Boolean = isActive() && cdpBackendAuthorized(packageName, currentBackend(), cancelled) {
            granted(shizukuBinder)
        }

        fun call(
            service: IBinder,
            action: String,
            argument: String,
            text: String? = null,
            admitted: () -> Boolean = { true },
            onDispatch: () -> Unit = {},
        ): JSONObject? =
            if (authorized() && admitted()) runCatching {
                onDispatch()
                OwnedCdpUserService.call(service, OwnedCdpUserService.ACTION, packageName, action, argument, text)
            }.getOrNull() else null

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            main.post {
                if (attachment !== this) return@post
                if (!isUsable(this)) {
                    disable()
                    return@post
                }
                worker.execute {
                    val connected = authorized() && runCatching {
                        OwnedCdpUserService.call(service, OwnedCdpUserService.ATTACH, packageName) != null
                    }.getOrDefault(false)
                    main.post result@{
                        if (attachment !== this) return@result
                        if (!connected || !isUsable(this)) disable()
                        else {
                            remote = service
                            main.removeCallbacks(timeout)
                            complete(true)
                            onChanged()
                        }
                    }
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            main.post { if (attachment === this) disable() }
        }

        override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
        override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)

        fun complete(success: Boolean) {
            val pending = waiters.toList()
            waiters.clear()
            pending.forEach { it(success) }
        }
    }

    private companion object {
        val worker = Executors.newSingleThreadExecutor()
    }
}
