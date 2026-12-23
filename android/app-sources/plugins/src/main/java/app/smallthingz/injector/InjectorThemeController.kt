package app.smallthingz.injector

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import smallthingz.ui.components.NativeThemeMode

internal sealed interface InjectorThemeWriteResult {
    data object Saved : InjectorThemeWriteResult
    data class Failed(
        val cause: RuntimeException?,
        val rollbackConfirmed: Boolean,
        val rollbackCause: RuntimeException? = null,
    ) : InjectorThemeWriteResult
}

/** Last accepted mode and whether its persistence is confirmed, published as one value. */
internal data class InjectorThemePersistenceSnapshot(
    val mode: NativeThemeMode,
    val confirmed: Boolean,
)

/** Process-owned feedback survives the Settings Activity that submitted the request. */
internal data class InjectorThemeSaveFailure(
    val request: Long,
    val requested: NativeThemeMode,
    val result: InjectorThemeWriteResult.Failed,
)

internal fun injectorThemeSaveError(failure: InjectorThemeSaveFailure, requestedLabel: String): String {
    val parts = mutableListOf("Could not save $requestedLabel theme.")
    failure.result.cause?.let { uiFailureReason(it, "") }?.takeIf { it.isNotBlank() }?.let(parts::add)
    if (!failure.result.rollbackConfirmed) {
        parts += "Saved theme is uncertain."
        failure.result.rollbackCause?.let { uiFailureReason(it, "") }
            ?.takeIf { it.isNotBlank() && it !in parts }?.let(parts::add)
    }
    return parts.joinToString("\n")
}

/**
 * Process-owned immediate theme selection. [select] and [dispatch] run on main; [execute] must
 * enqueue on one serial worker shared by saves and startup reconciliation. No disk or platform
 * mirror work runs in the selector callback. Accepted work outlives the originating Activity.
 */
internal class InjectorThemeController(
    initialMode: NativeThemeMode,
    private val persist: (previous: NativeThemeMode, selected: NativeThemeMode) -> InjectorThemeWriteResult,
    private val mirror: (NativeThemeMode) -> Unit,
    private val execute: (() -> Unit) -> Unit,
    private val dispatch: (() -> Unit) -> Unit,
    private val onMirrorFailure: (RuntimeException) -> Unit = {},
) {
    private val presented = MutableStateFlow(initialMode)
    private val committed = MutableStateFlow(initialMode)
    private val persistence = MutableStateFlow(InjectorThemePersistenceSnapshot(initialMode, true))
    private val failed = MutableStateFlow<InjectorThemeSaveFailure?>(null)
    val failure: StateFlow<InjectorThemeSaveFailure?> = failed.asStateFlow()
    val state: StateFlow<NativeThemeMode> = presented.asStateFlow()
    val committedState: StateFlow<NativeThemeMode> = committed.asStateFlow()
    /** Read once to avoid pairing a mode with confirmation from a different completed write. */
    val persistenceState: StateFlow<InjectorThemePersistenceSnapshot> = persistence.asStateFlow()
    val mode: NativeThemeMode get() = state.value
    private var latestRequest = 0L

    /** Completion runs on main after persistence and publication, even for superseded requests. */
    fun select(selected: NativeThemeMode, beforePersist: (() -> Unit)? = null,
        complete: ((InjectorThemeWriteResult) -> Unit)? = null) {
        val request = ++latestRequest
        failed.value = null
        presented.value = selected
        execute {
            // MCP alone supplies this original-job check. Ordinary UI selections have no gate.
            // Check on the persistence worker, not just when the main-thread draft was selected.
            try { beforePersist?.invoke() } catch (denied: RuntimeException) {
                val unchangedConfirmed = persistence.value.confirmed
                dispatch {
                    if (request == latestRequest) presented.value = committed.value
                    // No write ran; do not expose a UI Retry that could bypass the failed grant.
                    complete?.invoke(InjectorThemeWriteResult.Failed(denied, rollbackConfirmed = unchangedConfirmed))
                }
                return@execute
            }
            // Only this serial worker changes committed state. SharedPreferences memory may
            // change even on commit(false), so it is never reread as durable state.
            val result = persist(committed.value, selected)
            persistence.value = when (result) {
                InjectorThemeWriteResult.Saved -> InjectorThemePersistenceSnapshot(selected, true)
                is InjectorThemeWriteResult.Failed ->
                    InjectorThemePersistenceSnapshot(committed.value, result.rollbackConfirmed)
            }
            if (result == InjectorThemeWriteResult.Saved) {
                committed.value = selected
                applyMirror(selected)
            }
            dispatch {
                // A queued completion cannot replace a more recent immediate selection.
                if (request == latestRequest) {
                    presented.value = committed.value
                    if (request == latestRequest && result is InjectorThemeWriteResult.Failed) {
                        failed.value = InjectorThemeSaveFailure(request, selected, result)
                    }
                }
                complete?.invoke(result)
            }
        }
    }

    /** A retained or departing Settings row cannot retry a superseded failure. */
    fun retry(failure: InjectorThemeSaveFailure): Boolean {
        if (failed.value !== failure) return false
        select(failure.requested)
        return true
    }

    fun reconcileLaunch() {
        // Read on the same worker as saves, never capture a startup value before enqueueing.
        execute { applyMirror(committed.value) }
    }

    private fun applyMirror(mode: NativeThemeMode) {
        try {
            mirror(mode)
        } catch (error: RuntimeException) {
            // A platform refusal cannot undo the accepted preference or block later selections.
            onMirrorFailure(error)
        }
    }
}
