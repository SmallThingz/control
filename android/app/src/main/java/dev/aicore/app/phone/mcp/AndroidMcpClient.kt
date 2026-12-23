package dev.aicore.app.phone.mcp

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserManager
import dev.aicore.app.BuildConfig
import dev.aicore.app.phone.PhoneIntegrationFileAdmission
import dev.aicore.app.phone.checkPhoneIntegrationFileAccess
import dev.aicore.app.phone.newIdleSerialWorker
import dev.aicore.app.phone.savePhoneIntegrationFile
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.json.JSONObject

internal fun hasDedicatedProviderUid(
    packageName: String,
    declaredSharedUserId: String?,
    packagesForUid: Array<out String>?,
): Boolean = declaredSharedUserId == null && packagesForUid?.singleOrNull() == packageName

internal data class AndroidMcpProvider(
    val id: String,
    val packageName: String,
    val label: String,
    val enabled: Boolean,
    val description: String = "",
    /** Local discovery identity, not an access grant or user-visible provider description. */
    internal val installationIdentity: String? = null,
)

internal data class AndroidMcpIntegration(
    val id: String,
    val label: String,
    internal val identity: String,
    val description: String = "",
)

internal data class AndroidMcpAuthorizedProvider(
    val id: String,
    val label: String,
    val route: AndroidMcpRoute,
    val description: String = "",
) {
    val routeRef: String get() = route.reference
}

/** Inactive discovery returns metadata only, even when an opt-in no longer grants access. */
internal fun inactiveAndroidMcpProviders(
    installed: List<AndroidMcpProvider>,
    authorized: List<AndroidMcpAuthorizedProvider>,
    isCurrent: (AndroidMcpRoute) -> Boolean,
    isAllowed: () -> Boolean,
): List<AndroidMcpProvider> {
    if (!isAllowed()) throw AndroidMcpException("provider_forbidden")
    val activeIds = authorized.filter { isCurrent(it.route) }.mapTo(mutableSetOf()) { it.id }
    val inactive = installed.filter { it.id !in activeIds }
    if (!isAllowed()) throw AndroidMcpException("provider_forbidden")
    return inactive
}

/** Recheck selected routes against one fresh worker-side installation snapshot. */
internal fun currentAndroidMcpAuthorizedProviders(
    authorized: List<AndroidMcpAuthorizedProvider>,
    installedIdentities: Map<String, String>,
    isCurrent: (AndroidMcpRoute) -> Boolean,
    isAllowed: () -> Boolean,
): List<AndroidMcpAuthorizedProvider> {
    if (!isAllowed()) throw AndroidMcpException("provider_forbidden")
    val current = authorized.filter {
        installedIdentities[it.id] == it.route.identity && isCurrent(it.route)
    }
    if (!isAllowed()) throw AndroidMcpException("provider_forbidden")
    return current
}

/** Bound remote results without starting another provider operation after the output limit. */
internal fun <Installed, Result : Any> queryRemoteAndroidMcpProviders(
    installed: Iterable<Installed>,
    isAllowed: () -> Boolean,
    classify: (Installed) -> Result?,
): List<Result> {
    fun requireAllowed() {
        if (!isAllowed()) throw AndroidMcpException("provider_forbidden")
    }
    requireAllowed()
    val results = mutableListOf<Result>()
    for (provider in installed) {
        requireAllowed()
        val result = classify(provider)
        requireAllowed()
        if (result != null) {
            results.add(result)
            if (results.size == 32) break
        }
    }
    requireAllowed()
    return results
}

/** A completed mutating call cannot become a pre-dispatch failure when final admission is lost. */
internal fun <T> completeAndroidMcpRouteOperation(
    unknownOnFinalAdmissionFailure: Boolean,
    operation: () -> T,
    finalAdmission: () -> Unit,
): T {
    // Access, discovery, and RPC failures retain their existing classification.
    val result = operation()
    try {
        finalAdmission()
    } catch (failure: Exception) {
        if (unknownOnFinalAdmissionFailure) throw AndroidMcpException("provider_outcome_unknown")
        throw failure
    }
    return result
}

internal class AndroidMcpEnableRequest internal constructor(
    internal val selection: AndroidMcpSelection,
    val consent: PendingIntent?,
)

