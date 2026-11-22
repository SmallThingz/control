package dev.aicore.app.phone

import java.security.MessageDigest

internal data class AgentRequestSpec(
    val title: String,
    val message: String,
    val kind: String,
    val delivery: String,
    val timeoutSeconds: Int,
) {
    init {
        require(title.isNotBlank() && title.codePointCount(0, title.length) <= 120 && safe(title, false))
        require(message.isNotBlank() && message.codePointCount(0, message.length) <= 4000 && safe(message, true))
        require(kind in setOf("message", "approval"))
        require(delivery in setOf("notification", "overlay"))
        require(timeoutSeconds in 30..3600)
    }

    companion object {
        private fun safe(value: String, multiline: Boolean) = value.none {
            (it.isISOControl() && !(multiline && it in "\n\t")) ||
                it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069'
        }
    }
}

internal data class AgentRequestSnapshot(
    val id: String,
    val owner: String,
    val spec: AgentRequestSpec,
    val delivery: String,
    val expiresAt: Long,
    val state: String,
)

internal class AgentRequestFailure(val code: String) : IllegalStateException(code)

/** Main-thread owned. No response capability is returned to the remote caller. */
internal class AgentRequestStore(
    private val now: () -> Long,
    private val newId: () -> String,
    private val onExpired: (String) -> Unit = {},
) {
    private data class Entry(
        val id: String,
        val owner: String,
        val sourceId: String,
        val responseToken: String,
        val spec: AgentRequestSpec,
        var delivery: String,
        val expiresAt: Long,
        var state: String = "pending",
        var creationReceipt: String? = null,
    ) {
        fun snapshot() = AgentRequestSnapshot(id, owner, spec, delivery, expiresAt, state)
    }

    private val entries = linkedMapOf<String, Entry>()
    private val lastShown = mutableMapOf<String, Long>()

    fun show(owner: String, sourceId: String, spec: AgentRequestSpec, delivery: String): AgentRequestSnapshot {
        expire()
        entries.values.firstOrNull { it.owner == owner && it.sourceId == sourceId }?.let {
            require(it.spec == spec) { "Request replay changed content" }
            return it.snapshot()
        }
        val time = now()
        if (entries.values.count { it.state == "pending" } >= MAX_PENDING ||
            lastShown[owner]?.let { time - it < MIN_INTERVAL_MS } == true) throw AgentRequestFailure("busy")
        while (entries.size >= MAX_HISTORY) {
            val removable = entries.values.firstOrNull { it.state != "pending" } ?: throw AgentRequestFailure("busy")
            entries.remove(removable.id)
        }
        var id = newId()
        while (entries.containsKey(id)) id = newId()
        require(ID.matches(id))
        val token = newId()
        require(ID.matches(token))
        val entry = Entry(id, owner, sourceId, token, spec, delivery, time + spec.timeoutSeconds * 1000L)
        entries[id] = entry
        lastShown[owner] = time
        return entry.snapshot()
    }

    fun creationReceipt(owner: String, sourceId: String, spec: AgentRequestSpec): String? {
        expire()
        val entry = entries.values.firstOrNull { it.owner == owner && it.sourceId == sourceId } ?: return null
        require(entry.spec == spec) { "Request replay changed content" }
        return entry.creationReceipt
    }

    fun rememberCreationReceipt(owner: String, sourceId: String, value: String): Boolean {
        val entry = entries.values.firstOrNull { it.owner == owner && it.sourceId == sourceId } ?: return false
        require(entry.creationReceipt == null || entry.creationReceipt == value) { "Creation receipt changed" }
        entry.creationReceipt = value
        return true
    }

    fun get(owner: String, id: String): AgentRequestSnapshot {
        expire()
        return entries[id]?.takeIf { it.owner == owner }?.snapshot() ?: throw AgentRequestFailure("not_found")
    }

    fun pending(id: String): AgentRequestSnapshot? {
        expire()
        return entries[id]?.takeIf { it.state == "pending" }?.snapshot()
    }

    fun responseToken(id: String): String? = entries[id]?.takeIf { it.state == "pending" }?.responseToken

    fun respond(owner: String, id: String, token: String, response: String): Boolean {
        expire()
        val entry = entries[id] ?: return false
        if (entry.owner != owner || entry.state != "pending" ||
            !MessageDigest.isEqual(entry.responseToken.toByteArray(), token.toByteArray())) return false
        val allowed = if (entry.spec.kind == "approval") setOf("accepted", "rejected", "dismissed")
            else setOf("acknowledged", "dismissed")
        if (response !in allowed) return false
        entry.state = response
        return true
    }

    fun delivery(owner: String, id: String, value: String): AgentRequestSnapshot {
        require(value in setOf("notification", "overlay"))
        val item = get(owner, id)
        if (item.state == "pending") entries.getValue(id).delivery = value
        return entries.getValue(id).snapshot()
    }

    fun cancel(owner: String, id: String): AgentRequestSnapshot {
        val prior = get(owner, id)
        if (prior.state == "pending") entries.getValue(id).state = "cancelled"
        return entries.getValue(id).snapshot()
    }

    fun cancelOwner(owner: String): List<String> {
        val changed = entries.values.filter { it.owner == owner && it.state == "pending" }
        changed.forEach { it.state = "cancelled" }
        lastShown.remove(owner)
        return changed.map { it.id }
    }

    fun cancelAll(): List<String> {
        val changed = entries.values.filter { it.state == "pending" }
        changed.forEach { it.state = "cancelled" }
        lastShown.clear()
        return changed.map { it.id }
    }

    fun expire(): List<String> {
        val time = now()
        val changed = entries.values.filter { it.state == "pending" && time >= it.expiresAt }
        changed.forEach { it.state = "expired" }
        changed.forEach { onExpired(it.id) }
        return changed.map { it.id }
    }

    fun pendingIds(): List<String> = entries.values.filter { it.state == "pending" }.map { it.id }

    companion object {
        const val MAX_PENDING = 8
        const val MAX_HISTORY = 64
        const val MIN_INTERVAL_MS = 2000L
        val ID = Regex("[0-9a-f]{32}")
    }
}

