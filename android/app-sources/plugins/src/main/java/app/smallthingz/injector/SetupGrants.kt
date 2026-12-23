package app.smallthingz.injector

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import androidx.annotation.MainThread
import rikka.shizuku.Shizuku
import java.util.UUID
import java.util.concurrent.Executors

/** One setup batch after accepted privilege consent. The caller persists its once-per-setup flag. */
internal class SetupGrants(context: Context) : AutoCloseable {
    enum class Backend { SHIZUKU, ROOT }

    data class Result(
        val granted: Set<Capability>,
        val remaining: Set<Capability>,
        val message: String?,
        val outcomes: Map<Capability, SetupGrantPlan.Outcome> = emptyMap(),
    )

    private val appContext = context.applicationContext
    private val ownPackage = appContext.packageName
    private val ownUid = appContext.applicationInfo.uid
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var callback: ((Result) -> Unit)? = null
    private var used = false
    private var closed = false
    private var selected = emptySet<SetupGrantPlan.Grant>()
    private var bound = false
    private var dispatched = false
    @Volatile private var stopped = false
    @Volatile private var rootSession: SetupCommandSession? = null
    private var remote: ISetupGrantService? = null
    private val args = Shizuku.UserServiceArgs(ComponentName(appContext, SetupGrantService::class.java))
        .daemon(false)
        .processNameSuffix("setup_grants")
        .tag("injector-setup-${UUID.randomUUID()}")
        .version(1)

    private val timeout = Runnable { finish(unconfirmed("Setup timed out. Recheck permissions.")) }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            main.post {
                if (stopped || dispatched) return@post
                dispatched = true
                val service = ISetupGrantService.Stub.asInterface(binder)
                remote = service
                val grants = selected
                worker.execute {
                    try {
                        if (stopped) return@execute
                        val encoded = service.apply(grants.map { it.name }.toTypedArray())
                        verified(SetupGrantPlan.decode(encoded, grants))
                    } catch (_: Exception) {
                        verified(grants.associateWith { SetupGrantPlan.Outcome.UNKNOWN })
                    }
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            main.post { finish(unconfirmed("Shizuku disconnected. Recheck permissions.")) }
        }

        override fun onNullBinding(name: ComponentName) {
            main.post { finish(unconfirmed("Shizuku setup service is unavailable.")) }
        }
    }

    @MainThread
    fun run(backend: Backend, onComplete: (Result) -> Unit) {
        if (closed || used) {
            onComplete(unconfirmed("This setup batch was already attempted."))
            return
        }
        used = true
        callback = onComplete
        main.postDelayed(timeout, 60_000L)
        worker.execute {
            try {
                require(ownUid == Process.myUid() && appContext.applicationInfo.packageName == ownPackage)
                val current = CapabilityAccess.overview(appContext).associate { it.capability to it.state }
                @Suppress("DEPRECATION")
                val installed = appContext.packageManager.getPackageInfo(ownPackage, PackageManager.GET_PERMISSIONS)
                require(installed.applicationInfo?.uid == ownUid)
                val declared = installed.requestedPermissions.orEmpty().toSet()
                val grants = SetupGrantPlan.plan(Build.VERSION.SDK_INT).filterTo(linkedSetOf()) {
                    it.permission in declared && current[capability(it)] == CapabilityState.NEEDS_CONSENT
                }
                if (grants.isEmpty()) {
                    verified(emptyMap())
                    return@execute
                }
                val authorized = when (backend) {
                    Backend.ROOT -> current[Capability.ROOT] == CapabilityState.GRANTED
                    Backend.SHIZUKU -> Shizuku.pingBinder() && !Shizuku.isPreV11() &&
                        Shizuku.getVersion() >= 13 && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                }
                if (!authorized) {
                    main.post { finish(unconfirmed("Approve ${backend.name.lowercase()} access before setup.")) }
                    return@execute
                }
                main.post {
                    if (stopped) return@post
                    selected = grants
                    when (backend) {
                        Backend.ROOT -> worker.execute { runRoot(grants) }
                        Backend.SHIZUKU -> bindShizuku()
                    }
                }
            } catch (_: Exception) {
                main.post { finish(unconfirmed("Could not check setup access. Recheck permissions.")) }
            }
        }
    }

