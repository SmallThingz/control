package dev.aicore.app.phone.browser

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.aicore.app.phone.PhoneStyle
import org.json.JSONArray
import org.json.JSONObject
import smallthingz.ui.components.NativeFloatingDialog
import smallthingz.ui.components.NativeFloatingDialogContent
import smallthingz.ui.components.NativeSurface
import smallthingz.ui.components.NativeSurfaceStyle
import java.net.URI
import java.util.UUID

internal class BrowserSharing(
    private val anchor: View,
    private val readyPage: () -> WebView?,
    private val adBlocking: () -> Boolean,
    private val navigate: (String) -> Boolean,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var revision = 0L
    private var current: SharedPage? = null
    private var invalidateReview: (() -> Unit)? = null
    private var cancelRead: (() -> Unit)? = null

    fun invalidate() {
        revision++
        current = null
        invalidateReview?.invoke()
        cancelRead?.invoke()
    }

    fun requestSnapshot(onResult: (String, JSONObject?) -> Unit) {
        invalidate()
        val revisionAtStart = revision
        readVisiblePage { page ->
            if (page == null) {
                onResult("unavailable", null)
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
            confirm("Share browser view?", disclosure, "Share", valid@{ decision ->
                if (decision == ReviewDecision.CANCEL) {
                    onResult("cancelled", null)
                    return@valid
                }
                if (decision == ReviewDecision.INVALIDATE || revisionAtStart != revision || readyPage()?.url != page.url) {
                    onResult("unavailable", null)
                    return@valid
                }
                // Verify that the disclosure still matches the visible page after confirmation.
                readVisiblePage { live ->
                    if (live != page) {
                        onResult("unavailable", null)
                    } else {
                        current = candidate
                        onResult("completed", candidate.json())
                    }
                }
            })
        }
    }

    fun requestFollowLink(ref: String, onResult: (String) -> Unit) {
        val shared = current
        val link = shared?.links?.get(ref)
        if (shared == null || link == null || invalidateReview != null || cancelRead != null) {
            onResult("unavailable")
            return
        }
        current = null
        readVisiblePage { before ->
            if (before != shared.page) {
                onResult("unavailable")
                return@readVisiblePage
            }
            val revisionAtStart = revision
            confirm("Open this link?", "${link.label}\n\n${link.url}", "Open") { decision ->
                when {
                    decision == ReviewDecision.CANCEL -> onResult("cancelled")
                    decision == ReviewDecision.INVALIDATE || revisionAtStart != revision -> onResult("unavailable")
                    else -> readVisiblePage { after ->
                        val opened = after == shared.page && navigate(link.url)
                        onResult(if (opened) "completed" else "unavailable")
                    }
                }
            }
        }
    }

    fun reviewControls(title: String, message: String, action: String, done: (Boolean?) -> Unit) {
        confirm(title, message, action) { decision ->
            done(when (decision) {
                ReviewDecision.APPROVE -> true
                ReviewDecision.CANCEL -> false
                ReviewDecision.INVALIDATE -> null
            })
        }
    }

    private enum class ReviewDecision { APPROVE, CANCEL, INVALIDATE }

    private fun confirm(title: String, message: String, action: String, onResult: (ReviewDecision) -> Unit) {
        lateinit var dialog: NativeFloatingDialog
        var finished = false
        fun finish(decision: ReviewDecision) {
            if (finished) return
            finished = true
            invalidateReview = null
            dialog.dismiss()
            onResult(decision)
        }
        dialog = NativeFloatingDialog(anchor, anchor.resources.displayMetrics.density, { finish(ReviewDecision.CANCEL) }) { context, _, _ ->
            val style = PhoneStyle(context)
            val palette = style.componentPalette
            val padding = style.dp(16)
            val cancel = style.button("Cancel") { finish(ReviewDecision.CANCEL) }
            val approve = style.button(action, primary = true) { finish(ReviewDecision.APPROVE) }.apply {
                filterTouchesWhenObscured = true
            }
            val disclosure = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(padding, padding, padding, padding)
                addView(style.text(title, heading = true))
                addView(style.text(message).apply { setPadding(0, style.dp(8), 0, style.dp(12)) })
                addView(style.actionPair(cancel, approve), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            val surface = NativeSurface(context, NativeSurfaceStyle(palette.raised, outlineColor = palette.outline)).apply {
                addView(ScrollView(context).apply { addView(disclosure) }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            val content = FrameLayout(context).apply {
                setPadding(padding, padding, padding, padding)
                ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                    val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                    view.setPadding(edges.left + padding, edges.top + padding, edges.right + padding, edges.bottom + padding)
                    insets
                }
                addView(surface, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            NativeFloatingDialogContent(content, surface, bindWindowAccessibility = { root ->
                ViewCompat.setAccessibilityPaneTitle(surface, title)
                // The full-size root owns taps around the confirmation panel.
                root.setOnClickListener { finish(ReviewDecision.CANCEL) }
            }, dispose = { cancel.close(); approve.close() })
        }
        invalidateReview = { finish(ReviewDecision.INVALIDATE) }
        dialog.setTitle(title)
        requireNotNull(dialog.window).apply {
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            setLayout(MATCH_PARENT, MATCH_PARENT)
        }
        dialog.setCanceledOnTouchOutside(false)
        // A committed dismiss must settle before a later tap can approve the request.
        dialog.onBackPressedDispatcher.addCallback(dialog, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = finish(ReviewDecision.CANCEL)
        })
        dialog.setOnKeyListener { _, key, event ->
            if (key != KeyEvent.KEYCODE_ESCAPE) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) finish(ReviewDecision.CANCEL)
            true
        }
        dialog.show()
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
