package dev.aicore.app.phone.browser

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.net.URI

/** Loads a single immutable store snapshot using WebView's normal origin and network policy. */
@SuppressLint("SetJavaScriptEnabled")
@Suppress("DEPRECATION") // Explicitly disable the legacy file-URL permissions on supported devices.
internal fun browserAppPage(
    context: Context,
    app: BrowserApp,
    origin: BrowserAppOrigin,
    admitted: () -> Boolean,
    externalLink: (WebView, URI) -> Unit,
    backendApproved: Boolean = false,
    failed: (WebView) -> Unit,
): WebView {
    check(Application.getProcessName() == "${context.packageName}:browser_apps")
    WebView.setWebContentsDebuggingEnabled(false)
    val html = app.html.toByteArray(Charsets.UTF_8)
    val backend = BrowserAppNetworkBackend(app.backendPort, backendApproved)
    val policy = appContentPolicy(backend)
    val page = WebView(context)
    return try {
        page.apply {
            filterTouchesWhenObscured = true
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                allowFileAccessFromFileURLs = false
                allowUniversalAccessFromFileURLs = false
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                setGeolocationEnabled(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                safeBrowsingEnabled = true
            }
            if (Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!admitted()) return true
                    val address = request.url.toString().browserAppUri() ?: return true
                    if (origin.isEntry(address)) return request.method != "GET"
                    if (request.isForMainFrame && request.hasGesture() && !request.isRedirect &&
                        request.method == "GET" && origin.externalAddress(address)) {
                        externalLink(view, address)
                    }
                    return true
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val address = request.url.toString().browserAppUri() ?: return blockedAppRequest()
                    if (!admitted()) return blockedAppRequest()
                    if (origin.isEntry(address) && request.method == "GET" && request.isForMainFrame) {
                        return WebResourceResponse("text/html", "UTF-8", 200, "OK", mapOf(
                            "Cache-Control" to "no-store",
                            "X-Content-Type-Options" to "nosniff",
                            "Referrer-Policy" to "no-referrer",
                            "Content-Security-Policy" to policy,
                        ), ByteArrayInputStream(html))
                    }
                    if (!request.isForMainFrame && request.method == "GET") {
                        origin.assetPath(address)?.let(app.assets::get)?.let { asset ->
                            return WebResourceResponse(asset.mime, null, 200, "OK", mapOf(
                                "Cache-Control" to "no-store",
                                "X-Content-Type-Options" to "nosniff",
                            ), asset.open())
                        }
                    }
                    // No network fallback for synthetic hosts and no remote main document,
                    // including POST navigations that bypass shouldOverrideUrlLoading.
                    val safeSubresource = backend.permits(address) || origin.externalAddress(address) || address.scheme in setOf("data", "blob")
                    return if (admitted() && !request.isForMainFrame && safeSubresource) null else blockedAppRequest()
                }

                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    if (url.browserAppUri()?.let(origin::isEntry) != true) failed(view)
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) failed(view)
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    failed(view)
                    return true
                }
            }
        }
    } catch (failure: RuntimeException) {
        runCatching { page.destroy() }
        throw failure
    }
}

private fun String.browserAppUri(): URI? = runCatching { URI(this) }.getOrNull()

private fun blockedAppRequest() = WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
    mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0)))

// The page can use inline app code, HTTPS resources, and ordinary CORS-controlled fetch.
// It can't frame another document, install a worker, submit a remote form, or use local URLs.
internal fun appContentPolicy(backend: BrowserAppNetworkBackend): String {
    val localConnect = backend.authority?.let { " http://$it" }.orEmpty()
    return "default-src 'self' https: data: blob:; script-src 'self' https: 'unsafe-inline'; " +
        "style-src 'self' https: 'unsafe-inline'; connect-src 'self' https:$localConnect; " +
        "object-src 'none'; frame-src 'none'; frame-ancestors 'none'; worker-src 'none'; base-uri 'self'; form-action 'self'"
}
