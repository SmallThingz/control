package dev.aicore.app.phone

import java.security.MessageDigest
import org.json.JSONObject

internal data class AgentRequestOption(val id: String, val label: String) {
    init {
        require(ID.matches(id))
        require(label.isNotBlank() && label.codePointCount(0, label.length) <= 200 && AgentRequestSpec.safe(label, false))
    }
    companion object { val ID = Regex("[A-Za-z0-9_-]{1,64}") }
}

/** A draft is never part of request identity, and is not a remotely observable response. */
internal data class AgentRequestAnswer(val optionId: String? = null, val text: String? = null) {
    fun validText(): Boolean = text == null || text.codePointCount(0, text.length) <= 4000 && AgentRequestSpec.safe(text, true)
    fun validFor(spec: AgentRequestSpec): Boolean = spec.kind == "question" &&
        (optionId == null || spec.options.any { it.id == optionId }) &&
        validText() &&
        (optionId != null || !text.isNullOrBlank())

    fun json() = JSONObject().apply {
        optionId?.let { put("option_id", it) }
        text?.let { put("text", it) }
    }
}

internal data class AgentRequestSpec(
    val title: String,
    val message: String,
    val kind: String,
    val delivery: String,
    val timeoutSeconds: Int,
    val options: List<AgentRequestOption> = emptyList(),
) {
    init {
        require(title.isNotBlank() && title.codePointCount(0, title.length) <= 120 && safe(title, false))
        require(message.isNotBlank() && message.codePointCount(0, message.length) <= 4000 && safe(message, true))
        require(kind in setOf("message", "approval", "question"))
        require(options.size <= 8 && options.map { it.id }.toSet().size == options.size)
        require(kind == "question" || options.isEmpty())
        require(delivery in setOf("notification", "overlay"))
        require(timeoutSeconds in 30..3600)
    }

    companion object {
        fun safe(value: String, multiline: Boolean) = value.none {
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
    val answer: AgentRequestAnswer? = null,
) {
    fun result(op: String): JSONObject = JSONObject().put("op", op).put("status", "ok").put("value",
        JSONObject().put("request_id", id).put("state", state).put("delivery", delivery).apply {
            answer?.let { put("answer", it.json()) }
        })

    fun fitsAnswerBudget(answer: AgentRequestAnswer): Boolean = answer.validText() &&
        answerSize(answer) <= 8192

    // Selecting a choice may add bytes to an otherwise valid text draft. Let the user
    // shorten that draft incrementally; committing the answer still requires the full budget.
    fun permitsAnswerEdit(previous: AgentRequestAnswer, next: AgentRequestAnswer): Boolean =
        next.validText() && (answerSize(next) <= 8192 || answerSize(next) < answerSize(previous))

    private fun answerSize(answer: AgentRequestAnswer): Int =
        agentRequestEncodedSize(copy(state = "answered", answer = answer).result("status").toString())

    fun accepts(answer: AgentRequestAnswer): Boolean = answer.validFor(spec) && fitsAnswerBudget(answer)
}

internal class AgentRequestFailure(val code: String) : IllegalStateException(code)

internal enum class AgentRequestCommit { COMMITTED, RETRYABLE, UNAVAILABLE }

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
        var answer: AgentRequestAnswer? = null,
        var draft: AgentRequestAnswer = AgentRequestAnswer(),
    ) {
        fun snapshot() = AgentRequestSnapshot(id, owner, spec, delivery, expiresAt, state, answer)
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

    fun draft(owner: String, id: String, token: String): AgentRequestAnswer? {
        expire()
        return entries[id]?.takeIf { it.owner == owner && it.state == "pending" && it.responseToken == token }?.draft
    }

    fun saveDraft(owner: String, id: String, token: String, draft: AgentRequestAnswer): Boolean {
        expire()
        val entry = entries[id] ?: return false
        if (entry.owner != owner || entry.state != "pending" || entry.responseToken != token || entry.spec.kind != "question") return false
        entry.draft = draft
        return true
    }

    fun respond(owner: String, id: String, token: String, response: String, answer: AgentRequestAnswer? = null): Boolean {
        expire()
        val entry = entries[id] ?: return false
        if (entry.owner != owner || entry.state != "pending" ||
            !MessageDigest.isEqual(entry.responseToken.toByteArray(), token.toByteArray())) return false
        val allowed = when (entry.spec.kind) {
            "approval" -> setOf("accepted", "rejected", "dismissed")
            "question" -> setOf("answered", "dismissed")
            else -> setOf("acknowledged", "dismissed")
        }
        if (response !in allowed) return false
        if (response == "answered") {
            if (answer == null || !entry.snapshot().accepts(answer)) return false
        } else if (answer != null) return false
        entry.answer = answer
        entry.state = response
        entry.draft = AgentRequestAnswer()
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
        if (prior.state == "pending") entries.getValue(id).apply { state = "cancelled"; draft = AgentRequestAnswer() }
        return entries.getValue(id).snapshot()
    }

    fun cancelOwner(owner: String): List<String> {
        val changed = entries.values.filter { it.owner == owner && it.state == "pending" }
        changed.forEach { it.state = "cancelled"; it.draft = AgentRequestAnswer() }
        lastShown.remove(owner)
        return changed.map { it.id }
    }

    fun cancelAll(): List<String> {
        val changed = entries.values.filter { it.state == "pending" }
        changed.forEach { it.state = "cancelled"; it.draft = AgentRequestAnswer() }
        lastShown.clear()
        return changed.map { it.id }
    }

    fun expire(): List<String> {
        val time = now()
        val changed = entries.values.filter { it.state == "pending" && time >= it.expiresAt }
        changed.forEach { it.state = "expired"; it.draft = AgentRequestAnswer() }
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
