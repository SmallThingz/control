package dev.aicore.app.phone.browser.cdp

import android.content.Context
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.system.Os
import dev.aicore.app.phone.RootShell
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

internal fun isCdpProcessIdentity(uid: Int, gid: Int): Boolean =
    (uid == 0 || uid == OwnedCdpUserService.SHELL_UID) && gid == uid

internal fun directCdpRootAllowed(selected: Boolean, verifiedExecutable: String?): Boolean =
    selected && !verifiedExecutable.isNullOrEmpty()

internal fun installedCdpRootSelected(context: Context): Boolean =
    context.getSharedPreferences("rc.target-selection", Context.MODE_PRIVATE).getBoolean("rc.rootSelected", false)

/** UI-only cached availability. Actual attachment independently revalidates the route and browser peer. */
internal fun installedCdpAccessAvailable(context: Context): Boolean =
    (isCdpProcessIdentity(Process.myUid(), Os.getgid()) &&
        (Process.myUid() != 0 || installedCdpRootSelected(context))) ||
        directCdpRootAllowed(installedCdpRootSelected(context), RootShell.verifiedExecutable()) ||
        InstalledCdpAccessCache.shizukuReady()

internal fun refreshInstalledCdpAccess(context: Context, onChanged: () -> Unit = {}) {
    // Context is not retained. Callers must supply lifecycle-safe callbacks; root proof comes from existing verification.
    InstalledCdpAccessCache.refresh(onChanged)
}

internal fun installedCdpShizukuGranted(binder: IBinder): Boolean = runCatching {
    Shizuku.getBinder() === binder && !Shizuku.isPreV11() && Shizuku.getVersion() >= 13 &&
        isCdpBrokerUid(Shizuku.getUid()) && IShizukuService.Stub.asInterface(binder).checkSelfPermission() &&
        Shizuku.getBinder() === binder
}.getOrDefault(false)

private object InstalledCdpAccessCache {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val generation = AtomicLong()
    @Volatile private var grantedBinder: IBinder? = null

    fun shizukuReady(): Boolean = grantedBinder?.let { it === Shizuku.getBinder() && it.isBinderAlive } == true

    fun refresh(onChanged: () -> Unit) {
        val request = generation.incrementAndGet()
        worker.execute {
            val binder = Shizuku.getBinder()
            val granted = binder?.takeIf(::installedCdpShizukuGranted)
            main.post {
                if (generation.get() == request) grantedBinder = granted
                onChanged()
            }
        }
    }
}
