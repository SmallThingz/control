package app.smallthingz.injector

import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import app.smallthingz.mcp.provider.McpCall
import app.smallthingz.mcp.provider.McpProviderService
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Identity/presentation compatibility only. The SDK is the sole grant ledger. */
internal object ControlAccess {
    private val clientChanges = MutableStateFlow(0L)
    val clientChangesRevision = clientChanges.asStateFlow()
    private val clientsWorker = idleUiExecutor { task -> Thread(task, "injector-clients") }
    @Volatile private var clients: List<Client> = emptyList()

    enum class Scope(val label: String) {
        MANAGE("Manage plugins, catalogs, permissions, incidents, and integrations")
    }

    data class Caller(val uid: Int, val packageName: String, val signer: String,
        val firstInstallTime: Long = 0,
        val authorization: ControlAuthorization? = null,
        // Only the exact opaque SDK row key may revoke an installation. Never derive it.
        val approvalKey: String? = null,
    ) {
        // Historical receipt namespace. Deliberately not the SDK installation key.
        val key get() = "$uid:$packageName:$signer"
        val installationKey get() = "v2:$firstInstallTime:$key"
    }

    data class Client(val caller: Caller, val label: String, val scope: Scope,
        val scopeNames: List<String> = emptyList()) {
        // Prefer the exact public row handle. Bound unusually long handles to the unchanged
        // client_id schema; lookup still passes the original opaque key back to the SDK.
        val clientId: String get() = requireNotNull(caller.approvalKey).let { key ->
            if (key.length <= 512) key else "sdk:" + MessageDigest.getInstance("SHA-256")
                .digest(key.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
    }

    fun admitted(call: McpCall): Caller = call.caller.let {
        Caller(it.uid, it.packageName, it.signerSha256.sorted().joinToString(":"),
            it.firstInstallTime, ControlAuthorization { call.requireAccess() })
    }

    @Suppress("DEPRECATION")
    fun caller(context: Context, uid: Int): Caller? {
        val packages = context.packageManager
        val packageName = packages.getPackagesForUid(uid)?.singleOrNull() ?: return null
        val info = try {
            packages.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        // Package visibility can hide other members of a shared UID.
        if (info.applicationInfo?.uid != uid || info.sharedUserId != null ||
            info.applicationInfo?.enabled != true || info.firstInstallTime <= 0) return null
        val signers = info.signingInfo?.apkContentsSigners ?: return null
        if (signers.isEmpty()) return null
        val digest = MessageDigest.getInstance("SHA-256")
        val fingerprint = signers.map { signer ->
            digest.digest(signer.toByteArray()).joinToString("") { "%02x".format(it) }
        }.sorted().joinToString(":")
        return Caller(uid, packageName, fingerprint, info.firstInstallTime)
    }

    fun appLabel(context: Context, caller: Caller): String {
        val packages = context.packageManager
        return try {
            packages.getApplicationLabel(packages.getApplicationInfo(caller.packageName, 0))
                .toString().lineSequence().firstOrNull().orEmpty().filterNot {
                    it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()
                }.trim().take(100).ifBlank { caller.packageName }
        } catch (_: PackageManager.NameNotFoundException) {
            caller.packageName
        }
    }


    fun scope(context: Context, caller: Caller): Scope? = try { checkedScope(context, caller) }
        catch (_: RuntimeException) { null }

    fun checkedScope(context: Context, caller: Caller): Scope? {
        val authorization = caller.authorization ?: return null
        authorization.requireAccess()
        return Scope.MANAGE
    }

    fun hasGrant(context: Context, caller: Caller): Boolean = scope(context, caller) != null

    fun deliverIfGranted(context: Context, caller: Caller, deliver: () -> Unit): Boolean =
        dispatchManagement(context, caller) { deliver(); true } == true

    fun <T> dispatchManagement(context: Context, caller: Caller, dispatch: () -> T): T? {
        val authorization = caller.authorization ?: return null
        try { authorization.requireAccess() } catch (_: SecurityException) { return null }
        return dispatch()
    }

    // Existing pure domain tests supply this gate; production always uses an explicit SDK token.
    @Synchronized
    internal fun <T> dispatchManagement(resolveScope: () -> Scope?, dispatch: () -> T): T? =
        if (resolveScope() == Scope.MANAGE) dispatch() else null

    // Compatibility for the retired private Activity. Old PendingIntents can issue no authority.
    fun consent(context: Context, caller: Caller): PendingIntent? = null
    fun pendingCaller(context: Context, token: String?): Caller? = null
    fun finish(context: Context, token: String?, scope: Scope?): Boolean = false
    fun accessState(context: Context, caller: Caller): String =
        throw UnsupportedOperationException("Use the SDK Binder access state")
    fun revokeAccess(context: Context, caller: Caller, throughRevision: String): String =
        throw UnsupportedOperationException("Use the SDK Binder revocation")

    /** Call off main; a failed inventory read is never presented as an empty approval list. */
    fun approvedClients(context: Context): List<Client> = loadClients(context.applicationContext)

    private fun loadClients(context: Context): List<Client> {
        val loaded = McpProviderService.approvedClients(context, ControlProvider::class.java).map { approval ->
            val caller = Caller(approval.uid, approval.packageName,
                approval.signerSha256.sorted().joinToString(":"), approval.firstInstallTime,
                approvalKey = approval.installationKey)
            Client(caller, appLabel(context, caller), Scope.MANAGE, approval.scopeNames.toList())
        }.sortedBy { it.label.lowercase() }
        synchronized(this) {
            if (loaded != clients) {
                clients = loaded
                clientChanges.value += 1
            }
        }
        return loaded
    }

    fun refreshClients(context: Context) {
        val app = context.applicationContext
        clientsWorker.execute {
            try { loadClients(app) }
            catch (error: RuntimeException) {
                android.util.Log.w("InjectorControl", "Approved clients could not be refreshed", error)
            }
        }
    }

    fun revoke(context: Context, caller: Caller): Boolean {
        val key = caller.approvalKey ?: return false
        val app = context.applicationContext
        return try {
            McpProviderService.revokeClient(app, ControlProvider::class.java, key)
            // Revocation has committed. Publish even if a subsequent inventory read fails.
            synchronized(this) { clientChanges.value += 1 }
            true
        } catch (_: RuntimeException) { false }
    }

    internal fun activeClients(clients: List<Client>, resolveCaller: (Int) -> Caller?,
        resolveLabel: (Caller) -> String): List<Client> = clients
        .filter { resolveCaller(it.caller.uid) == it.caller }
        .map { it.copy(label = resolveLabel(it.caller)) }
        .sortedBy { it.label.lowercase() }
}
