package dev.aicore.app.phone.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.os.Parcel
import android.os.SystemClock
import android.provider.Settings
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
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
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
import androidx.core.view.doOnLayout
import androidx.webkit.Navigation
import androidx.webkit.NavigationListener
import androidx.webkit.Page
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.aicore.app.R
import dev.aicore.app.phone.ControlExports
import dev.aicore.app.phone.browserContentPreferences
import dev.aicore.app.phone.putBrowserContentSettings
import dev.aicore.app.phone.readCommittedBrowserContentPreferences
import dev.aicore.app.phone.PhoneActivity
import dev.aicore.app.phone.PhoneStyle
import dev.aicore.app.phone.browserAdExceptionsAfterChange
import java.io.ByteArrayInputStream
import org.json.JSONObject
import smallthingz.ui.components.NativeAnchoredMenuPanel
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeDeterminateLinearProgress
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeDialogEdge
import smallthingz.ui.components.NativePermissionDialog
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeTextField
import smallthingz.ui.text.NativeTypographyRole
import kotlin.math.roundToInt

private const val MAX_PENDING_SITE_PERMISSIONS = 8

internal class PhoneBrowserView(
    context: Context,
    private val style: PhoneStyle,
    private val closedTab: ClosedBrowserTab<Bundle>,
    private val onLastTabClosed: () -> Unit,
    private val onTabClosed: () -> Unit,
    private val onReopenClosedTab: () -> Unit,
    private val dismissTabUndo: () -> Unit,
    private val onTabCountChanged: () -> Unit = {},
) : LinearLayout(context) {
    private val colors = style.colors
    private val controls = colors.pageControls
    private val density = style.textDensity.density
    private val preferences = browserContentPreferences(context)
    private val rules = BrowserAdRules()
    private val localHistory = BrowserHistory(preferences)
    @Volatile private var contentSettings = readCommittedBrowserContentPreferences(context, preferences)
    private val sitePermissions = BrowserSitePermissionStore(preferences)
    @Volatile private var unblockedOrigins = preferences.getStringSet("unblocked_origins", emptySet()).orEmpty().toSet()
    private val blocking get() = contentSettings.blockAds
    private data class PendingAttachmentNavigation(
        val url: String,
        val operation: Long,
        val previousDocument: BrowserDocumentBeforeDownload?,
        val redirectedUrl: String? = null,
    )

    private class Tab(
        val popupProvenance: BrowserPopupProvenance = BrowserPopupProvenance(),
        val restoredPopupLineage: Boolean = false,
    ) {
        var page: WebView? = null
        val downloadProvenance = BrowserDownloadProvenance()
        val externalNavigation = BrowserExternalNavigation()
        var attachmentNavigation: PendingAttachmentNavigation? = null
        var downloadGeneration = 0L
        val permissionGrants = mutableSetOf<Pair<String, BrowserSitePermission>>()
        val permissionDenials = BrowserDocumentPermissionDenials()
        @Volatile var origin: String? = null
            private set
        var pageAddress: String? = null
            set(value) {
                field = value
                origin = value?.let(BrowserAddress::httpsOrigin)
            }
        var title: String? = null
        var status: String? = null
        var locationWarning = false
        val loadingProgress = BrowserLoadingProgress()
        var loadingOperation = 0L
        var loadingFailed = false
        var pageReady = false
        val documentReadiness = BrowserDocumentReadiness<Navigation, Page>()
        var navigationListener: NavigationListener? = null
        var committedPermissionUrl: String? = null
        val addressBinding = BrowserAddressBinding()
        var restoredDraft = false
        var savedAddress: BrowserAddressBinding.Snapshot? = null
    }

    private val initialTab = Tab()
    private var activeTab = initialTab
    private val tabs = mutableListOf(activeTab)
    private val page get() = activeTab.page
    private class BrowserPopup(val window: PopupWindow, val content: NativeAnchoredMenuPanel) {
        var afterDismiss: (() -> Unit)? = null
    }

    private class SettingsPresentation(val screen: BrowserSettings, val opener: View?) {
        var reloadOnReturn = false
        var contentDraft: BrowserContentDraft? = null
    }

    private var popup: BrowserPopup? = null
    private class SitePermissionRequest(
        val tab: Tab,
        val web: WebView,
        val key: Any,
        val document: String,
        val loadingOperation: Long,
        val origin: String,
        val permissions: Set<BrowserSitePermission>,
        val respond: (Boolean) -> Unit,
    ) {
        var confirmed = false
        var awaitingAndroid = false
        var androidDenied = false
    }

    private var browserSettings: SettingsPresentation? = null
    private val sitePermissionRequests = ArrayDeque<SitePermissionRequest>()
    private val sitePermissionRequest get() = sitePermissionRequests.firstOrNull()
    private var permissionDialog: NativePermissionDialog? = null
    private var permissionPrompt: BrowserPermissionPromptSession? = null

    private class FileSelection(
        val web: WebView,
        val document: String,
        val multiple: Boolean,
        val respond: ValueCallback<Array<Uri>>,
    ) {
        var resultReceived = false
        var invalidResult = false
        var result: Array<Uri>? = null
    }

    private val pendingFilePicker = PendingBrowserFilePicker(FileSelection::web) { request ->
        request.respond.onReceiveValue(null)
    }
    private val fileSelection get() = pendingFilePicker.current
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
    private val fullscreen = BrowserFullscreen(pageContainer, ::renderFullscreenChrome)
    private var startPage: View? = null
    private val tabSelector = compactToolbarIcon(BrowserSymbol.TABS, context.getString(R.string.rc_browser_tabs), ::showTabs)
    private val menu = compactToolbarIcon(BrowserSymbol.MENU, context.getString(R.string.rc_browser_menu), ::showNavigationMenu)
    private val siteButton = icon(BrowserSymbol.WEB, context.getString(R.string.browser_site_information)) { showSiteIdentity() }
    private val browserToolbar = BrowserTabSwipeLayout(
        context,
        swipeDistance = { dp(56).toFloat() },
        canSwipe = ::canSwipeTabs,
        onSwipe = ::switchTabFromToolbar,
    )
    private val compactFieldStyle = style.appearance.compactField.style
    private val address = NativeTextField(context, controls, compactFieldStyle.copy(
        filled = false, startPaddingDp = 0f,
    )).apply {
        hint = context.getString(R.string.rc_browser_address_hint)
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
    private val downloads = (context as? Activity)?.let(::BrowserDownloads)
    private val sharing = BrowserSharing(
        { page?.takeIf {
            activeTab.pageReady && canPresentPage() && !fullscreen.isShowing && popup == null &&
                sitePermissionRequest == null && fileSelection == null && !address.hasFocus() &&
                !activeTab.addressBinding.isDraft(address.text, activeTab.restoredDraft)
        } },
        { blocksAds(activeTab.origin) }, ::navigate,
    )

    init {
        formControls = BrowserControls({ page?.takeIf {
            activeTab.pageReady && canPresentPage() && !fullscreen.isShowing && popup == null &&
                sitePermissionRequest == null && fileSelection == null && !address.hasFocus() &&
                !activeTab.addressBinding.isDraft(address.text, activeTab.restoredDraft)
        } })
    }

    val canEnableCdp: Boolean get() = tabs.size == 1
    val tabUndoBottomInset: Int get() = tabOverview?.footerHeight ?: 0

    data class RecreationState(val tabs: List<TabState>, val activeIndex: Int)

    data class TabState(
        val address: BrowserAddressBinding.Snapshot?,
        val pageUrl: String?,
        val title: String?,
        val hadPage: Boolean,
        val history: Bundle?,
        val popupProvenance: BrowserPopupProvenance,
    )

    init {
        orientation = VERTICAL
        setBackgroundColor(controls.surface)
        isFocusableInTouchMode = true
        browserToolbar.addView(toolbar().apply {
            background = style.background(topBar = true)
            val sidePadding = (style.appearance.toolbars.centeredPaddingDp * density).roundToInt()
            setPaddingRelative(sidePadding, 0, sidePadding, 0)
            val omnibox = NativeGroupLayout(context, cornerRadiusDp = compactFieldStyle.radiusDp).apply {
                setRowOrientation(HORIZONTAL)
                setPaletteImmediately(controls.raised, Color.TRANSPARENT)
                addRow(siteButton, NativeGroupLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                addRow(address, NativeGroupLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
            addView(omnibox, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(2) })
            addView(NativeButtonTouchTarget(tabSelector, NativeButtonTouchTarget.HorizontalAlignment.END))
            addView(NativeButtonTouchTarget(menu, NativeButtonTouchTarget.HorizontalAlignment.START),
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(2) })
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
            TabState(tab.savedAddress, currentUrl, tab.title, tab.pageAddress != null || saved != null,
                saved?.second, tab.popupProvenance)
        }, tabs.indexOf(activeTab))
    }

    fun restoreAfterRecreation(state: RecreationState) {
        val restored = state.tabs.map { saved ->
            Tab(saved.popupProvenance, restoredPopupLineage = true).apply {
                pageAddress = saved.pageUrl
                title = saved.title
                savedAddress = saved.address
                val pageRestored = saved.history?.let { restoreHistory(this, it) } == true
                val addressTooLong = saved.address?.tooLong == true
                status = when {
                    saved.hadPage && !pageRestored && addressTooLong -> context.getString(R.string.rc_browser_restore_page_address_failed)
                    saved.hadPage && !pageRestored -> context.getString(R.string.rc_browser_restore_page_failed)
                    addressTooLong -> context.getString(R.string.rc_browser_restore_address_too_long)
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
        fullscreen.dismiss()
        if (tab !== activeTab) {
            activeTab.externalNavigation.clear()
            cancelSitePermissionRequests()
            cancelFileSelection()
            clearDownloadActivation(activeTab)
        }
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
        tabs.size > 1 && !address.hasFocus() && hasWindowFocus() && !fullscreen.isShowing &&
            popup == null && sitePermissionRequest == null && fileSelection == null && canPresentPage()

    private fun switchTabFromToolbar(direction: Int) {
        if (!canSwipeTabs()) return
        val step = if (layoutDirection == LAYOUT_DIRECTION_RTL) direction else -direction
        val tab = tabs.getOrNull(tabs.indexOf(activeTab) + step) ?: return
        saveAddress()
        captureActiveTabPreview()
        showTab(tab)
    }

    private fun newTab() {
        if (!canPresentBrowserUi() || browserSettings != null) return
        if (tabOverview == null) saveAddress()
        invalidateCdpPage()
        val tab = Tab()
        tabs.add(tab)
        removeTabOverview()
        showTab(tab)
        onTabCountChanged()
    }

    private fun closeTab(tab: Tab, offerUndo: Boolean = true) {
        val index = tabs.indexOf(tab)
        if (index < 0) return
        invalidateCdpPage()
        if (offerUndo) {
            val history = tab.page?.let(::saveHistory)?.second
            closedTab.remember(index, tabs.size == 1, tab.pageAddress != null, history, tab.popupProvenance)
        }
        val selectedIndex = tabs.indexOf(activeTab)
        tabs.removeAt(index)
        val nextIndex = browserTabIndexAfterClose(selectedIndex, index, tabs.size)
        if (nextIndex == null) {
            invalidateSharedPage()
            if (address.hasFocus()) requestFocus()
            hideAddressKeyboard()
            destroyPage(tab)
            onLastTabClosed()
            if (offerUndo) onTabClosed()
            return
        }
        val nextTab = tabs[nextIndex]
        if (nextTab !== activeTab) showTab(nextTab)
        destroyPage(tab)
        bindTabOverview()
        updateTabSelector()
        onTabCountChanged()
        if (offerUndo) onTabClosed()
    }

    fun reopenClosedTab() {
        if (!canPresentBrowserUi() || browserSettings != null || fullscreen.isShowing ||
            popup != null || sitePermissionRequest != null || fileSelection != null) return
        val saved = closedTab.take() ?: return
        if (tabOverview == null) saveAddress()
        invalidateCdpPage()
        val tab = Tab(saved.popupProvenance, restoredPopupLineage = true)
        if (saved.history?.let { restoreHistory(tab, it) } != true && saved.hadPage) {
            tab.status = context.getString(R.string.rc_browser_restore_closed_page_failed)
        }
        if (saved.wasLast && tabs.singleOrNull() === initialTab && initialTab.page == null &&
            initialTab.pageAddress == null && initialTab.savedAddress?.draft != true) {
            tabs.clear()
        }
        tabs.add(saved.insertionIndex(tabs.size), tab)
        removeTabOverview()
        showTab(tab)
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
        if (activeTab.status == invalidAddressNotice) showStatus(null)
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
        val url = BrowserAddress.fromOmnibox(input, contentSettings.searchEngine)
        if (url == null) showStatus(invalidAddressNotice) else openUrl(url)
    }

    fun navigate(input: String): Boolean {
        val url = BrowserAddress.fromInput(input)
        if (url == null) {
            showStatus(invalidAddressNotice)
            return false
        }
        return openUrl(url)
    }

    private fun openUrl(url: String): Boolean {
        if (removeBrowserSettings() != null) syncPageLifecycle()
        if (tabOverview != null) openTabFromOverview(activeTab)
        val web = page ?: createPage() ?: return false
        clearDownloadActivation(activeTab)
        startLoading(activeTab, url, explicitNavigation = true)
        activeTab.downloadProvenance.authorize(web, url, BrowserAddress.httpsOrigin(url))
        web.loadUrl(url)
        return true
    }

    fun goBack(): Boolean {
        if (fullscreen.dismiss()) return true
        if (browserSettings != null) {
            returnFromBrowserSettings()
            return true
        }
        if (tabOverview != null) {
            returnFromTabOverview()
            return true
        }
        val web = page?.takeIf { it.canGoBack() } ?: return false
        activeTab.externalNavigation.clear()
        cancelSitePermissionRequests()
        cancelFileSelection()
        clearDownloadActivation(activeTab)
        activeTab.pageAddress?.let(::acceptNavigationAddress)
        invalidateSharedPage()
        web.goBack()
        return true
    }

    fun goForward(): Boolean {
        if (tabOverview != null || browserSettings != null) return false
        val web = page?.takeIf { it.canGoForward() } ?: return false
        activeTab.externalNavigation.clear()
        fullscreen.dismiss(web)
        cancelSitePermissionRequests()
        cancelFileSelection()
        clearDownloadActivation(activeTab)
        activeTab.pageAddress?.let(::acceptNavigationAddress)
        invalidateSharedPage()
        web.goForward()
        return true
    }

    fun reload(explicitNavigation: Boolean = true): Boolean {
        if (tabOverview != null || browserSettings != null) return false
        val url = activeTab.pageAddress ?: return false
        val web = page ?: return explicitNavigation && navigate(url)
        clearDownloadActivation(activeTab)
        startLoading(activeTab, url, explicitNavigation)
        web.reload()
        return true
    }

    fun scrollPage(direction: Int): Boolean {
        if (fullscreen.isShowing || tabOverview != null || browserSettings != null ||
            sitePermissionRequest != null || fileSelection != null) return false
        val web = page ?: return false
        return when (direction) {
            -1 -> web.pageUp(false)
            1 -> web.pageDown(false)
            else -> false
        }
    }

    fun dispose() {
        fullscreen.dismiss()
        dismissPopup()
        removeBrowserSettings()
        removeTabOverview()
        cancelSitePermissionRequests()
        cancelFileSelection()
        downloads?.dispose()
        tabPreviews.evictAll()
        invalidateSharedPage()
        invalidateCdpPage()
        tabs.forEach(::destroyPage)
        removeStartPage()
        for (button in listOf(tabSelector, menu, siteButton)) button.close()
    }

    private fun destroyPage(tab: Tab) {
        tab.externalNavigation.clear()
        if (sitePermissionRequest?.tab === tab) cancelSitePermissionRequests()
        if (fileSelection?.web === tab.page) cancelFileSelection()
        clearDownloadActivation(tab)
        tab.attachmentNavigation = null
        tabPreviews.remove(tab)
        tab.loadingProgress.end()
        updateTabOverview(tab)
        val web = tab.page ?: return
        fullscreen.dismiss(web)
        tab.page = null
        tab.documentReadiness.clear()
        tab.navigationListener?.let { listener ->
            runCatching { WebViewCompat.removeNavigationListener(web, listener) }
        }
        tab.navigationListener = null
        tab.permissionGrants.clear()
        tab.permissionDenials.clear()
        tab.locationWarning = false
        tab.pageReady = false
        tab.committedPermissionUrl = null
        if (resumedPage === web) resumedPage = null
        if (web.parent === pageContainer) pageContainer.removeView(web)
        web.destroy()
    }

    fun prepareCdpPage(onInvalidated: () -> Unit): Boolean {
        // WebView debugging is process-wide, including detached background tabs.
        if (!canEnableCdp || !canPresentPage() || fullscreen.isShowing || cdpInvalidation != null ||
            sitePermissionRequest != null || fileSelection != null) return false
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

    fun showDebugFeedback(message: String?) {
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
        cancelSitePermissionRequests()
        cancelFileSelection()
        suspendBrowser()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) {
            applyAddressKeyboardHideWhenFocused()
            resolveSitePermissionWhenVisible()
            resolveFileSelectionWhenVisible()
            if (activeTab.locationWarning) renderStatus()
        }
        if (hasWindowFocus && openDebuggingOnFocus) {
            openDebuggingOnFocus = false
            if (isShown) onBrowserDebugging?.invoke()
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) {
            syncPageLifecycle()
            resolveSitePermissionWhenVisible()
            resolveFileSelectionWhenVisible()
        } else {
            if (browserForeground) cancelFileSelection()
            suspendBrowser()
        }
    }

    internal fun leaveBrowserScreen() {
        cancelSitePermissionRequests()
    }

    fun setBrowserForeground(foreground: Boolean) {
        if (browserForeground == foreground) return
        browserForeground = foreground
        if (foreground) {
            syncPageLifecycle()
            resolveSitePermissionWhenVisible()
            resolveFileSelectionWhenVisible()
        } else {
            suspendBrowser()
        }
    }

    private fun canPresentBrowserUi() = browserForeground && isAttachedToWindow && isShown &&
        windowVisibility == View.VISIBLE && !ControlExports.browserBusy

    private fun canPresentPage() = tabOverview == null && browserSettings == null && canPresentBrowserUi()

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
        activeTab.externalNavigation.clear()
        fullscreen.dismiss()
        clearDownloadActivation(activeTab)
        if (sitePermissionRequest?.confirmed != true) cancelSitePermissionRequests()
        addressKeyboardHidePending = false
        openDebuggingOnFocus = false
        dismissPopup()
        invalidateCdpPage()
        invalidateSharedPage()
        pauseVisiblePage()
    }

    private fun updateTabSelector() {
        val count = tabs.size
        ViewCompat.setStateDescription(tabSelector, resources.getQuantityString(R.plurals.rc_browser_tab_count, count, count))
    }

    private fun showNavigationMenu() {
        val tab = activeTab
        val externalAddress = tab.pageAddress?.takeIf { verifiedSiteOrigin() != null }
        val navigation = listOf(
            menuIcon(BrowserSymbol.BACK, context.getString(R.string.rc_browser_back), page?.canGoBack() == true) { goBack() },
            menuIcon(BrowserSymbol.FORWARD, context.getString(R.string.rc_browser_forward), page?.canGoForward() == true) { goForward() },
            menuIcon(BrowserSymbol.REFRESH, context.getString(R.string.rc_browser_reload), activeTab.pageAddress != null) { reload() },
            menuIcon(BrowserSymbol.CLOSE, context.getString(R.string.rc_browser_close_current_tab), true) { closeTab(activeTab) },
        )
        showPanel(menu, context.getString(R.string.rc_browser_menu), { navigation.forEach { it.close() } }, maxWidthDp = 248) {
            addPanelRow(toolbar().apply {
                for (button in navigation) addView(button, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            })
            addPanelRow(panelAction(context.getString(R.string.rc_browser_new_tab), BrowserSymbol.ADD, action = ::newTab), divider = true)
            if (closedTab.available) {
                addPanelRow(panelAction(context.getString(R.string.browser_reopen_closed_tab), BrowserSymbol.UNDO,
                    action = onReopenClosedTab))
            }
            addPanelRow(panelAction(context.getString(R.string.rc_browser_history), BrowserSymbol.HISTORY, action = ::showHistory))
            if (externalAddress != null) {
                addPanelRow(panelAction(context.getString(R.string.browser_open_in_another_browser), BrowserSymbol.WEB) {
                    if (tab === activeTab && tab.pageAddress == externalAddress && verifiedSiteOrigin() != null &&
                        !openInExternalBrowser(context, externalAddress)) {
                        showStatus(context.getString(R.string.browser_external_browser_unavailable), tab)
                    }
                })
            }
            addPanelRow(panelAction(context.getString(R.string.browser_settings), BrowserSymbol.SETTINGS,
                action = ::showBrowserSettings))
            downloads?.takeIf { it.isActive }?.let { manager ->
                addPanelRow(panelAction(context.getString(R.string.browser_download_cancel), action = manager::cancel))
            }
            if (onBrowserDebugging != null) {
                addPanelRow(panelAction(context.getString(R.string.rc_browser_debugging), enabled = canEnableCdp) {
                    if (hasWindowFocus()) onBrowserDebugging?.invoke() else openDebuggingOnFocus = true
                })
            }
        }
    }

    private fun menuIcon(symbol: BrowserSymbol, label: String, enabled: Boolean, action: () -> Unit) =
        icon(symbol, label) { runPanelAction(action) }.apply { style.bindButton(this, enabled, label = "") }

    private fun showTabs() {
        if (!canPresentPage() || !hasWindowFocus()) return
        dismissTabUndo()
        activeTab.externalNavigation.clear()
        fullscreen.dismiss()
        cancelSitePermissionRequests()
        cancelFileSelection()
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
        val title = tab.title?.takeIf { it.isNotBlank() } ?: tab.origin ?: context.getString(R.string.rc_browser_new_tab)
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
        dismissTabUndo()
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
        if (fullscreen.isShowing || !canUseTabPreviews() || !activeTab.pageReady || web.url != activeTab.pageAddress ||
            !web.isShown || web.width == 0 || web.height == 0) return
        val scale = 256f / web.width
        val height = (web.height * scale).roundToInt().coerceIn(1, 256)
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
        val clear = panelAction(context.getString(R.string.rc_browser_clear_history), action = {
            confirmBrowserAction(menu, context.getString(R.string.rc_browser_clear_history_title), context.getString(R.string.rc_browser_clear_history_message), context.getString(R.string.rc_browser_clear_history)) {
                localHistory.clear()
                closedTab.clear()
                dismissTabUndo()
                renderStartPage()
                showHistory()
            }
        })
        showPanel(menu, context.getString(R.string.rc_browser_history)) {
            addPanelRow(panelHeading(context.getString(R.string.rc_browser_history)))
            if (entries.isEmpty()) {
                addPanelRow(panelDetail(context.getString(R.string.rc_browser_history_empty)))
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

    private fun showSiteIdentity() {
        if (!canPresentPage()) return
        val tab = activeTab
        val identity = BrowserSiteIdentity(tab.origin, verifiedSiteOrigin())
        showPanel(siteButton, context.getString(R.string.browser_site_information), maxWidthDp = 312) {
            addPanelRow(browserSiteIdentityRow(context, style, identity))
            addPanelRow(panelAction(context.getString(R.string.browser_site_settings), BrowserSymbol.SETTINGS) {
                if (activeTab === tab && tab.origin == identity.origin) showSiteSettings()
            }, divider = true)
        }
    }

    private fun showBrowserSettings() {
        val settings = openBrowserSettings(R.string.browser_settings, menu) ?: return
        val screen = settings.screen
        val draft = BrowserContentDraft(contentSettings)
        settings.contentDraft = draft
        fun applyDraft() {
            if (browserSettings !== settings || !draft.isDirty ||
                !canPresentBrowserUi() || !hasWindowFocus()) return
            val previous = draft.saved
            val next = draft.pending
            if (next.allowCookies != previous.allowCookies &&
                runCatching { CookieManager.getInstance().setAcceptCookie(next.allowCookies) }.isFailure) {
                screen.showFeedback(context.getString(R.string.browser_cookies_unavailable))
                return
            }
            val adsWereBlocked = blocksAds(activeTab.origin)
            preferences.edit().putBrowserContentSettings(next).apply()
            contentSettings = next
            draft.applied()
            if (next.javaScript != previous.javaScript || next.blockPopups != previous.blockPopups ||
                next.disableThirdPartyCookies != previous.disableThirdPartyCookies) {
                tabs.forEach { tab -> tab.page?.let(::applyContentSettings) }
            }
            settings.reloadOnReturn = settings.reloadOnReturn || adsWereBlocked != blocksAds(activeTab.origin) ||
                next.javaScript != previous.javaScript || next.allowCookies != previous.allowCookies ||
                next.disableThirdPartyCookies != previous.disableThirdPartyCookies
            screen.bindDraft(false, onUndo = {}, onApply = {})
        }
        fun refreshDraftActions() {
            screen.bindDraft(
                dirty = draft.isDirty,
                onUndo = {
                    draft.discard()
                    refreshDraftActions()
                },
                onApply = ::applyDraft,
            )
        }
        fun updateDraft(next: BrowserContentSettings) {
            draft.pending = next
            refreshDraftActions()
        }
        lateinit var clearCookies: NativeSettingsRow
        clearCookies = screen.setting(R.string.browser_clear_session_cookies) {
            confirmBrowserAction(clearCookies, context.getString(R.string.browser_confirm_clear_session_cookies),
                context.getString(R.string.browser_confirm_clear_session_cookies_detail),
                context.getString(R.string.browser_clear_cookies), inSettings = true) {
                clearSessionCookies(screen)
            }
        }
        screen.group(R.string.browser_privacy,
            screen.toggle(R.string.browser_block_ads, checked = { draft.pending.blockAds }) {
                updateDraft(draft.pending.copy(blockAds = it))
            },
            screen.toggle(R.string.browser_allow_cookies, checked = { draft.pending.allowCookies }) {
                updateDraft(draft.pending.copy(allowCookies = it))
            },
            screen.toggle(R.string.browser_third_party_cookies, checked = { draft.pending.disableThirdPartyCookies }) {
                updateDraft(draft.pending.copy(disableThirdPartyCookies = it))
            },
            clearCookies,
        )
        screen.group(R.string.browser_content,
            screen.toggle(R.string.browser_javascript, checked = { draft.pending.javaScript }) {
                updateDraft(draft.pending.copy(javaScript = it))
            },
            screen.toggle(R.string.browser_automatic_popups, checked = { draft.pending.blockPopups }) {
                updateDraft(draft.pending.copy(blockPopups = it))
            },
        )
        screen.group(R.string.browser_search_engine,
            screen.searchEngine(current = { draft.pending.searchEngine }) {
                updateDraft(draft.pending.copy(searchEngine = it))
            },
        )
    }

    private fun showSiteSettings() {
        val tab = activeTab
        val identity = BrowserSiteIdentity(tab.origin, verifiedSiteOrigin())
        val settings = openBrowserSettings(R.string.browser_site_settings, siteButton) ?: return
        val screen = settings.screen
        val origin = identity.verifiedOrigin
        screen.group(null, browserSiteIdentityRow(context, style, identity))
        fun currentSite() = activeTab === tab && identity.canEdit(tab.origin)
        if (origin != null) {
            screen.group(R.string.browser_privacy,
                screen.toggle(R.string.browser_block_ads, checked = { blocksAds(origin) }, enabled = blocking,
                    detail = if (blocking) null else { _ -> R.string.browser_global_ad_blocking_off }) { enabled ->
                    if (!currentSite()) {
                        screen.showFeedback(context.getString(R.string.browser_site_changed))
                    } else {
                        val updated = browserAdExceptionsAfterChange(unblockedOrigins, origin, blockAds = enabled)
                        if (updated == null) {
                            screen.showFeedback(context.getString(R.string.browser_ad_exceptions_full))
                        } else if (updated != unblockedOrigins) {
                            unblockedOrigins = updated
                            preferences.edit().putStringSet("unblocked_origins", updated).apply()
                            if (blocking) settings.reloadOnReturn = true
                        }
                    }
                },
            )
        }
        val permissions = BrowserSitePermission.entries.map { permission ->
            if (origin == null || !supportsSitePermission(permission)) {
                screen.setting(permission.label, R.string.browser_unavailable)
            } else {
                screen.permission(
                    permission,
                    current = { sitePermissions.choice(origin, permission) },
                    openAndroidSettings = { recovery ->
                        if (currentSite()) openPermissionSettings(screen, recovery)
                        else screen.showFeedback(context.getString(R.string.browser_site_changed))
                    },
                ) { choice ->
                    if (currentSite()) {
                        setSitePermission(origin, permission, choice)
                    } else {
                        screen.showFeedback(context.getString(R.string.browser_site_changed))
                        false
                    }
                }
            }
        }
        screen.group(R.string.browser_permissions, *permissions.toTypedArray())
    }

    private fun openPermissionSettings(screen: BrowserSettings, recovery: BrowserPermissionRecovery) {
        val intent = when (recovery) {
            BrowserPermissionRecovery.APP_PERMISSION ->
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            BrowserPermissionRecovery.DEVICE_LOCATION -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            screen.showFeedback(context.getString(R.string.browser_android_settings_unavailable))
        } catch (_: SecurityException) {
            screen.showFeedback(context.getString(R.string.browser_android_settings_unavailable))
        }
    }

    private fun openBrowserSettings(title: Int, opener: View): SettingsPresentation? {
        if (!canPresentPage()) return null
        dismissTabUndo()
        activeTab.externalNavigation.clear()
        fullscreen.dismiss()
        dismissPopup()
        cancelSitePermissionRequests()
        cancelFileSelection()
        invalidateSharedPage()
        invalidateCdpPage()
        if (address.hasFocus()) requestFocus()
        hideAddressKeyboard()
        val screen = BrowserSettings(context, style, title, ::returnFromBrowserSettings)
        val settings = SettingsPresentation(screen, opener.takeIf { it.hasFocus() })
        browserSettings = settings
        browserToolbar.visibility = View.GONE
        pageContainer.visibility = View.GONE
        renderStatus()
        renderLoadingProgress()
        syncPageLifecycle()
        addView(screen, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        screen.focusBackAction()
        return settings
    }

    private fun returnFromBrowserSettings() {
        val settings = removeBrowserSettings() ?: return
        syncPageLifecycle()
        if (settings.reloadOnReturn) reload(explicitNavigation = false)
        settings.opener?.requestFocus()
    }

    private fun removeBrowserSettings(): SettingsPresentation? {
        val settings = browserSettings ?: return null
        dismissPopup()
        browserSettings = null
        settings.contentDraft?.discard()
        removeView(settings.screen)
        settings.screen.close()
        browserToolbar.visibility = View.VISIBLE
        pageContainer.visibility = View.VISIBLE
        renderStatus()
        renderLoadingProgress()
        return settings
    }

    private fun supportsSitePermission(permission: BrowserSitePermission): Boolean {
        val feature = when (permission) {
            BrowserSitePermission.CAMERA -> PackageManager.FEATURE_CAMERA_ANY
            BrowserSitePermission.MICROPHONE -> PackageManager.FEATURE_MICROPHONE
            BrowserSitePermission.LOCATION -> PackageManager.FEATURE_LOCATION
            BrowserSitePermission.MIDI_SYSEX -> PackageManager.FEATURE_MIDI
            BrowserSitePermission.PROTECTED_MEDIA -> return true
        }
        return context.packageManager.hasSystemFeature(feature)
    }

    private fun setSitePermission(origin: String, permission: BrowserSitePermission, choice: BrowserPermissionChoice): Boolean =
        setSitePermissions(origin, setOf(permission), choice)

    private fun setSitePermissions(
        origin: String, permissions: Set<BrowserSitePermission>, choice: BrowserPermissionChoice,
    ): Boolean {
        val previous = permissions.associateWith { sitePermissions.choice(origin, it) }
        val applied = sitePermissions.setChoices(origin, permissions, choice)
        if (applied == null) {
            showSitePermissionSaveFailure()
            return false
        }
        if (applied != choice) showSitePermissionSaveFailure(R.string.browser_legacy_permission_blocked)
        tabs.filter { it.origin == origin }.forEach { it.permissionDenials.applySiteChoice(permissions, applied) }
        if (applied == BrowserPermissionChoice.ALLOW) return true
        val changed = permissions.filter { previous[it] != applied }
        if (changed.isEmpty()) return true
        invalidateSharedPage()
        // A WebView can retain a grant after navigation. Replace every instance that received it.
        for (tab in tabs.filter { tab -> changed.any { (origin to it) in tab.permissionGrants } }) {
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
        return true
    }

    private fun showSitePermissionSaveFailure(messageId: Int = R.string.browser_site_permissions_full) {
        val message = context.getString(messageId)
        val settings = browserSettings
        if (settings != null) settings.screen.showFeedback(message) else showStatus(message)
    }

    private fun clearSessionCookies(screen: BrowserSettings) {
        invalidateSharedPage()
        val error = context.getString(R.string.browser_cookies_unavailable)
        runCatching { CookieManager.getInstance().removeSessionCookies(null) }
            .onSuccess { screen.clearFeedback(error) }
            .onFailure { screen.showFeedback(error) }
    }

    private fun confirmBrowserAction(
        anchor: View, title: String, detail: String, label: String, inSettings: Boolean = false, action: () -> Unit,
    ) {
        val cancel = panelAction(context.getString(R.string.rc_browser_cancel)) {}
        val confirm = panelAction(label, action = action).apply { filterTouchesWhenObscured = true }
        showPanel(anchor, title, inSettings = inSettings) {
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
            addView(style.text(context.getString(R.string.rc_browser_new_tab), heading = true, role = NativeTypographyRole.DISPLAY_SMALL).apply {
                setPaddingRelative(dp(16), 0, dp(16), dp(8))
            })
            if (recent.isNotEmpty()) {
                addView(panelHeading(context.getString(R.string.rc_browser_recent_visits)), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(12)
                })
            }
            addView(browserList {
                recent.forEachIndexed { index, entry ->
                    addPanelRow(historyEntry(entry) { openUrl(entry.url) }, divider = index > 0)
                }
                val history = if (recent.isEmpty()) browserEntry(context.getString(R.string.rc_browser_history), context.getString(R.string.rc_browser_history_empty), BrowserSymbol.HISTORY, ::showHistory)
                    else browserEntry(context.getString(R.string.rc_browser_all_history), null, BrowserSymbol.HISTORY, ::showHistory)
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
            secure -> context.getString(R.string.rc_browser_connection_secure)
            activeTab.pageAddress == null -> context.getString(R.string.rc_browser_no_site)
            else -> context.getString(R.string.rc_browser_connection_unverified)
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
        anchor: View, title: String, dispose: () -> Unit = {}, maxWidthDp: Int = 344, inSettings: Boolean = false,
        fill: NativeGroupLayout.() -> Unit,
    ) {
        val settings = browserSettings
        fun ownerVisible() = if (inSettings) settings != null && settings === browserSettings && canPresentBrowserUi()
            else canPresentPage() && sitePermissionRequest == null && fileSelection == null
        dismissPopup()
        if (!ownerVisible() || !anchor.isAttachedToWindow || !anchor.isShown) {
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
            if (ownerVisible()) action?.invoke()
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

    private fun compactToolbarIcon(symbol: BrowserSymbol, label: String, action: () -> Unit) =
        style.appearance.buttons.raisedIcon.let { recipe ->
            style.button("", recipe.copy(surface = recipe.surface.copy(
                minimumWidthDp = 40, minimumHeightDp = 40,
            )), action).apply {
                setLeadingIcon(context.getDrawable(symbol.drawable)?.mutate())
                contentDescription = label
                tooltipText = label
                filterTouchesWhenObscured = true
            }
        }

    private fun dp(value: Int) = style.dp(value)

    private fun beginSitePermissionRequest(
        tab: Tab,
        web: WebView,
        key: Any,
        requestedOrigin: String,
        permissions: Set<BrowserSitePermission>,
        respond: (Boolean) -> Unit,
    ) {
        if (sitePermissionRequests.any { it.key === key }) return
        val document = web.url
        val origin = browserPermissionOrigin(document, requestedOrigin)
        if (document == null || origin == null || sitePermissionRequests.size >= MAX_PENDING_SITE_PERMISSIONS ||
            fileSelection != null || (!hasWindowFocus() && sitePermissionRequest == null) ||
            !canPresentPage() || popup != null || cdpInvalidation != null ||
            tab !== activeTab || web !== tab.page || document != tab.pageAddress || tab.loadingFailed ||
            permissions.any { !supportsSitePermission(it) || sitePermissions.choice(origin, it) == BrowserPermissionChoice.BLOCK }) {
            respond(false)
            return
        }
        val request = SitePermissionRequest(tab, web, key, document, tab.loadingOperation, origin, permissions, respond)
        sitePermissionRequests.addLast(request)
        if (sitePermissionRequest === request) {
            invalidateSharedPage()
            resolveSitePermissionWhenVisible()
        }
    }

    private fun showSitePermissionPrompt(request: SitePermissionRequest) {
        val activity = context as? Activity
        if (activity == null) {
            finishSitePermissionRequest(allowed = false)
            return
        }
        val prompt = BrowserPermissionPromptSession(
            ownsRequest = { sitePermissionRequest === request && !request.confirmed },
            canAnswer = { canAnswerSitePermission(request) },
            onDecision = { allow -> decideSitePermission(request, allow) },
            onCancel = {
                if (sitePermissionRequest === request && !request.confirmed) finishSitePermissionRequest(allowed = false)
            })
        permissionPrompt = prompt
        val dialog = browserPermissionDialog(activity, style, request.origin, request.permissions,
            onCancel = prompt::cancel, block = prompt::block, allow = prompt::allow)
        permissionDialog = dialog
        try {
            dialog.showAtEdge(NativeDialogEdge.BOTTOM)
        } catch (_: WindowManager.BadTokenException) {
            finishSitePermissionRequest(allowed = false)
        }
    }

    private fun ownsSitePermissionDocument(request: SitePermissionRequest) =
        request.tab === activeTab && request.web === page && request.loadingOperation == request.tab.loadingOperation &&
            request.origin == request.tab.origin && request.document == request.tab.pageAddress &&
            request.document == request.web.url && !request.tab.loadingFailed

    private fun canAnswerSitePermission(request: SitePermissionRequest) =
        ownsSitePermissionDocument(request) && canActOnDocument(request.tab, request.web, request.document)

    @Suppress("DEPRECATION")
    private fun canActOnDocument(tab: Tab, web: WebView, document: String) =
        tab === activeTab && web === page && canPresentPage() && popup == null && cdpInvalidation == null &&
            document == tab.pageAddress && document == web.url && BrowserAddress.httpsOrigin(document) != null &&
            !tab.loadingFailed && web.certificate != null && (tab.pageReady || document == tab.committedPermissionUrl)

    private fun decideSitePermission(request: SitePermissionRequest, allow: Boolean) {
        if (sitePermissionRequest !== request || request.confirmed) return
        if (!canAnswerSitePermission(request)) {
            finishSitePermissionRequest(allowed = false)
            return
        }
        if (!allow) {
            request.tab.permissionDenials.block(request.permissions)
            finishSitePermissionRequest(allowed = false)
            setSitePermissions(request.origin, request.permissions, BrowserPermissionChoice.BLOCK)
            return
        }
        request.confirmed = true
        val androidPermissions = request.permissions.filterNot { it.androidAllows(context) }
            .flatMap { it.androidPermissions }.distinct().toTypedArray()
        request.awaitingAndroid = androidPermissions.isNotEmpty()
        dismissPermissionDialog()
        if (!request.awaitingAndroid) {
            post { resolveSitePermissionWhenVisible() }
            return
        }
        val activity = context as? PhoneActivity
        val started = activity?.requestBrowserPermissions(androidPermissions) { granted ->
            if (sitePermissionRequest === request) {
                request.awaitingAndroid = false
                request.androidDenied = request.permissions.any { !it.acceptsAndroidResult(androidPermissions, granted) }
                resolveSitePermissionWhenVisible()
            }
        } == true
        if (!started) finishSitePermissionRequest(allowed = false)
    }

    private fun resolveSitePermissionWhenVisible() {
        val request = sitePermissionRequest ?: return
        if (request.awaitingAndroid || !canPresentBrowserUi() || !hasWindowFocus()) return
        if (!ownsSitePermissionDocument(request) || !canPresentPage() || popup != null || cdpInvalidation != null ||
            request.tab.permissionDenials.blocks(request.permissions) ||
            request.permissions.any { sitePermissions.choice(request.origin, it) == BrowserPermissionChoice.BLOCK }) {
            finishSitePermissionRequest(allowed = false)
            return
        }
        // Startup scripts can request access before WebView reports its first visible commit.
        if (!request.tab.pageReady && request.document != request.tab.committedPermissionUrl) return
        if (!canAnswerSitePermission(request)) {
            finishSitePermissionRequest(allowed = false)
            return
        }
        if (BrowserSitePermission.LOCATION in request.permissions &&
            BrowserSitePermission.LOCATION.androidRecovery(context) == BrowserPermissionRecovery.DEVICE_LOCATION) {
            // WebView still owns the provider error after receiving the site's Allow.
            request.tab.locationWarning = true
            renderStatus()
        }
        if (!request.confirmed) {
            if (request.permissions.all {
                    sitePermissions.choice(request.origin, it) == BrowserPermissionChoice.ALLOW && it.androidAllows(context)
                }) {
                finishSitePermissionRequest(allowed = true)
            } else if (permissionDialog == null) {
                showSitePermissionPrompt(request)
            }
            return
        }
        if (request.androidDenied || request.permissions.any { !it.androidAllows(context) }) {
            finishSitePermissionRequest(allowed = false)
            showStatus(context.getString(R.string.browser_android_permission_denied))
            return
        }
        if (sitePermissions.setChoices(request.origin, request.permissions, BrowserPermissionChoice.ALLOW) == null) {
            finishSitePermissionRequest(allowed = false)
            showSitePermissionSaveFailure()
            return
        }
        finishSitePermissionRequest(allowed = true)
    }

    private fun finishSitePermissionRequest(allowed: Boolean?) {
        val request = sitePermissionRequests.removeFirstOrNull() ?: return
        dismissPermissionDialog()
        if (allowed == true) request.permissions.forEach { request.tab.permissionGrants.add(request.origin to it) }
        if (sitePermissionRequests.isNotEmpty()) post { resolveSitePermissionWhenVisible() }
        if (allowed != null) request.respond(allowed)
    }

    private fun cancelSitePermissionRequests() {
        val requests = sitePermissionRequests.toList()
        sitePermissionRequests.clear()
        dismissPermissionDialog()
        requests.forEach { it.respond(false) }
    }

    private fun forgetCanceledSitePermissionRequests(canceled: (SitePermissionRequest) -> Boolean) {
        val active = sitePermissionRequest ?: return
        sitePermissionRequests.removeAll { it !== active && canceled(it) }
        if (canceled(active)) finishSitePermissionRequest(allowed = null)
    }

    private fun dismissPermissionDialog() {
        permissionPrompt?.close()
        permissionPrompt = null
        val dialog = permissionDialog ?: return
        permissionDialog = null
        dialog.dismiss()
    }

    private fun beginFileSelection(
        tab: Tab,
        web: WebView,
        params: WebChromeClient.FileChooserParams,
        respond: ValueCallback<Array<Uri>>,
    ): Boolean {
        val document = web.url ?: return false
        if (!canActOnDocument(tab, web, document) || !hasWindowFocus() ||
            fileSelection != null || sitePermissionRequest != null) return false
        val intent = browserFilePickerIntent(params)
        if (intent == null) {
            showStatus(context.getString(R.string.browser_upload_files_only))
            return false
        }
        val activity = context as? PhoneActivity ?: return false
        val request = FileSelection(web, document, params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE, respond)
        pendingFilePicker.current = request
        invalidateSharedPage()
        val started = activity.launchBrowserFilePicker(intent) { resultCode, data ->
            if (pendingFilePicker.isCurrent(request)) {
                request.resultReceived = true
                request.result = if (resultCode == Activity.RESULT_OK)
                    browserSelectedDocuments(context, data, request.multiple) else null
                request.invalidResult = resultCode == Activity.RESULT_OK && request.result == null
                resolveFileSelectionWhenVisible()
            }
        }
        if (!started) {
            pendingFilePicker.current = null
            showStatus(context.getString(R.string.browser_upload_picker_unavailable))
        }
        return started
    }

    private fun resolveFileSelectionWhenVisible() {
        val request = fileSelection ?: return
        if (!request.resultReceived || !canPresentBrowserUi() || !hasWindowFocus()) return
        if (!canActOnDocument(activeTab, request.web, request.document)) {
            cancelFileSelection()
            return
        }
        pendingFilePicker.current = null
        request.respond.onReceiveValue(request.result)
        if (request.invalidResult) showStatus(context.getString(R.string.browser_upload_invalid_selection))
    }

    private fun cancelFileSelection() = pendingFilePicker.cancel()

    private fun openPageWindow(tab: Tab, source: WebView, userGesture: Boolean, result: Message): Boolean {
        val document = source.url ?: return false
        if (!canActOnDocument(tab, source, document) || !hasWindowFocus() ||
            sitePermissionRequest != null || fileSelection != null) return false
        if (!contentSettings.allowsPageWindow(
                userGesture = userGesture,
                openerIsAutomaticPopup = tab.popupProvenance.isAutomaticPopup,
                hasLiveAutomaticChild = tabs.any {
                    it.popupProvenance.isAutomaticChildOf(tab.popupProvenance, tab.loadingOperation, tab.restoredPopupLineage)
                },
            )) return false
        val transport = result.obj as? WebView.WebViewTransport ?: return false
        if (result.target == null) return false

        saveAddress()
        captureActiveTabPreview()
        val newTab = Tab(tab.popupProvenance.child(userGesture, tab.loadingOperation))
        val newPage = createPage(newTab) ?: return false
        tabs.add(newTab)
        showTab(newTab)
        transport.webView = newPage
        result.sendToTarget()
        onTabCountChanged()
        return true
    }

    fun handleDownloadPickerResult(request: Int, result: Int, data: Intent?): Boolean =
        downloads?.onActivityResult(request, result, data) == true

    private fun clearDownloadActivation(tab: Tab) {
        tab.downloadProvenance.clear()
        tab.downloadGeneration++
    }

    private fun offerDownload(tab: Tab, web: WebView, url: String?, userAgent: String?, disposition: String?, mime: String?) {
        if (web !== tab.page) return
        val get = tab.downloadProvenance.take(web, url)
        settleAttachmentNavigation(tab, web, url)

        val manager = downloads ?: return
        if (tab !== activeTab || !canPresentPage() || !hasWindowFocus() || popup != null ||
            cdpInvalidation != null || sitePermissionRequest != null || fileSelection != null) return
        val request = get?.let { BrowserDownloadRequest.from(url, userAgent, disposition, mime, it.cookieOrigin) }
        if (request == null) {
            showStatus(context.getString(R.string.browser_download_unavailable))
            return
        }
        fun visibleDocument(): BrowserDownloadConfirmationDocument {
            val active = activeTab
            val visiblePage = active.page
            return BrowserDownloadConfirmationDocument(
                active, visiblePage, visiblePage?.url, active.pageAddress, active.loadingOperation, active.downloadGeneration,
            )
        }
        val originalDocument = visibleDocument()
        fun canConfirm() = originalDocument.matches(visibleDocument()) && canPresentPage() &&
            !fullscreen.isShowing && cdpInvalidation == null

        fullscreen.dismiss(web)
        browserToolbar.doOnLayout {
            if (!canConfirm() || !hasWindowFocus() || popup != null || sitePermissionRequest != null ||
                fileSelection != null || !menu.isAttachedToWindow || !menu.isShown) return@doOnLayout
            confirmBrowserAction(menu, context.getString(R.string.browser_confirm_download),
                context.getString(R.string.browser_download_description, request.name, request.sourceOrigin),
                context.getString(R.string.browser_confirm_download_action)) {
                if (canConfirm()) {
                    val failure = BrowserDownloadFailureDelivery(
                        this, tab, PhoneBrowserView::downloadFailureTabs, PhoneBrowserView::showDownloadFailure,
                    )
                    manager.start(request, failure)
                }
            }
        }
    }

    private fun downloadFailureTabs(): List<Tab> = if (downloads?.disposed == false) tabs else emptyList()

    private fun showDownloadFailure(tab: Tab, message: String) = showStatus(message, tab)

    @Suppress("DEPRECATION")
    private fun documentBeforeNavigation(tab: Tab): BrowserDocumentBeforeDownload? {
        val web = tab.page ?: return null
        val url = tab.pageAddress
        return when {
            url == null && web.url == null -> BrowserDocumentBeforeDownload(null, null)
            tab.pageReady && url != null && url == web.url && web.certificate != null ->
                BrowserDocumentBeforeDownload(url, tab.title)
            else -> null
        }
    }

    @Suppress("DEPRECATION")
    private fun settleAttachmentNavigation(tab: Tab, web: WebView, url: String?) {
        val navigation = tab.attachmentNavigation ?: return
        if (navigation.operation != tab.loadingOperation ||
            !sameBrowserDownloadUrl(navigation.redirectedUrl ?: navigation.url, url) ||
            !sameBrowserDownloadUrl(navigation.url, tab.pageAddress)) return
        tab.attachmentNavigation = null
        tab.loadingProgress.end()
        val previous = navigation.previousDocument
        val history = if (previous == null) null else runCatching(web::copyBackForwardList).getOrNull()
        if (previous != null && history != null &&
            previous.stillDisplayed(web.url, history.currentItem?.url, web.certificate != null)) {
            tab.pageAddress = previous.url
            tab.title = previous.title
            tab.pageReady = previous.url != null
            tab.committedPermissionUrl = previous.url
            tab.loadingFailed = false
            if (previous.url == null) {
                destroyPage(tab)
                if (tab === activeTab) renderStartPage()
            }
            if (tab === activeTab && !tab.addressBinding.isDraft(address.text, tab.restoredDraft)) {
                bindAddress(previous.url.orEmpty())
            }
        }
        updateTabOverview(tab)
        if (tab === activeTab) {
            invalidateSharedPage()
            updateAddressGlyph()
            renderLoadingProgress()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun applyContentSettings(web: WebView) {
        web.settings.javaScriptEnabled = contentSettings.javaScript
        web.settings.javaScriptCanOpenWindowsAutomatically = contentSettings.allowAutomaticWindows
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, contentSettings.acceptThirdPartyCookies)
    }

    private fun createPage(tab: Tab = activeTab): WebView? {
        if (ControlExports.browserBusy) return null
        val web = try {
            WebView.setWebContentsDebuggingEnabled(false)
            WebView(context)
        } catch (_: RuntimeException) {
            showStatus(context.getString(R.string.rc_browser_webview_unavailable), tab)
            return null
        }
        web.isSaveEnabled = false
        web.settings.apply {
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
            setSupportMultipleWindows(true)
            setGeolocationEnabled(true)
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
        }
        configureBrowserCredentials(web)
        CookieManager.getInstance().setAcceptCookie(contentSettings.allowCookies)
        applyContentSettings(web)
        web.setOnScrollChangeListener { _, _, _, _, _ -> if (tab === activeTab) invalidateSharedPage() }
        web.webViewClient = BrowserClient(tab)
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView, filePathCallback: ValueCallback<Array<Uri>>, fileChooserParams: FileChooserParams,
            ): Boolean = beginFileSelection(tab, webView, fileChooserParams, filePathCallback)

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean =
                openPageWindow(tab, view, isUserGesture, resultMsg)

            override fun onCloseWindow(window: WebView) {
                if (tab.popupProvenance.openedByPage && window === tab.page) closeTab(tab, offerUndo = false)
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                val document = web.url
                val admitted = document != null && canActOnDocument(tab, web, document) && hasWindowFocus() &&
                    !address.hasFocus() && sitePermissionRequest == null && fileSelection == null
                fullscreen.show(web, view, callback, admitted)
            }

            override fun onHideCustomView() {
                fullscreen.dismiss(web, requestExit = false)
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                val permissions = BrowserSitePermission.fromWebResources(request.resources)
                if (permissions == null) {
                    request.deny()
                    return
                }
                beginSitePermissionRequest(tab, web, request, request.origin.toString(), permissions) { allowed ->
                    if (allowed) request.grant(permissions.mapNotNull { it.webResource }.toTypedArray()) else request.deny()
                }
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                forgetCanceledSitePermissionRequests { it.key === request }
            }

            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                beginSitePermissionRequest(tab, web, callback, origin, setOf(BrowserSitePermission.LOCATION)) { allowed ->
                    callback.invoke(origin, allowed, false)
                }
            }

            override fun onGeolocationPermissionsHidePrompt() {
                forgetCanceledSitePermissionRequests { it.web === web && BrowserSitePermission.LOCATION in it.permissions }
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
        web.setDownloadListener { url, userAgent, disposition, mime, _ ->
            offerDownload(tab, web, url, userAgent, disposition, mime)
        }
        tab.page = web
        observeDocumentReadiness(tab, web)
        if (tab === activeTab) attachPage(web)
        if (tab === activeTab && canPresentPage()) syncPageLifecycle() else web.onPause()
        return web
    }

    private fun attachPage(web: WebView) {
        removeStartPage()
        pageContainer.addView(web, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun startLoading(
        tab: Tab, url: String, explicitNavigation: Boolean = false, fromWebView: Boolean = false,
    ) {
        val previous = tab.attachmentNavigation?.previousDocument ?: documentBeforeNavigation(tab)
        if (!fromWebView) {
            tab.externalNavigation.clear()
            tab.documentReadiness.expectNavigation()
        }
        if (sitePermissionRequest?.tab === tab) cancelSitePermissionRequests()
        if (fileSelection?.web === tab.page) cancelFileSelection()
        tab.page?.let { fullscreen.dismiss(it) }
        if (tab === activeTab) invalidateSharedPage()
        tab.permissionDenials.clear()
        tab.locationWarning = false
        tab.pageReady = false
        tab.committedPermissionUrl = null
        tab.loadingFailed = false
        showStatus(null, tab)
        if (tab.pageAddress != url) tab.title = null
        tabPreviews.remove(tab)
        if (explicitNavigation) acceptNavigationAddress(url) else updateAddress(tab, url)
        updateTabOverview(tab)
        tab.loadingOperation = ++nextLoadingOperation
        tab.attachmentNavigation = PendingAttachmentNavigation(url, tab.loadingOperation, previous)
        tab.loadingProgress.start()
        if (tab === activeTab) renderLoadingProgress()
    }

    private fun renderFullscreenChrome() {
        browserToolbar.visibility = if (fullscreen.isShowing || tabOverview != null || browserSettings != null)
            View.GONE else View.VISIBLE
        if (fullscreen.isShowing) hideAddressKeyboard()
        invalidateSharedPage()
        renderStatus()
        renderLoadingProgress()
    }

    private fun renderLoadingProgress() {
        val loadingProgress = activeTab.loadingProgress
        progress.visibility = when {
            fullscreen.isShowing || tabOverview != null || browserSettings != null -> View.GONE
            loadingProgress.isLoading -> View.VISIBLE
            else -> View.INVISIBLE
        }
        progress.bind(loadingProgress.value / 100f, colors.primary, controls.outline, density,
            operationId = activeTab.loadingOperation, terminal = !loadingProgress.isLoading)
    }

    private fun observeDocumentReadiness(tab: Tab, web: WebView) {
        tab.navigationListener = runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.NAVIGATION_LISTENER)) return
            val listener = object : NavigationListener {
                override fun onNavigationStarted(navigation: Navigation) {
                    if (web === tab.page) {
                        val sameDocument = navigation.isSameDocument
                        tab.externalNavigation.start(navigation, navigation.url,
                            !sameDocument && navigation.wasInitiatedByPage(), SystemClock.uptimeMillis())
                        tab.documentReadiness.start(navigation, sameDocument)
                        pendingFilePicker.onNavigationStarted(web, sameDocument)
                        if (!sameDocument && sitePermissionRequest?.tab === tab) cancelSitePermissionRequests()
                        // Invalidate pending confirmations before exiting fullscreen, without consuming the observed GET.
                        tab.downloadGeneration =
                            browserDownloadGenerationAfterNavigationStart(tab.downloadGeneration, sameDocument)
                        fullscreen.navigationStarted(web, sameDocument)
                    }
                }

                override fun onNavigationCompleted(navigation: Navigation) {
                    if (web !== tab.page) return
                    tab.externalNavigation.complete(navigation, navigation.didCommit())
                    val newDocument = navigation.didCommit() && !navigation.isSameDocument
                    val page = if (newDocument && !navigation.didCommitErrorPage()) navigation.page else null
                    if (tab.documentReadiness.complete(navigation, newDocument, page, navigation.url)) {
                        restoreDocumentReadiness(tab, web)
                    }
                }

                override fun onPageLoadEvent(page: Page) {
                    if (web !== tab.page) return
                    tab.documentReadiness.load(page)
                    restoreDocumentReadiness(tab, web)
                }
            }
            WebViewCompat.addNavigationListener(web, listener)
            listener
        }.getOrNull()
    }

    private fun restoreDocumentReadiness(tab: Tab, web: WebView) {
        if (tab.pageReady || tab.loadingFailed || web !== tab.page) return
        val url = tab.documentReadiness.sameDocumentAddress(web.url, tab.pageAddress) { it.url } ?: return
        finishDocument(tab, web, url)
    }

    private fun finishDocument(tab: Tab, web: WebView, url: String) {
        clearDownloadActivation(tab)
        tab.attachmentNavigation = null
        tab.pageReady = !tab.loadingFailed && BrowserAddress.httpsOrigin(url) != null
        if (tab.pageReady) web.title?.let { updateTabTitle(tab, it) }
        if (tab === activeTab) {
            resolveSitePermissionWhenVisible()
            updateAddressGlyph()
            if (tab.pageReady && canPresentPage()) localHistory.record(url, tab.title)
        }
    }

    private fun reconcileLoadingProgress(tab: Tab, web: WebView) {
        if (tab.loadingProgress.reconcile(web.progress, web.url, tab.pageAddress) && tab === activeTab) renderLoadingProgress()
    }

    private fun showStatus(message: String?, tab: Tab = activeTab) {
        tab.status = message
        if (tab === activeTab) renderStatus()
    }

    private fun renderStatus() {
        val locationWarning = if (activeTab.locationWarning &&
            BrowserSitePermission.LOCATION.androidRecovery(context) == BrowserPermissionRecovery.DEVICE_LOCATION) {
            context.getString(R.string.browser_device_location_off_recovery)
        } else {
            activeTab.locationWarning = false
            null
        }
        val message = listOfNotNull(locationWarning, activeTab.status, debugFeedback).joinToString("\n")
        status.text = message
        status.visibility = if (message.isEmpty() || fullscreen.isShowing || tabOverview != null || browserSettings != null)
            View.GONE else View.VISIBLE
    }

    private fun failLoading(tab: Tab, message: String) {
        tab.externalNavigation.clear()
        tab.page?.let { fullscreen.dismiss(it) }
        if (sitePermissionRequest?.tab === tab) cancelSitePermissionRequests()
        if (fileSelection?.web === tab.page) cancelFileSelection()
        clearDownloadActivation(tab)
        tab.attachmentNavigation = null
        if (tab === activeTab) invalidateSharedPage()
        tab.documentReadiness.clear()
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
            if (originChanged) tab.page?.let { fullscreen.dismiss(it) }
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

    private fun canOfferExternalLink(tab: Tab, view: WebView) =
        tab === activeTab && view === tab.page && canPresentPage() && !fullscreen.isShowing &&
            sitePermissionRequest == null && fileSelection == null && cdpInvalidation == null && !tab.loadingFailed

    private fun offerExternalLink(tab: Tab, view: WebView, source: String, link: BrowserExternalLink) {
        val origin = BrowserAddress.httpsOrigin(source) ?: return
        val generation = tab.externalNavigation.generation
        fun current() = generation == tab.externalNavigation.generation && canOfferExternalLink(tab, view) &&
            runCatching { view.copyBackForwardList().currentItem?.url }.getOrNull() == source
        post {
            if (!current() || !hasWindowFocus() || popup != null) return@post
            val title = context.getString(R.string.browser_external_link_title)
            showPanel(menu, title) {
                addPanelRow(panelHeading(title))
                addPanelRow(panelDetail(origin))
                link.target?.let { target ->
                    addPanelRow(panelAction(context.getString(R.string.browser_external_link_open_app, target.label)) {
                        post {
                            if (current() && hasWindowFocus()) {
                                tab.externalNavigation.clear()
                                if (!openExternalLink(context, target)) {
                                    showStatus(context.getString(R.string.browser_external_link_no_app), tab)
                                    link.fallback?.let { offerExternalLink(tab, view, source, BrowserExternalLink(null, it)) }
                                }
                            }
                        }
                    }.apply { filterTouchesWhenObscured = true }, divider = true)
                }
                link.fallback?.let { fallback ->
                    addPanelRow(panelAction(context.getString(R.string.browser_external_link_open_site,
                        BrowserAddress.httpsOrigin(fallback))) {
                        post {
                            if (current() && hasWindowFocus()) {
                                tab.externalNavigation.clear()
                                openUrl(fallback)
                            }
                        }
                    }.apply { filterTouchesWhenObscured = true }, divider = true)
                }
                addPanelRow(panelAction(context.getString(android.R.string.cancel)) {}, divider = true)
            }
        }
    }

    private inner class BrowserClient(private val tab: Tab) : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val address = request.url.toString()
            val unsupported = BrowserAddress.navigationUri(address) == null
            if (view !== tab.page || !request.isForMainFrame) return unsupported
            val now = SystemClock.uptimeMillis()
            val source = view.url?.takeIf {
                request.hasGesture() && !request.isRedirect && request.method == "GET" &&
                    canActOnDocument(tab, view, it) && hasWindowFocus()
            }
            if (unsupported) {
                val document = tab.externalNavigation.intercept(address, source, request.isRedirect, now)
                val link = document?.takeIf { canOfferExternalLink(tab, view) && hasWindowFocus() && popup == null }
                    ?.let { browserExternalLink(address) }
                if (link == null || document == null) {
                    showStatus(context.getString(R.string.browser_external_link_blocked), tab)
                } else {
                    val pending = tab.attachmentNavigation?.takeIf {
                        it.previousDocument?.url == document
                    }
                    if (pending != null) settleAttachmentNavigation(tab, view, pending.redirectedUrl ?: pending.url)
                    offerExternalLink(tab, view, document, link)
                }
                return true
            }
            if (!request.isRedirect) {
                if (source == null) tab.externalNavigation.clear()
                else tab.externalNavigation.userLink(source, address, now)
            }
            if (sitePermissionRequest?.tab === tab) cancelSitePermissionRequests()
            if (fileSelection?.web === view) cancelFileSelection()
            clearDownloadActivation(tab)
            if (request.isRedirect) {
                val pending = tab.attachmentNavigation?.takeIf {
                    it.operation == tab.loadingOperation && sameBrowserDownloadUrl(it.url, tab.pageAddress)
                }
                if (pending != null) tab.attachmentNavigation = pending.copy(redirectedUrl = address)
            }
            if (tab === activeTab && request.hasGesture()) {
                if (!request.isRedirect && request.method == "GET") {
                    val initiator = view.url?.takeIf { canActOnDocument(tab, view, it) }?.let(BrowserAddress::httpsOrigin)
                    tab.downloadProvenance.authorize(view, address, initiator)
                }
                tab.pageAddress?.let(::acceptNavigationAddress)
            }
            return false
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (request.isForMainFrame) {
                tab.downloadProvenance.observe(view, request.url.toString(), request.method)
            }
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
                failLoading(tab, context.getString(R.string.rc_browser_secure_connection_failed))
            }
        }

        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
            if (view !== tab.page) return
            if (tab.navigationListener == null) {
                // On older providers this can bind an already observed user link, but cannot create one.
                tab.externalNavigation.start(Any(), url, pageInitiated = true, SystemClock.uptimeMillis())
            }
            startLoading(tab, url, fromWebView = true)
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            if (view === tab.page && view.url == url && tab.pageAddress == url && !tab.loadingFailed) {
                tab.externalNavigation.clear()
                tab.committedPermissionUrl = url
                tab.attachmentNavigation = null
                clearDownloadActivation(tab)
                if (tab === activeTab) resolveSitePermissionWhenVisible()
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (view !== tab.page) return
            if (view.url != url || tab.pageAddress != url) {
                restoreDocumentReadiness(tab, view)
                reconcileLoadingProgress(tab, view)
                return
            }
            finishDocument(tab, view, url)
            if (tab.loadingProgress.finish(url, view.url, tab.pageAddress)) {
                if (tab === activeTab) renderLoadingProgress()
            } else {
                reconcileLoadingProgress(tab, view)
            }
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            if (view !== tab.page) return
            if (tab === activeTab && url != tab.pageAddress) {
                tab.externalNavigation.clear()
                cancelSitePermissionRequests()
                cancelFileSelection()
                invalidateSharedPage()
            }
            updateAddress(tab, url)
            restoreDocumentReadiness(tab, view)
            reconcileLoadingProgress(tab, view)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (view === tab.page && request.isForMainFrame && request.url.toString() == tab.pageAddress) {
                failLoading(tab, context.getString(R.string.rc_browser_page_load_failed))
            }
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
            if (view === tab.page && request.isForMainFrame && request.url.toString() == tab.pageAddress) {
                showStatus(context.getString(R.string.rc_browser_http_error, errorResponse.statusCode), tab)
            }
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (view === tab.page) {
                if (tab === activeTab) invalidateCdpPage()
                destroyPage(tab)
                failLoading(tab, context.getString(R.string.rc_browser_page_closed))
            }
            return true
        }
    }

    private fun emptyResponse() = WebResourceResponse(
        "text/plain", "UTF-8", 204, "No Content", emptyMap(), ByteArrayInputStream(EMPTY_BODY),
    )

    private val invalidAddressNotice get() = context.getString(R.string.rc_browser_invalid_address)

    private companion object {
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
