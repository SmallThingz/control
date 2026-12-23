package dev.aicore.app.phone.browser.cdp

import android.content.Context
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.system.Os
import dev.aicore.app.phone.RootShell
import dev.aicore.app.phone.newIdleSerialWorker
import java.util.concurrent.ExecutorService
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

internal fun isCdpProcessIdentity(uid: Int, gid: Int): Boolean =
    (uid == 0 || uid == OwnedCdpUserService.SHELL_UID) && gid == uid

internal fun directCdpRootAllowed(selected: Boolean, verifiedExecutable: String?): Boolean =
    selected && !verifiedExecutable.isNullOrEmpty()

internal fun installedCdpRootSelected(context: Context): Boolean =
    context.getSharedPreferences("rc.target-selection", Context.MODE_PRIVATE).getBoolean("rc.rootSelected", false)

private fun nativeCdpAccess(context: Context): Boolean =
    isCdpProcessIdentity(Process.myUid(), Os.getgid()) &&
        (Process.myUid() != 0 || installedCdpRootSelected(context))

/** UI cache only; saving and actual attachment independently revalidate authority. */
internal fun installedCdpAccessAvailable(context: Context): Boolean =
    nativeCdpAccess(context) || InstalledCdpAccessCache.ready(context)

/** Presentation only: an in-flight probe is not a grant and must never admit an action. */
internal fun installedCdpAccessChecking(): Boolean = InstalledCdpAccessCache.checking()

/** Worker-only. Never asks Shizuku for a grant; root is rechecked only after prior successful opt-in. */
internal fun installedCdpAccessGrantedNow(context: Context): Boolean {
    check(Looper.myLooper() != Looper.getMainLooper()) { "CDP access check requires a worker" }
    return InstalledCdpAccessCache.checkNow(context.applicationContext)
}

internal fun refreshInstalledCdpAccess(context: Context, onChanged: () -> Unit = {}) {
    // Only application Context is retained. Callback must be weak/lifecycle-safe.
    InstalledCdpAccessCache.refresh(context.applicationContext, onChanged)
}

internal fun installedCdpShizukuGranted(binder: IBinder): Boolean = runCatching {
    Shizuku.getBinder() === binder && !Shizuku.isPreV11() && Shizuku.getVersion() >= 13 &&
        isCdpBrokerUid(Shizuku.getUid()) && IShizukuService.Stub.asInterface(binder).checkSelfPermission() &&
        Shizuku.getBinder() === binder
}.getOrDefault(false)

private object InstalledCdpAccessCache {
    private val worker: ExecutorService = newIdleSerialWorker()
    private val main = Handler(Looper.getMainLooper())
    private val state = CdpAccessState<IBinder>()

    fun checking(): Boolean = state.isChecking()

    fun ready(context: Context): Boolean {
        val proof = state.snapshot()
        return (proof.root && directCdpRootAllowed(installedCdpRootSelected(context), RootShell.verifiedExecutable())) ||
            proof.broker?.let { it === Shizuku.getBinder() && it.isBinderAlive } == true
    }

    private fun probe(context: Context, revision: Long): CdpAccessProof<IBinder> {
        val root = if (directCdpRootAllowed(installedCdpRootSelected(context), RootShell.verifiedExecutable())) {
            RootShell.identify(SystemClock.elapsedRealtime() + 8_000L) {
                state.current(revision) && installedCdpRootSelected(context)
            }.identity == RootShell.Identity.VERIFIED
        } else false
        val binder = Shizuku.getBinder()
        val broker = binder?.takeIf(::installedCdpShizukuGranted)
        return CdpAccessProof(broker, root)
    }

    fun checkNow(context: Context): Boolean {
        val observed = state.recheck { probe(context, it) }
        return nativeCdpAccess(context) ||
            (observed.root && directCdpRootAllowed(installedCdpRootSelected(context), RootShell.verifiedExecutable())) ||
            observed.broker?.let { it === Shizuku.getBinder() && it.isBinderAlive } == true
    }

    fun refresh(context: Context, onChanged: () -> Unit) {
        val revision = state.begin()
        worker.execute {
            val observed = runCatching { probe(context, revision) }.getOrDefault(CdpAccessProof())
            main.post {
                if (state.complete(revision, observed)) onChanged()
            }
        }
    }
}
