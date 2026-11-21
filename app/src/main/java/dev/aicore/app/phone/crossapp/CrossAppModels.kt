package dev.aicore.app.phone.crossapp

import java.util.Locale
import java.util.UUID

/** Explicit Activity Start consent for the focused app until Stop or session loss. */
internal enum class CrossAppConsent { SESSION }

internal enum class CrossAppOperation(val wire: String, val label: String) {
    SNAPSHOT("snapshot", "Share controls"),
    CLICK("click", "Click"),
    SET_TEXT("set_text", "Replace text"),
    PRESS_ENTER("press_enter", "Enter"),
    BACK("back", "Back"),
    HOME("home", "Home"),
    RECENTS("recents", "Recents"),
    SCROLL_FORWARD("scroll_forward", "Scroll forward"),
    SCROLL_BACKWARD("scroll_backward", "Scroll backward"),
}

internal data class CrossAppRequest(val id: String, val operation: CrossAppOperation, val ref: String? = null, val text: String? = null) {
    init {
        require((ref == null) == (operation == CrossAppOperation.SNAPSHOT))
        require((text != null) == (operation == CrossAppOperation.SET_TEXT))
        require(text == null || ordinaryUiText(text))
    }
}

internal data class CrossAppItem(val ref: String, val label: String, val actions: Set<CrossAppOperation>)
internal data class CrossAppSnapshot(val items: List<CrossAppItem>)

internal enum class CrossAppOutcome(val wire: String) {
    COMPLETED("completed"), DENIED("denied"), CANCELLED("cancelled"),
    UNAVAILABLE("unavailable"), FAILED("failed"), UNKNOWN("unknown"),
}

internal data class CrossAppReceipt(val outcome: CrossAppOutcome, val snapshot: CrossAppSnapshot? = null)

internal sealed interface CrossAppClaim {
    data class Granted(val deadlineElapsedRealtime: Long) : CrossAppClaim
    data object Withdrawn : CrossAppClaim
}

internal sealed interface CrossAppTransportEvent {
    data object Connected : CrossAppTransportEvent
    data class Requested(val request: CrossAppRequest) : CrossAppTransportEvent
    data class Withdrawn(val id: String) : CrossAppTransportEvent
    data object Disconnected : CrossAppTransportEvent
}

internal enum class CrossAppClose { END_SESSION, SCREEN_OFF, BINDING_LOST, SERVICE_LOST }

/** The transport and its callbacks are entered on the main thread. Network work belongs to the adapter. */
internal interface CrossAppTransport {
    fun start(onEvent: (CrossAppTransportEvent) -> Unit)
    fun claim(id: String, complete: (CrossAppClaim) -> Unit)
    fun finish(id: String, receipt: CrossAppReceipt)
    fun close(reason: CrossAppClose = CrossAppClose.END_SESSION)
}

internal enum class CrossAppStatus {
    INACTIVE, STARTING, STOPPING, WAITING_FOR_APP, ACTIVE, ACCESSIBILITY_REQUIRED, NOTIFICATIONS_REQUIRED, START_FAILED, DISCONNECTED,
}

internal data class CrossAppBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)
internal data class CrossAppWindow(val packageName: String, val id: Int, val bounds: CrossAppBounds)
internal data class CrossAppWindowObservation(
    val window: CrossAppWindow,
    val focusedWindowId: Int,
    val observedAtUptime: Long,
) {
    val inputFocused: Boolean get() = window.id == focusedWindowId
}
internal interface CrossAppNodeIdentity

internal data class CrossAppNode(
    val path: List<Int>,
    val uniqueId: String?,
    val viewId: String?,
    val className: String,
    val bounds: CrossAppBounds,
    val label: String,
    val actions: Set<CrossAppOperation>,
    val identity: CrossAppNodeIdentity,
    val inputFingerprint: String? = null,
    val navigation: Boolean = false,
)
internal data class CrossAppInspection(val window: CrossAppWindow, val nodes: List<CrossAppNode>)

internal fun List<CrossAppNode>.unambiguous(limit: Int): List<CrossAppNode> {
    fun labelKey(node: CrossAppNode) = node.navigation to node.label.trim().replace(whitespace, " ").lowercase(Locale.ROOT)
    val labels = groupingBy(::labelKey).eachCount()
    val identities = groupingBy { it.identity }.eachCount()
    return filter { labels[labelKey(it)] == 1 && identities[it.identity] == 1 }.take(limit)
}

private val whitespace = Regex("\\s+")

internal data class CrossAppReference(
    val window: CrossAppWindow,
    val node: CrossAppNode,
    val generation: Long,
    val expiresAt: Long,
)

/** References have one owner and refer only to the latest inspection within the visible app-control session. */
internal class CrossAppReferences {
    private var references = emptyMap<String, CrossAppReference>()
    private var generation = 0L
    private var expiresAt = 0L

    fun share(inspection: CrossAppInspection, now: Long): CrossAppSnapshot {
        clear()
        expiresAt = now + lifetimeMillis
        val items = inspection.nodes.map { node -> CrossAppItem(UUID.randomUUID().toString(), node.label, node.actions) }
        references = items.zip(inspection.nodes).associate { (item, node) ->
            item.ref to CrossAppReference(inspection.window, node, generation, expiresAt)
        }
        return CrossAppSnapshot(items)
    }

    fun find(request: CrossAppRequest, now: Long): CrossAppReference? {
        val ref = request.ref ?: return null
        expire(now)
        return references[ref]?.takeIf { request.operation in it.node.actions }
    }

    fun retains(reference: CrossAppReference, now: Long): Boolean = reference.generation == generation &&
        now < reference.expiresAt && references.values.any { it === reference }

    fun expire(now: Long) { if (expiresAt != 0L && now >= expiresAt) clear() }

    fun clear() {
        generation++
        references = emptyMap()
        expiresAt = 0L
    }

    companion object { const val lifetimeMillis = 120_000L }
}

/** Never infer permission to edit a password or accessibility-sensitive control. */
internal fun ordinaryEditable(editable: Boolean, password: Boolean, sensitive: Boolean, inputType: Int): Boolean =
    editable && !password && !sensitive && (inputType and 0xfff) !in setOf(0x81, 0x91, 0xe1, 0x12)

internal fun ordinaryUiText(text: String): Boolean = text.codePointCount(0, text.length) <= 4096 &&
    text.none { it.isISOControl() && it != '\n' && it != '\t' }

internal fun textReplacementOutcome(requested: String, readText: () -> String?): CrossAppOutcome =
    if (runCatching(readText).getOrNull() == requested) CrossAppOutcome.COMPLETED else CrossAppOutcome.UNKNOWN