internal interface AndroidMcpApprovalClient {
    /** Admission runs synchronously on the calling thread. Completion can run inline or on the revoke worker. */
    fun disableApprovedRoute(providerId: String, identity: String, routeRef: String,
        admitted: () -> Boolean, finished: (Result<Unit>) -> Unit)

    fun isCurrentEnable(request: AndroidMcpEnableRequest): Boolean
    fun verifyExistingEnable(integration: AndroidMcpIntegration, admitted: () -> Boolean): Boolean
    fun prepareEnable(integration: AndroidMcpIntegration, admitted: () -> Boolean): AndroidMcpEnableRequest
    fun commitApprovedEnable(request: AndroidMcpEnableRequest, admitted: () -> Boolean, claimWrite: () -> Boolean)
    fun retireEnable(request: AndroidMcpEnableRequest)
}

internal class AndroidMcpSavedFile(val value: JSONObject, val reportAllowed: () -> Boolean)

internal fun saveAuthorizedAndroidMcpFile(
    state: AndroidMcpState,
    route: AndroidMcpRoute,
    allowed: () -> Boolean,
    readGrant: () -> AndroidMcpGrantVersion,
    checkUri: () -> Unit,
    save: (PhoneIntegrationFileAdmission) -> JSONObject,
): AndroidMcpSavedFile {
    val local = { allowed() && state.isCurrent(route) }
    fun checkGrant(): Unit = state.observeRoute(route) {
        if (!allowed()) throw AndroidMcpException("provider_forbidden")
        val grant = readGrant()
        state.dispatch(route) {
            if (route.providerGrant != grant) throw AndroidMcpException("provider_denied")
        }
    }
    checkGrant()
    // A denied URI or failed copy does not retire the provider's integration grant.
    val value = save(PhoneIntegrationFileAdmission(local, ::checkGrant) { link -> state.dispatch(route, link) })
    return AndroidMcpSavedFile(value) {
        try {
            checkGrant()
            checkUri()
            local()
        } catch (_: Exception) {
            false
        }
    }
}

internal class AndroidMcpClient private constructor(private val context: Context) : AndroidMcpApprovalClient {
    private class InstalledProvider(
        val component: ComponentName,
        val uid: Int,
        val identity: String,
        val label: String,
        val description: String,
    ) {
        val id: String get() = component.flattenToString()
    }

    private val packageManager = context.packageManager
    private val main = Handler(Looper.getMainLooper())
    private val optInObservers = mutableSetOf<() -> Unit>()

    /** The Settings owner subscribes and unsubscribes on the main thread. */
    fun observeOptInChanges(onChanged: () -> Unit): AutoCloseable {
        check(Looper.myLooper() == Looper.getMainLooper())
        optInObservers.add(onChanged)
        return AutoCloseable { optInObservers.remove(onChanged) }
    }

    private fun notifyOptInChanged() {
        main.post { optInObservers.toList().forEach { it() } }
    }
    private val userManager = context.getSystemService(UserManager::class.java)
    private val preferences by lazy { context.getSharedPreferences("android_mcp_integrations", Context.MODE_PRIVATE) }
    // Device-local revocation intent is deliberately separate from exportable opt-in settings.
    private val revocations by lazy { context.getSharedPreferences("android_mcp_revocations", Context.MODE_PRIVATE) }
    private val revocationRecords = AndroidMcpRevocations(
        read = { key -> revocations.getString(key, null) },
        commit = { changes ->
            val edit = revocations.edit()
            changes.forEach { (key, value) ->
                if (value == null) edit.remove(key) else edit.putString(key, value)
            }
            edit.commit()
        },
    )
    private val callerIdentity: String by lazy {
        @Suppress("DEPRECATION")
        val pkg = packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        if (pkg.applicationInfo?.uid != Process.myUid()) changed()
        val signers = pkg.signingInfo?.apkContentsSigners?.takeIf { it.isNotEmpty() } ?: unavailable()
        val sha256 = MessageDigest.getInstance("SHA-256")
        val fingerprints = signers.map { sha256.digest(it.toByteArray()).toHex() }.sorted().joinToString("+")
        "${context.packageName}:${Process.myUid()}:${pkg.firstInstallTime}:$fingerprints"
    }
    private val revocationWorker = newIdleSerialWorker()
    private class ProviderMutation(val lock: ReentrantLock = ReentrantLock(), var users: Int = 0)
    private val mutationLocks = mutableMapOf<String, ProviderMutation>()
    private val random = SecureRandom()
    private val state = AndroidMcpState(
        load = { id -> if (revocationRecords.hasPending(id)) null else preferences.getString(id, null) },
        save = { id, identity -> preferences.edit().putString(id, identity).commit() },
        newReference = { ByteArray(16).also(random::nextBytes).toHex() },
    )

