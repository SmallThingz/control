package dev.aicore.app.phone.browser

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.UUID

internal class BrowserSharing(
    private val context: Context,
    private val readyPage: () -> WebView?,
    private val adBlocking: () -> Boolean,
    private val navigate: (String) -> Boolean,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var revision = 0L
    private var current: SharedPage? = null
    private var review: AlertDialog? = null
    private var cancelRead: (() -> Unit)? = null

    fun invalidate() {
        revision++
        current = null
        review?.dismiss()
        cancelRead?.invoke()
    }

    fun requestSnapshot(onResult: (JSONObject?) -> Unit) {
        invalidate()
        val revisionAtStart = revision
        readVisiblePage { page ->
            if (page == null) {
                onResult(null)
                return@readVisiblePage
            }
            val candidate = SharedPage(page, page.links.associateBy { UUID.randomUUID().toString() })
            val disclosure = buildString {
                append(page.origin)
                append("\n\nBack available: ${if (page.canGoBack) "Yes" else "No"}")
                append("\nForward available: ${if (page.canGoForward) "Yes" else "No"}")
                append("\nAd blocking: ${if (page.adBlocking) "On" else "Off"}")
                if (page.links.isEmpty()) append("\n\nNo visible links available to share.")
                else {
                    append("\n\nVisible link labels")
                    page.links.forEach { append("\n\u2022 ${it.label}") }
                }
            }
            confirm("Share browser view?", disclosure, "Share", valid@{ approved ->
                if (!approved || revisionAtStart != revision || readyPage()?.url != page.url) {
                    onResult(null)
                    return@valid
                }
                // Verify that the disclosure still matches the visible page after confirmation.
                readVisiblePage { live ->
                    if (live != page) {
                        onResult(null)
                    } else {
                        current = candidate
                        onResult(candidate.json())
                    }
                }
            })
        }
    }

    fun requestFollowLink(ref: String, onResult: (Boolean) -> Unit) {
        val shared = current
        val link = shared?.links?.get(ref)
        if (shared == null || link == null || review != null || cancelRead != null) {
            onResult(false)
            return
        }
        current = null
        readVisiblePage { before ->
            if (before != shared.page) {
                onResult(false)
                return@readVisiblePage
            }
            val revisionAtStart = revision
            confirm("Open this link?", "${link.label}\n\n${link.url}", "Open") { approved ->
                if (!approved || revisionAtStart != revision) {
                    onResult(false)
                } else {
                    readVisiblePage { after -> onResult(after == shared.page && navigate(link.url)) }
                }
            }
        }
    }

    private fun confirm(title: String, message: String, action: String, onResult: (Boolean) -> Unit) {
        var approved = false
        val dialog = AlertDialog.Builder(context)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("Cancel", null)
            .setPositiveButton(action) { _, _ -> approved = true }
            .create()
        review = dialog
        dialog.setOnDismissListener {
            if (review === dialog) review = null
            onResult(approved)
        }
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
    }

    private fun readVisiblePage(onResult: (VisibleBrowserPage?) -> Unit) {
        val web = readyPage()
        val url = web?.url
        val origin = url?.let(BrowserAddress::httpsOrigin)
        if (web == null || url == null || origin == null || cancelRead != null) {
            onResult(null)
            return
        }
        val readingRevision = revision
        val back = web.canGoBack()
        val forward = web.canGoForward()
        val blocking = adBlocking()
        var finished = false
        val timeout = Runnable { cancelRead?.invoke() }
        fun finish(result: VisibleBrowserPage?) {
            if (finished) return
            finished = true
            handler.removeCallbacks(timeout)
            cancelRead = null
            onResult(result)
        }
        cancelRead = { finish(null) }
        handler.postDelayed(timeout, 3_000)
        // This constant only reads visible anchors from the main document. No request or page data is inserted into it.
        web.evaluateJavascript(VISIBLE_ANCHORS) { result ->
            if (finished) return@evaluateJavascript
            if (readingRevision != revision || web !== readyPage() || web.url != url) {
                finish(null)
            } else {
                finish(parseBrowserPage(result, url, origin, back, forward, blocking))
            }
        }
    }
}

internal data class VisibleBrowserLink(val label: String, val url: String)

internal data class VisibleBrowserPage(
    val url: String,
    val origin: String,
    val documentTime: Double,
    val links: List<VisibleBrowserLink>,
    val canGoBack: Boolean,
    val canGoForward: Boolean,
    val adBlocking: Boolean,
)

