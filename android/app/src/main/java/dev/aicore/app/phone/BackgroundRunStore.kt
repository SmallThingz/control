package dev.aicore.app.phone

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.annotation.RequiresApi
import java.util.UUID

/** The grant identity survives service detach and can differ from a recovered session's Stop ID. */
internal class QuickBackgroundRun(val id: UUID) {
    @Volatile var rateLimited = false
        private set

    fun revokeForRateLimit(store: BackgroundRunStore): Boolean {
        rateLimited = true
        return store.stopQuick(id)
    }
}

/** A background grant contains only the user's selected scope and recovery provenance. */
internal class BackgroundRunStore(context: Context) {
    private val app = context.applicationContext
    private val storage = ControlStorage(app)
    private val revocation get() = deviceStorage(app).getSharedPreferences("control.background.revocation", Context.MODE_PRIVATE)

    fun newGrant(id: UUID, profile: String, targets: Set<String>, shizukuUid: Int?, appControlAdmitted: Boolean = false,
        appControlRevoked: Boolean = false): BackgroundRunGrant? = CommittedPhoneSettings.access {
        runCatching {
            BackgroundRunGrant(id, UUID.fromString(profile), PhoneTunnel.provider(app), targets.toSet(), shizukuUid,
                Process.myPid(), System.currentTimeMillis(), packageInfo().lastUpdateTime, bootCount(),
                appControlAdmitted, appControlRevoked, quickSelected())
        }.getOrNull()
    }

    private fun quickSelected() = PhoneTunnel.provider(app) == TunnelProvider.CLOUDFLARE &&
        TunnelConfigStore(app).cloudflareMode() == CloudflareConnectionMode.QUICK

    fun quickRunCurrent(id: UUID): Boolean = CommittedPhoneSettings.access {
        synchronized(lock) {
            runCatching { quickSelected() && isUnrevoked(id) && read()?.let { it.quick && it.id == id } == true }.getOrDefault(false)
        }
    }

    // Recovery resolves the committed provider while holding the grant-store monitor.
    // Match settings mutation admission: settings -> background, never the reverse.
    fun recover(origin: BackgroundRecoveryOrigin): BackgroundRunGrant? = CommittedPhoneSettings.access {
        synchronized(lock) {
            runCatching {
                val saved = read() ?: return@runCatching null
                if (!isUnrevoked(saved.id)) return@runCatching null
                val packageInfo = packageInfo()
                val boot = bootCount()
                if (origin == BackgroundRecoveryOrigin.FOREGROUND_VERIFIED_UPDATE &&
                    (boot != saved.boot || packageInfo.lastUpdateTime <= saved.packageUpdatedAt)) return@runCatching null
                val packageFlags = requireNotNull(packageInfo.applicationInfo).flags
                val lastExit = if (Build.VERSION.SDK_INT >= 30) {
                    runCatching { previousExit(saved) }.getOrDefault(BackgroundPreviousExit.UNKNOWN)
                } else BackgroundPreviousExit.UNKNOWN
                val admitted = saved.admitsRecovery(origin, boot, packageInfo.lastUpdateTime,
                    packageFlags and ApplicationInfo.FLAG_STOPPED != 0, lastExit) { revoke(it) }
                if (!admitted || saved.provider != PhoneTunnel.provider(app) || saved.quick != quickSelected()) return@runCatching null
                saved.copy(process = Process.myPid(), recordedAt = System.currentTimeMillis(),
                    packageUpdatedAt = packageInfo.lastUpdateTime, boot = boot)
            }.getOrNull()
        }
    }

    // A process-local Stop cannot authorize a restore if a restart could still recover the grant.
    fun hasUnrevokedGrant(): Boolean = synchronized(lock) {
        runCatching { read()?.let { isPersistentlyUnrevoked(it.id) } ?: false }.getOrDefault(true)
    }

    private fun isUnrevoked(id: UUID) = id != revokedInProcess && id !in failedQuickRevocations && isPersistentlyUnrevoked(id)

    private fun isPersistentlyUnrevoked(id: UUID) =
        backgroundGrantIsUnrevoked(id, revocation.getString(revokedRunKey, null))

