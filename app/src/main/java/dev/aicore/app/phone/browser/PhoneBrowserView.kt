package dev.aicore.app.phone.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneStyle
import java.io.ByteArrayInputStream
import org.json.JSONObject
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeIconButton
import smallthingz.ui.components.NativeIconButtonStyle
import smallthingz.ui.components.NativeSwitch
import smallthingz.ui.components.NativeSwitchStyle

internal class PhoneBrowserView(
    context: Context,
    private val style: PhoneStyle,
    onClose: () -> Unit,
    onShowSessionControls: () -> Unit,
    onExit: () -> Unit,
) : LinearLayout(context) {
    private val controls = style.componentPalette
    private val preferences = context.getSharedPreferences("phone_browser", Context.MODE_PRIVATE)
    private val rules = BrowserAdRules()
    @Volatile private var blocking = preferences.getBoolean("block_ads", true)
    private var page: WebView? = null
    private val pageContainer = FrameLayout(context)
    private val back = icon(BrowserSymbol.BACK, "Back") { goBack() }
    private val forward = icon(BrowserSymbol.FORWARD, "Forward") { goForward() }
    private val refresh = icon(BrowserSymbol.REFRESH, "Reload") { reload() }
    private val sessionControls = style.icon(R.drawable.rc_session_controls, "Show session controls").apply {
        ViewCompat.setStateDescription(this, "Collapsed")
        setOnClickListener { onShowSessionControls() }
    }
    private val compactActions: LinearLayout
    private val address = style.input().apply {
        hint = "Web address"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setSingleLine(true)
        setSelectAllOnFocus(true)
        textDirection = View.TEXT_DIRECTION_LTR
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        isSaveEnabled = false
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (action != EditorInfo.IME_ACTION_GO && !enter) return@setOnEditorActionListener false
            navigate(text.toString())
            true
        }
    }
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(controls.accent)
        visibility = View.INVISIBLE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val status = TextView(context).apply {
        setPadding(dp(16), dp(8), dp(16), dp(8))
        textSize = 14f
        setTextColor(controls.content)
        setBackgroundColor(controls.raised)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
    }
    private var pageAddress: String? = null
    private val loadingProgress = BrowserLoadingProgress()
    private var loadingFailed = false
    private var pageReady = false
    private var cdpInvalidation: (() -> Unit)? = null
    private val sharing = BrowserSharing(
        context, { page?.takeIf { pageReady && isAttachedToWindow && isShown && !address.hasFocus() } }, { blocking }, ::navigate,
    )

    val canRestoreEmptyBrowser: Boolean
        get() = page == null && pageAddress == null && address.text.isNullOrEmpty()

    init {
        orientation = VERTICAL
        setBackgroundColor(controls.surface)
        isFocusableInTouchMode = true
        val close = icon(BrowserSymbol.CLOSE, "Close browser", onClose)
        val go = style.button("Go", primary = true, outlined = false).apply {
            setOnClickListener { navigate(address.text.toString()) }
        }
        val blocker = NativeSwitch(context, controls, NativeSwitchStyle(horizontalPaddingDp = 8f)).apply {
            text = "Block ads"
            setSingleLine(false)
            bindChecked(blocking)
            onCheckedChange = { enabled ->
                blocking = enabled
                preferences.edit().putBoolean("block_ads", enabled).apply()
                reload()
            }
        }
        addView(row().apply {
            addView(address, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(go, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
            addView(close)
        })
        val navigation = NativeGroupLayout(context, cornerRadiusDp = 12f, orientation = HORIZONTAL).apply {
            setPaletteImmediately(controls.surface, controls.outline)
            for (button in listOf(back, forward, refresh)) {
                addRow(button, NativeGroupLayout.LayoutParams(dp(48), dp(48)))
            }
        }
        compactActions = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            addView(sessionControls, LayoutParams(dp(48), dp(48)))
            addView(style.button("Exit", primary = false, outlined = false).apply {
                contentDescription = "Exit Remote Control"
                tooltipText = contentDescription
                setOnClickListener { onExit() }
            })
        }
        val actions = BrowserControlsRow(context, navigation, compactActions)
        addView(BrowserControlsRow(context, actions, blocker).apply {
            setPaddingRelative(dp(12), 0, dp(12), 0)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(progress, LayoutParams(LayoutParams.MATCH_PARENT, dp(3)))
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(pageContainer, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        updateNavigation()
        requestFocus()
    }

    fun showCompactSessionActions(show: Boolean) {
        compactActions.visibility = if (show) View.VISIBLE else View.GONE
    }

    fun sessionControlsHasFocus() = sessionControls.hasFocus()

    fun focusSessionControls() = sessionControls.requestFocus()

    fun navigate(input: String): Boolean {
        val url = BrowserAddress.fromInput(input)
        if (url == null) {
            showStatus("Enter a valid HTTPS address.")
            return false
        }
        val web = page ?: createPage() ?: return false
        requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
        startLoading(url)
        web.loadUrl(url)
        return true
    }

    fun goBack(): Boolean {
        val web = page?.takeIf { it.canGoBack() } ?: return false
        sharing.invalidate()
        web.goBack()
        return true
    }

    fun goForward(): Boolean {
        val web = page?.takeIf { it.canGoForward() } ?: return false
        sharing.invalidate()
        web.goForward()
        return true
    }

    fun reload(): Boolean {
        val url = pageAddress ?: return false
        val web = page ?: return navigate(url)
        startLoading(url)
        web.reload()
        return true
    }

    fun scrollPage(direction: Int): Boolean {
        val web = page ?: return false
        return when (direction) {
            -1 -> web.pageUp(false)
            1 -> web.pageDown(false)
            else -> false
        }
    }

    fun dispose() {
        sharing.invalidate()
        invalidateCdpPage()
        loadingProgress.end()
        renderLoadingProgress()
        val web = page ?: return
        page = null
        pageReady = false
        pageContainer.removeView(web)
        web.destroy()
    }

    fun prepareCdpPage(onInvalidated: () -> Unit): Boolean {
        if (!isAttachedToWindow || !isShown || cdpInvalidation != null) return false
        if (page == null && createPage() == null) return false
        cdpInvalidation = onInvalidated
        return true
    }

    fun releaseCdpPage() { cdpInvalidation = null }

    private fun invalidateCdpPage() {
        val callback = cdpInvalidation ?: return
        releaseCdpPage()
        WebView.setWebContentsDebuggingEnabled(false)
        callback()
    }

    fun invalidateSharedPage() = sharing.invalidate()

    fun requestVisibleSnapshot(onResult: (JSONObject?) -> Unit) = sharing.requestSnapshot(onResult)

    fun requestFollowLink(ref: String, onResult: (Boolean) -> Unit) = sharing.requestFollowLink(ref, onResult)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        sharing.invalidate()
    }

    override fun onDetachedFromWindow() {
        invalidateCdpPage()
        sharing.invalidate()
        super.onDetachedFromWindow()
    }

    private fun row() = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(12), 0, dp(12), 0)
    }

    private fun icon(symbol: BrowserSymbol, label: String, action: () -> Unit) =
        NativeIconButton(context, controls, NativeIconButtonStyle()).apply {
            setImageDrawable(BrowserIcon(symbol, dp(24)))
            contentDescription = label
            tooltipText = label
            setOnClickListener { action() }
        }

    private fun dp(value: Int) = style.dp(value)

    @SuppressLint("SetJavaScriptEnabled")
    private fun createPage(): WebView? {
        val web = try {
            WebView.setWebContentsDebuggingEnabled(false)
            WebView(context)
        } catch (_: RuntimeException) {
            showStatus("Android WebView is unavailable.")
            return null
        }
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            setGeolocationEnabled(false)
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        web.setOnScrollChangeListener { _, _, _, _, _ -> sharing.invalidate() }
        web.webViewClient = BrowserClient()
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (view !== page || loadingFailed) return
                if (loadingProgress.update(newProgress, view.progress, view.url, pageAddress)) renderLoadingProgress()
            }
        }
        page = web
        pageContainer.addView(web, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        return web
    }

    private fun startLoading(url: String) {
        sharing.invalidate()
        pageReady = false
        loadingFailed = false
        status.visibility = View.GONE
        updateAddress(url)
        loadingProgress.start()
        renderLoadingProgress()
        updateNavigation()
    }

    private fun renderLoadingProgress() {
        progress.progress = loadingProgress.value
        progress.visibility = if (loadingProgress.isLoading) View.VISIBLE else View.INVISIBLE
    }

    private fun reconcileLoadingProgress(web: WebView) {
        if (loadingProgress.reconcile(web.progress, web.url, pageAddress)) renderLoadingProgress()
    }

    private fun showStatus(message: String) {
        status.text = message
        status.visibility = View.VISIBLE
    }

    private fun failLoading(message: String) {
        sharing.invalidate()
        pageReady = false
        loadingFailed = true
        loadingProgress.end()
        renderLoadingProgress()
        showStatus(message)
        updateNavigation()
    }

    private fun updateAddress(url: String) {
        if (BrowserAddress.navigationUri(url) == null) return
        pageAddress = url
        if (!address.hasFocus() && !TextUtils.equals(address.text, url)) address.setText(url)
    }

    private fun updateNavigation() {
        back.isEnabled = page?.canGoBack() == true
        forward.isEnabled = page?.canGoForward() == true
        refresh.isEnabled = pageAddress != null
    }

    private inner class BrowserClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val unsupported = BrowserAddress.navigationUri(request.url.toString()) == null
            if (unsupported && request.isForMainFrame) showStatus("This link requires a valid HTTPS address.")
            return unsupported
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            when (request.url.scheme) {
                "http", "file", "content" -> return emptyResponse()
            }
            return if (blocking && rules.blocks(request.url.host, request.isForMainFrame)) emptyResponse() else null
        }

        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
            if (view === page) startLoading(url)
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (view !== page) return
            pageReady = !loadingFailed && view.url == url && BrowserAddress.httpsOrigin(url) != null
            if (loadingProgress.finish(url, view.url, pageAddress)) renderLoadingProgress()
            else reconcileLoadingProgress(view)
            updateNavigation()
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            if (view !== page) return
            if (url != pageAddress) sharing.invalidate()
            updateAddress(url)
            reconcileLoadingProgress(view)
            updateNavigation()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (view === page && request.isForMainFrame) failLoading("Page could not load. Try reloading.")
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
            if (view === page && request.isForMainFrame) showStatus("Page returned HTTP ${errorResponse.statusCode}.")
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (view === page) {
                dispose()
                failLoading("The page closed. Try reloading.")
            }
            return true
        }
    }

    private fun emptyResponse() = WebResourceResponse(
        "text/plain", "UTF-8", 204, "No Content", emptyMap(), ByteArrayInputStream(EMPTY_BODY),
    )

    private companion object {
        val EMPTY_BODY = ByteArray(0)
    }
}

