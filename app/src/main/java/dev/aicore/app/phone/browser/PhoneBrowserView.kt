package dev.aicore.app.phone.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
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
import smallthingz.ui.components.NativeAnchoredMenuPanel
import smallthingz.ui.components.NativeDeterminateLinearProgress
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeTextField
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.text.NativeTypographyRole
import kotlin.math.roundToInt

internal class PhoneBrowserView(
    context: Context,
    private val style: PhoneStyle,
    private val onLastTabClosed: () -> Unit,
    private val onTabCountChanged: () -> Unit = {},
) : LinearLayout(context) {
    private val colors = style.colors
    private val controls = colors.pageControls
    private val density = style.textDensity.density
    private val preferences = context.getSharedPreferences("phone_browser", Context.MODE_PRIVATE)
    private val rules = BrowserAdRules()
    private val localHistory = BrowserHistory(preferences)
    private var cookiesAllowed = preferences.getBoolean("cookies_allowed", true)
    private var protectedMediaOrigins = preferences.getStringSet(BrowserProtectedMedia.ALLOWED_ORIGINS, emptySet())
        .orEmpty().toSet()
    @Volatile private var unblockedOrigins = preferences.getStringSet("unblocked_origins", emptySet()).orEmpty().toSet()
    @Volatile private var blocking = preferences.getBoolean("block_ads", true)
    private class Tab {
        var page: WebView? = null
        val protectedMediaGrants = mutableSetOf<String>()
        @Volatile var origin: String? = null
            private set
        var pageAddress: String? = null
            set(value) {
                field = value
                origin = value?.let(BrowserAddress::httpsOrigin)
            }
        var title: String? = null
        var status: String? = null
        val loadingProgress = BrowserLoadingProgress()
        var loadingOperation = 0L
        var loadingFailed = false
        var pageReady = false
        val addressBinding = BrowserAddressBinding()
        var restoredDraft = false
        var savedAddress: BrowserAddressBinding.Snapshot? = null
    }

    private var activeTab = Tab()
    private val tabs = mutableListOf(activeTab)
    private val page get() = activeTab.page
    private class BrowserPopup(val window: PopupWindow, val content: NativeAnchoredMenuPanel) {
        var afterDismiss: (() -> Unit)? = null
    }

    private var popup: BrowserPopup? = null
    private var tabOverview: BrowserTabOverview? = null
    private var tabSelectorHadFocus = false
    private var tabOverviewScrollY = 0
    private var nextLoadingOperation = 0L
    private val tabPreviews = object : LruCache<Tab, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: Tab, value: Bitmap) = value.allocationByteCount
    }
    private var openDebuggingOnFocus = false
    private var addressKeyboardHidePending = false
    private var browserForeground = false
    private var resumedPage: WebView? = null
    var onBrowserDebugging: (() -> Unit)? = null
    private val pageContainer = FrameLayout(context)
    private var startPage: View? = null
    private val tabSelector = icon(BrowserSymbol.TABS, "Tabs") { showTabs() }
    private val menu = icon(BrowserSymbol.MENU, "Browser menu") { showNavigationMenu() }
    private val siteButton = icon(BrowserSymbol.WEB, "Site settings") { showSiteSettings() }
    private val browserToolbar = BrowserTabSwipeLayout(
        context,
        swipeDistance = { dp(56).toFloat() },
        canStart = ::canSwipeTabs,
        onSwipe = ::switchTabFromToolbar,
    )
    private val compactFieldStyle = style.appearance.compactField.style
    private val address = NativeTextField(context, controls, compactFieldStyle.copy(
        filled = false, startPaddingDp = 0f,
    )).apply {
        hint = "Search or enter address"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setSingleLine(true)
        setSelectAllOnFocus(true)
        textDirection = View.TEXT_DIRECTION_LTR
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        isSaveEnabled = false
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setOnFocusChangeListener { _, focused ->
            invalidateSharedPage()
            if (!focused) syncCommittedAddress()
            updateAddressGlyph()
        }
        setOnScrollChangeListener { _, x, _, _, _ -> if (x != 0) alignCommittedAddress() }
        setOnEditorActionListener { _, action, event ->
            if (event != null) {
                if (event.keyCode != KeyEvent.KEYCODE_ENTER && event.keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    return@setOnEditorActionListener false
                }
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) submitOmnibox(text.toString())
            } else if (action == EditorInfo.IME_ACTION_GO) {
                submitOmnibox(text.toString())
            } else {
                return@setOnEditorActionListener false
            }
            true
        }
    }
    private val progress = NativeDeterminateLinearProgress(context, colors.primary, controls.outline, density).apply {
        visibility = View.INVISIBLE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val status = style.text().apply {
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setBackgroundColor(controls.raised)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
    }
    private var debugFeedback: String? = null
    private var cdpInvalidation: (() -> Unit)? = null
    private lateinit var formControls: BrowserControls
    private val sharing = BrowserSharing(
        { page?.takeIf {
            activeTab.pageReady && canPresentPage() && popup == null && !address.hasFocus() &&
                !activeTab.addressBinding.isDraft(address.text, activeTab.restoredDraft)
        } },
        { blocksAds(activeTab.origin) }, ::navigate,
    )

    init {
        formControls = BrowserControls({ page?.takeIf {
            activeTab.pageReady && canPresentPage() && popup == null && !address.hasFocus() &&
                !activeTab.addressBinding.isDraft(address.text, activeTab.restoredDraft)
        } })
    }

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
        browserToolbar.addView(toolbar().apply {
            background = style.background(topBar = true)
            val sidePadding = (style.appearance.toolbars.centeredPaddingDp * density).roundToInt()
            setPaddingRelative(sidePadding, sidePadding, sidePadding, sidePadding)
            val omnibox = NativeGroupLayout(context, cornerRadiusDp = compactFieldStyle.radiusDp).apply {
                setRowOrientation(HORIZONTAL)
                setPaletteImmediately(controls.raised, Color.TRANSPARENT)
                addRow(siteButton, NativeGroupLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                addRow(address, NativeGroupLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
            addView(omnibox, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = sidePadding })
            addView(tabSelector)
            addView(menu)
        }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(browserToolbar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(progress, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(pageContainer, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        renderStartPage()
        updateTabSelector()
        updateAddressGlyph()
        requestFocus()
    }

    fun captureForRecreation(): RecreationState {
        if (tabOverview == null) saveAddress()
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
        invalidateSharedPage()
        if (tabOverview == null) requestFocus()
        pageContainer.removeAllViews()
        activeTab = tab
        tab.page?.let(::attachPage)
        renderStartPage()
        syncPageLifecycle()
        val url = tab.pageAddress.orEmpty()
        val text = saved?.restoredText(tab.pageAddress) ?: url
        bindAddress(url)
        tab.restoredDraft = saved?.draft == true && text != url
        if (tab.restoredDraft) address.setText(text)
        if (tabOverview == null && saved?.focused == true) address.requestFocus()
        else if (wasEditingAddress) {
            addressKeyboardHidePending = true
            applyAddressKeyboardHideWhenFocused()
        }
        saved?.selectionIn(text)?.let { (start, end) -> address.setSelection(start, end) }
        alignCommittedAddress()
        updateAddressGlyph()
        renderStatus()
        renderLoadingProgress()
        updateTabSelector()
    }

    private fun canSwipeTabs() =
        tabs.size > 1 && !address.hasFocus() && hasWindowFocus() && canPresentPage()

    private fun switchTabFromToolbar(direction: Int) {
        if (!hasWindowFocus() || !canPresentPage()) return
        val step = if (layoutDirection == LAYOUT_DIRECTION_RTL) direction else -direction
        val tab = tabs.getOrNull(tabs.indexOf(activeTab) + step) ?: return
        saveAddress()
        captureActiveTabPreview()
        showTab(tab)
    }

    private fun newTab() {
        if (tabOverview == null) return
        invalidateCdpPage()
        val tab = Tab()
        tabs.add(tab)
        openTabFromOverview(tab)
        onTabCountChanged()
    }

    private fun closeTab(tab: Tab) {
        val index = tabs.indexOf(tab)
        if (index < 0) return
        invalidateCdpPage()
        val selectedIndex = tabs.indexOf(activeTab)
        tabs.removeAt(index)
        val nextIndex = browserTabIndexAfterClose(selectedIndex, index, tabs.size)
        if (nextIndex == null) {
            invalidateSharedPage()
            if (address.hasFocus()) requestFocus()
            hideAddressKeyboard()
            destroyPage(tab)
            onLastTabClosed()
            return
        }
        val nextTab = tabs[nextIndex]
        if (nextTab !== activeTab) showTab(nextTab)
        destroyPage(tab)
        bindTabOverview()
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
        updateAddressGlyph()
        // Same-document history does not pass through onPageStarted.
        if (activeTab.status == INVALID_ADDRESS_NOTICE) showStatus(null)
        // Write the accepted URL before the synchronous blur handler can see the old edit.
        bindAddress(url)
        if (address.hasFocus()) requestFocus()
        hideAddressKeyboard()
    }

    private fun applyAddressKeyboardHideWhenFocused() {
        if (!hasWindowFocus() || !addressKeyboardHidePending) return
        // Wait for focus to settle after the tab picker closes.
        post {
            if (!hasWindowFocus() || !canPresentPage() || !addressKeyboardHidePending) return@post
            addressKeyboardHidePending = false
            if (!address.hasFocus()) hideAddressKeyboard()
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

    private fun submitOmnibox(input: String) {
        val url = BrowserAddress.fromOmnibox(input)
        if (url == null) showStatus(INVALID_ADDRESS_NOTICE) else openUrl(url)
    }

    fun navigate(input: String): Boolean {
        val url = BrowserAddress.fromInput(input)
        if (url == null) {
            showStatus(INVALID_ADDRESS_NOTICE)
            return false
        }
        return openUrl(url)
    }

    private fun openUrl(url: String): Boolean {
        if (tabOverview != null) openTabFromOverview(activeTab)
        val web = page ?: createPage() ?: return false
        startLoading(activeTab, url, explicitNavigation = true)
        web.loadUrl(url)
        return true
    }

    fun goBack(): Boolean {
        if (tabOverview != null) {
            returnFromTabOverview()
            return true
        }
        val web = page?.takeIf { it.canGoBack() } ?: return false
        activeTab.pageAddress?.let(::acceptNavigationAddress)
        invalidateSharedPage()
        web.goBack()
        return true
    }

    fun goForward(): Boolean {
        if (tabOverview != null) return false
        val web = page?.takeIf { it.canGoForward() } ?: return false
        activeTab.pageAddress?.let(::acceptNavigationAddress)
        invalidateSharedPage()
        web.goForward()
        return true
    }

    fun reload(explicitNavigation: Boolean = true): Boolean {
        if (tabOverview != null) return false
        val url = activeTab.pageAddress ?: return false
        val web = page ?: return explicitNavigation && navigate(url)
        startLoading(activeTab, url, explicitNavigation)
        web.reload()
        return true
    }

    fun scrollPage(direction: Int): Boolean {
        if (tabOverview != null) return false
        val web = page ?: return false
        return when (direction) {
            -1 -> web.pageUp(false)
            1 -> web.pageDown(false)
            else -> false
        }
    }

    fun dispose() {
        dismissPopup()
        removeTabOverview()
        tabPreviews.evictAll()
        invalidateSharedPage()
        invalidateCdpPage()
        tabs.forEach(::destroyPage)
        removeStartPage()
        for (button in listOf(tabSelector, menu, siteButton)) button.close()
    }

    private fun destroyPage(tab: Tab) {
        tabPreviews.remove(tab)
        tab.loadingProgress.end()
        updateTabOverview(tab)
        val web = tab.page ?: return
        tab.page = null
        tab.protectedMediaGrants.clear()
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

    fun invalidateSharedPage(): Boolean {
        sharing.invalidate()
        return if (::formControls.isInitialized) formControls.invalidate() else false
    }

    fun showDebugFeedback(message: String?, previous: String? = null) {
        if (previous != null && debugFeedback != previous) return
        debugFeedback = message
        renderStatus()
    }

    fun requestVisibleSnapshot(admitted: () -> Boolean, onResult: (String, JSONObject?) -> Unit) =
        sharing.requestSnapshot(admitted, onResult)

    fun requestFollowLink(ref: String, admitted: () -> Boolean, onResult: (String) -> Unit) =
        sharing.requestFollowLink(ref, admitted, onResult)

    fun requestBrowserControls(admitted: () -> Boolean, onResult: (String, JSONObject?) -> Unit) {
        invalidateSharedPage()
        formControls.snapshot(admitted, onResult)
    }

    fun requestBrowserControl(action: String, ref: String, text: String?, admitted: () -> Boolean,
        tryDispatchInput: () -> Boolean, onResult: (String) -> Unit) =
        formControls.act(action, ref, text, admitted, tryDispatchInput, onResult)


    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        invalidateSharedPage()
    }

    override fun onDetachedFromWindow() {
        suspendBrowser()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) applyAddressKeyboardHideWhenFocused()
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

    private fun canPresentPage() = tabOverview == null && browserForeground &&
        isAttachedToWindow && isShown && windowVisibility == View.VISIBLE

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
        addressKeyboardHidePending = false
        openDebuggingOnFocus = false
        dismissPopup()
        invalidateCdpPage()
        invalidateSharedPage()
        pauseVisiblePage()
    }

    private fun updateTabSelector() {
        val count = tabs.size
        ViewCompat.setStateDescription(tabSelector, if (count == 1) "1 tab" else "$count tabs")
    }

    private fun showNavigationMenu() {
        val navigation = listOf(
            menuIcon(BrowserSymbol.BACK, "Back", page?.canGoBack() == true) { goBack() },
            menuIcon(BrowserSymbol.FORWARD, "Forward", page?.canGoForward() == true) { goForward() },
            menuIcon(BrowserSymbol.REFRESH, "Reload", activeTab.pageAddress != null) { reload() },
            menuIcon(BrowserSymbol.CLOSE, "Close current tab", true) { closeTab(activeTab) },
        )
        lateinit var adBlocking: NativeToggleRow
        adBlocking = style.toggle("Block ads") { enabled ->
            val previouslyBlocked = blocksAds(activeTab.origin)
            blocking = enabled
            preferences.edit().putBoolean("block_ads", enabled).apply()
            style.bindToggle(adBlocking, blocking)
            reloadActiveForSettings { previouslyBlocked != blocksAds(it.origin) }
        }
        style.bindToggle(adBlocking, blocking)
        showPanel(menu, "Browser menu", {
            navigation.forEach { it.close() }
            adBlocking.close()
        }, maxWidthDp = 248) {
            addPanelRow(adBlocking)
            addPanelRow(toolbar().apply {
                for (button in navigation) addView(button, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            })
            addPanelRow(panelAction("History", BrowserSymbol.HISTORY, action = ::showHistory))
            if (onBrowserDebugging != null) {
                addPanelRow(panelAction("Browser debugging", enabled = canEnableCdp) {
                    if (hasWindowFocus()) onBrowserDebugging?.invoke() else openDebuggingOnFocus = true
                })
            }
        }
    }

    private fun menuIcon(symbol: BrowserSymbol, label: String, enabled: Boolean, action: () -> Unit) =
        icon(symbol, label) { runPanelAction(action) }.apply { style.bindButton(this, enabled, label = "") }

    private fun showTabs() {
        if (!canPresentPage() || !hasWindowFocus()) return
        dismissPopup()
        tabSelectorHadFocus = tabSelector.hasFocus()
        saveAddress()
        invalidateCdpPage()
        captureActiveTabPreview()
        invalidateSharedPage()
        if (address.hasFocus()) requestFocus()
        hideAddressKeyboard()
        val overview = BrowserTabOverview(context, style, onBack = ::returnFromTabOverview, onNewTab = ::newTab)
        tabOverview = overview
        browserToolbar.visibility = View.GONE
        pageContainer.visibility = View.GONE
        renderStatus()
        renderLoadingProgress()
        syncPageLifecycle()
        addView(overview, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        bindTabOverview()
        overview.restoreScrollPosition(tabOverviewScrollY)
        overview.focusBackAction()
    }

    private fun bindTabOverview() {
        val overview = tabOverview ?: return
        val allowPreviews = canUseTabPreviews()
        overview.bind(tabs.map { entry(it, allowPreviews) })
    }

    private fun updateTabOverview(tab: Tab) {
        val overview = tabOverview ?: return
        overview.update(entry(tab, canUseTabPreviews()))
    }

    private fun entry(tab: Tab, allowPreview: Boolean): BrowserTabOverview.Entry {
        val title = tab.title?.takeIf { it.isNotBlank() } ?: tab.origin ?: "New tab"
        return BrowserTabOverview.Entry(
            key = tab,
            title = title,
            origin = tab.origin?.takeUnless { it == title },
            hasPage = tab.pageAddress != null,
            preview = if (allowPreview) tabPreviews.get(tab) else null,
            current = tab === activeTab,
            select = { openTabFromOverview(tab) },
            close = { closeTab(tab) },
        )
    }

    private fun returnFromTabOverview() {
        val restoreOpener = tabSelectorHadFocus
        openTabFromOverview(activeTab)
        if (restoreOpener && tabOverview == null && !address.hasFocus()) tabSelector.requestFocus()
    }

    private fun openTabFromOverview(tab: Tab) {
        if (tabOverview == null || tab !in tabs) return
        removeTabOverview()
        showTab(tab)
    }

    private fun removeTabOverview() {
        val overview = tabOverview ?: return
        tabOverviewScrollY = overview.scrollPosition
        tabOverview = null
        tabSelectorHadFocus = false
        removeView(overview)
        overview.close()
        browserToolbar.visibility = View.VISIBLE
        pageContainer.visibility = View.VISIBLE
    }

    private fun canUseTabPreviews(): Boolean {
        val window = (context as? Activity)?.window ?: return false
        return window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0
    }

    private fun captureActiveTabPreview() {
        val web = page ?: return
        if (!canUseTabPreviews() || !activeTab.pageReady || web.url != activeTab.pageAddress ||
            !web.isShown || web.width == 0 || web.height == 0) return
        val scale = 256f / web.width
        val height = (web.height * scale).roundToInt().coerceIn(1, 160)
        val bitmap = Bitmap.createBitmap(256, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        try {
            canvas.scale(scale, scale)
            canvas.translate(-web.scrollX.toFloat(), -web.scrollY.toFloat())
            web.draw(canvas)
            if (bitmap.getPixel(0, 0) == Color.TRANSPARENT &&
                bitmap.getPixel(bitmap.width / 2, height / 2) == Color.TRANSPARENT &&
                bitmap.getPixel(bitmap.width - 1, height - 1) == Color.TRANSPARENT) {
                bitmap.recycle()
            } else {
                tabPreviews.put(activeTab, bitmap)
            }
        } catch (_: RuntimeException) {
            bitmap.recycle()
        }
    }

    private fun showHistory() {
        val entries = localHistory.recent()
        val clear = panelAction("Clear history", action = {
            confirmBrowserAction(menu, "Clear history?", "Remove the browser’s saved visits. Open tabs stay open.", "Clear history") {
                localHistory.clear()
                renderStartPage()
                showHistory()
            }
        })
        showPanel(menu, "History") {
            addPanelRow(panelHeading("History"))
            if (entries.isEmpty()) {
                addPanelRow(panelDetail("No saved visits yet."))
            } else {
                addPanelRow(clear)
                addPanelRow(browserList {
                    entries.forEachIndexed { index, entry ->
                        addPanelRow(historyEntry(entry) {
                            runPanelAction { openUrl(entry.url) }
                        }, divider = index > 0)
                    }
                }, inset = 4)
            }
        }
    }

    private fun blocksAds(origin: String?): Boolean = blocking && (origin == null || origin !in unblockedOrigins)

    private fun reloadActiveForSettings(affected: (Tab) -> Boolean = { true }) {
        if (affected(activeTab)) reload(explicitNavigation = false)
    }

    private fun showSiteSettings() {
        if (!canPresentPage()) return
        val origin = verifiedSiteOrigin()
        val toggles = mutableListOf<NativeToggleRow>()
        val siteShields = origin?.let { siteOrigin ->
            lateinit var site: NativeToggleRow
            site = style.toggle("Block ads on this site") { enabled ->
                unblockedOrigins = if (enabled) unblockedOrigins - siteOrigin else unblockedOrigins + siteOrigin
                preferences.edit().putStringSet("unblocked_origins", unblockedOrigins).apply()
                style.bindToggle(site, blocksAds(siteOrigin), enabled = blocking)
                reloadActiveForSettings { it.origin == siteOrigin }
            }.also(toggles::add)
            style.bindToggle(site, blocksAds(siteOrigin), enabled = blocking)
            site
        }
        lateinit var cookies: NativeToggleRow
        cookies = style.toggle("Allow site cookies") { enabled ->
            if (runCatching { CookieManager.getInstance().setAcceptCookie(enabled) }.isFailure) {
                showStatus("Android WebView cookies are unavailable.")
                return@toggle
            }
            cookiesAllowed = enabled
            preferences.edit().putBoolean("cookies_allowed", enabled).apply()
            style.bindToggle(cookies, cookiesAllowed)
            reloadActiveForSettings()
        }.also(toggles::add)
        style.bindToggle(cookies, cookiesAllowed)
        val protectedMedia = origin?.let { site ->
            style.toggle("Allow protected media on this site") { allowed ->
                setProtectedMedia(site, allowed)
            }.also { toggle ->
                style.bindToggle(toggle, site in protectedMediaOrigins)
                toggles.add(toggle)
            }
        }
        val clear = panelAction("Clear session cookies") {
            confirmBrowserAction(siteButton, "Clear session cookies?", "This applies to all sites in the RC browser. Some sites may sign you out.", "Clear cookies", ::clearSessionCookies)
        }
        showPanel(siteButton, "Site settings", { toggles.forEach { it.close() } }) {
            addPanelRow(panelHeading("Site settings"))
            origin?.let { addPanelRow(panelDetail(it)) }
            siteShields?.let { addPanelRow(it, divider = true) }
            addPanelRow(cookies, divider = true)
            addPanelRow(panelDetail("Cookie controls apply to all tabs. Third-party cookies are blocked."))
            addPanelRow(clear, divider = true)
            addPanelRow(panelHeading("Site permissions"), divider = true)
            if (protectedMedia != null) {
                addPanelRow(protectedMedia)
                addPanelRow(panelDetail("Allows this site to use Android’s protected media identifier to request a playback license."))
            } else {
                addPanelRow(panelDetail("Open a site to manage its protected media permission."))
            }
            addPanelRow(panelDetail("Camera · Blocked\nMicrophone · Blocked\nLocation · Blocked"))
        }
    }

    private fun setProtectedMedia(origin: String, allowed: Boolean) {
        dismissPopup()
        invalidateSharedPage()
        protectedMediaOrigins = if (allowed) protectedMediaOrigins + origin else protectedMediaOrigins - origin
        preferences.edit().putStringSet(BrowserProtectedMedia.ALLOWED_ORIGINS, protectedMediaOrigins).apply()
        if (allowed) {
            showStatus("Protected media allowed. Reload the page to retry playback.")
            return
        }
        // Android's grant belongs to the WebView. Retire any instance that received it,
        // even if the tab has since navigated to a different origin.
        for (tab in tabs.filter { origin in it.protectedMediaGrants }) {
            val saved = tab.page?.let(::saveHistory)
            val url = tab.pageAddress
            if (tab === activeTab) invalidateCdpPage()
            destroyPage(tab)
            if (saved?.let { restoreHistory(tab, it.second) } != true && url != null) {
                createPage(tab)?.let { web ->
                    startLoading(tab, url)
                    web.loadUrl(url)
                }
            }
        }
        showStatus("Protected media blocked for this site.")
    }

    private fun clearSessionCookies() {
        invalidateSharedPage()
        runCatching {
            CookieManager.getInstance().removeSessionCookies { removed ->
                if (canPresentPage()) showStatus(if (removed) "Session cookies cleared." else "No session cookies to clear.")
            }
        }.onFailure { showStatus("Android WebView cookies are unavailable.") }
    }

    private fun confirmBrowserAction(anchor: View, title: String, detail: String, label: String, action: () -> Unit) {
        val cancel = panelAction("Cancel") {}
        val confirm = panelAction(label, action = action).apply { filterTouchesWhenObscured = true }
        showPanel(anchor, title) {
            addPanelRow(panelHeading(title))
            addPanelRow(panelDetail(detail))
            addPanelRow(cancel, divider = true)
            addPanelRow(confirm, divider = true)
        }
    }

    private fun panelHeading(title: String) = style.text(title, heading = true).apply {
        setPaddingRelative(dp(16), dp(14), dp(16), dp(4))
    }

    private fun panelDetail(detail: String) = style.text(detail, secondary = true).apply {
        setPaddingRelative(dp(16), dp(4), dp(16), dp(10))
    }

    private fun panelAction(
        label: String,
        symbol: BrowserSymbol? = null,
        enabled: Boolean = true,
        action: () -> Unit,
    ) = browserEntry(label, null, symbol) { runPanelAction(action) }.apply { isEnabled = enabled }

    private fun NativeGroupLayout.addPanelRow(
        row: View, divider: Boolean = false, inset: Int = 0, width: Int = LayoutParams.MATCH_PARENT,
    ) {
        addRow(row, NativeGroupLayout.LayoutParams(width, LayoutParams.WRAP_CONTENT).apply {
            dividerTop = divider
            setMargins(dp(inset), dp(inset), dp(inset), dp(inset))
        })
    }

    private fun browserList(fill: NativeGroupLayout.() -> Unit) = style.settingsGroup().apply(fill)

    private fun browserEntry(title: String, detail: String?, symbol: BrowserSymbol?, action: () -> Unit) =
        NativeSettingsRow(context, style.settingsSelectionPalette).apply {
            bind(title, detail, symbol?.let { context.getDrawable(it.drawable) }, onClick = action)
            titleView.maxLines = 2
            titleView.ellipsize = TextUtils.TruncateAt.END
            detailView.maxLines = 1
            detailView.ellipsize = TextUtils.TruncateAt.END
        }

    private fun renderStartPage() {
        removeStartPage()
        if (activeTab.page != null || activeTab.pageAddress != null) return
        val recent = localHistory.recent(4)
        val column = LinearLayout(context).apply {
            orientation = VERTICAL
            setPaddingRelative(dp(16), dp(36), dp(16), dp(24))
            addView(style.text("New tab", heading = true, role = NativeTypographyRole.DISPLAY_SMALL).apply {
                setPaddingRelative(dp(16), 0, dp(16), dp(8))
            })
            if (recent.isNotEmpty()) {
                addView(panelHeading("Recent visits"), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(12)
                })
            }
            addView(browserList {
                recent.forEachIndexed { index, entry ->
                    addPanelRow(historyEntry(entry) { openUrl(entry.url) }, divider = index > 0)
                }
                val history = if (recent.isEmpty()) browserEntry("History", "No saved visits yet.", BrowserSymbol.HISTORY, ::showHistory)
                    else browserEntry("View all history", null, BrowserSymbol.HISTORY, ::showHistory)
                addPanelRow(history, divider = recent.isNotEmpty())
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                if (recent.isEmpty()) topMargin = dp(12)
            })
        }
        val scroll = ScrollView(context).apply {
            background = style.background()
            addView(column, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        startPage = scroll
        pageContainer.addView(scroll, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun historyEntry(entry: BrowserHistory.Entry, action: () -> Unit) =
        browserEntry(entry.label, entry.origin.takeUnless { it == entry.label }, BrowserSymbol.HISTORY, action)

    private fun removeStartPage() {
        startPage?.let(pageContainer::removeView)
        startPage = null
    }

    @Suppress("DEPRECATION")
    private fun verifiedSiteOrigin(): String? {
        val web = page ?: return null
        return verifiedBrowserSiteOrigin(activeTab.pageReady, activeTab.pageAddress, web.url, web.certificate != null)
    }

    private fun updateAddressGlyph() {
        val secure = !address.hasFocus() &&
            !activeTab.addressBinding.isDraft(address.text, activeTab.restoredDraft) && verifiedSiteOrigin() != null
        val icon = if (secure) BrowserSymbol.LOCK else BrowserSymbol.WEB
        if (siteButton.tag != icon) {
            siteButton.tag = icon
            siteButton.setLeadingIcon(context.getDrawable(icon.drawable))
        }
        val description = when {
            secure -> "Secure HTTPS connection"
            activeTab.pageAddress == null -> "No site selected"
            else -> "Connection not verified"
        }
        ViewCompat.setStateDescription(siteButton, description)
    }

    private fun runPanelAction(action: () -> Unit) {
        val owner = popup ?: return
        if (owner.afterDismiss != null) return
        owner.afterDismiss = action
        owner.content.expanded(false) { owner.window.dismiss() }
    }

    private fun dismissPopup() {
        popup?.apply {
            afterDismiss = null
            window.dismiss()
        }
    }

    private fun showPanel(
        anchor: View, title: String, dispose: () -> Unit = {}, maxWidthDp: Int = 344, fill: NativeGroupLayout.() -> Unit,
    ) {
        dismissPopup()
        if (!canPresentPage() || !anchor.isAttachedToWindow) {
            dispose()
            return
        }
        invalidateSharedPage()
        val group = NativeGroupLayout(context, cornerRadiusDp = 0f).apply {
            setPaletteImmediately(Color.TRANSPARENT, Color.TRANSPARENT)
            fill()
        }
        val scroll = ScrollView(context).apply {
            ViewCompat.setAccessibilityPaneTitle(this, title)
            addView(group, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val content = style.appearance.modals.anchoredPanel.createPanel(scroll, style.textDensity, colors)
        val panelWidth = minOf((width - dp(16)).coerceAtLeast(1), dp(maxWidthDp))
        val panel = PopupWindow(content, panelWidth, LayoutParams.WRAP_CONTENT, true).apply {
            content.applyWindowStyle(this)
            isOutsideTouchable = true
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        }
        val owner = BrowserPopup(panel, content)
        panel.setOnDismissListener {
            val action = if (popup === owner) {
                popup = null
                owner.afterDismiss
            } else null
            owner.afterDismiss = null
            dispose()
            if (canPresentPage()) action?.invoke()
        }
        popup = owner
        val alignStart = anchor === siteButton
        val rtl = anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val alignRight = rtl == alignStart
        content.setAnimationPivot(if (alignRight) 1f else 0f, 0f)
        content.expanded(true)
        try {
            val inset = if (alignRight) -dp(8) else dp(8)
            panel.showAsDropDown(anchor, inset, dp(4), if (alignStart) Gravity.START else Gravity.END)
        } catch (_: WindowManager.BadTokenException) {
            if (popup === owner) {
                popup = null
                panel.setOnDismissListener(null)
                panel.dismiss()
                dispose()
            }
        }
    }

    private fun toolbar() = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(4), 0, dp(4), 0)
    }

    private fun icon(symbol: BrowserSymbol, label: String, action: () -> Unit) =
        style.icon(symbol.drawable, label, action)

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
            // Let links targeting a new window navigate the current tab through its WebViewClient.
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(cookiesAllowed)
            setAcceptThirdPartyCookies(web, false)
        }
        web.setOnScrollChangeListener { _, _, _, _, _ -> if (tab === activeTab) invalidateSharedPage() }
        web.webViewClient = BrowserClient(tab)
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                if (tab !== activeTab || tab.page !== web || !canPresentPage() || !hasWindowFocus() ||
                    popup != null || cdpInvalidation != null) {
                    request.deny()
                    return
                }
                val origin = BrowserProtectedMedia.allowedOrigin(web.url, request.origin.toString(),
                    request.resources, protectedMediaOrigins)
                if (origin == null || origin != tab.origin) {
                    request.deny()
                    return
                }
                tab.protectedMediaGrants.add(origin)
                request.grant(arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID))
            }

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (view !== tab.page || tab.loadingFailed) return
                if (tab.loadingProgress.update(newProgress, view.progress, view.url, tab.pageAddress) && tab === activeTab) {
                    renderLoadingProgress()
                }
            }

            override fun onReceivedTitle(view: WebView, title: String) {
                if (view !== tab.page || view.url != tab.pageAddress || view.title != title) return
                updateTabTitle(tab, title)
            }
        }
        tab.page = web
        if (tab === activeTab) attachPage(web)
        if (tab === activeTab && canPresentPage()) syncPageLifecycle() else web.onPause()
        return web
    }

    private fun attachPage(web: WebView) {
        removeStartPage()
        pageContainer.addView(web, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun startLoading(tab: Tab, url: String, explicitNavigation: Boolean = false) {
        if (tab === activeTab) invalidateSharedPage()
        tab.pageReady = false
        tab.loadingFailed = false
        showStatus(null, tab)
        if (tab.pageAddress != url) tab.title = null
        tabPreviews.remove(tab)
        if (explicitNavigation) acceptNavigationAddress(url) else updateAddress(tab, url)
        updateTabOverview(tab)
        tab.loadingOperation = ++nextLoadingOperation
        tab.loadingProgress.start()
        if (tab === activeTab) renderLoadingProgress()
    }

    private fun renderLoadingProgress() {
        val loadingProgress = activeTab.loadingProgress
        progress.visibility = when {
            tabOverview != null -> View.GONE
            loadingProgress.isLoading -> View.VISIBLE
            else -> View.INVISIBLE
        }
        progress.bind(loadingProgress.value / 100f, colors.primary, controls.outline, density,
            operationId = activeTab.loadingOperation, terminal = !loadingProgress.isLoading)
    }

    private fun reconcileLoadingProgress(tab: Tab, web: WebView) {
        if (tab.loadingProgress.reconcile(web.progress, web.url, tab.pageAddress) && tab === activeTab) renderLoadingProgress()
    }

    private fun showStatus(message: String?, tab: Tab = activeTab) {
        tab.status = message
        if (tab === activeTab) renderStatus()
    }

    private fun renderStatus() {
        val message = listOfNotNull(activeTab.status, debugFeedback).joinToString("\n")
        status.text = message
        status.visibility = if (message.isEmpty() || tabOverview != null) View.GONE else View.VISIBLE
    }

    private fun failLoading(tab: Tab, message: String) {
        if (tab === activeTab) invalidateSharedPage()
        tab.pageReady = false
        tab.loadingFailed = true
        tab.loadingProgress.end()
        tabPreviews.remove(tab)
        updateTabOverview(tab)
        if (tab === activeTab) {
            renderLoadingProgress()
            updateAddressGlyph()
        }
        showStatus(message, tab)
    }

    private fun updateAddress(tab: Tab, url: String) {
        if (BrowserAddress.navigationUri(url) == null) return
        if (tab.pageAddress != url) {
            val originChanged = tab.origin != BrowserAddress.httpsOrigin(url)
            tabPreviews.remove(tab)
            tab.pageAddress = url
            if (originChanged) tab.title = null
            updateTabOverview(tab)
        }
        if (tab === activeTab) {
            syncCommittedAddress()
            updateAddressGlyph()
        }
    }

    private fun updateTabTitle(tab: Tab, title: String) {
        val updated = title.browserTitle()
        if (tab.title != updated) {
            tab.title = updated
            updateTabOverview(tab)
        }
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
            if (!blocksAds(tab.origin)) return null
            rules.matchingDomain(request.url.host, request.isForMainFrame) ?: return null
            return emptyResponse()
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            if (view === tab.page && error.url == tab.pageAddress) {
                failLoading(tab, "Could not establish a secure connection.")
            }
        }

        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
            if (view === tab.page) startLoading(tab, url)
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (view !== tab.page) return
            if (view.url != url || tab.pageAddress != url) {
                reconcileLoadingProgress(tab, view)
                return
            }
            tab.pageReady = !tab.loadingFailed && BrowserAddress.httpsOrigin(url) != null
            if (tab.pageReady) view.title?.let { updateTabTitle(tab, it) }
            if (tab === activeTab) {
                updateAddressGlyph()
                if (tab.pageReady && canPresentPage()) localHistory.record(url, tab.title)
            }
            if (tab.loadingProgress.finish(url, view.url, tab.pageAddress)) {
                if (tab === activeTab) renderLoadingProgress()
            } else {
                reconcileLoadingProgress(tab, view)
            }
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            if (view !== tab.page) return
            if (tab === activeTab && url != tab.pageAddress) invalidateSharedPage()
            updateAddress(tab, url)
            reconcileLoadingProgress(tab, view)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (view === tab.page && request.isForMainFrame && request.url.toString() == tab.pageAddress) {
                failLoading(tab, "Page could not load. Try reloading.")
            }
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
            if (view === tab.page && request.isForMainFrame && request.url.toString() == tab.pageAddress) {
                showStatus("Page returned HTTP ${errorResponse.statusCode}.", tab)
            }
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

internal fun browserTabIndexAfterClose(selectedIndex: Int, closedIndex: Int, remainingCount: Int): Int? = when {
    remainingCount == 0 -> null
    closedIndex < selectedIndex -> selectedIndex - 1
    else -> minOf(selectedIndex, remainingCount - 1)
}

internal fun verifiedBrowserSiteOrigin(
    ready: Boolean, committedUrl: String?, currentUrl: String?, hasCertificate: Boolean,
): String? = if (ready && hasCertificate && committedUrl == currentUrl) committedUrl?.let(BrowserAddress::httpsOrigin) else null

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
