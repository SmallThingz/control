package dev.aicore.app.phone.browser

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.WebView
import java.net.URI

/** Only a real link hit is eligible. Image-anchor extra is the image src, not its href. */
internal fun browserContextLinkHit(type: Int) =
    type == WebView.HitTestResult.SRC_ANCHOR_TYPE || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE

internal fun browserContextLinkAddress(raw: String?): String? {
    if (raw == null || raw.length > 16_384 || raw.any(Char::isISOControl) || sensitiveOAuthAddress(raw)) return null
    val uri = BrowserAddress.navigationUri(raw) ?: return null
    if (uri.port == 0 || browserCredentialQuery(uri)) return null
    return uri.toASCIIString()
}

/** Credential callback parameters are not ordinary signed download URLs. */
internal fun browserCredentialQuery(uri: URI): Boolean {
    val names = sequenceOf(uri.query, uri.fragment).filterNotNull()
        .flatMap { it.split('&').asSequence() }.map { it.substringBefore('=').lowercase(java.util.Locale.ROOT) }.toSet()
    return names.any { it in setOf("access_token", "id_token", "refresh_token", "client_secret", "samlresponse", "assertion",
        "oauth_token", "oauth_verifier", "oauth_token_secret", "code_verifier", "client_assertion") } ||
        ("code" in names && "state" in names)
}

internal class BrowserContextLinkPress {
    private var revision = 0L
    private var down = false

    fun touchDown() { revision++; down = true }
    fun touchUp() { down = false }
    fun cancel() { if (down) revision++; down = false }

    data class Ticket(val revision: Long, val type: Int, val extra: String?, val document: BrowserDownloadConfirmationDocument,
        val navigationRevision: Long)

    fun capture(type: Int, extra: String?, document: BrowserDownloadConfirmationDocument, navigationRevision: Long = 0): Ticket? {
        if (!down || !browserContextLinkHit(type)) return null
        down = false // exactly one context menu per physical press
        return Ticket(revision, type, extra, document, navigationRevision)
    }

    fun current(ticket: Ticket, document: BrowserDownloadConfirmationDocument, navigationRevision: Long = ticket.navigationRevision) =
        ticket.revision == revision && ticket.document.matches(document) && ticket.navigationRevision == navigationRevision

    fun resolve(ticket: Ticket, document: BrowserDownloadConfirmationDocument, href: String?, imageSrc: String?): String? {
        if (!current(ticket, document)) return null
        if (ticket.type == WebView.HitTestResult.SRC_ANCHOR_TYPE) {
            // The synchronous native anchor hit contains the href; never replace it with a later focused node.
            return browserContextLinkAddress(ticket.extra)
        }
        // Verify that the asynchronous renderer reply refers to the same image anchor.
        if (ticket.extra.isNullOrEmpty() || imageSrc != ticket.extra) return null
        return browserContextLinkAddress(href)
    }
}


/** Actual WebView input adapter. It does not evaluate script or interfere with normal touch dispatch. */
internal fun installBrowserContextLinkInput(web: WebView, document: () -> BrowserDownloadConfirmationDocument,
    navigationRevision: () -> Long, admits: () -> Boolean,
    onLink: (BrowserContextLinkPress, BrowserContextLinkPress.Ticket, String) -> Unit) {
    val press = BrowserContextLinkPress()
    web.setOnTouchListener { _, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> press.touchDown()
            MotionEvent.ACTION_UP -> press.touchUp()
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> press.cancel()
        }
        false
    }
    web.setOnLongClickListener {
        if (!admits()) return@setOnLongClickListener false
        val hit = web.hitTestResult
        val ticket = press.capture(hit.type, hit.extra, document(), navigationRevision()) ?: return@setOnLongClickListener false
        val started = SystemClock.elapsedRealtime()
        fun present(href: String?, imageSrc: String?) {
            if (!admits() || !press.current(ticket, document(), navigationRevision()) ||
                SystemClock.elapsedRealtime() - started !in 0L..2_000L) return
            val link = press.resolve(ticket, document(), href, imageSrc) ?: return
            onLink(press, ticket, link)
        }
        if (ticket.type == WebView.HitTestResult.SRC_ANCHOR_TYPE) {
            web.post { present(null, null) }
        } else {
            // The image-anchor hit data contains only the image src;
            // ask the same renderer for the underlying link href and src.
            val handler = Handler(Looper.getMainLooper()) { message ->
                present(message.data.getString("url"), message.data.getString("src"))
                true
            }
            web.requestFocusNodeHref(handler.obtainMessage())
        }
        true
    }
}