/** Loading-bar state only; page readiness and sharing authorization remain with the WebView callbacks. */
internal class BrowserLoadingProgress {
    var isLoading = false
        private set
    var value = 0
        private set

    fun start() {
        isLoading = true
        value = 0
    }

    fun update(progress: Int, currentProgress: Int, currentUrl: String?, acceptedAddress: String?): Boolean {
        // History changes can leave onPageFinished naming the previous document address.
        // A queued 100% callback alone is insufficient: check the current WebView snapshot too.
        if (!isLoading || progress != currentProgress || currentUrl == null || currentUrl != acceptedAddress) return false
        value = progress.coerceIn(0, 100)
        if (progress == 100) end()
        return true
    }

    fun reconcile(currentProgress: Int, currentUrl: String?, acceptedAddress: String?): Boolean =
        update(currentProgress, currentProgress, currentUrl, acceptedAddress)

    fun finish(finishedUrl: String, currentUrl: String?, acceptedAddress: String?): Boolean {
        if (!isLoading || finishedUrl != currentUrl || finishedUrl != acceptedAddress) return false
        end()
        return true
    }

    fun end() { isLoading = false }
}

private class BrowserControlsRow(
    context: Context,
    private val primary: View,
    private val secondary: View,
) : LinearLayout(context) {
    init {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        addView(primary, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(secondary, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val arranged = if (secondary.visibility == GONE || MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            HORIZONTAL
        } else {
            val available = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
            val width = MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST)
            val height = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            primary.measure(width, height)
            secondary.measure(width, height)
            if (primary.measuredWidth + secondary.measuredWidth <= available) HORIZONTAL else VERTICAL
        }
        if (orientation != arranged) orientation = arranged
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
