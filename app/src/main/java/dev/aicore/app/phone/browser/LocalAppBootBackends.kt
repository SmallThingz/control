package dev.aicore.app.phone.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.aicore.app.phone.LocalApps
import dev.aicore.app.phone.TermuxWorkspace
import dev.aicore.app.phone.newIdleSerialWorker
import java.util.concurrent.Executor

internal fun readApprovedLocalApp(apps: BrowserAppStore, approval: LocalAppBootApproval): BrowserAppSnapshot? =
    runCatching { apps.read(approval.id) }.getOrNull()
        ?.takeIf { LocalAppBootApproval.from(it) == approval }
        ?.let(::BrowserAppSnapshot)

/** Tracks the service's current scan owner separately from delayed reservation cleanup. */
internal class LocalAppBootScan {
    class Owner(val boot: Int, val admitted: () -> Boolean)

    private var owner: Owner? = null
    private var scanned = false

    fun begin(boot: Int, admitted: () -> Boolean): Owner? {
        if (scanned) return null
        val current = owner ?: Owner(boot, admitted).also { owner = it }
        if (current.boot != boot) return null
        scanned = true
        return current
    }

    fun isCurrent(expected: Owner) = owner === expected

    fun reopenAfterRelease(boot: Int): Owner? {
        val current = owner?.takeIf { it.boot == boot } ?: return null
        scanned = false
        return current
    }

    fun stop() {
        owner = null
        scanned = false
    }
}

/** Main-thread owner for boot-started Termux leases. The viewer has its own lease owner. */
internal class LocalAppBootBackends(private val context: Context, private val worker: Executor) {
    private val main = Handler(Looper.getMainLooper())
    private val apps by lazy { BrowserAppStore(context) }
    private val store by lazy { LocalAppBootStore(context) }
    private data class Running(
        val session: LocalBackendSession,
        val observer: BrowserAppFolderObserver,
        val link: LocalAppBootLink,
    )
    private val running = mutableMapOf<String, Running>()
    private val revokedOrigins = mutableSetOf<String>()
    private val scan = LocalAppBootScan()

    fun start(boot: Int, admitted: () -> Boolean) {
        if (boot < 0 || !admitted() || !LocalApps.isEnabled(context)) return
        val owner = scan.begin(boot, admitted) ?: return
        worker.execute {
            val approvals = runCatching { store.approvals() }.getOrDefault(emptyList())
            for (approval in approvals) {
                val snapshot = readApprovedLocalApp(apps, approval) ?: continue
                if (!runCatching { TermuxWorkspace.accessState(context) == "probe_required" }.getOrDefault(false)) break
                val token = runCatching { store.reserve(approval, boot) }.getOrNull() ?: continue
                if (readApprovedLocalApp(apps, approval)?.revision != snapshot.revision ||
                    !runCatching { approval in store.approvals() }.getOrDefault(false)) {
                    runCatching { store.releaseBeforeDispatch(approval.origin, boot, token) }
                    continue
                }
                main.post {
                    if (!scan.isCurrent(owner) || approval.origin in revokedOrigins ||
                        !owner.admitted() || !LocalApps.isEnabled(context)) {
                        maintenance.execute {
                            val released = runCatching {
                                store.releaseBeforeDispatch(approval.origin, boot, token)
                            }.getOrDefault(false)
                            if (released) main.post {
                                if (approval.origin !in revokedOrigins) {
                                    scan.reopenAfterRelease(boot)?.let { current ->
                                        start(current.boot, current.admitted)
                                    }
                                }
                            }
                        }
                    } else if (runCatching { launch(approval, snapshot) }.getOrNull() == false) {
                        maintenance.execute { runCatching { store.releaseBeforeDispatch(approval.origin, boot, token) } }
                    }
                }
            }
        }
    }

    /** False is reserved for failures before calling Termux. */
    private fun launch(approval: LocalAppBootApproval, snapshot: BrowserAppSnapshot): Boolean {
        if (approval.origin in running) return false
        val session = runCatching { LocalBackendSession(snapshot.revision) }.getOrNull() ?: return false
        val link = runCatching { LocalAppBootLink(context, snapshot) }.getOrNull()
        if (link == null) {
            runCatching { session.close() }
            return false
        }
        if (!runCatching { TermuxWorkspace.startBrowserBackend(context, session.command(snapshot.app)) }.getOrDefault(false)) {
            link.close()
            session.close()
            return true
        }
        fun recheck() {
            maintenance.execute {
                val current = readApprovedLocalApp(apps, approval)
                main.post {
                    if (!LocalApps.isEnabled(context) || current?.revision != snapshot.revision) {
                        retire(approval.origin, session)
                    }
                }
            }
        }
        val observer = BrowserAppFolderObserver(context, maintenance, ::recheck)
        running[approval.origin] = Running(session, observer, link)
        try {
            link.observe()
            session.observe(ready = link::markReady, ended = { completed ->
                link.finish(completed)
                main.post { retire(approval.origin, session) }
            })
            observer.show(approval.id)
            recheck()
        } catch (failure: Throwable) {
            retire(approval.origin, session)
            throw failure
        }
        return true
    }

    private fun retire(origin: String, session: LocalBackendSession) {
        val entry = running[origin]?.takeIf { it.session === session } ?: return
        running.remove(origin)
        closeLeases(listOf(entry))
    }

    fun stop() {
        scan.stop()
        val entries = running.values.toList()
        running.clear()
        closeLeases(entries)
    }

    fun revoke(origin: String) {
        revokedOrigins.add(origin)
        running[origin]?.let { retire(origin, it.session) }
    }

    private fun closeLeases(entries: List<Running>) {
        entries.forEach { entry ->
            entry.link.close()
            runCatching { entry.session.close() }
        }
        if (entries.isNotEmpty()) maintenance.execute {
            entries.forEach { runCatching { it.observer.close() } }
        }
    }

    private companion object {
        // A posted cancellation can outlive the service worker. This idle worker never dispatches backends.
        val maintenance = newIdleSerialWorker()
    }
}
