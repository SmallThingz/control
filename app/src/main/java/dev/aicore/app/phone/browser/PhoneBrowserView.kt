package dev.aicore.app.phone.browser

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebBackForwardList
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Switch
import androidx.core.view.ViewCompat
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneStyle
import java.io.ByteArrayInputStream
import org.json.JSONObject
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeLinearProgress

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
    private val sessionControls = style.icon(R.drawable.rc_session_controls, "Show session controls", onShowSessionControls).apply {
        ViewCompat.setStateDescription(this, "Collapsed")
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
        setOnFocusChangeListener { _, focused -> if (!focused) syncCommittedAddress() }
        setOnScrollChangeListener { _, x, _, _, _ -> if (x != 0) alignCommittedAddress() }
        setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (action != EditorInfo.IME_ACTION_GO && !enter) return@setOnEditorActionListener false
            navigate(text.toString())
            true
        }
    }
    private val progress = NativeLinearProgress(context, controls.accent, controls.outline, gapDp = 0f).apply {
        isIndeterminate = false
        max = 100
        applyAppearance(roundedEnds = false, showStopMarker = false)
        visibility = View.INVISIBLE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val status = style.text().apply {
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setBackgroundColor(controls.raised)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
    }
    private var pageAddress: String? = null
    private val loadingProgress = BrowserLoadingProgress()
    private var loadingFailed = false
    private var pageReady = false
    private val addressBinding = BrowserAddressBinding()
    private var restoredDraft = false
    private var cdpInvalidation: (() -> Unit)? = null
    private val sharing = BrowserSharing(
        this, { page?.takeIf {
            pageReady && isAttachedToWindow && isShown && !address.hasFocus() && !addressBinding.isDraft(address.text, restoredDraft)
        } },
        { blocking }, ::navigate,
    )

    val canRestoreEmptyBrowser: Boolean
        get() = page == null && pageAddress == null && address.text.isNullOrEmpty()

    data class RecreationState(
        val address: BrowserAddressBinding.Snapshot?,
        val pageUrl: String?,
        val hadPage: Boolean,
        val history: Bundle?,
    )

    init {
        orientation = VERTICAL
        setBackgroundColor(controls.surface)
        isFocusableInTouchMode = true
        val close = icon(BrowserSymbol.CLOSE, "Close browser", onClose)
        val go = style.button("Go", primary = true) { navigate(address.text.toString()) }
        // The browser keeps the platform switch's thumb drag in addition to its row click.
        val blocker = Switch(context).apply {
            text = "Block ads"
            minHeight = dp(48)
            isFocusable = true
            setSingleLine(false)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(controls.content)
            setPaddingRelative(dp(8), 0, dp(8), 0)
            switchPadding = dp(8)
            val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = android.content.res.ColorStateList(states, intArrayOf(controls.outline, controls.accent, controls.muted))
            trackTintList = android.content.res.ColorStateList(states, intArrayOf(controls.outline, controls.accent, controls.outline))
            isChecked = blocking
            setOnCheckedChangeListener { _, enabled ->
                blocking = enabled
                preferences.edit().putBoolean("block_ads", enabled).apply()
                reload(explicitNavigation = false)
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
            addView(style.button("Exit", action = onExit).apply {
                contentDescription = "Exit Remote Control"
                tooltipText = contentDescription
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

    fun captureForRecreation(): RecreationState {
        val saved = page?.let(::saveHistory)
        val currentUrl = saved?.first ?: BrowserAddress.restorableUrl(pageAddress)
        val addressState = addressBinding.capture(
            address.text, address.hasFocus(), restoredDraft, address.selectionStart, address.selectionEnd,
        )
        return RecreationState(addressState, currentUrl, pageAddress != null || saved != null, saved?.second)
    }

    fun restoreAfterRecreation(state: RecreationState) {
        state.pageUrl?.let(::updateAddress)
        state.address?.let { saved ->
            val text = saved.restoredText(state.pageUrl) ?: return@let
            restoredDraft = saved.draft && text != state.pageUrl.orEmpty()
            if (saved.draft) address.setText(text) else bindAddress(text)
            if (saved.focused) address.requestFocus()
            saved.selectionIn(text)?.let { (start, end) -> address.setSelection(start, end) }
        }
        val pageRestored = state.history?.let(::restoreHistory) == true
        if (!pageRestored) state.pageUrl?.let(::updateAddress)
        updateNavigation()
        val addressTooLong = state.address?.tooLong == true
        when {
            state.hadPage && !pageRestored && addressTooLong -> showStatus("Could not restore the page or address.")
            state.hadPage && !pageRestored -> showStatus("Could not restore the page.")
            addressTooLong -> showStatus("The address was too long to restore.")
        }
    }

    private fun saveHistory(web: WebView): Pair<String, Bundle>? {
        val state = Bundle()
        return try {
            val history = web.saveState(state) ?: return null
            val url = restorableHistoryUrl(history) ?: return null
            val parcel = Parcel.obtain()
            try {
                parcel.writeBundle(state)
                if (parcel.dataSize() <= MAX_RETAINED_HISTORY_BYTES) url to state else null
            } finally {
                parcel.recycle()
            }
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun restoreHistory(state: Bundle): Boolean {
        val web = createPage() ?: return false
        val currentUrl = try {
            web.restoreState(state)?.let(::restorableHistoryUrl)
        } catch (_: RuntimeException) {
            null
        }
        if (currentUrl == null) {
            dispose()
            return false
        }
        updateAddress(currentUrl)
        return true
    }

    private fun restorableHistoryUrl(history: WebBackForwardList): String? {
        val url = BrowserAddress.restorableUrl(history.currentItem?.url) ?: return null
        for (index in 0 until history.size) {
            val item = history.getItemAtIndex(index) ?: return null
            if (BrowserAddress.restorableUrl(item.url) == null || BrowserAddress.restorableUrl(item.originalUrl) == null) return null
        }
        return url
    }

    private fun acceptNavigationAddress(url: String) {
        pageAddress = url
        restoredDraft = false
        // Same-document history does not pass through onPageStarted.
        if (TextUtils.equals(status.text, INVALID_ADDRESS_NOTICE)) status.visibility = View.GONE
        // Write the accepted URL before the synchronous blur handler can see the old edit.
        bindAddress(url)
        if (address.hasFocus()) requestFocus()
        // Tab can leave the address keyboard open after focus moves to a toolbar button.
        val token = windowToken ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowInsetsController?.hide(WindowInsets.Type.ime())
        } else {
            context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(token, 0)
        }
    }

    fun navigate(input: String): Boolean {
        val url = BrowserAddress.fromInput(input)
        if (url == null) {
            showStatus(INVALID_ADDRESS_NOTICE)
            return false
        }
        val web = page ?: createPage() ?: return false
        startLoading(url, explicitNavigation = true)
        web.loadUrl(url)
        return true
    }

    fun goBack(): Boolean {
        val web = page?.takeIf { it.canGoBack() } ?: return false
        pageAddress?.let(::acceptNavigationAddress)
        sharing.invalidate()
        web.goBack()
        return true
    }

    fun goForward(): Boolean {
        val web = page?.takeIf { it.canGoForward() } ?: return false
        pageAddress?.let(::acceptNavigationAddress)
        sharing.invalidate()
        web.goForward()
        return true
    }

    fun reload(explicitNavigation: Boolean = true): Boolean {
        val url = pageAddress ?: return false
        val web = page ?: return explicitNavigation && navigate(url)
        startLoading(url, explicitNavigation)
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

    fun requestVisibleSnapshot(onResult: (String, JSONObject?) -> Unit) = sharing.requestSnapshot(onResult)

    fun requestFollowLink(ref: String, onResult: (String) -> Unit) = sharing.requestFollowLink(ref, onResult)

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
        style.icon(BrowserIcon(symbol, dp(24)), label, action)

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
        web.isSaveEnabled = false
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

    private fun startLoading(url: String, explicitNavigation: Boolean = false) {
        sharing.invalidate()
        pageReady = false
        loadingFailed = false
        status.visibility = View.GONE
        if (explicitNavigation) acceptNavigationAddress(url) else updateAddress(url)
        loadingProgress.start()
        renderLoadingProgress()
        updateNavigation()
    }

    private fun renderLoadingProgress() {
        if (progress.progress != loadingProgress.value) progress.progress = loadingProgress.value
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
        syncCommittedAddress()
    }

    private fun bindAddress(url: String) = showBoundAddress(addressBinding.bind(url))

    private fun syncCommittedAddress() {
        val url = pageAddress ?: return
        val text = addressBinding.bindFromPage(url, address.text, address.hasFocus(), restoredDraft) ?: return
        showBoundAddress(text)
    }

    private fun showBoundAddress(text: String) {
        if (!TextUtils.equals(address.text, text)) address.setText(text)
        alignCommittedAddress()
    }

    private fun alignCommittedAddress() {
        val committed = pageAddress ?: return
        // TextView can scroll to the old selection during layout, even after Go removed focus.
        // Keep the origin visible in the passive LTR field without changing its text or selection.
        if (address.scrollX != 0 && !address.hasFocus() && !restoredDraft && TextUtils.equals(address.text, committed)) {
            address.scrollTo(0, address.scrollY)
        }
    }

    private fun updateNavigation() {
        style.bindButton(back, page?.canGoBack() == true)
        style.bindButton(forward, page?.canGoForward() == true)
        style.bindButton(refresh, pageAddress != null)
    }

    private inner class BrowserClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val unsupported = BrowserAddress.navigationUri(request.url.toString()) == null
            if (unsupported && request.isForMainFrame) showStatus("This link requires a valid HTTPS address.")
            if (!unsupported && view === page && request.isForMainFrame && request.hasGesture()) {
                pageAddress?.let(::acceptNavigationAddress)
            }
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
        const val INVALID_ADDRESS_NOTICE = "Enter a valid HTTPS address."
        const val MAX_RETAINED_HISTORY_BYTES = 256 * 1024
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
