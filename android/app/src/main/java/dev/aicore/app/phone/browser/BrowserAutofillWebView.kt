package dev.aicore.app.phone.browser

import android.content.Context
import android.os.Build
import android.view.ViewStructure
import android.view.autofill.AutofillManager
import android.webkit.WebView

internal const val AUTOFILL_ORIGIN = "app.smallthingz.control.autofill.ORIGIN"
internal const val AUTOFILL_FORM_ORIGIN = "app.smallthingz.control.autofill.FORM_ORIGIN"

/** Snapshot from the owning tab's committed document, never the address draft. */
internal data class BrowserAutofillDocument(val origin: String, val generation: Long)

internal class BrowserAutofillOriginCapture {
    private var calls = 0
    private var origin: String? = null
    fun record(raw: String?) {
        calls++
        // Chrome supplies the form's origin before AssistStructure strips its port.
        // Retain only canonical origin, never the raw URL, fields or their values.
        origin = if (calls == 1) runCatching { raw?.let(BrowserAddress::httpsOrigin) }.getOrNull() else null
    }
    fun verified(before: BrowserAutofillDocument?, after: BrowserAutofillDocument?): String? {
        if (calls != 1 || before == null || before != after ||
            BrowserAddress.httpsOrigin(before.origin) != before.origin) return null
        return origin?.takeIf { it == before.origin }
    }
}

/** One platform structure request may own one cancellation. A retired
 * inactive renderer never cancels another tab's Activity-scoped session. */
internal class BrowserAutofillTransaction {
    private var offered = false
    fun offer() { offered = true }
    fun retire(cancelSession: Boolean, cancel: () -> Unit) {
        val wasOffered = offered
        offered = false
        if (wasOffered && cancelSession) cancel()
    }
}

/** Preserve WebView's real virtual Autofill protocol and its session-scoped IDs.
 * Supply exact origin metadata only if the committed document and actual
 * WebView form agree before and after the synchronous native structure call. */
internal class BrowserAutofillWebView(
    context: Context,
    private val currentDocument: (WebView) -> BrowserAutofillDocument?,
) : WebView(context) {
    // Native provider transactions are invalidated only when this renderer
    // retires its document or tab, not when credential UI takes window focus.
    private val transaction = BrowserAutofillTransaction()

    fun retireAutofill(cancelSession: Boolean) {
        transaction.retire(cancelSession) {
            runCatching { context.getSystemService(AutofillManager::class.java)?.cancel() }
        }
    }

    override fun onProvideAutofillVirtualStructure(structure: ViewStructure, flags: Int) {
        transaction.offer()
        if (Build.VERSION.SDK_INT < 34) {
            super.onProvideAutofillVirtualStructure(structure,flags)
            return
        }
        val before = runCatching { currentDocument(this) }.getOrNull()
        val capture = BrowserAutofillOriginCapture()
        super.onProvideAutofillVirtualStructure(BrowserAutofillStructure(structure,capture::record) { raw ->
            runCatching { raw?.let(BrowserAddress::httpsOrigin) }.getOrNull()
        },flags)
        if (structure.hasExtras()) {
            structure.extras.remove(AUTOFILL_ORIGIN)
            structure.extras.remove(AUTOFILL_FORM_ORIGIN)
        }
        val exact = capture.verified(before,runCatching { currentDocument(this) }.getOrNull()) ?: return
        structure.setClassName(WebView::class.java.name)
        structure.extras.putString(AUTOFILL_ORIGIN,exact)
        structure.extras.putString(AUTOFILL_FORM_ORIGIN,exact)
    }
}