    @JvmOverloads
    fun save(grant: BackgroundRunGrant, stagedQuickRun: QuickBackgroundRun? = null, restoring: Boolean = false): Boolean =
        synchronized(lock) {
            runCatching {
                if (grant.quick) {
                    // Check under the same lock as stopQuick: if a write is already in progress,
                    // stopQuick will see it. A queued restore also needs its original record.
                    if (stagedQuickRun?.rateLimited == true) return@runCatching false
                    if (restoring && (!isUnrevoked(grant.id) ||
                            read()?.let { it.quick && it.id == grant.id } != true)) return@runCatching false
                }
                storage.write(recordName, grant.encode())
                true
            }.getOrDefault(false)
        }

    fun contains(expected: UUID): Boolean = synchronized(lock) {
        runCatching { read()?.matchesStop(expected) == true }.getOrDefault(false)
    }

    fun updateAppControl(expected: BackgroundRunGrant, admitted: Boolean): Boolean = synchronized(lock) {
        runCatching {
            val saved = read() ?: return@runCatching false
            if (!isUnrevoked(saved.id)) return@runCatching false
            // The captured grant identity remains stable across App Control-only transitions.
            val snapshot = saved.copy(appControlAdmitted = expected.appControlAdmitted, appControlRevoked = expected.appControlRevoked)
            if (snapshot != expected) return@runCatching false
            val changed = saved.withAppControlAdmission(admitted) ?: return@runCatching false
            storage.write(recordName, changed.encode())
            true
        }.getOrDefault(false)
    }

    fun stop(): Boolean = synchronized(lock) {
        revoke(runCatching { read()?.id }.getOrNull())
    }

    fun stopQuick(expected: UUID): Boolean = synchronized(lock) {
        val persisted = runCatching { read() }.fold(
            onSuccess = { saved ->
                saved == null || !saved.quick || saved.id != expected || revoke(expected, preserveOtherVeto = true)
            },
            onFailure = {
                // The unreadable record may belong to a later Start. Veto only the captured ID.
                runCatching { persistRevocationVeto(expected, preserveOtherVeto = true) }.getOrDefault(false)
            },
        )
        if (!persisted) failedQuickRevocations.add(expected)
        persisted
    }

    private fun revoke(stopped: UUID?, preserveOtherVeto: Boolean = false): Boolean {
        if (!preserveOtherVeto && stopped != null) revokedInProcess = stopped
        return persistBackgroundRevocation(
            { storage.write(recordName, BackgroundRunGrant.stopped()) },
            { storage.remove(recordName) },
        ) {
            stopped != null && persistRevocationVeto(stopped, preserveOtherVeto)
        }
    }

    private fun persistRevocationVeto(id: UUID, preserveOtherVeto: Boolean): Boolean {
        val value = id.toString()
        if (preserveOtherVeto) {
            val existing = revocation.getString(revokedRunKey, null)
            if (existing != null && existing != value) return false
        }
        return revocation.edit().putString(revokedRunKey, value).commit()
    }

    private fun read() = storage.read(recordName, BackgroundRunGrant.maxLength)?.let(BackgroundRunGrant::decode)
    private fun packageInfo(): PackageInfo = app.packageManager.getPackageInfo(app.packageName, 0)
    private fun bootCount() = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)

    @RequiresApi(30)
    private fun previousExit(grant: BackgroundRunGrant): BackgroundPreviousExit {
        val manager = app.getSystemService(ActivityManager::class.java) ?: return BackgroundPreviousExit.UNKNOWN
        val exit = manager.getHistoricalProcessExitReasons(app.packageName, grant.process, 8).firstOrNull {
            it.timestamp >= grant.recordedAt && it.processName == app.applicationInfo.processName && it.packageUid == Process.myUid()
        } ?: return BackgroundPreviousExit.UNKNOWN
        if (Build.VERSION.SDK_INT >= 34 && exit.reason == ApplicationExitInfo.REASON_PACKAGE_UPDATED) {
            return BackgroundPreviousExit.PACKAGE_UPDATED
        }
        return when (exit.reason) {
            ApplicationExitInfo.REASON_USER_REQUESTED ->
                backgroundUserRequestedExit(Build.VERSION.SDK_INT, app.packageName, exit.description)
            ApplicationExitInfo.REASON_USER_STOPPED -> BackgroundPreviousExit.USER_STOP
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> BackgroundPreviousExit.PERMISSION_CHANGE
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_SIGNALED -> BackgroundPreviousExit.SYSTEM_INTERRUPTION
            else -> BackgroundPreviousExit.UNKNOWN
        }
    }

    private companion object {
        val lock = Any()
        const val recordName = "control-background-run"
        const val revokedRunKey = "run"
        var revokedInProcess: UUID? = null
        val failedQuickRevocations = mutableSetOf<UUID>()
    }
}
