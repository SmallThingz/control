package dev.aicore.app.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import dev.aicore.app.phone.browser.BrowserBackend
import java.util.concurrent.atomic.AtomicReference

/** One currently paired session owns the advisory settings event. It contains
 * no settings, credentials, route facts or authority. A queued old event
 * cannot wake a replacement owner or clear its registration. */
internal object PhoneCommittedSettingsEvents {
    private class Registration(val changed: (current: () -> Boolean) -> Unit)
    private val current = AtomicReference<Registration?>()

    interface Subscription : AutoCloseable {
        fun isCurrent(): Boolean
    }

    fun observe(changed: (current: () -> Boolean) -> Unit): Subscription {
        val original = Registration(changed)
        current.set(original)
        return object : Subscription {
            override fun isCurrent() = current.get() === original
            override fun close() { current.compareAndSet(original, null) }
        }
    }

    // The registered callback only queues owner work, never reads settings
    // or invokes user/session code under a transaction lock.
    fun changed() {
        val original = current.get() ?: return
        // An advisory queueing failure cannot replace the actual settings
        // transaction result, including a durable commit or rollback error.
        runCatching { original.changed { current.get() === original } }
    }
}

/** The tunnel worker publishes state; the main owner callback rechecks
 * the original registration and static listener identity when it runs. */
internal class PhoneStaticStateEvents<T : Any>(private val admitted: (String) -> Boolean) {
    private class Registration<T>(
        val credential: String,
        val changed: (T, current: () -> Boolean) -> Unit,
    ) {
        // The publisher's existing serial worker owns this field.
        var last: T? = null
    }
    private val current = AtomicReference<Registration<T>?>()

    fun observe(credential: String, changed: (T, current: () -> Boolean) -> Unit): AutoCloseable {
        val original = Registration(credential, changed)
        current.set(original)
        return AutoCloseable { current.compareAndSet(original, null) }
    }

    fun publish(value: T) {
        val original = current.get() ?: return
        fun currentOwner() = current.get() === original && admitted(original.credential)
        if (!currentOwner()) {
            // A static listener loss or intervening Quick owner invalidates
            // the last delivered state. A reappearance with the same state
            // must be observable, even when the queued old callback was lost.
            if (current.get() === original) original.last = null
            return
        }
        if (original.last == value) return
        original.last = value
        runCatching { original.changed(value, ::currentOwner) }
    }
}

/** Active original phone owner only. No polling or new timer. All delivered
 * callbacks run on the main owner queue; close retires queued work immediately.
 * Package IDs are advisory for a scoped resolver on the existing worker. */
internal class PhoneSessionEventSources(
    context: Context,
    private val onSettingsOrCatalog: () -> Unit,
    private val onTunnel: (PhoneTunnel.State) -> Unit,
    private val onAuthorization: () -> Unit,
    private val onPackage: (String) -> Unit,
) : AutoCloseable {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val token = Any()
    private var closed = false
    private var settingsQueued = false
    private var authorizationQueued = false
    private var packageQueued = false
    private val pendingPackages = linkedSetOf<String>()
    private var tunnelRegistration: AutoCloseable? = null
    private var tunnelToken: Any? = null

    private val settings: PhoneCommittedSettingsEvents.Subscription = PhoneCommittedSettingsEvents.observe { current ->
        main.postAtTime({
            if (live() && current()) settingsChanged()
        }, token, android.os.SystemClock.uptimeMillis())
    }

    private fun live(): Boolean = !closed && settings.isCurrent()

    private val packages = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!live() || intent.action !in packageActions || intent.data?.scheme != "package") return
            val name = intent.data?.schemeSpecificPart?.takeIf(BrowserBackend::isPackageName) ?: return
            if (name == app.packageName) return
            pendingPackages.add(name)
            if (packageQueued) return
            packageQueued = true
            main.postAtTime({
                packageQueued = false
                if (live()) {
                    val batch = pendingPackages.toList()
                    pendingPackages.clear()
                    batch.forEach { if (live()) onPackage(it) }
                }
            }, token, android.os.SystemClock.uptimeMillis())
        }
    }

    val packageEventsAvailable: Boolean = runCatching {
        val filter = IntentFilter().apply {
            packageActions.forEach(::addAction)
            addDataScheme("package")
        }
        // Package manager broadcasts originate at system server; do not
        // admit arbitrary external broadcasts as a reason for transport work.
        ContextCompat.registerReceiver(app, packages, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }.isSuccess

    private fun settingsChanged() {
        if (!live() || settingsQueued) return
        settingsQueued = true
        main.postAtTime({
            settingsQueued = false
            if (live()) onSettingsOrCatalog()
        }, token, android.os.SystemClock.uptimeMillis())
    }

    /** InstalledCdpSession already owns attachment generation/readiness.
     * Its actual onChanged callback supplies this advisory, not authority. */
    fun installedCdpChanged() = settingsChanged()

    /** Forward from existing owner system/focus/permission callbacks. No
     * separate screen/user receiver. Unlock can expose a new committed
     * credential-protected browser selection or package catalog. */
    fun systemAuthorizationChanged(unlocked: Boolean = false) {
        if (!live()) return
        if (unlocked) settingsChanged()
        if (authorizationQueued) return
        authorizationQueued = true
        main.postAtTime({
            authorizationQueued = false
            if (live()) onAuthorization()
        }, token, android.os.SystemClock.uptimeMillis())
    }

    /** Only an original paired static listener calls this, passing its
     * existing McpBearer.value. Quick owns its separate ticket/lease callback. */
    fun attachStaticTunnel(credential: String) {
        check(live() && tunnelRegistration == null)
        val original = Any()
        tunnelToken = original
        tunnelRegistration = PhoneTunnel.observeStaticState(credential) { state, current ->
            main.postAtTime({
                if (live() && tunnelToken === original && current()) onTunnel(state)
            }, token, android.os.SystemClock.uptimeMillis())
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        tunnelToken = null
        tunnelRegistration?.close()
        tunnelRegistration = null
        settings.close()
        if (packageEventsAvailable) runCatching { app.unregisterReceiver(packages) }
        main.removeCallbacksAndMessages(token)
        pendingPackages.clear()
    }

    companion object {
        private val packageActions = setOf(Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED,
            Intent.ACTION_PACKAGE_CHANGED, Intent.ACTION_PACKAGE_REMOVED)
    }
}
