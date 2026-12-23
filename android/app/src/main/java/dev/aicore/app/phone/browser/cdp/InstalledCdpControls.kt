package dev.aicore.app.phone.browser.cdp

import android.os.SystemClock
import dev.aicore.app.phone.browser.BrowserAddress
import dev.aicore.app.phone.browser.BrowserControlPage
import dev.aicore.app.phone.browser.browserControlExpression
import dev.aicore.app.phone.browser.parseBrowserControls
import java.util.UUID
import org.json.JSONObject

/** A document-local snapshot and its existing CDP execution world, retained for one action. */
internal class InstalledCdpControls(
    private val transport: OwnedCdpTransport,
) {
    private data class Document(val frameId: String, val loaderId: String, val url: String)
    private data class Snapshot(
        val target: String,
        val socket: OwnedCdpTransport.PageChannel,
        val contextId: Int,
        val document: Document,
        val page: BrowserControlPage,
        val expiresAt: Long,
    )

    private val channel = UUID.randomUUID().toString()
    private var snapshot: Snapshot? = null

    fun invalidate() {
        val old = snapshot
        snapshot = null
        old?.let {
            runCatching {
                it.socket.use { socket ->
                    socket.evaluate(it.contextId, expression(it.page.token, "dispose"))
                }
            }
        }
    }

    fun expire() {
        if (snapshot?.let { SystemClock.elapsedRealtime() >= it.expiresAt } == true) invalidate()
    }

    fun snapshot(target: String): JSONObject? {
        invalidate()
        val socket = transport.openPageChannel(target)
        try {
            val document = socket.document() ?: return null
            val origin = BrowserAddress.httpsOrigin(document.url) ?: return null
            val contextId = socket.world(document) ?: return null
            val token = UUID.randomUUID().toString()
            val result = socket.evaluate(contextId, expression(token)) as? JSONObject ?: return null
            val page = parseBrowserControls(result.toString(), document.url, origin, token) ?: return null
            if (socket.document() != document ||
                socket.evaluate(contextId, expression(token, "check")) != "ready"
            ) return null
            val visibleText = result.opt("visibleText") as? String ?: return null
            if (visibleText.codePointCount(0, visibleText.length) > 2048) return null
            val truncated = result.opt("truncated") as? Boolean ?: return null
            val report = page.json().put("visible_text", visibleText).put("truncated", truncated)
            val entries = report.getJSONArray("items")
            for (index in 0 until entries.length()) {
                val item = entries.getJSONObject(index)
                val actions = item.getJSONArray("actions")
                for (offset in 0 until actions.length()) {
                    actions.put(offset, "cdp_" + actions.getString(offset).removePrefix("browser_"))
                }
            }
            snapshot = Snapshot(target, socket, contextId, document, page,
                SystemClock.elapsedRealtime() + 120_000)
            return report
        } finally {
            if (snapshot?.socket !== socket) runCatching { socket.close() }
        }
    }

    fun act(target: String, action: String, reference: String, text: String?): String {
        expire()
        val old = snapshot ?: return "unavailable"
        if (target != old.target) return "unavailable"
        val browserAction = "browser_" + action.removePrefix("cdp_")
        val item = old.page.items.singleOrNull { it.ref == reference && browserAction in it.actions }
            ?: return "unavailable"
        snapshot = null
        return old.socket.use { socket ->
            if (socket.document() != old.document ||
                socket.evaluate(old.contextId, expression(old.page.token, "check")) !=
                    "ready"
            ) return@use "unavailable"
            // The renderer validates the document-local token and same element again before mutating.
            val expression = expression(old.page.token, "$browserAction:${item.index}", text)
            val outcome = socket.evaluate(old.contextId, expression) as? String
            outcome?.takeIf { it in setOf("completed", "unavailable", "unknown") } ?: "unknown"
        }
    }

    fun scroll(target: String, direction: String): String {
        invalidate()
        return transport.openPageChannel(target).use { socket ->
            val document = socket.document() ?: return@use "unavailable"
            if (!validCdpUrl(document.url)) return@use "unavailable"
            val contextId = socket.world(document) ?: return@use "unavailable"
            val key = JSONObject.quote("__rcScroll_" + UUID.randomUUID())
            val url = JSONObject.quote(document.url)
            val pin = "(() => { if (location.href !== $url) return false; " +
                "Object.defineProperty(globalThis, $key, {value: true}); return true; })()"
            if (socket.evaluate(contextId, pin) != true || socket.document() != document) return@use "unavailable"
            val sign = if (direction == "up") -1 else 1
            val scroll = "(() => { if (location.href !== $url || globalThis[$key] !== true) return 'unavailable'; " +
                "const before = scrollY; scrollBy({top: $sign * Math.max(1, innerHeight * 0.8), behavior: 'instant'}); " +
                "return scrollY === before ? 'unavailable' : 'completed'; })()"
            socket.evaluate(contextId, scroll) as? String ?: "unknown"
        }
    }

    private fun expression(token: String, operation: String? = null, text: String? = null): String =
        browserControlExpression(channel, token, operation, text, includeVisibleText = true)

    private fun OwnedCdpTransport.PageChannel.document(): Document? {
        val frame = call("Page.getFrameTree")?.getJSONObject("frameTree")?.getJSONObject("frame") ?: return null
        val url = frame.getString("url")
        val fragment = frame.optString("urlFragment").takeIf { '#' !in url && it.startsWith('#') }.orEmpty()
        return Document(frame.getString("id"), frame.getString("loaderId"), url + fragment)
    }

    private fun OwnedCdpTransport.PageChannel.world(document: Document): Int? =
        call("Page.createIsolatedWorld", JSONObject().put("frameId", document.frameId)
            .put("worldName", "rc-selected-browser"))?.getInt("executionContextId")

    private fun OwnedCdpTransport.PageChannel.evaluate(contextId: Int, expression: String): Any? {
        val result = call("Runtime.evaluate", JSONObject().put("expression", expression)
            .put("contextId", contextId).put("returnByValue", true)) ?: return null
        if (result.has("exceptionDetails")) return null
        return result.getJSONObject("result").opt("value")
    }
}
