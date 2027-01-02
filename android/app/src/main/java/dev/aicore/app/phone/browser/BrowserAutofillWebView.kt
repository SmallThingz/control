package dev.aicore.app.phone.browser

import android.content.Context
import android.content.pm.PackageManager
import java.security.MessageDigest
import android.os.Build
import android.view.ViewStructure
import android.view.autofill.AutofillManager
import android.webkit.WebView

internal const val AUTOFILL_ORIGIN = "app.smallthingz.control.autofill.ORIGIN"
internal const val AUTOFILL_FORM_ORIGIN = "app.smallthingz.control.autofill.FORM_ORIGIN"
internal const val AUTOFILL_DOCUMENT_URL = "app.smallthingz.control.autofill.DOCUMENT_URL"
private const val MYPASS_PACKAGE="app.itsmesamey.mypass"
private const val MYPASS_SERVICE="dev.mypass.MyPassAutofillService"

/** Snapshot from the owning tab's committed document, never the address draft. */
internal data class BrowserAutofillDocument(val origin:String,val generation:Long,val url:String?=null) {
    override fun toString()="BrowserAutofillDocument(redacted)"
}
internal data class BrowserAutofillProvider(val packageName:String,val className:String,val uid:Int,val signer:String)
internal fun trustedAutofillProvider(pkg:String?,service:String?,uid:Int,signer:String?,ownSigner:String?):BrowserAutofillProvider? {
    if(pkg!=MYPASS_PACKAGE||service!=MYPASS_SERVICE||uid<0||signer==null||signer!=ownSigner||!signer.matches(Regex("[0-9a-f]{64}")))return null
    return BrowserAutofillProvider(pkg,service,uid,signer)
}
private fun Context.currentTrustedAutofillProvider():BrowserAutofillProvider?=runCatching {
    val component=getSystemService(AutofillManager::class.java)?.autofillServiceComponentName?:return null
    if(component.packageName!=MYPASS_PACKAGE||component.className!=MYPASS_SERVICE)return null
    val info=packageManager.getPackageInfo(component.packageName,PackageManager.GET_SIGNING_CERTIFICATES)
    val app=requireNotNull(info.applicationInfo)
    val service=packageManager.getServiceInfo(component,0)
    require(app.enabled&&service.enabled&&info.sharedUserId==null&&service.applicationInfo.uid==app.uid)
    fun signer(packageInfo:android.content.pm.PackageInfo):String=MessageDigest.getInstance("SHA-256").digest(
        requireNotNull(packageInfo.signingInfo).apkContentsSigners.single().toByteArray()).toHexString()
    val ownInfo=packageManager.getPackageInfo(packageName,PackageManager.GET_SIGNING_CERTIFICATES)
    trustedAutofillProvider(component.packageName,component.className,app.uid,signer(info),signer(ownInfo))
}.getOrNull()
internal fun autofillDocumentAddress(before:BrowserAutofillDocument?,after:BrowserAutofillDocument?,
    providerBefore:BrowserAutofillProvider?,providerAfter:BrowserAutofillProvider?,origin:String):String? {
    if(before==null||before!=after||providerBefore==null||providerBefore!=providerAfter||before.origin!=origin)return null
    val raw=before.url?.takeIf{it.length in 1..8192}?:return null
    val uri=BrowserAddress.navigationUri(raw)?:return null
    // Omit, never strip, sensitive callback addresses. Literal path/query/
    // fragment identity is otherwise retained for exact/prefix matching.
    return raw.takeIf{BrowserAddress.httpsOrigin(it)==origin&&!sensitiveOAuthAddress(it)&&!browserCredentialQuery(uri, setOf("password", "passwd"))}
}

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
        val providerBefore=before?.let{context.currentTrustedAutofillProvider()}
        val capture = BrowserAutofillOriginCapture()
        super.onProvideAutofillVirtualStructure(BrowserAutofillStructure(structure,capture::record) { raw ->
            runCatching { raw?.let(BrowserAddress::httpsOrigin) }.getOrNull()
        },flags)
        if (structure.hasExtras()) {
            structure.extras.remove(AUTOFILL_ORIGIN)
            structure.extras.remove(AUTOFILL_FORM_ORIGIN)
            structure.extras.remove(AUTOFILL_DOCUMENT_URL)
        }
        val after=runCatching { currentDocument(this) }.getOrNull()
        val exact = capture.verified(before,after) ?: return
        structure.setClassName(WebView::class.java.name)
        structure.extras.putString(AUTOFILL_ORIGIN,exact)
        structure.extras.putString(AUTOFILL_FORM_ORIGIN,exact)
        // Full URLs can carry private paths/queries. Only the exact currently
        // selected same-signer MyPass service receives them, not other providers.
        autofillDocumentAddress(before,after,providerBefore,providerBefore?.let{context.currentTrustedAutofillProvider()},exact)?.let {
            structure.extras.putString(AUTOFILL_DOCUMENT_URL,it)
        }
    }
}
