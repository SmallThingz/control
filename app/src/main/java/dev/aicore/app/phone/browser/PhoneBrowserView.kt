package dev.aicore.app.phone.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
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
import android.widget.PopupWindow
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import dev.aicore.app.phone.PhoneStyle
import java.io.ByteArrayInputStream
import org.json.JSONObject
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeLinearProgress
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeMaterialSwitchPalette
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.components.NativeTextField

internal class PhoneBrowserView(
    context: Context,
    private val style: PhoneStyle,
    onBackToRc: () -> Unit,
    private val onTabCountChanged: () -> Unit = {},
) : LinearLayout(context) {
    private val controls = style.componentPalette
    private val preferences = context.getSharedPreferences("phone_browser", Context.MODE_PRIVATE)
    private val rules = BrowserAdRules()
    @Volatile private var blocking = preferences.getBoolean("block_ads", true)
    private class Tab {
        var page: WebView? = null
        var pageAddress: String? = null
        var title: String? = null
        var status: String? = null
        val loadingProgress = BrowserLoadingProgress()
        var loadingFailed = false
        var pageReady = false
        var reloadForShields = false
        val addressBinding = BrowserAddressBinding()
        var restoredDraft = false
        var savedAddress: BrowserAddressBinding.Snapshot? = null
    }

    private var activeTab = Tab()
    private val tabs = mutableListOf(activeTab)
    private val page get() = activeTab.page
    private var popup: PopupWindow? = null
    private var openDebuggingOnFocus = false
    private var pendingAddressKeyboard: Boolean? = null
    private var browserForeground = false
    private var resumedPage: WebView? = null
    var onBrowserDebugging: (() -> Unit)? = null
    private val pageContainer = FrameLayout(context)
    private val returnToRc = icon(BrowserSymbol.BACK, "Back to Remote Control") {
        if (address.hasFocus()) requestFocus()
        hideAddressKeyboard()
        onBackToRc()
    }
    private val shields = icon(BrowserSymbol.SHIELD, "Shields") { showShields() }
    private val tabSelector = icon(BrowserSymbol.TABS, "Tabs") { showTabs() }
    private val menu = icon(BrowserSymbol.MENU, "Browser menu") { showNavigationMenu() }
    private val address: NativeTextField = style.input().apply {
        hint = "Web address"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setSingleLine(true)
        setSelectAllOnFocus(true)
        textDirection = View.TEXT_DIRECTION_LTR
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        isSaveEnabled = false
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setOnFocusChangeListener { _, focused ->
            sharing.invalidate()
            if (!focused) syncCommittedAddress()
        }
        setOnScrollChangeListener { _, x, _, _, _ -> if (x != 0) alignCommittedAddress() }
        setOnEditorActionListener { _, action, event ->
            if (event != null) {
                if (event.keyCode != KeyEvent.KEYCODE_ENTER && event.keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    return@setOnEditorActionListener false
                }
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) navigate(text.toString())
            } else if (action == EditorInfo.IME_ACTION_GO) {
                navigate(text.toString())
            } else {
                return@setOnEditorActionListener false
            }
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
    private var cdpInvalidation: (() -> Unit)? = null
    private val sharing = BrowserSharing(
        this, { page?.takeIf {
            activeTab.pageReady && canPresentPage() && popup == null && !address.hasFocus() &&
                !activeTab.addressBinding.isDraft(address.text, activeTab.restoredDraft)
        } },
        { blocking }, ::navigate,
    )

    val canEnableCdp: Boolean get() = tabs.size == 1

    data class RecreationState(val tabs: List<TabState>, val activeIndex: Int)

    data class TabState(
        val address: BrowserAddressBinding.Snapshot?,
        val pageUrl: String?,
        val title: String?,
        val hadPage: Boolean,
        val history: Bundle?,
    )

    init {
        orientation = VERTICAL
        setBackgroundColor(controls.surface)
        isFocusableInTouchMode = true
        addView(toolbar().apply {
            addView(returnToRc)
            addView(address, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(shields)
            addView(tabSelector)
            addView(menu)
        })
        addView(progress, LayoutParams(LayoutParams.MATCH_PARENT, dp(3)))
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(pageContainer, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        updateShields()
        updateTabSelector()
        requestFocus()
    }

    fun captureForRecreation(): RecreationState {
        saveAddress()
        return RecreationState(tabs.map { tab ->
            val saved = tab.page?.let(::saveHistory)
            val currentUrl = saved?.first ?: BrowserAddress.restorableUrl(tab.pageAddress)
            TabState(tab.savedAddress, currentUrl, tab.title, tab.pageAddress != null || saved != null, saved?.second)
        }, tabs.indexOf(activeTab))
    }

    fun restoreAfterRecreation(state: RecreationState) {
        val restored = state.tabs.map { saved ->
            Tab().apply {
                pageAddress = saved.pageUrl
                title = saved.title
                savedAddress = saved.address
                val pageRestored = saved.history?.let { restoreHistory(this, it) } == true
                val addressTooLong = saved.address?.tooLong == true
                status = when {
                    saved.hadPage && !pageRestored && addressTooLong -> "Could not restore the page or address."
                    saved.hadPage && !pageRestored -> "Could not restore the page."
                    addressTooLong -> "The address was too long to restore."
                    else -> null
                }
            }
        }
        tabs.clear()
        tabs.addAll(restored)
        showTab(tabs[state.activeIndex])
        onTabCountChanged()
    }

    private fun saveAddress() {
        activeTab.savedAddress = activeTab.addressBinding.capture(
            address.text, address.hasFocus(), activeTab.restoredDraft, address.selectionStart, address.selectionEnd,
        )
    }

    private fun showTab(tab: Tab) {
        val saved = tab.savedAddress
        val wasEditingAddress = address.hasFocus()
        sharing.invalidate()
        requestFocus()
        pageContainer.removeAllViews()
        activeTab = tab
        tab.page?.let(::attachPage)
        syncPageLifecycle()
        val url = tab.pageAddress.orEmpty()
        val text = saved?.restoredText(tab.pageAddress) ?: url
        bindAddress(url)
        tab.restoredDraft = saved?.draft == true && text != url
        if (tab.restoredDraft) address.setText(text)
        if (saved?.focused == true) address.requestFocus()
        else if (wasEditingAddress) requestAddressKeyboard(visible = false)
        saved?.selectionIn(text)?.let { (start, end) -> address.setSelection(start, end) }
        alignCommittedAddress()
        renderStatus()
        renderLoadingProgress()
        updateTabSelector()
        if (tab.reloadForShields) {
            tab.reloadForShields = false
            reload(explicitNavigation = false)
        }
    }

    private fun switchTo(tab: Tab) {
        if (tab === activeTab) return
        saveAddress()
        showTab(tab)
    }

    private fun newTab() {
        invalidateCdpPage()
        val tab = Tab()
        tabs.add(tab)
        switchTo(tab)
        address.requestFocus()
        requestAddressKeyboard(visible = true)
        onTabCountChanged()
    }

    private fun closeTab(tab: Tab) {
        invalidateCdpPage()
        val index = tabs.indexOf(tab)
        tabs.removeAt(index)
        if (tabs.isEmpty()) tabs.add(Tab())
        if (tab === activeTab) showTab(tabs[minOf(index, tabs.lastIndex)])
        destroyPage(tab)
        updateTabSelector()
        onTabCountChanged()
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

    private fun restoreHistory(tab: Tab, state: Bundle): Boolean {
        val web = createPage(tab) ?: return false
        val currentUrl = try {
            web.restoreState(state)?.let(::restorableHistoryUrl)
        } catch (_: RuntimeException) {
            null
        }
        if (currentUrl == null) {
            destroyPage(tab)
            return false
        }
        updateAddress(tab, currentUrl)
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
        activeTab.pageAddress = url
        activeTab.restoredDraft = false
        // Same-document history does not pass through onPageStarted.
        if (activeTab.status == INVALID_ADDRESS_NOTICE) showStatus(null)
        // Write the accepted URL before the synchronous blur handler can see the old edit.
        bindAddress(url)
        if (address.hasFocus()) requestFocus()
        hideAddressKeyboard()
    }

    private fun requestAddressKeyboard(visible: Boolean) {
        pendingAddressKeyboard = visible
        applyAddressKeyboardWhenFocused()
    }

    private fun applyAddressKeyboardWhenFocused() {
        if (!hasWindowFocus() || pendingAddressKeyboard == null) return
        // Wait for focus to settle after the tab picker closes and the editor is selected.
        post {
            if (!hasWindowFocus() || !canPresentPage()) return@post
            val visible = pendingAddressKeyboard ?: return@post
            pendingAddressKeyboard = null
            if (!visible) {
                if (!address.hasFocus()) hideAddressKeyboard()
            } else if (address.hasFocus()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    address.windowInsetsController?.show(WindowInsets.Type.ime())
                } else {
                    context.getSystemService(InputMethodManager::class.java)?.showSoftInput(address, InputMethodManager.SHOW_IMPLICIT)
                }
            }
        }
    }

    private fun hideAddressKeyboard() {
        // Moving focus to a toolbar button can leave the address keyboard open.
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
        startLoading(activeTab, url, explicitNavigation = true)
        web.loadUrl(url)
        return true
    }

    fun goBack(): Boolean {
        val web = page?.takeIf { it.canGoBack() } ?: return false
        activeTab.pageAddress?.let(::acceptNavigationAddress)
        sharing.invalidate()
        web.goBack()
        return true
    }

    fun goForward(): Boolean {
        val web = page?.takeIf { it.canGoForward() } ?: return false
        activeTab.pageAddress?.let(::acceptNavigationAddress)
        sharing.invalidate()
        web.goForward()
        return true
    }

    fun reload(explicitNavigation: Boolean = true): Boolean {
        val url = activeTab.pageAddress ?: return false
        val web = page ?: return explicitNavigation && navigate(url)
        startLoading(activeTab, url, explicitNavigation)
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
        popup?.dismiss()
        sharing.invalidate()
        invalidateCdpPage()
        tabs.forEach(::destroyPage)
        for (button in listOf(returnToRc, shields, tabSelector, menu)) button.close()
    }

    private fun destroyPage(tab: Tab) {
        tab.loadingProgress.end()
        val web = tab.page ?: return
        tab.page = null
        tab.pageReady = false
        if (resumedPage === web) resumedPage = null
        if (web.parent === pageContainer) pageContainer.removeView(web)
        web.destroy()
    }

    fun prepareCdpPage(onInvalidated: () -> Unit): Boolean {
        // WebView debugging is process-wide, including detached background tabs.
        if (!canEnableCdp || !canPresentPage() || cdpInvalidation != null) return false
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
        suspendBrowser()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) applyAddressKeyboardWhenFocused()
        if (hasWindowFocus && openDebuggingOnFocus) {
            openDebuggingOnFocus = false
            if (isShown) onBrowserDebugging?.invoke()
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) syncPageLifecycle() else suspendBrowser()
    }

    fun setBrowserForeground(foreground: Boolean) {
        if (browserForeground == foreground) return
        browserForeground = foreground
        if (foreground) syncPageLifecycle() else suspendBrowser()
    }

    private fun canPresentPage() = browserForeground && isAttachedToWindow && isShown && windowVisibility == View.VISIBLE

    private fun syncPageLifecycle() {
        val visiblePage = page.takeIf { canPresentPage() }
        if (visiblePage === resumedPage) return
        pauseVisiblePage()
        resumedPage = visiblePage
        visiblePage?.onResume()
    }

    private fun pauseVisiblePage() {
        resumedPage?.onPause()
        resumedPage = null
    }

    private fun suspendBrowser() {
        pendingAddressKeyboard = null
        openDebuggingOnFocus = false
        popup?.dismiss()
        invalidateCdpPage()
        sharing.invalidate()
        pauseVisiblePage()
    }

    private fun updateShields() {
        shields.isSelected = blocking
        ViewCompat.setStateDescription(shields, if (blocking) "Ad blocking on" else "Ad blocking off")
        shields.setLeadingIcon(BrowserIcon(if (blocking) BrowserSymbol.SHIELD_ON else BrowserSymbol.SHIELD, dp(24)))
        style.bindButton(shields, true, label = "")
    }

    private fun updateTabSelector() {
        val count = tabs.size
        ViewCompat.setStateDescription(tabSelector, if (count == 1) "1 tab" else "$count tabs")
    }

    private fun showShields() {
        val colors = NativeMaterialSwitchPalette(
            controls.raised, controls.content, controls.accent, controls.onAccent, controls.outline, controls.selection,
        )
        lateinit var toggle: NativeToggleRow
        val density = resources.displayMetrics.density
        toggle = NativeToggleRow(
            context, style.text("Block ads"), null, NativeMaterialSwitchView(context, colors, blocking),
        ) { enabled ->
            blocking = enabled
            preferences.edit().putBoolean("block_ads", enabled).apply()
            for (tab in tabs) {
                if (tab !== activeTab && tab.page != null) tab.reloadForShields = true
            }
            updateShields()
            toggle.bindToggle(blocking, true, density, controls.content, colors)
            reload(explicitNavigation = false)
        }.apply { bindToggle(blocking, true, density, controls.content, colors) }
        showPanel(shields, "Shields", { toggle.close() }) {
            addRow(toggle, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    private fun showNavigationMenu() {
        val actions = mutableListOf(
            panelAction("Back", page?.canGoBack() == true) { goBack() },
            panelAction("Forward", page?.canGoForward() == true) { goForward() },
            panelAction("Reload", activeTab.pageAddress != null) { reload() },
        )
        if (onBrowserDebugging != null) {
            actions += panelAction("Browser debugging", canEnableCdp) {
                if (hasWindowFocus()) onBrowserDebugging?.invoke() else openDebuggingOnFocus = true
            }
        }
        showPanel(menu, "Browser menu", { actions.forEach { it.close() } }) {
            actions.forEach { addAction(it) }
        }
    }

    private fun showTabs() {
        val buttons = mutableListOf<NativeMaterialButtonView>()
        showPanel(tabSelector, "Tabs", { buttons.forEach { it.close() } }) {
            addAction(panelAction("New tab") { newTab() }.also(buttons::add))
            tabs.forEachIndexed { index, tab ->
                val origin = tab.pageAddress?.let(BrowserAddress::httpsOrigin)
                val label = tab.title?.takeIf { it.isNotBlank() } ?: origin ?: "New tab"
                val select = style.button(label, primary = tab === activeTab) {
                    popup?.dismiss()
                    switchTo(tab)
                }.apply {
                    isSelected = tab === activeTab
                    contentDescription = "Tab ${index + 1}, $label"
                    if (isSelected) ViewCompat.setStateDescription(this, "Current tab")
                }
                val close = icon(BrowserSymbol.CLOSE, "Close tab ${index + 1}") {
                    popup?.dismiss()
                    closeTab(tab)
                }
                buttons.add(select)
                buttons.add(close)
                addRow(toolbar().apply {
                    addView(select, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                    addView(close)
                }, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    dividerTop = true
                })
            }
        }
    }

    private fun panelAction(label: String, enabled: Boolean = true, action: () -> Unit) = style.button(label) {
        popup?.dismiss()
        action()
    }.apply { style.bindButton(this, enabled) }

    private fun NativeGroupLayout.addAction(button: NativeMaterialButtonView) {
        addRow(button, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun showPanel(anchor: View, title: String, dispose: () -> Unit, fill: NativeGroupLayout.() -> Unit) {
        popup?.dismiss()
        sharing.invalidate()
        val group = NativeGroupLayout(context, cornerRadiusDp = 12f).apply {
            setPaletteImmediately(controls.raised, controls.outline)
            fill()
        }
        val content = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            ViewCompat.setAccessibilityPaneTitle(this, title)
            addView(group, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val panel = PopupWindow(content, minOf(width, dp(300)), LayoutParams.WRAP_CONTENT, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(8).toFloat()
            isOutsideTouchable = true
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            setOnDismissListener {
                dispose()
                popup = null
            }
        }
        popup = panel
        panel.showAsDropDown(anchor, 0, 0, Gravity.END)
    }

    private fun toolbar() = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(4), 0, dp(4), 0)
    }

    private fun icon(symbol: BrowserSymbol, label: String, action: () -> Unit) =
        style.icon(BrowserIcon(symbol, dp(24)), label, action)

    private fun dp(value: Int) = style.dp(value)

    @SuppressLint("SetJavaScriptEnabled")
    private fun createPage(tab: Tab = activeTab): WebView? {
        val web = try {
            WebView.setWebContentsDebuggingEnabled(false)
            WebView(context)
        } catch (_: RuntimeException) {
            showStatus("Android WebView is unavailable.", tab)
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
        web.setOnScrollChangeListener { _, _, _, _, _ -> if (tab === activeTab) sharing.invalidate() }
        web.webViewClient = BrowserClient(tab)
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (view !== tab.page || tab.loadingFailed) return
                if (tab.loadingProgress.update(newProgress, view.progress, view.url, tab.pageAddress) && tab === activeTab) {
                    renderLoadingProgress()
                }
            }

            override fun onReceivedTitle(view: WebView, title: String) {
                if (view === tab.page) tab.title = title.take(200)
            }
        }
        tab.page = web
        if (tab === activeTab) attachPage(web)
        if (tab === activeTab && canPresentPage()) syncPageLifecycle() else web.onPause()
        return web
    }

    private fun attachPage(web: WebView) {
        pageContainer.addView(web, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun startLoading(tab: Tab, url: String, explicitNavigation: Boolean = false) {
        if (tab === activeTab) sharing.invalidate()
        tab.pageReady = false
        tab.loadingFailed = false
        showStatus(null, tab)
        if (explicitNavigation) acceptNavigationAddress(url) else updateAddress(tab, url)
        tab.loadingProgress.start()
        if (tab === activeTab) renderLoadingProgress()
    }

    private fun renderLoadingProgress() {
        val loadingProgress = activeTab.loadingProgress
        if (progress.progress != loadingProgress.value) progress.progress = loadingProgress.value
        progress.visibility = if (loadingProgress.isLoading) View.VISIBLE else View.INVISIBLE
    }

    private fun reconcileLoadingProgress(tab: Tab, web: WebView) {
        if (tab.loadingProgress.reconcile(web.progress, web.url, tab.pageAddress) && tab === activeTab) renderLoadingProgress()
    }

    private fun showStatus(message: String?, tab: Tab = activeTab) {
        tab.status = message
        if (tab === activeTab) renderStatus()
    }

    private fun renderStatus() {
        val message = activeTab.status
        status.text = message.orEmpty()
        status.visibility = if (message == null) View.GONE else View.VISIBLE
    }

    private fun failLoading(tab: Tab, message: String) {
        if (tab === activeTab) sharing.invalidate()
        tab.pageReady = false
        tab.loadingFailed = true
        tab.loadingProgress.end()
        if (tab === activeTab) renderLoadingProgress()
        showStatus(message, tab)
    }

    private fun updateAddress(tab: Tab, url: String) {
        if (BrowserAddress.navigationUri(url) == null) return
        tab.pageAddress = url
        if (tab === activeTab) syncCommittedAddress()
    }

    private fun bindAddress(url: String) = showBoundAddress(activeTab.addressBinding.bind(url))

    private fun syncCommittedAddress() {
        val url = activeTab.pageAddress ?: return
        val text = activeTab.addressBinding.bindFromPage(url, address.text, address.hasFocus(), activeTab.restoredDraft) ?: return
        showBoundAddress(text)
    }

    private fun showBoundAddress(text: String) {
        if (!TextUtils.equals(address.text, text)) address.setText(text)
        alignCommittedAddress()
    }

    private fun alignCommittedAddress() {
        val committed = activeTab.pageAddress ?: return
        // TextView can scroll to the old selection during layout, even after navigation removed focus.
        // Keep the origin visible in the passive LTR field without changing its text or selection.
        if (address.scrollX != 0 && !address.hasFocus() && !activeTab.restoredDraft && TextUtils.equals(address.text, committed)) {
            address.scrollTo(0, address.scrollY)
        }
    }

    private inner class BrowserClient(private val tab: Tab) : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val unsupported = BrowserAddress.navigationUri(request.url.toString()) == null
            if (view !== tab.page || !request.isForMainFrame) return unsupported
            if (unsupported) showStatus("This link requires a valid HTTPS address.", tab)
            if (!unsupported && tab === activeTab && request.hasGesture()) {
                tab.pageAddress?.let(::acceptNavigationAddress)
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
            if (view === tab.page) startLoading(tab, url)
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (view !== tab.page) return
            tab.pageReady = !tab.loadingFailed && view.url == url && BrowserAddress.httpsOrigin(url) != null
            if (tab.loadingProgress.finish(url, view.url, tab.pageAddress)) {
                if (tab === activeTab) renderLoadingProgress()
            } else {
                reconcileLoadingProgress(tab, view)
            }
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            if (view !== tab.page) return
            if (tab === activeTab && url != tab.pageAddress) sharing.invalidate()
            updateAddress(tab, url)
            reconcileLoadingProgress(tab, view)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (view === tab.page && request.isForMainFrame) failLoading(tab, "Page could not load. Try reloading.")
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
            if (view === tab.page && request.isForMainFrame) showStatus("Page returned HTTP ${errorResponse.statusCode}.", tab)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (view === tab.page) {
                if (tab === activeTab) invalidateCdpPage()
                destroyPage(tab)
                failLoading(tab, "The page closed. Try reloading.")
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