private data class SharedPage(val page: VisibleBrowserPage, val links: Map<String, VisibleBrowserLink>) {
    fun json(): JSONObject = JSONObject()
        .put("origin", page.origin)
        .put("can_go_back", page.canGoBack)
        .put("can_go_forward", page.canGoForward)
        .put("ad_blocking", page.adBlocking)
        .put("links", JSONArray().also { array ->
            links.forEach { (ref, link) -> array.put(JSONObject().put("ref", ref).put("label", link.label)) }
        })
}

private val unsafeLabelCharacters = Regex("[\\p{Cc}\\p{Cf}\\s]+")

internal fun parseBrowserPage(raw: String?, url: String, origin: String, back: Boolean, forward: Boolean, blocking: Boolean): VisibleBrowserPage? {
    if (raw == null || raw.length > 40_000) return null
    val payload = try { JSONObject(raw) } catch (_: org.json.JSONException) { return null }
    val location = payload.opt("location") as? String ?: return null
    // Match the main-frame document the WebView believes is on screen, including same-document history changes.
    if (location != url && (url != origin || location != "$origin/")) return null
    val documentTime = (payload.opt("documentTime") as? Number)?.toDouble() ?: return null
    if (!documentTime.isFinite() || documentTime <= 0) return null
    val items = payload.optJSONArray("links") ?: return null
    val links = (0 until minOf(items.length(), 12)).mapNotNull { index ->
        val item = items.optJSONObject(index) ?: return@mapNotNull null
        val target = (item.opt("url") as? String)?.takeIf { it.length <= 2048 } ?: return@mapNotNull null
        if (BrowserAddress.httpsOrigin(target) != origin) return@mapNotNull null
        val label = (item.opt("label") as? String).orEmpty().replace(unsafeLabelCharacters, " ").trim().take(100)
            .trimEnd { Character.isHighSurrogate(it) || it.isWhitespace() }
        if (label.isEmpty()) return@mapNotNull null
        VisibleBrowserLink(label, URI(target).toASCIIString())
    }.distinct()
    return VisibleBrowserPage(url, origin, documentTime, links, back, forward, blocking)
}

private const val VISIBLE_ANCHORS = """
(() => {
    const viewport = window.visualViewport;
    const left = viewport ? viewport.offsetLeft : 0;
    const top = viewport ? viewport.offsetTop : 0;
    const right = left + (viewport ? viewport.width : window.innerWidth);
    const bottom = top + (viewport ? viewport.height : window.innerHeight);
    const links = [];
    const range = document.createRange();
    function textIsVisible(rect, a) {
        const x = Math.max(rect.left, left), y = Math.max(rect.top, top);
        const width = Math.min(rect.right, right) - x, height = Math.min(rect.bottom, bottom) - y;
        return width > 0 && height > 0 && a.contains(document.elementFromPoint(x + width / 2, y + height / 2));
    }
    const anchors = document.querySelectorAll('a[href]');
    for (let index = 0; index < Math.min(anchors.length, 1024) && links.length < 12; index++) {
        const a = anchors[index];
        if (a.isContentEditable || a.closest('form,[hidden],[inert],[aria-hidden=true]') ||
            a.matches('[download],[onclick],[aria-disabled=true],[role]:not([role=link])') ||
            a.querySelector('input,select,textarea,button,[contenteditable],[role=button]')) continue;
        const target = a.href;
        if (typeof target !== 'string' || target.length > 2048) continue;
        try { if (new URL(target).origin !== location.origin) continue; } catch (_) { continue; }
        if (!Array.from(a.getClientRects()).slice(0, 16).some(rect => textIsVisible(rect, a))) continue;
        const walker = document.createTreeWalker(a, NodeFilter.SHOW_TEXT);
        const text = [];
        for (let count = 0, node; count < 32 && (node = walker.nextNode()); count++) {
            if (node.parentElement.closest('[hidden],[inert],[aria-hidden=true],script,style')) continue;
            let shown = !!node.nodeValue.trim();
            for (let parent = node.parentElement; parent && shown; parent = parent.parentElement) {
                const style = getComputedStyle(parent);
                shown = style.visibility === 'visible' && style.opacity !== '0' && style.pointerEvents !== 'none';
            }
            if (!shown) continue;
            range.selectNodeContents(node);
            if (Array.from(range.getClientRects()).slice(0, 16).some(rect => textIsVisible(rect, a))) {
                text.push(node.nodeValue.slice(0, 100));
            }
        }
        const label = text.join(' ').trim().replace(/\s+/g, ' ').slice(0, 100);
        if (label) links.push({label, url: target});
    }
    return {location: location.href, documentTime: performance.timeOrigin, links};
})()
"""
