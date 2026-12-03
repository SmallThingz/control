package app.smallthingz.injector

import android.content.Context
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Build
import androidx.annotation.Keep
import java.util.concurrent.atomic.AtomicBoolean

/** Loaded by Shizuku v13+ using its documented package-context constructor. */
@Keep
class SetupGrantService @Keep constructor(context: Context) : ISetupGrantService.Stub() {
    private val ownerPackage = context.packageName
    private val ownerUid = context.applicationInfo.uid
    private val used = AtomicBoolean()
    private val cancelled = AtomicBoolean()
    @Volatile private var session: SetupCommandSession? = null

    @Suppress("DEPRECATION")
    private val installed = context.packageManager.getPackageInfo(ownerPackage, PackageManager.GET_PERMISSIONS)
    private val declared = installed.requestedPermissions.orEmpty().toSet()

    init {
        require(context.applicationInfo.packageName == ownerPackage && installed.applicationInfo?.uid == ownerUid)
    }

    override fun apply(grants: Array<String>): Array<String> {
        checkCaller()
        check(used.compareAndSet(false, true)) { "Setup already attempted" }
        val selected = grants.map(SetupGrantPlan.Grant::valueOf).toSet()
        require(selected.size == grants.size && selected.all { it in SetupGrantPlan.plan(Build.VERSION.SDK_INT) })
        require(selected.all { it.permission in declared })
        val shell = SetupCommandSession(root = false)
        session = shell
        val result = try {
            if (cancelled.get() || !shell.start()) {
                selected.associateWith { SetupGrantPlan.Outcome.UNAVAILABLE }
            } else {
                SetupGrantPlan.run(
                    Build.VERSION.SDK_INT, ownerPackage, ownerUid / 100_000, selected,
                    { cancelled.get() || shell.isCancelled() }, shell::execute,
                )
            }
        } catch (_: Exception) {
            selected.associateWith { SetupGrantPlan.Outcome.UNKNOWN }
        } finally {
            shell.close()
            session = null
        }
        return SetupGrantPlan.encode(result)
    }

    override fun cancel() {
        checkCaller()
        cancelled.set(true)
        session?.close()
    }

    override fun destroy() {
        cancelled.set(true)
        session?.close()
        System.exit(0)
    }

    private fun checkCaller() {
        check(Binder.getCallingUid() == ownerUid) { "Caller is not this app installation" }
    }
}
