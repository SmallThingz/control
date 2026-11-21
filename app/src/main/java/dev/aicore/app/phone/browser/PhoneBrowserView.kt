package dev.aicore.app.phone.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import android.text.InputType
import android.text.TextUtils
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
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSettingsRowStyle
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.components.NativeMaterialButtonStyle
import smallthingz.ui.components.NativeSurface
import smallthingz.ui.components.NativeSurfaceStyle
import smallthingz.ui.components.NativeTextField
import smallthingz.ui.components.NativeTextFieldStyle
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.text.TextStyle
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.unit.Density
import smallthingz.ui.unit.sp

internal class PhoneBrowserView(
    context: Context,
    private val style: PhoneStyle,
    private val onBackToRc: () -> Unit,
    private val onTabCountChanged: () -> Unit = {},
) : LinearLayout(context) {
    private val controls = style.componentPalette
    private val preferences = context.getSharedPreferences("phone_browser", Context.MODE_PRIVATE)
    private val rules = BrowserAdRules()
    private val localHistory = BrowserHistory(preferences)
    private val buttonDensity = Density(context)
    private val buttonTypography = TextStyle(fontSize = 15.sp, lineHeight = 21.sp)
    private val fontResolver by lazy { createFontFamilyResolver(context) }
    private var cookiesAllowed = preferences.getBoolean("cookies_allowed", true)
    private var protectedMediaOrigins = preferences.getStringSet(BrowserProtectedMedia.ALLOWED_ORIGINS, emptySet())
        .orEmpty().toSet()
    @Volatile private var unblockedOrigins = preferences.getStringSet("unblocked_origins", emptySet()).orEmpty().toSet()
    @Volatile private var blocking = preferences.getBoolean("block_ads", true)
    private class Tab {
        var page: WebView? = null
        val blockedAds = BrowserAdLog()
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
        var loadingFailed = false
        var pageReady = false
        var needsSettingsReload = false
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
    private var startPage: View? = null
    private val startPageButtons = mutableListOf<NativeMaterialButtonView>()
    private val tabSelector = icon(BrowserSymbol.TABS, "Tabs") { showTabs() }
    private val menu = icon(BrowserSymbol.MENU, "Browser menu") { showNavigationMenu() }
    private val address: NativeTextField = NativeTextField(context, controls, NativeTextFieldStyle(
        minHeightDp = 46f, horizontalPaddingDp = 12f, verticalPaddingDp = 8f,
        textStyle = NativeTextStyle(14f, 20f), outlined = false,
    )).apply {
        hint = "Search or enter address"
        compoundDrawablePadding = dp(8)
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
        addView(toolbar().apply {
            background = style.background(topBar = true)
            setPaddingRelative(dp(12), dp(3), dp(4), dp(3))
            val omnibox = NativeSurface(context, NativeSurfaceStyle(controls.raised, cornerRadiusDp = 24f)).apply {
                addView(address, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
            addView(omnibox, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
            addView(tabSelector)
            addView(menu)
        })
        addView(progress, LayoutParams(LayoutParams.MATCH_PARENT, dp(3)))
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(pageContainer, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        renderStartPage()
        updateTabSelector()
        updateAddressGlyph()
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
        invalidateSharedPage()
        requestFocus()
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
        if (saved?.focused == true) address.requestFocus()
        else if (wasEditingAddress) requestAddressKeyboard(visible = false)
        saved?.selectionIn(text)?.let { (start, end) -> address.setSelection(start, end) }
        alignCommittedAddress()
        updateAddressGlyph()
        renderStatus()
        renderLoadingProgress()
        updateTabSelector()
        if (tab.needsSettingsReload) {
            tab.needsSettingsReload = false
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
        onTabCountChanged()
    }

    private fun closeTab(tab: Tab) {
        val index = tabs.indexOf(tab)
        if (index < 0) return
        invalidateCdpPage()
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
        updateAddressGlyph()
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
        val web = page ?: createPage() ?: return false
        startLoading(activeTab, url, explicitNavigation = true)
        web.loadUrl(url)
        return true
    }

    fun goBack(): Boolean {
        val web = page?.takeIf { it.canGoBack() } ?: return false
        activeTab.pageAddress?.let(::acceptNavigationAddress)
        invalidateSharedPage()
        web.goBack()
        return true
    }

    fun goForward(): Boolean {
        val web = page?.takeIf { it.canGoForward() } ?: return false
        activeTab.pageAddress?.let(::acceptNavigationAddress)
        invalidateSharedPage()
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
        invalidateSharedPage()
        invalidateCdpPage()
        tabs.forEach(::destroyPage)
        removeStartPage()
        for (button in listOf(tabSelector, menu)) button.close()
    }

    private fun destroyPage(tab: Tab) {
        tab.loadingProgress.end()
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
        invalidateSharedPage()
        pauseVisiblePage()
    }

    private fun updateTabSelector() {
        val count = tabs.size
        if (tabSelector.tag != count) {
            tabSelector.tag = count
            tabSelector.setLeadingIcon(BrowserIcon(BrowserSymbol.TABS, dp(24), count))
        }
        ViewCompat.setStateDescription(tabSelector, if (count == 1) "1 tab" else "$count tabs")
    }

    private fun showNavigationMenu() {
        val navigation = listOf(
            menuIcon(BrowserSymbol.BACK, "Back", page?.canGoBack() == true) { goBack() },
            menuIcon(BrowserSymbol.FORWARD, "Forward", page?.canGoForward() == true) { goForward() },
            menuIcon(BrowserSymbol.REFRESH, "Reload", activeTab.pageAddress != null) { reload() },
        )
        val actions = mutableListOf(
            panelAction("History", BrowserSymbol.HISTORY, action = ::showHistory),
            panelAction("Ad log", BrowserSymbol.SHIELD, action = ::showAdLog),
            panelAction("Site settings", BrowserSymbol.SITE_SETTINGS, action = ::showSiteSettings),
        )
        if (onBrowserDebugging != null) {
            actions += panelAction("Browser debugging", enabled = canEnableCdp) {
                if (hasWindowFocus()) onBrowserDebugging?.invoke() else openDebuggingOnFocus = true
            }
        }
        actions += panelAction("Close browser", BrowserSymbol.CLOSE) {
            if (address.hasFocus()) requestFocus()
            hideAddressKeyboard()
            onBackToRc()
        }
        showPanel(menu, "Browser menu", { (navigation + actions).forEach { it.close() } }, maxWidthDp = 248) {
            addPanelRow(tonalSurface(controls.surface, 16f, toolbar().apply {
                for (button in navigation) addView(button, LayoutParams(0, dp(48), 1f))
            }), inset = 6)
            actions.forEach { addPanelRow(it) }
        }
    }

    private fun menuIcon(symbol: BrowserSymbol, label: String, enabled: Boolean, action: () -> Unit) =
        icon(symbol, label) { popup?.dismiss(); action() }.apply { style.bindButton(this, enabled, label = "") }

    private fun showTabs() {
        val buttons = mutableListOf<NativeMaterialButtonView>()
        val add = style.button("New tab", primary = true) {
            popup?.dismiss()
            newTab()
        }.apply { setLeadingIcon(BrowserIcon(BrowserSymbol.ADD, dp(20))) }.also(buttons::add)
        showPanel(tabSelector, "Tabs", { buttons.forEach { it.close() } }, maxWidthDp = 424) {
            addPanelRow(toolbar().apply {
                setPaddingRelative(dp(12), dp(4), dp(4), dp(4))
                addView(style.text("Tabs", heading = true), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                addView(add, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            })
            tabs.forEachIndexed { index, tab ->
                val origin = tab.origin
                val title = tab.title?.takeIf { it.isNotBlank() } ?: origin ?: "New tab"
                val current = tab === activeTab
                val select = browserEntry(title, origin?.takeUnless { it == title },
                    if (origin == null) BrowserSymbol.TABS else BrowserSymbol.WEB) {
                    popup?.dismiss()
                    switchTo(tab)
                }.apply {
                    isSelected = current
                    if (current) ViewCompat.setStateDescription(this, "Current tab")
                }
                val close = icon(BrowserSymbol.CLOSE, "Close tab ${index + 1}, $title") {
                    closeTab(tab)
                    showTabs()
                }
                buttons.add(close)
                addPanelRow(tonalSurface(if (current) controls.selection else controls.surface, 16f, toolbar().apply {
                    setPaddingRelative(0, 0, dp(2), 0)
                    addView(select, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                    addView(close)
                }), inset = 4)
            }
        }
    }

    private fun showAdLog() {
        val tab = activeTab
        val entries = tab.blockedAds.snapshot()
        val clear = panelAction("Clear ad log") {
            tab.blockedAds.clear()
            showAdLog()
        }
        showPanel(menu, "Ad log", { clear.close() }) {
            addPanelRow(panelHeading("Ad log"))
            if (entries.isEmpty()) {
                addPanelRow(panelDetail(if (blocksAds(tab.origin)) "No ad requests blocked in this tab yet."
                    else "Ad blocking is off for this tab."))
            } else {
                addPanelRow(panelDetail("Ad domains blocked in this tab"))
                entries.forEach { (domain, count) ->
                    addPanelRow(NativeSettingsRow(context, controls).apply {
                        bind(domain, value = count.toString())
                    })
                }
                addPanelRow(clear)
            }
        }
    }

    private fun showHistory() {
        val entries = localHistory.recent()
        val actions = entries.map { entry ->
            panelAction(historyLabel(entry)) { openUrl(entry.url) }
        }
        val clear = panelAction("Clear history", action = {
            confirmBrowserAction("Clear history?", "Remove the browser’s saved visits. Open tabs stay open.", "Clear history") {
                localHistory.clear()
                renderStartPage()
                showHistory()
            }
        })
        showPanel(menu, "History", { (actions + clear).forEach { it.close() } }) {
            addPanelRow(panelHeading("History"))
            if (actions.isEmpty()) addPanelRow(panelDetail("No saved visits yet."))
            else addPanelRow(clear)
            actions.forEach { addPanelRow(it, divider = true) }
        }
    }

    private fun blocksAds(origin: String?): Boolean = blocking && (origin == null || origin !in unblockedOrigins)

    private fun reloadForSettings(affected: (Tab) -> Boolean = { true }) {
        for (tab in tabs.filter(affected)) {
            if (tab === activeTab) reload(explicitNavigation = false)
            else if (tab.page != null) tab.needsSettingsReload = true
        }
    }

    private fun showSiteSettings() {
        val origin = activeTab.origin
        val toggles = mutableListOf<NativeToggleRow>()
        var siteShields: NativeToggleRow? = null
        val shields = style.toggle("Block ads by default") { enabled ->
            blocking = enabled
            preferences.edit().putBoolean("block_ads", enabled).apply()
            style.bindToggle(toggles.first(), blocking)
            siteShields?.let { style.bindToggle(it, blocksAds(origin), enabled = blocking) }
            reloadForSettings { tab -> tab.origin?.let(unblockedOrigins::contains) != true }
        }.also(toggles::add)
        style.bindToggle(shields, blocking)
        if (origin != null) {
            lateinit var site: NativeToggleRow
            site = style.toggle("Block ads on this site") { enabled ->
                unblockedOrigins = if (enabled) unblockedOrigins - origin else unblockedOrigins + origin
                preferences.edit().putStringSet("unblocked_origins", unblockedOrigins).apply()
                style.bindToggle(site, blocksAds(origin), enabled = blocking)
                reloadForSettings { it.origin == origin }
            }.also(toggles::add)
            style.bindToggle(site, blocksAds(origin), enabled = blocking)
            siteShields = site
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
            reloadForSettings()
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
            confirmBrowserAction("Clear session cookies?", "This applies to all sites in the RC browser. Some sites may sign you out.", "Clear cookies", ::clearSessionCookies)
        }
        showPanel(menu, "Site settings", { toggles.forEach { it.close() }; clear.close() }) {
            addPanelRow(panelHeading("Site settings"))
            origin?.let { addPanelRow(panelDetail(it)) }
            addPanelRow(shields, divider = true)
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
        popup?.dismiss()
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

    private fun confirmBrowserAction(title: String, detail: String, label: String, action: () -> Unit) {
        val cancel = panelAction("Cancel") {}
        val confirm = panelAction(label, action = action).apply { filterTouchesWhenObscured = true }
        showPanel(menu, title, { cancel.close(); confirm.close() }) {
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
    ) = browserAction(label, symbol, enabled) {
        popup?.dismiss()
        action()
    }

    private fun browserAction(
        label: String,
        symbol: BrowserSymbol? = null,
        enabled: Boolean = true,
        action: () -> Unit,
    ) = NativeMaterialButtonView(
        context, false, buttonTypography, buttonDensity, fontResolver,
        NativeMaterialButtonStyle(16, minimumHeightDp = 48, radiusDp = 16f, alignContentStart = true),
        onClick = action,
    ).apply {
        symbol?.let { setLeadingIcon(BrowserIcon(it, dp(22))) }
        bind(label, enabled, Color.TRANSPARENT, if (enabled) controls.content else controls.muted)
    }

    private fun NativeGroupLayout.addPanelRow(row: View, divider: Boolean = false, inset: Int = 0) {
        addRow(row, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            dividerTop = divider
            setMargins(dp(inset), dp(inset), dp(inset), dp(inset))
        })
    }

    private fun tonalSurface(color: Int, radius: Float, child: View) =
        NativeSurface(context, NativeSurfaceStyle(color, cornerRadiusDp = radius)).apply {
            addView(child, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

    private fun browserEntry(title: String, detail: String?, symbol: BrowserSymbol, action: () -> Unit) =
        NativeSettingsRow(context, controls, NativeSettingsRowStyle(
            minHeightDp = 60f, horizontalPaddingDp = 12f, verticalPaddingDp = 8f,
            titleSizeSp = 15f, cornerRadiusDp = 16,
        )).apply {
            bind(title, detail, BrowserIcon(symbol, dp(24)), onClick = action)
            titleView.maxLines = 2
            titleView.ellipsize = TextUtils.TruncateAt.END
            detailView.maxLines = 1
            detailView.ellipsize = TextUtils.TruncateAt.END
        }

    private fun renderStartPage() {
        removeStartPage()
        if (activeTab.page != null || activeTab.pageAddress != null) return
        val recent = localHistory.recent(4)
        val search = browserAction("Search or enter address", BrowserSymbol.SEARCH) {
            address.requestFocus()
            requestAddressKeyboard(visible = true)
        }.also(startPageButtons::add)
        val column = LinearLayout(context).apply {
            orientation = VERTICAL
            setPaddingRelative(dp(24), dp(32), dp(24), dp(24))
            addView(NativeText(context, controls, NativeTextStyle(34f, 42f, weight = 600)).apply {
                text = "New tab"
                isAccessibilityHeading = true
                gravity = Gravity.CENTER
                setPaddingRelative(0, dp(24), 0, dp(20))
            })
            addView(tonalSurface(controls.raised, 24f, search), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            if (recent.isNotEmpty()) {
                addView(NativeText(context, controls, NativeTextStyle(18f, 24f, weight = 600)).apply {
                    text = "Recent visits"
                    isAccessibilityHeading = true
                    setPaddingRelative(dp(4), dp(32), dp(4), dp(8))
                }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                recent.forEach { entry ->
                    val item = browserEntry(entry.label, entry.origin.takeUnless { it == entry.label }, BrowserSymbol.HISTORY) {
                        openUrl(entry.url)
                    }
                    addView(tonalSurface(controls.raised, 16f, item), LayoutParams(
                        LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(6) })
                }
            }
        }
        val scroll = ScrollView(context).apply {
            addView(column, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        startPage = scroll
        pageContainer.addView(scroll, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun historyLabel(entry: BrowserHistory.Entry) =
        if (entry.label == entry.origin) entry.label else "${entry.label}\n${entry.origin}"

    private fun removeStartPage() {
        startPage?.let(pageContainer::removeView)
        startPage = null
        startPageButtons.forEach { it.close() }
        startPageButtons.clear()
    }

    private fun updateAddressGlyph() {
        val lock = activeTab.pageReady && !address.hasFocus()
        val symbol = if (lock) BrowserSymbol.LOCK else BrowserSymbol.SEARCH
        if (address.tag == symbol) return
        address.tag = symbol
        val glyph = BrowserIcon(symbol, dp(20)).apply { setTint(if (lock) controls.accent else controls.muted) }
        address.setCompoundDrawablesRelativeWithIntrinsicBounds(glyph, null, null, null)
    }

    private fun showPanel(
        anchor: View, title: String, dispose: () -> Unit, maxWidthDp: Int = 344, fill: NativeGroupLayout.() -> Unit,
    ) {
        popup?.dismiss()
        if (!canPresentPage() || !anchor.isAttachedToWindow) {
            dispose()
            return
        }
        invalidateSharedPage()
        val group = NativeGroupLayout(context, cornerRadiusDp = 0f).apply {
            setPaletteImmediately(Color.TRANSPARENT, Color.TRANSPARENT)
            fill()
        }
        val content = ScrollView(context).apply {
            setPadding(dp(6), dp(6), dp(6), dp(6))
            ViewCompat.setAccessibilityPaneTitle(this, title)
            addView(group, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val panelWidth = minOf((width - dp(16)).coerceAtLeast(1), dp(maxWidthDp))
        val panel = PopupWindow(content, panelWidth, LayoutParams.WRAP_CONTENT, true).apply {
            setBackgroundDrawable(GradientDrawable().apply {
                setColor(controls.raised)
                cornerRadius = dp(22).toFloat()
            })
            elevation = dp(6).toFloat()
            isOutsideTouchable = true
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        }
        panel.setOnDismissListener {
            if (popup === panel) popup = null
            dispose()
        }
        popup = panel
        try {
            val inset = if (anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL) dp(8) else -dp(8)
            panel.showAsDropDown(anchor, inset, dp(4), Gravity.END)
        } catch (_: WindowManager.BadTokenException) {
            if (popup === panel) {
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
                if (view === tab.page) tab.title = title.browserTitle()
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
        val message = listOfNotNull(activeTab.status, debugFeedback).joinToString("\n")
        status.text = message
        status.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun failLoading(tab: Tab, message: String) {
        if (tab === activeTab) invalidateSharedPage()
        tab.pageReady = false
        tab.loadingFailed = true
        tab.loadingProgress.end()
        if (tab === activeTab) {
            renderLoadingProgress()
            updateAddressGlyph()
        }
        showStatus(message, tab)
    }

    private fun updateAddress(tab: Tab, url: String) {
        if (BrowserAddress.navigationUri(url) == null) return
        tab.pageAddress = url
        if (tab === activeTab) {
            syncCommittedAddress()
            updateAddressGlyph()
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
            val domain = rules.matchingDomain(request.url.host, request.isForMainFrame) ?: return null
            tab.blockedAds.record(domain)
            return emptyResponse()
        }

        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
            if (view === tab.page) startLoading(tab, url)
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (view !== tab.page) return
            tab.pageReady = !tab.loadingFailed && view.url == url && BrowserAddress.httpsOrigin(url) != null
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