    private fun bindShizuku() {
        bound = true
        try {
            Shizuku.bindUserService(args, connection)
        } catch (_: Exception) {
            finish(unconfirmed("Could not start the Shizuku setup service."))
        }
    }

    private fun runRoot(grants: Set<SetupGrantPlan.Grant>) {
        val session = SetupCommandSession(root = true)
        rootSession = session
        try {
            if (stopped) return
            val outcomes = if (session.start()) {
                SetupGrantPlan.run(
                    Build.VERSION.SDK_INT, ownPackage, ownUid / 100_000, grants,
                    { stopped || session.isCancelled() }, session::execute,
                )
            } else grants.associateWith { SetupGrantPlan.Outcome.UNAVAILABLE }
            verified(outcomes)
        } catch (_: Exception) {
            verified(grants.associateWith { SetupGrantPlan.Outcome.UNKNOWN })
        } finally {
            session.close()
            rootSession = null
        }
    }

    private fun verified(outcomes: Map<SetupGrantPlan.Grant, SetupGrantPlan.Outcome>) {
        if (stopped) return
        val result = try {
            val overview = CapabilityAccess.overview(appContext)
            val granted = overview.filter { it.capability in TARGETS && it.state == CapabilityState.GRANTED }
                .mapTo(linkedSetOf()) { it.capability }
            val remaining = TARGETS - granted
            Result(
                granted, remaining,
                if (remaining.isEmpty()) "Permissions enabled." else "Some permissions need manual approval.",
                outcomes.mapKeys { capability(it.key) },
            )
        } catch (_: Exception) {
            unconfirmed("Could not verify setup. Recheck permissions.")
        }
        main.post { finish(result) }
    }

    @MainThread
    fun cancel() {
        finish(unconfirmed("Setup cancelled. Recheck permissions."))
    }

    @MainThread
    override fun close() {
        if (closed) return
        closed = true
        callback = null
        stop()
    }

    private fun finish(result: Result) {
        if (stopped || closed) return
        val completed = callback ?: return
        callback = null
        stop()
        completed(result)
    }

    private fun stop() {
        stopped = true
        main.removeCallbacksAndMessages(null)
        rootSession?.close()
        worker.shutdownNow()
        if (bound) {
            bound = false
            val service = remote
            remote = null
            releaseShizuku(service)
        }
    }

    private fun releaseShizuku(service: ISetupGrantService?) {
        // SDK 13.1.5 shares mutable listeners with its main-thread connection callbacks.
        try {
            service?.cancel()
        } catch (_: Exception) {
            // The service may already have exited.
        }
        try {
            Shizuku.unbindUserService(args, connection, true)
        } catch (_: Exception) {
            // The server may have stopped during the batch.
        } finally {
            try {
                // SDK 13.1.5 clears its local connection list only with remove=false.
                Shizuku.unbindUserService(args, connection, false)
            } catch (_: Exception) {
                // The connection holds only this closed instance and application context.
            }
        }
    }

    private fun unconfirmed(message: String) = Result(emptySet(), TARGETS, message)

    private companion object {
        val TARGETS = setOf(
            Capability.POST_NOTIFICATIONS, Capability.WRITE_SETTINGS, Capability.OVERLAY,
            Capability.USAGE_STATS, Capability.BATTERY_OPTIMIZATION,
        )

        fun capability(grant: SetupGrantPlan.Grant): Capability = when (grant) {
            SetupGrantPlan.Grant.NOTIFICATIONS -> Capability.POST_NOTIFICATIONS
            SetupGrantPlan.Grant.WRITE_SETTINGS -> Capability.WRITE_SETTINGS
            SetupGrantPlan.Grant.OVERLAY -> Capability.OVERLAY
            SetupGrantPlan.Grant.USAGE_STATS -> Capability.USAGE_STATS
            SetupGrantPlan.Grant.BATTERY -> Capability.BATTERY_OPTIMIZATION
        }
    }
}
