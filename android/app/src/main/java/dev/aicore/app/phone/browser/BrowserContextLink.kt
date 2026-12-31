package dev.aicore.app.phone.browser

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.WebView
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

/** Only a real link hit is eligible. Image-anchor extra is the image src, not its href. */
internal fun browserContextLinkHit(type: Int) =
    type == WebView.HitTestResult.SRC_ANCHOR_TYPE || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE

internal fun browserContextLinkAddress(raw: String?): String? {
    if (raw == null || raw.length > 16_384 || raw.any(Char::isISOControl) || sensitiveOAuthAddress(raw)) return null
    val uri = BrowserAddress.navigationUri(raw) ?: return null
    if (uri.port == 0 || browserCredentialQuery(uri)) return null
    return uri.toASCIIString()
}

/** Decode only parameter names. A percent-escaped delimiter in a signed value is not a new key. */
private fun browserQueryName(raw: String): String? {
    if ('%' !in raw && raw.all { it.code < 128 }) return raw.lowercase(Locale.ROOT)
    val bytes = ByteArrayOutputStream(raw.length)
    var cursor = 0
    fun hex(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }
    return runCatching {
        while (cursor < raw.length) {
            val percent = raw.indexOf('%', cursor)
            val end = if (percent < 0) raw.length else percent
            if (end > cursor) {
                val literal = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(raw, cursor, end))
                val encoded = ByteArray(literal.remaining())
                literal.get(encoded)
                bytes.write(encoded)
            }
            if (percent < 0) break
            if (percent + 2 >= raw.length) return null
            val high = hex(raw[percent + 1])
            val low = hex(raw[percent + 2])
            if (high < 0 || low < 0) return null
            bytes.write((high shl 4) or low)
            cursor = percent + 3
        }
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes.toByteArray())).toString().lowercase(Locale.ROOT)
    }.getOrNull()
}

/** Credential callback parameters are not ordinary signed download URLs. */
internal fun browserCredentialQuery(uri: URI, additionalSensitiveNames: Set<String> = emptySet()): Boolean {
    val names = mutableSetOf<String>()
    for (part in listOfNotNull(uri.rawQuery, uri.rawFragment)) {
        for (field in part.splitToSequence('&')) {
            names += browserQueryName(field.substringBefore('=')) ?: return true
        }
    }
    return names.any { it in additionalSensitiveNames || it in setOf("access_token", "id_token", "refresh_token", "client_secret", "samlresponse", "assertion",
        "oauth_token", "oauth_verifier", "oauth_token_secret", "code_verifier", "client_assertion") } ||
        ("code" in names && "state" in names)
}

internal class BrowserContextLinkPress {
    private var revision = 0L
    private var down = false
    private var pending = false

    private var screenX = 0
    private var screenY = 0

    fun touchDown(x: Int = 0, y: Int = 0) {
        screenX = x
        screenY = y
        revision++
        down = true
        pending = false
    }
    fun touchUp() { down = false }
    fun cancel() {
        // A captured image-anchor still owns a renderer reply until it is
        // presented. Cancellation must revoke it, not just the down state.
        if (down || pending) revision++
        down = false
        pending = false
    }

    data class Ticket(val revision: Long, val type: Int, val extra: String?, val document: BrowserDownloadConfirmationDocument,
        val navigationRevision: Long, val screenX: Int, val screenY: Int)

    fun capture(type: Int, extra: String?, document: BrowserDownloadConfirmationDocument, navigationRevision: Long = 0): Ticket? {
        if (!down || !browserContextLinkHit(type)) return null
        down = false // exactly one context menu per physical press
        pending = true
        return Ticket(revision, type, extra, document, navigationRevision, screenX, screenY)
    }

    fun current(ticket: Ticket, document: BrowserDownloadConfirmationDocument, navigationRevision: Long = ticket.navigationRevision) =
        ticket.revision == revision && ticket.document.matches(document) && ticket.navigationRevision == navigationRevision

    fun resolve(ticket: Ticket, document: BrowserDownloadConfirmationDocument, href: String?, imageSrc: String?): String? {
        if (!pending || !current(ticket, document)) return null
        pending = false // one renderer reply; keep presented menu ticket current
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
            MotionEvent.ACTION_DOWN -> press.touchDown(event.rawX.toInt(), event.rawY.toInt())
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
