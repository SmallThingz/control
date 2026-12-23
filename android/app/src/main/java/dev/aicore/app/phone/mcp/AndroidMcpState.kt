package dev.aicore.app.phone.mcp

import dev.aicore.app.phone.newIdleSerialWorker
import java.util.concurrent.Future

internal data class AndroidMcpGrantVersion(val revision: Long, val revokedThrough: Long)

internal data class AndroidMcpRoute internal constructor(
    internal val providerId: String,
    internal val identity: String,
    internal val revision: Long,
    internal val reference: String,
    internal val providerGrant: AndroidMcpGrantVersion? = null,
)

internal data class AndroidMcpSelection(
    val providerId: String,
    val identity: String,
    val revision: Long,
)

/** The registry keeps local opt-in and the lifetime of work admitted under each opt-in. */
internal class AndroidMcpState(
    private val load: (String) -> String?,
    private val save: (String, String?) -> Boolean,
    private val newReference: () -> String,
) {
    private val revisions = mutableMapOf<String, Long>()
    private val forcedOff = mutableSetOf<String>()
    private val routes = mutableMapOf<String, AndroidMcpRoute>()
    private val revocations = mutableMapOf<String, AndroidMcpSelection>()

    @Synchronized
    fun isEnabled(providerId: String, identity: String): Boolean = enabledIdentity(providerId) == identity

    @Synchronized
    fun capture(providerId: String): AndroidMcpRoute? {
        val identity = enabledIdentity(providerId) ?: return null
        val current = routes[providerId]
        if (current?.identity == identity) return current
        return AndroidMcpRoute(providerId, identity, revision(providerId), newReference()).also {
            routes[providerId] = it
        }
    }

    @Synchronized
    fun lookup(providerId: String, reference: String): AndroidMcpRoute? {
        val route = routes[providerId] ?: return null
        return route.takeIf { it.reference == reference && isCurrent(it) }
    }

    /** Only a live provider listing can issue a reference for a newly observed grant. */
    @Synchronized
    fun authorizedRoute(route: AndroidMcpRoute, grant: AndroidMcpGrantVersion): AndroidMcpRoute? {
        val current = lookup(route.providerId, route.reference) ?: return null
        if (current.providerGrant == grant) return current
        if (current != route) return null
        val reference = if (route.providerGrant == null) route.reference else newReference()
        return route.copy(reference = reference, providerGrant = grant).also { routes[route.providerId] = it }
    }

    @Synchronized
    fun isCurrent(route: AndroidMcpRoute): Boolean =
        revision(route.providerId) == route.revision &&
            routes[route.providerId] == route &&
            isEnabled(route.providerId, route.identity)

    /** Retire only the observed route, leaving local opt-in and newer enable requests intact. */
    @Synchronized
    private fun invalidate(route: AndroidMcpRoute) {
        if (routes[route.providerId] == route) routes.remove(route.providerId)
    }

    /** Provider work must run outside the registry lock; only retirement is synchronized. */
    fun <T> observeRoute(route: AndroidMcpRoute, operation: () -> T): T = try {
        operation()
    } catch (failure: AndroidMcpException) {
        when (failure.code) {
            "provider_denied", "provider_unavailable", "provider_changed", "provider_outcome_unknown" -> invalidate(route)
        }
        throw failure
    }

    fun observeAccess(route: AndroidMcpRoute, access: () -> Boolean): Boolean = observeRoute(route) {
        access().also { granted -> if (!granted) invalidate(route) }
    }

    @Synchronized
    fun <T> dispatch(route: AndroidMcpRoute, action: () -> T): T {
        if (!isCurrent(route)) {
            throw AndroidMcpException("provider_disabled")
        }
        return action()
    }

    @Synchronized
    fun beginEnable(providerId: String, identity: String): AndroidMcpSelection {
        if (providerId in revocations) throw AndroidMcpException("provider_revoking")
        return AndroidMcpSelection(providerId, identity, advance(providerId))
    }

    /** Retire routes before a worker performs storage or provider IPC. */
    @Synchronized
    fun beginDisable(providerId: String, identity: String): AndroidMcpSelection =
        AndroidMcpSelection(providerId, identity, advance(providerId)).also {
            forcedOff.add(providerId)
            revocations[providerId] = it
        }

    /** Claim an existing route and retire it in the same transaction as final admission. */
    @Synchronized
    fun beginApprovedDisable(providerId: String, identity: String, routeRef: String,
        admitted: () -> Boolean): AndroidMcpSelection {
        val route = lookup(providerId, routeRef) ?: throw AndroidMcpException("provider_disabled")
        if (route.identity != identity) throw AndroidMcpException("provider_changed")
        if (!admitted()) throw AndroidMcpException("provider_forbidden")
        return beginDisable(providerId, identity)
    }

    /** Recovery must not replace a live OFF and discard its one-shot revision capture. */
    @Synchronized
    fun beginDisableRecovery(providerId: String, identity: String): AndroidMcpSelection {
        if (providerId in revocations) throw AndroidMcpException("provider_revoking")
        return beginDisable(providerId, identity)
    }

    @Synchronized
    fun isCurrentDisable(selection: AndroidMcpSelection): Boolean =
        revocations[selection.providerId] == selection

    @Synchronized
    fun dispatchDisable(selection: AndroidMcpSelection, action: () -> Unit) {
        if (!isCurrentDisable(selection)) throw AndroidMcpException("provider_disabled")
        action()
    }

    @Synchronized
    fun persistDisable(selection: AndroidMcpSelection): Boolean {
        if (!isCurrentDisable(selection)) throw AndroidMcpException("provider_disabled")
        return persist(selection.providerId, null)
    }

    @Synchronized
    fun finishDisable(selection: AndroidMcpSelection) {
        if (revocations[selection.providerId] == selection) revocations.remove(selection.providerId)
    }

    @Synchronized
    fun isCurrent(selection: AndroidMcpSelection): Boolean =
        revision(selection.providerId) == selection.revision

    @Synchronized
    fun dispatch(selection: AndroidMcpSelection, action: () -> Unit) {
        if (!isCurrent(selection)) throw AndroidMcpException("provider_disabled")
        action()
    }

    @Synchronized
    fun completeEnable(selection: AndroidMcpSelection, admitted: () -> Boolean = { true }): Boolean {
        if (!isCurrent(selection)) throw AndroidMcpException("provider_disabled")
        advance(selection.providerId)
        if (!admitted()) throw AndroidMcpException("provider_disabled")
        return persist(selection.providerId, selection.identity)
    }

    @Synchronized
    fun cancelEnable(selection: AndroidMcpSelection) {
        if (isCurrent(selection)) advance(selection.providerId)
    }

    /** An approval owner has withdrawn admission. Retire the selection even if that owner closes. */
    fun retireEnable(selection: AndroidMcpSelection): Future<*> =
        enableRetirements.submit { cancelEnable(selection) }

    @Synchronized
    fun disable(providerId: String): Boolean {
        advance(providerId)
        return persist(providerId, null)
    }

    @Synchronized
    fun <T> withSettingsOptInTransaction(action: () -> T): T = action()

    @Synchronized
    fun settingsOptInsChanged(ids: Set<String>) {
        ids.forEach { id ->
            advance(id)
            forcedOff.remove(id)
        }
    }

    private fun enabledIdentity(providerId: String): String? =
        if (providerId in forcedOff || providerId in revocations) null else load(providerId)

    private fun revision(providerId: String): Long = revisions[providerId] ?: 0L

    private fun advance(providerId: String): Long {
        routes.remove(providerId)
        return (revision(providerId) + 1).also { revisions[providerId] = it }
    }

    private fun persist(providerId: String, identity: String?): Boolean {
        if (!save(providerId, identity)) {
            forcedOff.add(providerId)
            return false
        }
        forcedOff.remove(providerId)
        return true
    }

    private companion object {
        val enableRetirements = newIdleSerialWorker()
    }
}
