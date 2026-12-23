package dev.aicore.app.phone.crossapp

import org.json.JSONArray
import org.json.JSONObject

/** App control shares the ordinary pairing; the service still owns its visible Stop and node leases. */
internal class SessionCrossAppTransport(
    private val claimRequest: (String, (CrossAppClaim) -> Unit) -> Unit,
    private val finishRequest: (String, CrossAppReceipt) -> Unit,
    private val onClaimWithdrawn: () -> Unit,
    private val onClosed: (reason: CrossAppClose, heldPoll: Boolean) -> Unit,
    private val onReady: () -> Unit = {},
) : CrossAppTransport {
    private var events: ((CrossAppTransportEvent) -> Unit)? = null
    private var pending: String? = null
    private var queued: CrossAppRequest? = null
    private var closed = false

    override fun start(onEvent: (CrossAppTransportEvent) -> Unit) {
        check(!closed && events == null)
        events = onEvent
        onEvent(CrossAppTransportEvent.Connected)
        onReady()
        queued?.let { request ->
            queued = null
            if (!closed) events?.invoke(CrossAppTransportEvent.Requested(request))
        }
    }

    fun offer(raw: JSONObject, pollGeneration: Long, currentGeneration: Long): Boolean {
        // A poll started before suspension cannot inspect through the replacement transport.
        if (pollGeneration != currentGeneration) return false
        val request = runCatching { parseCrossAppRequest(raw) }.getOrNull() ?: return false
        return offer(request)
    }

    internal fun offer(request: CrossAppRequest): Boolean {
        if (closed || pending != null) return false
        pending = request.id
        if (events == null) queued = request else events?.invoke(CrossAppTransportEvent.Requested(request))
        return true
    }

    fun withdraw(id: String) {
        if (pending != id) return
        pending = null
        queued = null
        events?.invoke(CrossAppTransportEvent.Withdrawn(id))
    }

    override fun claim(id: String, complete: (CrossAppClaim) -> Unit) {
        if (closed || pending != id) { complete(CrossAppClaim.Withdrawn); return }
        claimRequest(id) { claim ->
            // If finish already took this request, its result owns the next poll.
            if (!closed && pending == id) {
                if (claim == CrossAppClaim.Withdrawn) pending = null
                complete(claim)
                if (claim == CrossAppClaim.Withdrawn) onClaimWithdrawn()
            }
        }
    }

    override fun finish(id: String, receipt: CrossAppReceipt) {
        if (closed || pending != id) return
        pending = null
        finishRequest(id, receipt)
    }

    override fun close(reason: CrossAppClose) {
        if (closed) return
        closed = true
        val heldPoll = pending != null
        pending = null
        queued = null
        events = null
        onClosed(reason, heldPoll)
    }
}

internal fun parseCrossAppRequest(raw: JSONObject): CrossAppRequest {
    val id = raw.getString("id")
    require(Regex("[0-9a-f]{32}").matches(id) && raw.getString("target") == "android")
    val operation = CrossAppOperation.entries.first { it.wire == raw.getString("action") }
    val inspection = operation == CrossAppOperation.SNAPSHOT || operation == CrossAppOperation.WINDOWS
    val fields = setOf("id", "target", "action") +
        (if (inspection) emptySet() else setOf("ref")) +
        (if (operation == CrossAppOperation.SET_TEXT) setOf("text") else emptySet()) +
        (if (operation == CrossAppOperation.SNAPSHOT && raw.has("window_ref")) setOf("window_ref") else emptySet())
    require(raw.keys().asSequence().toSet() == fields && fields.all { raw.opt(it) is String })
    val reference = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    val ref = if (inspection) null else raw.getString("ref").also { require(reference.matches(it)) }
    val windowRef = if ("window_ref" in fields) raw.getString("window_ref").also { require(reference.matches(it)) } else null
    return CrossAppRequest(id, operation, ref, if (operation == CrossAppOperation.SET_TEXT) raw.getString("text") else null,
        windowRef = windowRef)
}

internal fun CrossAppSnapshot.toJson() = JSONObject().put("items", JSONArray(items.map { item ->
    JSONObject().put("ref", item.ref).put("label", item.label).put("actions", JSONArray(item.actions.map { it.wire }))
}))

internal fun List<CrossAppWindowItem>.toWindowInventoryJson() =
    JSONObject().put("windows", JSONArray(map { window ->
        JSONObject().put("window_ref", window.ref).put("package_name", window.packageName)
            .put("display_id", window.displayId).put("focused", window.focused)
    }))
