package dev.aicore.app.phone.crossapp

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.aicore.app.phone.LocalPhoneBridge
import dev.aicore.app.phone.PhoneHttpFailure
import dev.aicore.app.phone.PhoneTransport
import java.util.concurrent.Executor
import org.json.JSONArray
import org.json.JSONObject

/** The local app-control mode owns its bridge without retaining a UI context. */
internal class NativeCrossAppTransport(
    private val worker: Executor,
    private val packageName: String,
    mcpToken: String,
    private val pairToken: String,
) : CrossAppTransport {
    private val main = Handler(Looper.getMainLooper())
    private var api = PhoneTransport("http://127.0.0.1:8765", pairToken)
    private var startupToken: String? = mcpToken
    @Volatile private var closed = false
    private var events: ((CrossAppTransportEvent) -> Unit)? = null
    private var pending: CrossAppRequest? = null
    private var busy = false
    private var claimed = false
    private var revision = 0L
    // These two fields belong to the serialized bridge worker shared with regular RC.
    private var ownsBridge = false
    private var session: String? = null

    override fun start(onEvent: (CrossAppTransportEvent) -> Unit) {
        check(!closed && events == null)
        val mcp = requireNotNull(startupToken)
        startupToken = null
        events = onEvent
        request({
            val actualToken = checkNotNull(LocalPhoneBridge.shared.open(this, mcp, pairToken))
            ownsBridge = true
            api = PhoneTransport("http://127.0.0.1:8765", actualToken)
            check(!closed)
            val opened = api.post("session", targets = setOf("android"), crossAppPackage = packageName)
            val id = opened.getString("session")
            check(requestId.matches(id) && opened.getString("cross_app_package") == packageName)
            session = id
        }) {
            events?.invoke(CrossAppTransportEvent.Connected)
            poll()
        }
    }

    private fun poll() {
        if (closed) return
        val started = revision
        request({ api.post("poll", session).optJSONObject("request") }) { raw ->
            if (started == revision && !busy && !claimed) {
                val polled = runCatching { raw?.let(::parse) }.getOrElse { disconnect(); return@request }
                if (pending != polled) {
                    pending?.let { events?.invoke(CrossAppTransportEvent.Withdrawn(it.id)) }
                    pending = polled
                    polled?.let { events?.invoke(CrossAppTransportEvent.Requested(it)) }
                }
            }
            if (!closed) main.postDelayed(::poll, if (pending == null) 500L else 4000L)
        }
    }

    override fun claim(id: String, complete: (CrossAppClaim) -> Unit) {
        if (closed || busy || claimed || pending?.id != id) {
            complete(CrossAppClaim.Withdrawn)
            return
        }
        val ticket = ++revision
        busy = true
        val started = SystemClock.elapsedRealtime()
        request({ api.post("claim", session, id) }, onConflict = {
            if (revision == ticket) {
                resetRequest()
                complete(CrossAppClaim.Withdrawn)
            }
        }) { response ->
            if (revision != ticket) return@request
            if (!response.optBoolean("ok")) { disconnect(); return@request }
            busy = false
            claimed = true
            val remaining = response.optLong("remaining_ms").coerceIn(0L, 120_000L)
            complete(CrossAppClaim.Granted(started + remaining - 1000L))
        }
    }

    override fun finish(id: String, receipt: CrossAppReceipt) {
        if (closed || pending?.id != id) return
        // A requester can leave the target while its claim response is still in flight.
        revision++
        busy = true
        val snapshot = receipt.snapshot?.json()
        request({ api.post("result", session, id, receipt.outcome.wire, snapshot, "cross_app_snapshot") },
            onConflict = ::resetRequest) { resetRequest() }
    }

    private fun resetRequest() {
        pending = null
        busy = false
        claimed = false
    }

    private fun <T> request(work: () -> T, onConflict: (() -> Unit)? = null, done: (T) -> Unit) {
        worker.execute {
            if (closed) return@execute
            val result = runCatching(work)
            main.post {
                if (closed) return@post
                result.fold(done) { failure ->
                    if (failure is PhoneHttpFailure && failure.code == 409 && onConflict != null) onConflict()
                    else disconnect()
                }
            }
        }
    }

    private fun disconnect() {
        try { events?.invoke(CrossAppTransportEvent.Disconnected) }
        finally { close() }
    }

    override fun close() {
        if (closed) return
        closed = true
        startupToken = null
        events = null
        resetRequest()
        main.removeCallbacksAndMessages(null)
        worker.execute {
            if (ownsBridge) {
                val disconnected = runCatching { session?.let { api.post("disconnect", it) } != null }.getOrDefault(false)
                LocalPhoneBridge.shared.close(this, disconnected)
            }
        }
    }

    private fun parse(raw: JSONObject): CrossAppRequest {
        val id = raw.getString("id")
        require(requestId.matches(id) && raw.getString("target") == "android")
        val operation = CrossAppOperation.entries.first { it.wire == raw.getString("action") }
        val fields = setOf("id", "target", "action")
        if (operation == CrossAppOperation.SNAPSHOT) {
            require(raw.keys().asSequence().toSet() == fields && fields.all { raw.opt(it) is String })
            return CrossAppRequest(id, operation)
        }
        val exact = fields + "ref"
        require(raw.keys().asSequence().toSet() == exact && exact.all { raw.opt(it) is String })
        val ref = raw.getString("ref")
        require(nodeRef.matches(ref))
        return CrossAppRequest(id, operation, ref)
    }

    private fun CrossAppSnapshot.json() = JSONObject().put("items", JSONArray(items.map { item ->
        JSONObject().put("ref", item.ref).put("label", item.label).put("actions", JSONArray(item.actions.map { it.wire }))
    }))

    private companion object {
        val requestId = Regex("[0-9a-f]{32}")
        val nodeRef = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