    /** Local Settings discovery. The switch reflects Control's opt-in. */
    fun providers(): List<AndroidMcpProvider> {
        if (!unlocked()) return emptyList()
        return discover().map { provider ->
            AndroidMcpProvider(
                provider.id,
                provider.component.packageName,
                provider.label,
                state.isEnabled(provider.id, provider.identity),
                provider.description,
                installationIdentity = provider.identity,
            )
        }
    }

    fun integrationForApproval(id: String): AndroidMcpIntegration? {
        requireUnlocked()
        return resolve(component(id))?.let { AndroidMcpIntegration(it.id, it.label, it.identity, it.description) }
    }

    override fun prepareEnable(integration: AndroidMcpIntegration, admitted: () -> Boolean): AndroidMcpEnableRequest =
        prepareEnable(integration.id, integration.identity, admitted)

    /** Cheap publication/launch guard: no provider IPC, package lookup, or storage operation. */
    override fun isCurrentEnable(request: AndroidMcpEnableRequest): Boolean = state.isCurrent(request.selection)

    /** Call from a worker following a local user action, then launch consent from the foreground Activity. */
    fun prepareEnable(providerId: String, expectedIdentity: String? = null,
        admitted: () -> Boolean = { true }): AndroidMcpEnableRequest = withProviderMutation(providerId) {
        requireUnlocked()
        val provider = resolve(component(providerId)) ?: unavailable()
        if (expectedIdentity != null && expectedIdentity != provider.identity) changed()
        requireAllowed(admitted)
        settlePendingRevocation(provider, admitted)
        val selection = state.beginEnable(provider.id, provider.identity)
        try {
            withProvider(provider) { binding ->
                val admit = forSelection(provider, selection, admitted)
                val consent = if (binding.access(admit)) {
                    null
                } else {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                        throw AndroidMcpException("provider_consent_in_app")
                    }
                    binding.consent(admit).also { verifyConsent(provider, it) }
                }
                checkSelection(provider, selection)
                requireEnableAdmission(selection, admitted)
                AndroidMcpEnableRequest(selection, consent)
            }
        } catch (failure: Exception) {
            state.cancelEnable(selection)
            throw failure
        }
    }

    /** OFF retires routes and durably records intent before returning; only provider IPC is queued. */
    fun disableProvider(providerId: String, expectedIdentity: String, finished: (Result<Unit>) -> Unit) {
        val id = component(providerId).flattenToString()
        require(expectedIdentity.isNotBlank())
        disableSelection(state.beginDisable(id, expectedIdentity), finished)
    }

    override fun disableApprovedRoute(providerId: String, identity: String, routeRef: String,
        admitted: () -> Boolean, finished: (Result<Unit>) -> Unit) {
        val selection = try {
            requireUnlocked()
            val component = component(providerId)
            if (!routeReference.matches(routeRef)) throw AndroidMcpException("invalid_request")
            val provider = resolve(component) ?: unavailable()
            if (provider.identity != identity) changed()
            state.beginApprovedDisable(provider.id, identity, routeRef, admitted)
        } catch (failure: Exception) {
            finished(Result.failure(failure))
            return
        }
        disableSelection(selection, finished, notifySettings = true)
    }

    private fun disableSelection(selection: AndroidMcpSelection, finished: (Result<Unit>) -> Unit,
        notifySettings: Boolean = false) {
        val id = selection.providerId
        val expectedIdentity = selection.identity
        try {
            if (notifySettings) notifyOptInChanged()
            var originalAttempt: AndroidMcpRevocationAttempt? = null
            // Do not wait for the provider mutation worker to make OFF durable. An in-flight
            // enable is already fenced by beginDisable. Cached granted revisions are not cutoffs.
            requireUnlocked()
            state.dispatchDisable(selection) {
                val previous = revocationRecords.pending(id)
                if (previous != null && !previous.matchesInstallation(callerIdentity, expectedIdentity)) {
                    // Only this fresh explicit OFF may supersede a different installation.
                    // A stale Settings row must not displace the newer installation's record.
                    val current = resolve(component(id)) ?: unavailable()
                    if (current.identity != expectedIdentity) changed()
                }
                originalAttempt = revocationRecords.begin(id, callerIdentity, expectedIdentity, supersedeInstallation = true)
                if (!state.persistDisable(selection)) unavailable()
            }
            revocationWorker.execute {
                val result = runCatching {
                    withProviderMutation(id) {
                        try {
                            completeDisable(selection, requireNotNull(originalAttempt))
                        } finally {
                            state.finishDisable(selection)
                        }
                    }
                }
                // A retired Activity callback cannot replay an already completed revocation.
                runCatching { finished(result) }
            }
        } catch (failure: Exception) {
            state.finishDisable(selection)
            finished(Result.failure(failure))
        }
    }

    private fun completeDisable(selection: AndroidMcpSelection, originalAttempt: AndroidMcpRevocationAttempt? = null) {
        requireUnlocked()
        var pending: AndroidMcpPendingRevocation? = null
        state.dispatchDisable(selection) {
            pending = revocationRecords.pending(selection.providerId) ?: throw AndroidMcpException("provider_disabled")
            requireNotNull(pending).requireInstallation(callerIdentity, selection.identity)
            revocationRecords.confirm(selection.providerId, requireNotNull(pending))
            if (!state.persistDisable(selection)) unavailable()
        }
        var record = requireNotNull(pending)
        val provider = resolve(component(selection.providerId)) ?: unavailable()
        if (provider.identity != selection.identity) changed()
        withProvider(provider) { binding ->
            val admit: (() -> Unit) -> Unit = { send ->
                verify(provider)
                state.dispatchDisable(selection, send)
            }
            if (record.throughRevision == null && originalAttempt != null && originalAttempt.pending == record &&
                originalAttempt.claimInitialCapture()) {
                // Consume the live ticket before IPC. An error or process death leaves unknown
                // intent behind; neither recovery nor a repeated OFF can acquire another ticket.
                val access = binding.accessState(admit)
                admit { record = revocationRecords.capture(selection.providerId, record, access.revision) }
            }
            record.complete(callerIdentity, provider.identity,
                access = { binding.accessAfterRevoke(admit) },
                revoke = { binding.revokeAccess(it, admit) },
                accessState = { binding.accessState(admit) })
            admit {}
        }
        state.dispatchDisable(selection) {
            revocationRecords.finish(selection.providerId, record)
        }
    }

    /** A fresh explicit ON first finishes a previous OFF; an old callback never targets a new selection. */
    private fun settlePendingRevocation(provider: InstalledProvider, admitted: () -> Boolean) {
        val pending = revocationRecords.pending(provider.id) ?: return
        requireAllowed(admitted)
        val selection = state.beginDisableRecovery(provider.id, provider.identity)
        try {
            if (pending.matchesInstallation(callerIdentity, provider.identity)) {
                completeDisable(selection)
            } else {
                // Explicit ON may recover from replacement only after the current installation
                // independently denies access. Never issue the old revoke against that installation.
                state.dispatchDisable(selection) {
                    if (!state.persistDisable(selection)) unavailable()
                }
                withProvider(provider) { binding ->
                    val admit: (() -> Unit) -> Unit = { send ->
                        requireAllowed(admitted)
                        verify(provider)
                        state.dispatchDisable(selection, send)
                    }
                    pending.confirmReplacementDenied(callerIdentity, provider.identity,
                        accessState = { binding.accessState(admit) },
                        access = { binding.accessAfterRevoke(admit) })
                    admit {}
                }
                state.dispatchDisable(selection) {
                    requireAllowed(admitted)
                    revocationRecords.finish(provider.id, pending)
                }
            }
        } finally {
            state.finishDisable(selection)
        }
        requireAllowed(admitted)
    }

    private fun <T> withProviderMutation(id: String, action: () -> T): T {
        val mutation = synchronized(mutationLocks) {
            mutationLocks.getOrPut(id) { ProviderMutation() }.also { it.users++ }
        }
        try {
            return mutation.lock.withLock(action)
        } finally {
            synchronized(mutationLocks) {
                if (--mutation.users == 0) mutationLocks.remove(id)
            }
        }
    }

    /** Call on a worker with a fast, thread-safe check that the Settings owner is still active. */
    fun verifyEnable(request: AndroidMcpEnableRequest, admitted: () -> Boolean): String {
        requireUnlocked()
        val selection = request.selection
        requireEnableAdmission(selection, admitted)
        val provider = resolve(component(selection.providerId)) ?: unavailable()
        if (provider.identity != selection.identity) changed()
        checkSelection(provider, selection)
        requireEnableAdmission(selection, admitted)
        withProvider(provider) { binding ->
            if (!binding.access(forSelection(provider, selection, admitted))) denied()
        }
        checkSelection(provider, selection)
        requireEnableAdmission(selection, admitted)
        return selection.identity
    }

    /** Reuse an existing authorized opt-in without advancing its route generation. */
    override fun verifyExistingEnable(integration: AndroidMcpIntegration, admitted: () -> Boolean): Boolean {
        requireUnlocked()
        requireAllowed(admitted)
        val provider = resolve(component(integration.id)) ?: unavailable()
        if (provider.identity != integration.identity) changed()
        if (!state.isEnabled(provider.id, provider.identity)) return false
        val route = state.capture(provider.id) ?: return false
        if (route.identity != integration.identity) changed()
        return state.observeAccess(route) {
            withRoute(route, admitted) { binding, admit -> binding.access(admit) }
        }
    }

    /** Verify provider permission and persist the same installation and selection. */
    override fun commitApprovedEnable(request: AndroidMcpEnableRequest, admitted: () -> Boolean,
        claimWrite: () -> Boolean) {
        verifyEnable(request, admitted)
        val selection = request.selection
        val provider = resolve(component(selection.providerId)) ?: unavailable()
        checkSelection(provider, selection)
        if (provider.identity != selection.identity) changed()
        // The selection lock protects the final admission and write as one operation.
        if (!state.completeEnable(selection) { admitted() && claimWrite() }) unavailable()
        notifyOptInChanged()
    }

    /** Cancels only this pending enable request, including when its Settings owner closes. */
    fun cancelEnable(request: AndroidMcpEnableRequest) {
        state.cancelEnable(request.selection)
    }

    override fun retireEnable(request: AndroidMcpEnableRequest) {
        state.retireEnable(request.selection)
    }

    fun <T> withSettingsOptInTransaction(action: () -> T): T = state.withSettingsOptInTransaction(action)

    fun currentOptIns(ids: Set<String>): Map<String, String?> =
        ids.associateWith { preferences.getString(it, null) }

    fun verifySettingsOptIns(changes: Map<String, String?>) {
        requireUnlocked()
        for ((id, identity) in changes) {
            if (identity == null) continue
            val provider = resolve(component(id)) ?: unavailable()
            if (provider.identity != identity) changed()
            withProvider(provider) { binding ->
                if (!binding.access { send -> verify(provider); send() }) denied()
            }
            verify(provider)
        }
    }

    fun writeSettingsOptIns(changes: Map<String, String?>, restoring: Boolean = false) {
        requireUnlocked()
        if (!restoring) {
            for ((id, identity) in changes) {
                if (identity == null) continue
                val provider = resolve(component(id)) ?: unavailable()
                if (provider.identity != identity) changed()
            }
        }
        val edit = preferences.edit()
        changes.forEach { (id, identity) -> edit.putString(id, identity) }
        if (!edit.commit()) unavailable()
        state.settingsOptInsChanged(changes.keys)
        if (changes.isNotEmpty()) notifyOptInChanged()
    }

    /** Remote discovery discloses only integrations that currently grant access. Runs on a worker. */
    fun authorizedProviders(isAllowed: () -> Boolean): List<AndroidMcpAuthorizedProvider> {
        requireAllowed(isAllowed)
        if (!unlocked()) {
            requireAllowed(isAllowed)
            return emptyList()
        }
        val authorized = queryRemoteAndroidMcpProviders(discover(), isAllowed) {
            authorizedProvider(it, isAllowed)
        }
        requireAllowed(isAllowed)
        // A provider checked early may disappear or be replaced while a later provider responds.
        // Keep this package scan on the worker; final reportAllowed checks remain local and cheap.
        val identities = discover().associate { it.id to it.identity }
        return currentAndroidMcpAuthorizedProviders(authorized, identities, ::isCurrent, isAllowed)
    }

    /** Installed metadata excluding current access grants; never requests consent or enables an integration. */
    fun inactiveProviders(isAllowed: () -> Boolean): List<AndroidMcpProvider> {
        requireAllowed(isAllowed)
        if (!unlocked()) {
            requireAllowed(isAllowed)
            return emptyList()
        }
        val checked = queryRemoteAndroidMcpProviders(discover(), isAllowed) { provider ->
            val authorized = authorizedProvider(provider, isAllowed)
            val inactive = inactiveAndroidMcpProviders(
                installed = listOf(AndroidMcpProvider(provider.id, provider.component.packageName,
                    provider.label, state.isEnabled(provider.id, provider.identity), provider.description)),
                authorized = listOfNotNull(authorized),
                isCurrent = { route -> route.identity == provider.identity && isCurrent(route) },
                isAllowed = isAllowed,
            )
            if (inactive.isEmpty()) null else provider to authorized
        }
        requireAllowed(isAllowed)
        // Do not publish an uninstalled/replaced service or introduce an installation we did not check.
        // A later installation change can remove a selected row; do not probe beyond the output budget to refill it.
        val identities = checked.associate { it.first.id to it.first.identity }
        val current = discover().filter { identities[it.id] == it.identity }
        val currentIdentities = current.associate { it.id to it.identity }
        val inactive = inactiveAndroidMcpProviders(
            installed = current.map { provider ->
                AndroidMcpProvider(provider.id, provider.component.packageName, provider.label,
                    state.isEnabled(provider.id, provider.identity), provider.description)
            },
            authorized = checked.mapNotNull { it.second },
            isCurrent = { route -> currentIdentities[route.providerId] == route.identity && isCurrent(route) },
            isAllowed = isAllowed,
        )
        val result = if (unlocked()) inactive else emptyList()
        requireAllowed(isAllowed)
        return result
    }

    private fun authorizedProvider(
        provider: InstalledProvider,
        isAllowed: () -> Boolean,
    ): AndroidMcpAuthorizedProvider? {
        requireAllowed(isAllowed)
        if (!state.isEnabled(provider.id, provider.identity)) return null
        val route = state.capture(provider.id) ?: return null
        if (route.identity != provider.identity) return null
        val authorized = try {
            val grant = verifiedProviderGrant(route, isAllowed)
            state.authorizedRoute(route, grant)
        } catch (failure: AndroidMcpException) {
            if (failure.code == "provider_forbidden") throw failure
            null
        }
        requireAllowed(isAllowed)
        return if (authorized != null && isCurrent(authorized)) {
            AndroidMcpAuthorizedProvider(provider.id, provider.label, authorized, provider.description)
        } else null
    }

    fun route(providerId: String, routeRef: String): AndroidMcpRoute {
        requireUnlocked()
        val id = component(providerId).flattenToString()
        if (!routeReference.matches(routeRef)) throw AndroidMcpException("invalid_request")
        return state.lookup(id, routeRef) ?: throw AndroidMcpException("provider_disabled")
    }

    fun isCurrent(route: AndroidMcpRoute): Boolean = unlocked() && state.isCurrent(route)

    /** Runs on the provider worker; the UI publication guard performs only local route checks. */
    fun <T> withFinalInstallationCheck(
        routes: List<AndroidMcpRoute>,
        isAllowed: () -> Boolean,
        collect: () -> T,
    ): T = completeAndroidMcpDiscovery(
        routes,
        isAllowed,
        installedIdentities = {
            requireUnlocked()
            discover().associate { it.id to it.identity }
        },
        isCurrent = ::isCurrent,
        collect = collect,
    )

    fun tools(route: AndroidMcpRoute, cursor: String? = null, isAllowed: () -> Boolean): JSONObject {
        val params = AndroidMcpProtocol.toolsParams(cursor)
        return AndroidMcpProtocol.toolsResult(toolRequest(route, isAllowed, "tools/list", params))
    }

    fun call(route: AndroidMcpRoute, tool: String, arguments: JSONObject, isAllowed: () -> Boolean): JSONObject {
        val params = AndroidMcpProtocol.callParams(tool, arguments)
        return AndroidMcpProtocol.callResult(toolRequest(route, isAllowed, "tools/call", params))
    }

    private fun verifiedProviderGrant(route: AndroidMcpRoute, isAllowed: () -> Boolean): AndroidMcpGrantVersion =
        withRoute(route, isAllowed) { binding, admit ->
            val access = binding.checkedAccessState(admit)
            if (!access.granted) denied()
            AndroidMcpGrantVersion(access.revision, access.revokedThrough)
        }

    fun saveFile(route: AndroidMcpRoute, uri: String, name: String, isAllowed: () -> Boolean): AndroidMcpSavedFile {
        val owner = component(route.providerId).packageName
        return saveAuthorizedAndroidMcpFile(state, route, { unlocked() && isAllowed() },
            readGrant = { verifiedProviderGrant(route, isAllowed) },
            checkUri = { checkPhoneIntegrationFileAccess(context, owner, uri) },
            save = { admission -> savePhoneIntegrationFile(context, owner, uri, name, admission) })
    }

    private fun toolRequest(
        route: AndroidMcpRoute,
        isAllowed: () -> Boolean,
        method: String,
        params: JSONObject,
    ): JSONObject {
        val id = UUID.randomUUID().toString()
        val message = AndroidMcpProtocol.request(method, id, BuildConfig.VERSION_NAME, params)
        return withRoute(route, isAllowed, unknownOnFinalAdmissionFailure = method == "tools/call") { binding, admit ->
            if (!state.observeAccess(route) { binding.access(admit) }) denied()
            val discoverId = UUID.randomUUID().toString()
            val discovery = AndroidMcpProtocol.request("server/discover", discoverId, BuildConfig.VERSION_NAME, JSONObject())
            val capabilities = AndroidMcpProtocol.response(binding.rpc(discovery, admit), discoverId)
            AndroidMcpProtocol.requireToolsCapability(capabilities)
            AndroidMcpProtocol.response(binding.rpc(message, admit, unknownAfterDispatch = method == "tools/call"), id)
        }
    }

    private fun <T> withRoute(
        route: AndroidMcpRoute,
        isAllowed: () -> Boolean,
        unknownOnFinalAdmissionFailure: Boolean = false,
        operation: (AndroidMcpBinder, (() -> Unit) -> Unit) -> T,
    ): T = state.observeRoute(route) {
        requireUnlocked()
        requireAllowed(isAllowed)
        state.dispatch(route) {}
        val provider = resolve(component(route.providerId)) ?: unavailable()
        if (provider.identity != route.identity) changed()
        withProvider(provider) { binding ->
            val admit: (() -> Unit) -> Unit = { send ->
                verify(provider)
                state.dispatch(route) {
                    requireAllowed(isAllowed)
                    send()
                }
            }
            completeAndroidMcpRouteOperation(
                unknownOnFinalAdmissionFailure,
                operation = { operation(binding, admit) },
                finalAdmission = { admit {} },
            )
        }
    }

    private fun forSelection(
        provider: InstalledProvider,
        selection: AndroidMcpSelection,
        admitted: () -> Boolean = { true },
    ): (() -> Unit) -> Unit = { send ->
        verify(provider)
        state.dispatch(selection) {
            requireEnableAdmission(selection, admitted)
            send()
        }
    }

    private fun requireEnableAdmission(selection: AndroidMcpSelection, admitted: () -> Boolean) {
        if (!admitted()) {
            state.cancelEnable(selection)
            throw AndroidMcpException("provider_disabled")
        }
    }

    private fun checkSelection(provider: InstalledProvider, selection: AndroidMcpSelection) {
        requireUnlocked()
        verify(provider)
        if (!state.isCurrent(selection)) throw AndroidMcpException("provider_disabled")
    }

    private fun <T> withProvider(provider: InstalledProvider, operation: (AndroidMcpBinder) -> T): T =
        AndroidMcpBinder.withProvider(context, provider.component, provider.uid, operation)

    private fun verify(provider: InstalledProvider) {
        val current = resolve(provider.component) ?: unavailable()
        if (current.identity != provider.identity) changed()
    }

    @Suppress("DEPRECATION")
    private fun discover(packageName: String? = null): List<InstalledProvider> =
        packageManager.queryIntentServices(Intent(AndroidMcpProtocol.DISCOVERY_ACTION).setPackage(packageName), PackageManager.GET_META_DATA)
            .mapNotNull { it.serviceInfo?.let(::installed) }
            .distinctBy { it.id }
            .sortedBy { it.id }

    private fun resolve(component: ComponentName): InstalledProvider? =
        discover(component.packageName).firstOrNull { it.component == component }

    @Suppress("DEPRECATION")
    private fun installed(service: ServiceInfo): InstalledProvider? {
        if (!service.exported || !service.enabled || !service.applicationInfo.enabled ||
            service.applicationInfo.uid == Process.myUid() ||
            !AndroidMcpProtocol.supportsAccessControl(service.metaData?.get(AndroidMcpProtocol.ACCESS_CONTROL_METADATA))
        ) {
            return null
        }
        val application = service.applicationInfo
        val pkg = try {
            packageManager.getPackageInfo(service.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        if (pkg.applicationInfo?.uid != application.uid ||
            !hasDedicatedProviderUid(
                service.packageName,
                pkg.sharedUserId,
                packageManager.getPackagesForUid(application.uid),
            )
        ) {
            return null
        }
        val signers = pkg.signingInfo?.apkContentsSigners?.takeIf { it.isNotEmpty() } ?: return null
        val sha256 = MessageDigest.getInstance("SHA-256")
        val fingerprints = signers.map { sha256.digest(it.toByteArray()).toHex() }.sorted().joinToString("+")
        // ServiceInfo exposes the service's descriptionRes but has no SDK loadDescription method.
        val description = if (service.descriptionRes == 0) null else
            packageManager.getText(service.packageName, service.descriptionRes, application)
        return InstalledProvider(
            ComponentName(service.packageName, service.name),
            application.uid,
            "${application.uid}:${pkg.firstInstallTime}:$fingerprints",
            packageManager.getApplicationLabel(application).toString(),
            normalizeAndroidMcpDescription(description ?: ""),
        )
    }

    private fun verifyConsent(provider: InstalledProvider, intent: PendingIntent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            intent.creatorPackage != provider.component.packageName || intent.creatorUid != provider.uid ||
            !intent.isActivity || !intent.isImmutable
        ) {
            throw AndroidMcpException("provider_protocol_error")
        }
    }

    private fun component(id: String): ComponentName {
        val parsed = ComponentName.unflattenFromString(id)
        if (id.length > 512 || parsed == null || parsed.flattenToString() != id) {
            throw AndroidMcpException("invalid_request")
        }
        return parsed
    }

    private fun unlocked(): Boolean = !context.isDeviceProtectedStorage && userManager?.isUserUnlocked == true

    private fun requireUnlocked() {
        if (!unlocked()) unavailable()
    }

    private fun requireAllowed(isAllowed: () -> Boolean) {
        if (!isAllowed()) throw AndroidMcpException("provider_forbidden")
    }

    private fun unavailable(): Nothing = throw AndroidMcpException("provider_unavailable")
    private fun denied(): Nothing = throw AndroidMcpException("provider_denied")
    private fun changed(): Nothing = throw AndroidMcpException("provider_changed")

    companion object {
        private val routeReference = Regex("[a-f0-9]{32}")

        @Volatile private var instance: AndroidMcpClient? = null

        fun get(context: Context): AndroidMcpClient = instance ?: synchronized(this) {
            instance ?: AndroidMcpClient(context.applicationContext)
                .also { instance = it }
        }

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
