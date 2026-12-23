package app.smallthingz.injector

import java.io.File
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

internal typealias WaitForRootExit = (waitFor: (timeoutMillis: Long) -> Boolean) -> Boolean

/** Only consent to check the manager survives process death. Availability is observed again. */
internal class RootAccess(
    private val worker: Executor,
    private val optedIn: () -> Boolean,
    private val remember: () -> Unit,
    private val executable: () -> File?,
    private val identity: (File, WaitForRootExit) -> CapabilityState,
    private val elapsed: () -> Long,
    private val changed: () -> Unit,
) {
    enum class Request { SETTINGS, EXPLICIT, PLUGIN, SETUP }

    private class GuardedRequest(val request: Request, val beforeDispatch: () -> Unit) {
        val result = CompletableFuture<CapabilityState>()
    }

    private class Check {
        val result = CompletableFuture<CapabilityState>()
        val guarded = mutableListOf<GuardedRequest>()
        var started = false
        var hasRequest = false
        var discoveryOnly = false
        var mayRequest = false
        var explicit = false
        var interactive = false
        var timedOut = false
    }
    private var pending: Check? = null
    private var observed = CapabilityState.UNKNOWN
    private var checkedAt = 0L

    @Synchronized fun state(): CapabilityState =
        if (observed == CapabilityState.GRANTED && elapsed() - checkedAt >= 60_000L) CapabilityState.UNKNOWN else observed

    @Synchronized fun pendingResult(): CompletableFuture<CapabilityState>? = pending?.result

    @Synchronized fun refresh(request: Request, beforeDispatch: (() -> Unit)? = null): CompletableFuture<CapabilityState> {
        val interactive = request == Request.EXPLICIT || request == Request.SETUP
        val check = pending?.takeUnless {
            (it.discoveryOnly && request != Request.SETTINGS) || (it.timedOut && interactive)
        } ?: Check()
        val guarded = beforeDispatch?.let { GuardedRequest(request, it) }
        if (guarded == null) contribute(check, request)
        else {
            // Each SDK request has its own result: rejecting it cannot cancel ordinary UI waiters.
            check.result.whenComplete { state, failure ->
                if (failure == null) guarded.result.complete(state)
                else guarded.result.completeExceptionally(failure)
            }
            if (check.started) authorize(check, guarded) else check.guarded += guarded
        }
        if (pending !== check) {
            pending = check
            try { worker.execute { run(check) } }
            catch (failure: RuntimeException) {
                if (pending === check) pending = null
                check.result.completeExceptionally(failure)
                throw failure
            }
        }
        return guarded?.result ?: check.result
    }

    // Called under this monitor, at dispatch or when joining a check already in flight.
    private fun authorize(check: Check, request: GuardedRequest) {
        try {
            request.beforeDispatch()
            contribute(check, request.request)
        } catch (failure: Exception) {
            request.result.completeExceptionally(failure)
        }
    }

    private fun contribute(check: Check, request: Request) {
        check.hasRequest = true
        if (request != Request.SETTINGS) check.mayRequest = true
        if (request == Request.EXPLICIT) check.explicit = true
        if (request == Request.EXPLICIT || request == Request.SETUP) check.interactive = true
    }

    private fun run(check: Check) {
        val result = try {
            val chosen = optedIn()
            val su = executable()
            // A plugin arriving after a passive lookup decides against su gets its own check.
            val discoveryOnly = synchronized(this) {
                // Do not let a queued SDK request contribute consent or prompt eligibility until
                // its original job is checked at the actual worker dispatch boundary.
                check.started = true
                check.guarded.forEach { authorize(check, it) }
                check.guarded.clear()
                if (!chosen && !check.mayRequest) {
                    check.discoveryOnly = true
                }
                check.discoveryOnly
            }
            if (!chosen && synchronized(this) { check.explicit }) remember()
            when {
                !synchronized(this) { check.hasRequest } -> state()
                su == null -> CapabilityState.UNAVAILABLE
                discoveryOnly -> CapabilityState.UNKNOWN
                else -> identity(su) { waitFor -> waitForIdentity(check, waitFor) }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            CapabilityState.UNKNOWN
        } catch (_: IOException) {
            CapabilityState.UNAVAILABLE
        } catch (_: SecurityException) {
            CapabilityState.UNAVAILABLE
        } catch (_: RuntimeException) {
            CapabilityState.UNKNOWN
        }
        val completedAt = elapsed()
        val explicit = synchronized(this) {
            if (pending === check) {
                if (check.hasRequest) {
                    observed = result
                    checkedAt = completedAt
                }
                pending = null
            }
            check.explicit
        }
        try {
            // Includes an explicit choice that joined while the manager was answering. An approved
            // plugin or first-run setup establishes consent only on a successful manager response.
            if (synchronized(this) { check.hasRequest } &&
                (explicit || result == CapabilityState.GRANTED) && !optedIn()) remember()
        } finally {
            check.result.complete(result)
            changed()
        }
    }

    private fun waitForIdentity(check: Check, waitFor: (Long) -> Boolean): Boolean {
        val startedAt = elapsed()
        var waited = 0L
        while (true) {
            val remaining = synchronized(this) {
                val budget = if (check.interactive) 60_000L else 4_000L
                (budget - waited).also { if (it <= 0L) check.timedOut = true }
            }
            if (remaining <= 0L) return false
            if (waitFor(remaining)) return true
            // A timed wait exhausted its slice. Recheck for an interactive join before teardown.
            waited = maxOf(waited + remaining, elapsed() - startedAt)
        }
    }
}