internal enum class AgentRequestResponseSurface { DIALOG, OVERLAY, NOTIFICATION_DISMISS }

internal fun agentRequestResponseAllowed(
    surface: AgentRequestResponseSurface,
    enabled: Boolean,
    overlayEnabled: Boolean,
    overlayGranted: Boolean,
    ownsOverlay: Boolean,
    visibleDialog: Boolean,
    unlocked: Boolean,
): Boolean = enabled && when (surface) {
    AgentRequestResponseSurface.DIALOG -> visibleDialog && unlocked
    AgentRequestResponseSurface.OVERLAY -> overlayEnabled && overlayGranted && ownsOverlay && unlocked
    AgentRequestResponseSurface.NOTIFICATION_DISMISS -> true
}

/** Android may encode '/' as '\/' whereas serde_json leaves it unescaped. */
internal fun agentRequestEncodedSize(json: String): Int =
    json.replace("\\/", "/").toByteArray(Charsets.UTF_8).size

/** Bounded receipts for rejected requests which did not allocate a store record. */
internal class AgentRequestCreationReceipts {
    private data class Receipt(val spec: AgentRequestSpec, val value: String)
    private val entries = linkedMapOf<Pair<String, String>, Receipt>()

    fun find(owner: String, sourceId: String, spec: AgentRequestSpec): String? {
        val prior = entries[owner to sourceId] ?: return null
        require(prior.spec == spec) { "Request replay changed content" }
        return prior.value
    }

    fun remember(owner: String, sourceId: String, spec: AgentRequestSpec, value: String) {
        val key = owner to sourceId
        val prior = entries[key]
        if (prior != null) {
            require(prior.spec == spec && prior.value == value) { "Creation receipt changed" }
            return
        }
        while (entries.size >= AgentRequestStore.MAX_HISTORY) entries.remove(entries.keys.first())
        entries[key] = Receipt(spec, value)
    }
}
