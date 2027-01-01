package dev.aicore.app.phone.browser

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Parcel
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.LruCache
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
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
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.widget.doAfterTextChanged
import androidx.webkit.Navigation
import androidx.webkit.NavigationListener
import androidx.webkit.Page
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.aicore.app.R
import dev.aicore.app.phone.ControlExports
import dev.aicore.app.phone.PhoneBackTarget
import dev.aicore.app.phone.browserContentPreferences
import dev.aicore.app.phone.putBrowserContentSettings
import dev.aicore.app.phone.readCommittedBrowserContentPreferences
import dev.aicore.app.phone.PhoneActivity
import dev.aicore.app.phone.PhoneLocalNetworkAccess
import dev.aicore.app.phone.PhoneStyle
import dev.aicore.app.phone.phoneActionUnlocked
import dev.aicore.app.phone.browserAdExceptionsAfterChange
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.OutputStream
import java.lang.ref.WeakReference
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import smallthingz.ui.components.NativePermissionDialog
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeAnchoredMenuRecipe
import smallthingz.ui.components.NativeToolbarMenuContent
import smallthingz.ui.components.NativeToolbarMenuModel
import smallthingz.ui.components.NativeToolbarMenuRow
import smallthingz.ui.components.NativeToolbarPopupHost
import smallthingz.ui.components.NativeToolbarPopupSide
import smallthingz.ui.reverb.*
import kotlin.math.roundToInt

private const val MAX_PENDING_SITE_PERMISSIONS = 8
private const val MAX_ENCODED_TAB_PREVIEW_BYTES = 256 * 1024

internal class PhoneBrowserView(
    context: Context,
    private val style: PhoneStyle,
    private val closedTab: ClosedBrowserTab<Bundle>,
    private val onTabClosed: () -> Unit,
    private val onReopenClosedTab: () -> Unit,
    private val dismissTabUndo: () -> Unit,
    private val onTabCountChanged: () -> Unit = {},
) : ReverbBrowserChrome(context, style.reverbTheme, context.getString(R.string.rc_browser_address_hint),
    ReverbBrowserChromeAction("site", context.getString(R.string.browser_site_information), BrowserSymbol.WEB.chromeIcon()),
    ReverbBrowserChromeAction("tabs", context.getString(R.string.rc_browser_tabs), BrowserSymbol.TABS.chromeIcon()),
    ReverbBrowserChromeAction("menu", context.getString(R.string.rc_browser_menu), BrowserSymbol.MENU.chromeIcon())) {
    private val preferences = browserContentPreferences(context)
    private val downloadPreference = BrowserDownloadPreference(preferences)
    private val websiteDarkMode = BrowserWebsiteDarkMode(preferences) { style.dark }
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
        // WebView does not provide the target URL in onCreateWindow. Carry the
        // opener's exception until the new tab commits its first real document.
        @Volatile var popupOpenerOrigin: String? = null
        var popupTap: BrowserPopupTap? = null
        var popupGuard: androidx.webkit.ScriptHandler? = null
        var reloadWhenVisible = false
        var webAuthenticationConfiguration: BrowserWebAuthenticationResult? = null
        val captureOutputs = mutableListOf<BrowserCaptureOutput>()
        val downloadProvenance = BrowserDownloadProvenance()
        val externalNavigation = BrowserExternalNavigation()
        val oauthLoopback = BrowserOAuthLoopback()
        val oauthPrivacy = BrowserOAuthPrivacy()
        var oauthDelivery: BrowserOAuthCancellation? = null
        fun cancelOAuthDelivery() {
            val previous = oauthDelivery
            oauthDelivery = null
            previous?.cancel()
        }
        fun retireOAuth() {
            oauthLoopback.clear()
            cancelOAuthDelivery()
        }
        var attachmentNavigation: PendingAttachmentNavigation? = null
        var downloadGeneration = 0L
        val permissionGrants = mutableSetOf<Pair<String, BrowserSitePermission>>()
        val permissionDenials = BrowserDocumentPermissionDenials()
        @Volatile var origin: String? = null
            private set
        @Volatile var pageAddress: String? = null
            set(value) {
                if (field != value) previewId = null
                field = value
                origin = value?.let(BrowserAddress::httpsOrigin)
            }
        var previewCapture: BrowserTabStore.Capture? = null
        var previewCompareToken: Any? = null
        var previewId: String? = null
            set(value) {
                if (field != value) { previewCapture = null; previewCompareToken = null }
                field = value
            }
        var pendingRestore = false
        var title: String? = null
        var restorationNotice: String? = null
        var httpDiagnostic: String? = null
        var failure: PageFailure? = null
        val loadingProgress = BrowserLoadingProgress()
        var loadingOperation = 0L
        var loadingFailed = false
        var pendingHistoryVisit = false
        var pageReady = false
        val documentReadiness = BrowserDocumentReadiness<Navigation, Page>()
        var navigationListener: NavigationListener? = null
        var committedPermissionUrl: String? = null
        var autofillGeneration = 0L
        var autofillCommitted = false
        val addressBinding = BrowserAddressBinding()
        var restoredDraft = false
        var savedAddress: BrowserAddressBinding.Snapshot? = null
    }

    /** Immutable failure ownership; presentation never owns a navigation. */
    private class PageFailure(
        val message: String,
        val web: WebView?,
        val document: String?,
        val operation: Long,
        val retryUrl: String?,
    )

    private var initialTab = Tab()
    private var activeTab = initialTab
    private val tabs = mutableListOf(activeTab)
    private val externalReturn = BrowserExternalReturn<Tab>()
    private data class PageRoute(val tab: Tab, val address: String?, val fullscreen: Boolean)
    private data class BrowserBackKey(
        val tab: Tab,
        val page: WebView?,
        val address: String?,
        val rendererAddress: String?,
        val loadingOperation: Long,
        val historyRevision: Long,
        val entryRoute: Any?,
        val destination: Any,
        val blocker: Any?,
        val externalReceipt: Any?,
    )
    private data class HistoryBackPosition(
        val index: Int,
        val size: Int,
        val current: String,
        val previous: String,
    )

    private fun backDestination(): BackDestination = browserBackDestination(
        canGoBack = page?.canGoBack() == true,
        returnExternal = onExternalBack != null && externalReturn.receiptFor(activeTab) != null,
        standaloneLast = standalone != null && tabs.size == 1,
        hasTabOrDocument = tabs.size > 1 || page != null || activeTab.pageAddress != null || activeTab.failure != null,
    )
    private var historyRevision = 0L
    private var fullscreenPresentation = Any()
    private var entryRoute: Any? = null
    private val screenTransition = ReverbScreenTransition(this)
    private val page get() = activeTab.page
    private class SettingsPresentation(val screen: BrowserSettings, val opener: View?) {
        var handleBack: (() -> Unit)? = null
        var reloadOnReturn = false
        var contentDraft: BrowserContentDraft? = null
    }

    private var navigationPopup: ReverbBrowserChromePopup? = null
    private var popup: AutoCloseable? = null
        set(value) {
            if (field === value) return
            if (field === navigationPopup) navigationPopup = null
            field = value
            onBackTargetChanged?.invoke()
        }
    private var confirmation: ReverbConfirmationSheet? = null
        set(value) {
            if (field === value) return
            field = value
            onBackTargetChanged?.invoke()
        }
    private var pendingModalAction: (() -> Unit)? = null
        set(value) {
            if (field === value) return
            field = value
            onBackTargetChanged?.invoke()
        }
    private val chromeModalShowing get() = popup != null || confirmation != null || pendingModalAction != null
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
    private var downloadsPanel: ReverbBrowserPanelDownloads? = null
    private var downloadsBinding: BrowserDownloadPanelBinding? = null
    private val sitePermissionRequests = ArrayDeque<SitePermissionRequest>()
    private val sitePermissionRequest get() = sitePermissionRequests.firstOrNull()
    private var permissionDialog: NativePermissionDialog? = null
    private var permissionPrompt: BrowserPermissionPromptSession? = null

    private class FileSelection(
        val tab: Tab,
        val web: WebView,
        var document: String,
        val loadingOperation: Long,
        val picker: BrowserFilePickerRequest,
        val respond: ValueCallback<Array<Uri>>,
    ) {
        var awaitingAndroid = false
        var launched = false
        var cancelTransport: AutoCloseable? = null
        var capture: BrowserCaptureOutput? = null
        var resultReceived = false
        var invalidResult = false
        var result: Array<Uri>? = null
        var historyNavigation: FileSelectionHistoryNavigation? = null
    }

    /** Only an explicit same-document start may bridge the history/completion callback order. */
    private class FileSelectionHistoryNavigation(
        val navigation: Navigation,
        val document: String,
        var historyObserved: Boolean,
    ) {
        var committed = false
    }

    private var cancelingFileSelection = false
    private val pendingFilePicker = PendingBrowserFilePicker(FileSelection::web) { request ->
        onBackTargetChanged?.invoke()
        val cancellation = request.cancelTransport
        request.cancelTransport = null
        cancellation?.close()
        request.capture?.close()
        request.capture = null
        cancelingFileSelection = true
        try {
            request.respond.onReceiveValue(null)
        } finally {
            cancelingFileSelection = false
        }
    }
    private val fileSelection get() = pendingFilePicker.current
    private var tabOverview: BrowserTabOverview? = null
    private var safeInsets = Insets.NONE
    private var tabSelectorHadFocus = false
    private var tabOverviewScrollY = 0
    private var nextLoadingOperation = 0L
    // Published previews are shared with overview entries, card models and ImageView drawables.
    // Eviction releases only this cache's reference; it must never recycle a published bitmap.
    private val tabPreviews = object : LruCache<Tab, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: Tab, value: Bitmap) = value.allocationByteCount
    }
    // Historical pixels only; these records never own a Bitmap, Drawable, Tab or WebView.
    private class PreviewIdentity(tab: Tab, web: WebView, val document: String,
        val operation: Long, val privacyEpoch: Long) {
        val tab = WeakReference(tab)
        val web = WeakReference(web)
    }
    private class EncodedPreview(val identity: PreviewIdentity, overview: BrowserTabOverview,
        val bytes: ByteArray, val length: Int) {
        val overview = WeakReference(overview)
    }
    private class PreviewOutput : OutputStream() {
        val bytes = ByteArray(MAX_ENCODED_TAB_PREVIEW_BYTES)
        var length = 0
            private set
        var overflow = false
            private set
        private fun reserve(count: Int) {
            if (count > bytes.size - length) {
                overflow = true
                throw IOException("Tab preview exceeds memory budget")
            }
        }
        override fun write(value: Int) {
            reserve(1)
            bytes[length++] = value.toByte()
        }
        override fun write(source: ByteArray, offset: Int, count: Int) {
            if (offset < 0 || count < 0 || offset > source.size - count) throw IndexOutOfBoundsException()
            reserve(count)
            source.copyInto(bytes, length, offset, offset + count)
            length += count
        }
    }
    // Static nested work: never captures a View, Activity, live WebView or published Bitmap.
    // epoch is read/written only on main; cancellation is the only cross-thread mutable flag.
    private class PreviewEncodeWork(
        owner: PhoneBrowserView,
        val identity: PreviewIdentity,
        overview: BrowserTabOverview,
        var epoch: Long,
        val pixels: IntArray,
        val height: Int,
        val main: Handler,
    ) : Runnable {
        val owner = WeakReference(owner)
        val overview = WeakReference(overview)
        val cancelled = AtomicBoolean(false)
        val deliveryFailed = AtomicBoolean(false)

        @WorkerThread
        override fun run() {
            var bitmap: Bitmap? = null
            var output: PreviewOutput? = null
            var encoded = false
            try {
                if (!cancelled.get()) {
                    // This private bitmap is never published. Only this worker may recycle it.
                    val scratch = Bitmap.createBitmap(pixels, 256, height, Bitmap.Config.ARGB_8888)
                        .also { bitmap = it }
                    pixels.fill(0)
                    if (!cancelled.get()) {
                        val sink = PreviewOutput().also { output = it }
                        encoded = scratch.compress(Bitmap.CompressFormat.PNG, 100, sink) &&
                            !sink.overflow && sink.length > 0 && !cancelled.get()
                    }
                }
            } catch (_: IOException) {
                // Fixed-cap overflow is an optional-preview failure, never buffer growth.
            } catch (_: RuntimeException) {
                // No renderer or UI recovery work belongs on this thread.
            } catch (_: OutOfMemoryError) {
                // Native codec scratch is transient and is not covered by the byte cap.
            } finally {
                pixels.fill(0)
                bitmap?.recycle()
                if (!encoded) {
                    output?.bytes?.fill(0)
                    output = null
                }
            }
            // Posting failure must release the output too. Never call UI cleanup on this worker.
            var posted = false
            try {
                posted = main.post(PreviewEncodeCompletion(this, output))
            } catch (_: RuntimeException) {
                // The main owner observes failure at its next retention/recovery entry point.
            } catch (_: OutOfMemoryError) {
                // No UI access is safe here, even to reset its in-flight flag.
            } finally {
                if (!posted) {
                    output?.bytes?.fill(0)
                    cancelled.set(true)
                    deliveryFailed.set(true)
                }
            }
        }
    }

    private class PreviewEncodeCompletion(
        private val work: PreviewEncodeWork,
        private val output: PreviewOutput?,
    ) : Runnable {
        @MainThread
        override fun run() {
            val owner = work.owner.get()
            if (owner == null) output?.bytes?.fill(0)
            else owner.finishPreviewEncode(work, output)
        }
    }

    // The worker holds only bounded raster references and an opaque tab token, never a live WebView.
    private class PreviewCompareWork(
        owner: PhoneBrowserView,
        val store: BrowserTabStore,
        val previous: Bitmap,
        val bitmap: Bitmap,
        val prior: BrowserTabStore.Capture,
        val priorId: String,
        val operation: Long,
        val privacyEpoch: Long,
    ) : Runnable {
        val token = Any()
        private val owner = WeakReference(owner)
        val cancelled = AtomicBoolean(false)
        val deliveryFailed = AtomicBoolean(false)

        @WorkerThread
        override fun run() {
            val match = if (cancelled.get()) null else try {
                BrowserPreviewPixelMatch.compare(previous, bitmap)
            } catch (_: RuntimeException) { null }
              catch (_: OutOfMemoryError) { null }
            var posted = false
            try {
                posted = Handler(Looper.getMainLooper()).post {
                    owner.get()?.finishPreviewComparison(this, match)
                }
            } catch (_: RuntimeException) {
                // The UI owner drops a failed delivery at its next capture entry.
            } catch (_: OutOfMemoryError) {
                // Do not retain a failed optional delivery.
            } finally {
                if (!posted) { cancelled.set(true); deliveryFailed.set(true) }
            }
        }
    }

    private var activePreviewComparison: PreviewCompareWork? = null
    private var deferredPreviewComparison: PreviewCompareWork? = null

    // Controlled scheduling seam for ownership tests; production always starts a worker thread.
    private var previewEncodeExecutor: Executor = Executor { Thread(it, "BrowserPreviewEncoder").start() }
    private var pendingPreviewEncode: PreviewEncodeWork? = null
    private var capturedPreviewIdentity: PreviewIdentity? = null
    private var encodedPreview: EncodedPreview? = null
    // The window owner must opt in and revoke BEFORE setting FLAG_SECURE. Fail closed until wired.
    private var previewRetentionAllowed = false
    private var previewPrivacyEpoch = 0L
    private var previewWorkEpoch = 0L
    private val savedPreviewReads = BrowserPreviewReadOwner()
    private var previewCodecRunning = false
    private var addressKeyboardHidePending = false
    private var imeVisible = false
    private var browserForeground = false
    private var resumedPage: WebView? = null
    var onBrowserDebugging: (() -> Unit)? = null
    var onFeedback: ((String) -> Unit)? = null
    var onFeedbackRetired: (() -> Unit)? = null
    var onControlHome: (() -> Unit)? = null
    var onLastBlankBack: (() -> Unit)? = null
    var onExternalBack: ((BrowserExternalBackAttempt) -> Unit)? = null
    var onBackTargetChanged: (() -> Unit)? = null
    private var feedbackRevision = 0L
    private val pageContainer = pageHost
    private val fullscreen = BrowserFullscreen(pageContainer, ::renderFullscreenChrome)
    private var startPage: ReverbBrowserChromeStartPage? = null
    private var startPageHistory: List<BrowserHistory.Entry>? = null
    private var failurePage: ReverbBrowserChromeFailurePage? = null
    private var presentedFailure: PageFailure? = null
    private val tabSelector = tabsAction
    private val menu = menuAction
    private val siteButton = siteAction
    private val browserToolbar = chromeToolbar
    private val scrollDirection = BrowserScrollDirection(android.view.ViewConfiguration.get(context).scaledTouchSlop)

    private fun revealToolbar() {
        scrollDirection.reset()
        showToolbar()
    }

    private fun applyWebsiteTheme(web: WebView) {
        websiteDarkMode.applyTo(web)
        bindRendererScheme(web, websiteDarkMode.enabled)
    }

    private var addressTextBindingDepth = 0
    private var suggestions: ReverbAddressSuggestions? = null
    private val suggestAfterEdit = Runnable { showSuggestions() }
    private val address = addressEditor.apply {
        setOnFocusChangeListener { _, focused ->
            invalidateSharedPage()
            if (focused) revealToolbar()
            if (!focused) {
                dismissSuggestions()
                syncCommittedAddress()
            } else if (activeTab.addressBinding.isDraft(text, activeTab.restoredDraft)) {
                post(suggestAfterEdit)
            }
            updateAddressGlyph()
        }
        doAfterTextChanged {
            // Accessibility replacement need not focus the editor. Refresh passive site state
            // in both directions; host-owned binds retain their existing refresh ordering.
            if (addressTextBindingDepth == 0 && !hasFocus()) updateAddressGlyph()
            else updateAddressDirection()
            if (hasFocus() && addressTextBindingDepth == 0) {
                removeCallbacks(suggestAfterEdit)
                if (text.isNullOrBlank()) dismissSuggestions() else postDelayed(suggestAfterEdit, 75)
            }
        }
        setOnLongClickListener {
            // Native editing gestures remain available for draft text.
            val tab = activeTab
            if (tab.pageAddress == null || tab.addressBinding.isDraft(text, tab.restoredDraft) ||
                !canPresentPage() || !hasWindowFocus() || chromeModalShowing) false
            else { showSiteIdentity(); true }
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
    private var cdpInvalidation: (() -> Unit)? = null
    private lateinit var formControls: BrowserControls
    private val downloads = (context as? Activity)?.let { BrowserDownloads(it, ::drainDownloadPickerFeedback) }
    private val sharing = BrowserSharing(
        { page?.takeIf {
            activeTab.pageReady && canPresentPage() && !fullscreen.isShowing && !chromeModalShowing &&
                sitePermissionRequest == null && fileSelection == null && !address.hasFocus() &&
                !activeTab.addressBinding.isDraft(address.text, activeTab.restoredDraft)
        } },
        { blocksAds(activeTab.origin) }, ::navigate,
    )

    init {
        formControls = BrowserControls({ page?.takeIf {
            activeTab.pageReady && canPresentPage() && !fullscreen.isShowing && !chromeModalShowing &&
                sitePermissionRequest == null && fileSelection == null && !address.hasFocus() &&
                !activeTab.addressBinding.isDraft(address.text, activeTab.restoredDraft)
        } })
    }

    val canEnableCdp: Boolean get() = tabs.size == 1
    val tabUndoBottomInset: Int
        get() = browserTabUndoBottomObstruction(
            safeBottom = safeInsets.bottom,
            overviewClearance = tabOverview?.footerHeight,
            toolbarAtBottom = toolbarAtBottom,
            toolbarVisible = browserToolbar.visibility == View.VISIBLE,
            toolbarHeight = browserToolbar.height.takeIf { it > 0 } ?: browserToolbar.measuredHeight,
            toolbarBottomMargin = (browserToolbar.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0,
        )

    /** The outer frame retains its own edges and forwards only the insets this browser owns. */
    fun applySafeInsets(insets: Insets) {
        if (panelClosed) return
        safeInsets = insets
        bindSafeInsets()
    }

    private fun bindSafeInsets() {
        val overview = tabOverview
        if (overview == null) {
            applyContentSafeInsets(safeInsets)
        } else {
            applyContentSafeInsets(Insets.of(safeInsets.left, safeInsets.top, safeInsets.right, 0))
            overview.applySafeInsets(Insets.of(0, 0, 0, safeInsets.bottom))
        }
    }

    internal var standalone: WebAppTarget? = null
    private var tabStore: BrowserTabStore? = null

    fun connectTabStore(restore: Boolean) {
        retirePreviewComparisons()
        tabStore?.retirePendingRetries()
        val store = BrowserTabStore(context)
        tabStore = store
        if (!restore) return
        val session = store.read() ?: return
        tabs.clear()
        val lineage = session.popupLineage()
        session.tabs.mapIndexedTo(tabs) { index, entry ->
            Tab(lineage[index], restoredPopupLineage = true).apply {
                pageAddress = entry.url
                title = entry.title
                previewId = entry.preview.takeIf { previewRetentionAllowed }
                pendingRestore = entry.url != null
            }
        }
        initialTab = tabs.first()
        showTab(tabs[session.selected])
    }

    private fun saveTabs() {
        val store = tabStore ?: return
        val selected = tabs.indexOf(activeTab)
        if (selected < 0 || panelClosed) return
        val entries = tabs.map { tab ->
            val popup = tab.popupProvenance
            val opener = if (popup.isAutomaticPopup) tabs.indexOfFirst {
                popup.isAutomaticChildOf(it.popupProvenance, it.loadingOperation, restoredOpener = true)
            } else null
            val sensitive = tab.oauthPrivacy.historySensitive || tab.oauthPrivacy.currentSensitive(tab.pageAddress)
            BrowserTabSession.Entry(tab.oauthPrivacy.stableAddress(tab.pageAddress), tab.title.takeUnless { sensitive },
                tab.previewId.takeUnless { sensitive }, popup.openedByPage, opener)
        }
        store.save(BrowserTabSession(entries, selected))
    }

    private fun clearSavedPreviews() {
        retirePreviewComparisons()
        if (tabs.none { it.previewId != null }) return
        tabs.forEach { it.previewId = null }
        saveTabs()
    }

    private fun loadSavedPreviews() {
        val store = tabStore ?: return
        val overview = tabOverview ?: return
        if (!previewRetentionAllowed || !canUseTabPreviews() || !canPresentBrowserUi()) return
        val lease = savedPreviewReads.begin() ?: return
        val epoch = previewWorkEpoch
        for (tab in tabs) {
            val id = tab.previewId ?: continue
            if (tab.oauthPrivacy.historySensitive || tabPreviews.get(tab) != null) continue
            store.load(id, lease) { bitmap ->
                if (bitmap != null) {
                    if (savedPreviewReads.owns(lease) && epoch == previewWorkEpoch && tabOverview === overview &&
                        tab in tabs && !tab.oauthPrivacy.historySensitive && tab.previewId == id && previewRetentionAllowed && canUseTabPreviews() &&
                        canPresentBrowserUi() && tabPreviews.get(tab) == null) {
                        tabPreviews.put(tab, bitmap)
                        updateTabOverview(tab)
                    } else {
                        // Only this newly decoded, unpublished bitmap is ours to recycle.
                        bitmap.recycle()
                    }
                }
            }
        }
    }

    data class RecreationState(val tabs: List<TabState>, val activeIndex: Int, val externalIndex: Int = -1,
        val externalMode: BrowserExternalReturnMode? = null)

    data class TabState(
        val address: BrowserAddressBinding.Snapshot?,
        val pageUrl: String?,
        val title: String?,
        val hadPage: Boolean,
        val history: Bundle?,
        val popupProvenance: BrowserPopupProvenance,
        val previewId: String?,
        val pendingRestore: Boolean,
    )

    init {
        positionToolbar(preferences.getBoolean("bottom_address_bar", false))
        chromeInputAllowed = { canPresentPage() && !fullscreen.isShowing && !chromeModalShowing &&
            sitePermissionRequest == null && fileSelection == null }
        onChromeAction = { id ->
            when (id) {
                "site" -> showSiteIdentity()
                "tabs" -> showTabs()
                "menu" -> showNavigationMenu()
            }
        }
        canSwipeToolbar = ::canSwipeTabs
        onToolbarSwipe = ::switchTabFromToolbar
        renderStartPage()
        updateTabSelector()
        updateAddressGlyph()
        requestFocus()
        transitionToPage()
    }

    fun captureForRecreation(): RecreationState {
        if (tabOverview == null) saveAddress()
        return RecreationState(tabs.map { tab ->
            val saved = saveHistory(tab)
            if (tab.oauthPrivacy.historySensitive || tab.oauthPrivacy.currentSensitive(tab.pageAddress)) {
                val stable = tab.oauthPrivacy.stableAddress(tab.pageAddress)
                TabState(null, stable, null, stable != null, null, tab.popupProvenance, null, stable != null)
            } else {
                val currentUrl = saved?.first ?: retainedBrowserAddress(tab.pageAddress)
                TabState(tab.savedAddress?.takeUnless { sensitiveOAuthAddress(it.text) }, currentUrl,
                    tab.title, tab.pageAddress != null || saved != null, saved?.second,
                    tab.popupProvenance, tab.previewId, tab.pendingRestore)
            }
        }, tabs.indexOf(activeTab), tabs.indexOfFirst { externalReturn.receiptFor(it) != null },
            tabs.firstNotNullOfOrNull(externalReturn::receiptFor)?.mode)
    }

    fun restoreAfterRecreation(state: RecreationState) {
        invalidateRetainedPreview()
        val restored = state.tabs.map { saved ->
            Tab(saved.popupProvenance, restoredPopupLineage = true).apply {
                val sensitive = sensitiveOAuthAddress(saved.pageUrl) || sensitiveOAuthAddress(saved.address?.text)
                pageAddress = retainedBrowserAddress(saved.pageUrl)
                title = saved.title.takeUnless { sensitive }
                previewId = saved.previewId.takeIf { previewRetentionAllowed && !sensitive }
                pendingRestore = saved.pendingRestore && !sensitive
                savedAddress = saved.address.takeUnless { sensitive }
                val pageRestored = !sensitive && saved.history?.let { restoreHistory(this, it) } == true
                val pageMissing = !sensitive && saved.hadPage && !pageRestored && !pendingRestore
                val addressTooLong = !sensitive && saved.address?.tooLong == true
                // A retained URL without a restored renderer still needs a visible Reload action.
                if (pageMissing && saved.pageUrl != null && failure == null) {
                    failLoading(this, context.getString(R.string.rc_browser_restore_page_failed))
                }
                val needsPageNotice = pageMissing && failure == null
                restorationNotice = when {
                    needsPageNotice && addressTooLong -> context.getString(R.string.rc_browser_restore_page_address_failed)
                    needsPageNotice -> context.getString(R.string.rc_browser_restore_page_failed)
                    addressTooLong -> context.getString(R.string.rc_browser_restore_address_too_long)
                    else -> null
                }
            }
        }
        tabs.clear()
        tabs.addAll(restored)
        externalReturn.clear()
        state.externalMode?.let { mode -> tabs.getOrNull(state.externalIndex)?.let { externalReturn.claim(it, mode) } }
        showTab(tabs[state.activeIndex])
        onTabCountChanged()
    }

    private fun saveAddress() {
        if (activeTab.oauthPrivacy.historySensitive || activeTab.oauthPrivacy.currentSensitive(activeTab.pageAddress) ||
            sensitiveOAuthAddress(address.text.toString())) {
            activeTab.savedAddress = null
            return
        }
        activeTab.savedAddress = activeTab.addressBinding.capture(
            address.text, address.hasFocus(), activeTab.restoredDraft, address.selectionStart, address.selectionEnd,
        )
    }

    private fun showTab(tab: Tab) {
        revealToolbar()
        if (tab !== activeTab) invalidateRetainedPreview()
        retireFeedback()
        removeFailurePage()
        fullscreen.dismiss()
        if (tab !== activeTab) {
            retireLocalNavigation()
            retireBrowserAutofill(activeTab)
            incomingGoogleAuthorization?.let(::retireIncomingGoogleAuthorization)
            dismissBrowserModal()
            activeTab.externalNavigation.clear()
            activeTab.popupTap = null
            activeTab.retireOAuth()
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
        renderFailurePage()
        tab.restorationNotice?.let { message ->
            tab.restorationNotice = null
            showFeedback(message, tab)
        }
        syncPageLifecycle()
        val url = tab.pageAddress.orEmpty()
        val text = saved?.restoredText(tab.pageAddress) ?: url
        bindAddress(url)
        tab.restoredDraft = saved?.restoresDraft == true
        if (tab.restoredDraft) setBoundAddressText(text)
        if (tabOverview == null && saved?.focused == true) address.requestFocus()
        else if (wasEditingAddress) {
            addressKeyboardHidePending = true
            applyAddressKeyboardHideWhenFocused()
        }
        saved?.selectionIn(text)?.let { (start, end) ->
            // The retained display text can outlive the URL bound to the editor.
            val length = address.length()
            address.setSelection(start.coerceAtMost(length), end.coerceAtMost(length))
        }
        alignCommittedAddress()
        updateAddressGlyph()
        renderLoadingProgress()
        updateTabSelector()
        transitionToPage()
        saveTabs()
        onBackTargetChanged?.invoke()
    }

    private fun transitionToPage() {
        if (tabOverview == null && browserSettings == null && downloadsPanel == null) {
            transitionToBrowserRoute(PageRoute(activeTab, activeTab.pageAddress, fullscreen.isShowing))
        }
    }

    private fun transitionToBrowserRoute(route: Any) {
        if (entryRoute == route) return
        entryRoute = route
        screenTransition.transitionTo(route)
        onBackTargetChanged?.invoke()
    }

    private fun canSwipeTabs() =
        tabs.size > 1 && !address.hasFocus() && hasWindowFocus() && !fullscreen.isShowing &&
            !chromeModalShowing && sitePermissionRequest == null && fileSelection == null && canPresentPage()

    private fun switchTabFromToolbar(direction: Int) {
        if (!canSwipeTabs()) return
        val step = if (layoutDirection == LAYOUT_DIRECTION_RTL) direction else -direction
        val tab = tabs.getOrNull(tabs.indexOf(activeTab) + step) ?: return
        saveAddress()
        captureActiveTabPreview()
        showTab(tab)
    }

    private fun newTab() {
        if (!canPresentBrowserUi() || browserSettings != null || downloadsPanel != null) return
        if (tabOverview == null) {
            saveAddress()
            // The menu retires its modal before dispatch; capture before detaching the outgoing page.
            captureActiveTabPreview()
        }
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
        externalReturn.retire(tab)
        invalidateCdpPage()
        var undoAdmitted = offerUndo
        if (offerUndo) {
            if (tab === activeTab && tabOverview == null) saveAddress()
            val history = saveHistory(tab)
            if (tab.oauthPrivacy.historySensitive || tab.oauthPrivacy.currentSensitive(tab.pageAddress) ||
                sensitiveOAuthAddress(tab.savedAddress?.text)) {
                undoAdmitted = false
                closedTab.clear()
                dismissTabUndo()
            } else {
                closedTab.remember(index, tabs.size == 1, tab.pageAddress != null || history != null,
                    history?.second, tab.popupProvenance, tab.savedAddress,
                    pageUrl = history?.first ?: retainedBrowserAddress(tab.pageAddress), title = tab.title)
            }
        }
        val selectedIndex = tabs.indexOf(activeTab)
        tabs.removeAt(index)
        val nextIndex = browserTabIndexAfterClose(selectedIndex, index, tabs.size)
        // Keep the browser alive. Undo replaces this placeholder unless the user edits it.
        val nextTab = if (nextIndex == null) {
            removeTabOverview()
            initialTab = Tab()
            tabs.add(initialTab)
            initialTab
        } else tabs[nextIndex]
        if (nextTab !== activeTab) showTab(nextTab)
        destroyPage(tab)
        saveTabs()
        bindTabOverview()
        updateTabSelector()
        onTabCountChanged()
        if (undoAdmitted) onTabClosed()
    }

    fun reopenClosedTab() {
        if (!canPresentBrowserUi() || browserSettings != null || downloadsPanel != null || fullscreen.isShowing ||
            chromeModalShowing || sitePermissionRequest != null || fileSelection != null) return
        val saved = closedTab.take() ?: return
        if (sensitiveOAuthAddress(saved.pageUrl) || sensitiveOAuthAddress(saved.address?.text)) return
        if (tabOverview == null) {
            saveAddress()
            captureActiveTabPreview()
        }
        invalidateCdpPage()
        val tab = Tab(saved.popupProvenance, restoredPopupLineage = true).apply {
            pageAddress = saved.pageUrl
            title = saved.title
            savedAddress = saved.address
        }
        if (saved.history?.let { restoreHistory(tab, it) } != true && saved.hadPage) {
            failLoading(tab, context.getString(R.string.rc_browser_restore_closed_page_failed))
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

    private fun historyContainsOAuth(history: WebBackForwardList): Boolean =
        sensitiveOAuthHistory((0 until history.size).asSequence().map { index ->
            val item = history.getItemAtIndex(index)
            item?.url to item?.originalUrl
        })

    private fun saveHistory(tab: Tab): Pair<String, Bundle>? {
        val web = tab.page ?: return null
        if (tab.oauthPrivacy.historySensitive || tab.oauthPrivacy.currentSensitive(tab.pageAddress)) return null
        return try {
            if (historyContainsOAuth(web.copyBackForwardList())) {
                tab.oauthPrivacy.markHistorySensitive()
                tab.savedAddress = null
                invalidateRetainedPreview(tab)
                tabPreviews.remove(tab)
                tab.previewId = null
                return null
            }
            val state = Bundle()
            val history = web.saveState(state) ?: return null
            // The serializer's own returned list must also be safe.
            if (historyContainsOAuth(history)) {
                tab.oauthPrivacy.markHistorySensitive()
                tab.savedAddress = null
                invalidateRetainedPreview(tab)
                tabPreviews.remove(tab)
                tab.previewId = null
                return null
            }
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
        val url = retainedBrowserAddress(history.currentItem?.url) ?: return null
        for (index in 0 until history.size) {
            val item = history.getItemAtIndex(index) ?: return null
            if (retainedBrowserAddress(item.url) == null || retainedBrowserAddress(item.originalUrl) == null) return null
        }
        return url
    }

    private fun acceptNavigationAddress(url: String) {
        if (activeTab.pageAddress != url) invalidateRetainedPreview(activeTab)
        activeTab.pageAddress = url
        activeTab.restoredDraft = false
        updateAddressGlyph()
        // Same-document history does not pass through onPageStarted.
        retireFeedback()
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

    private fun canSubmitOmnibox() = canPresentPage() && hasWindowFocus() && !chromeModalShowing &&
        !fullscreen.isShowing && browserActionOwnerPresent(address) && sitePermissionRequest == null && fileSelection == null

    private fun dismissSuggestions() {
        address.removeCallbacks(suggestAfterEdit)
        val panel = suggestions ?: return
        suggestions = null
        panel.close()
    }

    private fun showSuggestions() {
        val wasShowing = suggestions != null
        dismissSuggestions()
        if (!address.hasFocus() || !canSubmitOmnibox()) return
        val input = address.text.toString()
        val engine = contentSettings.searchEngine
        val results = browserSuggestions(input, localHistory.recent(), engine)
        if (results.isEmpty()) return
        val tab = activeTab
        val engineName = context.searchOptions(engine).optionLabel(engine)
        val matches = results.map { result ->
            val visit = result.visit
            val title = visit?.title?.takeIf { it.isNotBlank() } ?: result.text
            val detail = if (visit == null) engineName else visit.url.takeUnless { it == title }
            val edit = if (result.text != input.trim()) context.getString(R.string.browser_edit_suggestion, result.text) else null
            ReverbAddressMatch(title, detail, visit != null, edit)
        }
        lateinit var panel: ReverbAddressSuggestions
        fun current() = suggestions === panel && activeTab === tab && address.hasFocus() &&
            TextUtils.equals(address.text, input) && engine == contentSettings.searchEngine && canSubmitOmnibox()
        panel = ReverbAddressSuggestions(this, style.reverbTheme, matches,
            R.drawable.rc_material_search, R.drawable.rc_material_history, !wasShowing,
            select = { if (current()) submitOmnibox(results[it].text) },
            edit = {
                if (current()) {
                    dismissSuggestions()
                    setBoundAddressText(results[it].text)
                    address.setSelection(address.length())
                }
            })
        suggestions = panel
    }

    private fun submitOmnibox(input: String) {
        if (!canSubmitOmnibox()) return
        if (refuseLocalCallbackNavigation(input, clearDraft = true)) return
        val url = BrowserAddress.fromOmnibox(input, contentSettings.searchEngine)
        if (reviewBrowserGoogleNavigation(input.trim(), url, clearDraft = true) != null) return
        if (url == null) showFeedback(invalidAddressNotice)
        else if (PhoneLocalNetworkAccess.missingForBrowser(context, url)) requestLocalNetworkNavigation(input, url)
        else openUrl(url)
    }

    private data class LocalNavigationReceipt(val tab: Tab, val web: WebView?, val operation: Long,
        val epoch: Long, val draft: String, val url: String)
    private var localNavigationEpoch = 0L
    private var approvedLocalNavigation: LocalNavigationReceipt? = null

    private fun retireLocalNavigation() {
        ++localNavigationEpoch
        approvedLocalNavigation = null
    }

    private fun requestLocalNetworkNavigation(input: String, url: String) {
        retireLocalNavigation()
        val tab = activeTab
        val receipt = LocalNavigationReceipt(tab, tab.page, tab.loadingOperation, localNavigationEpoch, input, url)
        val activity = context as? PhoneActivity
        val started = activity?.requestBrowserPermissions(arrayOf(PhoneLocalNetworkAccess.permission)) { granted ->
            if (localNavigationEpoch != receipt.epoch || activeTab !== tab || tab.page !== receipt.web ||
                tab.loadingOperation != receipt.operation || address.text.toString() != receipt.draft) return@requestBrowserPermissions
            if (PhoneLocalNetworkAccess.permission in granted && !PhoneLocalNetworkAccess.missingForBrowser(context, url)) {
                approvedLocalNavigation = receipt
                continueLocalNetworkNavigation()
            } else showFeedback(context.getString(R.string.rc_local_network_permission_required))
        } == true
        if (!started) showFeedback(context.getString(R.string.rc_local_network_permission_required))
    }

    private fun continueLocalNetworkNavigation() {
        val receipt = approvedLocalNavigation ?: return
        if (localNavigationEpoch != receipt.epoch || activeTab !== receipt.tab || receipt.tab.page !== receipt.web ||
            receipt.tab.loadingOperation != receipt.operation || address.text.toString() != receipt.draft) {
            approvedLocalNavigation = null
            return
        }
        if (!canSubmitOmnibox()) return
        approvedLocalNavigation = null
        if (!PhoneLocalNetworkAccess.missingForBrowser(context, receipt.url)) openUrl(receipt.url)
    }

    private var incomingGoogleAuthorization: BrowserIncomingLink? = null
    private var incomingGooglePopup: AutoCloseable? = null
    private var incomingGoogleRetired: (() -> Unit)? = null

    private fun finishIncomingGoogleAuthorization(receipt: BrowserIncomingLink) {
        if (incomingGoogleAuthorization !== receipt) return
        incomingGoogleAuthorization = null
        incomingGooglePopup = null
        receipt.retire()
        val retired = incomingGoogleRetired
        incomingGoogleRetired = null
        retired?.invoke()
    }

    internal fun retireIncomingGoogleAuthorization(receipt: BrowserIncomingLink) {
        if (incomingGoogleAuthorization !== receipt) return
        val owner = incomingGooglePopup
        finishIncomingGoogleAuthorization(receipt)
        if (owner != null && popup === owner) {
            popup = null
            owner.close()
        }
    }

    private fun pageActionChromeAvailable() = BrowserIncomingLink.pageActionChromeAvailable(
        popup, incomingGooglePopup, incomingGoogleAuthorization != null, confirmation != null, pendingModalAction != null)

    private fun hasCurrentPageAuthorizationPrompt(tab: Tab, web: WebView?): Boolean {
        if (web == null) return false
        val now = SystemClock.uptimeMillis()
        val visible = canOfferExternalLink(tab, web)
        fun providerOrigin() = BrowserAddress.httpsOrigin(web.url.orEmpty())?.takeIf {
            it == BrowserAddress.httpsOrigin(tab.pageAddress.orEmpty())
        }
        return tab.oauthLoopback.hasCurrentPrompt(::providerOrigin, visible, now) ||
            tab.externalNavigation.hasCurrentPrompt(
                { externalPromptSource(tab, web) }, visible, now)
    }

    /** A current page redirect/callback is already admitted and may be
     * single-use. An incoming, not-yet-started Google review yields to it;
     * retire exactly that review and say why rather than keeping two prompts. */
    private fun yieldIncomingGoogleReviewToPageAction(tab: Tab) {
        if (tab !== activeTab) return
        val receipt = incomingGoogleAuthorization ?: return
        retireIncomingGoogleAuthorization(receipt)
        if (canPresentPage()) showFeedback(context.getString(R.string.browser_google_auth_busy), tab)
    }

    /** Initial external authorization choice, never an embedded load or local
     * callback. The exact visible tab/document/operation owns this review. */
    internal fun offerIncomingGoogleAuthorization(receipt: BrowserIncomingLink,
        admitted: () -> Boolean, retired: () -> Unit) =
        offerGoogleAuthorization(receipt, admitted, retired, deferPresentation = false)

    private fun offerGoogleAuthorization(receipt: BrowserIncomingLink,
        admitted: () -> Boolean, retired: () -> Unit, deferPresentation: Boolean) {
        val tab = activeTab
        val web = tab.page
        val document = tab.pageAddress
        val operation = tab.loadingOperation
        fun current() = incomingGoogleAuthorization === receipt && admitted() &&
            receipt.live(SystemClock.elapsedRealtime()) && canPresentPage() && !fullscreen.isShowing &&
            sitePermissionRequest == null && fileSelection == null && cdpInvalidation == null &&
            activeTab === tab && tab.page === web && tab.pageAddress == document && tab.loadingOperation == operation
        fun finish() = finishIncomingGoogleAuthorization(receipt)
        if (receipt.kind != BrowserIncomingLink.Kind.GOOGLE || !admitted()) {
            retired()
            return
        }
        if (BrowserIncomingLink.reviewBlocked(incomingGoogleAuthorization != null, chromeModalShowing) {
                hasCurrentPageAuthorizationPrompt(tab, web)
            }) {
            retired()
            showFeedback(context.getString(R.string.browser_google_auth_busy), tab)
            return
        }
        incomingGoogleAuthorization = receipt
        incomingGoogleRetired = retired
        fun present() = browserToolbar.doOnLayout {
            if (!current() || !hasWindowFocus() || chromeModalShowing) {
                val notify = incomingGoogleAuthorization === receipt && admitted() && canPresentPage()
                val message = if (chromeModalShowing) R.string.browser_google_auth_busy else R.string.browser_google_auth_expired
                finish()
                if (notify) showFeedback(context.getString(message), tab)
                return@doOnLayout
            }
            if (hasCurrentPageAuthorizationPrompt(tab, web)) {
                finish()
                showFeedback(context.getString(R.string.browser_google_auth_busy), tab)
                return@doOnLayout
            }
            val title = context.getString(R.string.browser_google_auth_external_title)
            val model = BrowserMenuModel(ReverbBrowserChromeMenuKind.EXTERNAL_LINK, title).apply {
                heading = title
                detail = context.getString(R.string.browser_google_auth_external_reason)
            }
            model.row(context.getString(R.string.browser_google_auth_external_action)) {
                if (current() && hasWindowFocus()) {
                    val url = receipt.takeGoogle(SystemClock.elapsedRealtime())
                    finish()
                    if (url != null && !openGoogleAuthorizationInExternalBrowser(context, url))
                        showFeedback(context.getString(R.string.browser_external_browser_unavailable), tab)
                } else finish()
            }
            model.row(context.getString(android.R.string.cancel)) { finish() }
            showPanel(menu, model, ::current, onRetired = ::finish)
            if (incomingGoogleAuthorization === receipt) incomingGooglePopup = popup
        }
        if (deferPresentation) post { present() } else present()
    }

    /** Direct browser entry uses the same exact provider review as ACTION_VIEW.
     * No raw request survives in the omnibox, history, pending owner, or a
     * destroyed document. The caller may further restrict the page owner. */
    private fun reviewBrowserGoogleNavigation(raw: String?, normalized: String?, clearDraft: Boolean = false,
        owner: () -> Boolean = { true }): Boolean? {
        if (!incomingGoogleAuthorizationEndpoint(raw) && !incomingGoogleAuthorizationEndpoint(normalized)) return null
        val tab = activeTab
        val web = tab.page
        val operation = tab.loadingOperation
        val document = tab.pageAddress
        fun current() = owner() && activeTab === tab && tab.page === web &&
            tab.loadingOperation == operation && tab.pageAddress == document && canPresentPage()
        val now = SystemClock.elapsedRealtime()
        val receipt = BrowserIncomingLink.browserGoogleNavigation(raw, normalized,
            current() && hasWindowFocus() && !chromeModalShowing && !fullscreen.isShowing &&
                sitePermissionRequest == null && fileSelection == null && cdpInvalidation == null, now) ?: return null
        if (clearDraft) {
            tab.savedAddress = null
            tab.restoredDraft = false
            bindAddress(tab.oauthPrivacy.stableAddress(document).orEmpty())
            if (address.hasFocus()) requestFocus()
            hideAddressKeyboard()
        }
        if (receipt.kind != BrowserIncomingLink.Kind.GOOGLE) {
            receipt.retire()
            if (canPresentPage()) showFeedback(context.getString(R.string.browser_google_auth_expired), tab)
            return false
        }
        // Register the same slot synchronously so suspend/navigation clears
        // it even before the deferred popup is laid out. Only presentation
        // (not ownership) waits for the WebView callback to return.
        offerGoogleAuthorization(receipt, ::current, receipt::retire, deferPresentation = true)
        postDelayed({ retireIncomingGoogleAuthorization(receipt); receipt.retire() },
            receipt.remaining(SystemClock.elapsedRealtime()))
        return true
    }

    fun isRetainedOAuthResponse(address: String?): Boolean {
        val value = address ?: return false
        if (!possibleLoopbackAddress(value)) return false
        val now = SystemClock.uptimeMillis()
        return tabs.any { it.oauthLoopback.refusesRendererResponse(value, now) }
    }

    fun openIncomingLink(url: String, returnMode: BrowserExternalReturnMode) {
        if (BrowserAddress.restorableUrl(url) == null || !canPresentBrowserUi()) return
        if (isRetainedOAuthResponse(url)) {
            showFeedback(context.getString(R.string.browser_oauth_navigation_not_redirect), activeTab)
            return
        }
        removeBrowserSettings()
        removeDownloadsPanel()
        dismissBrowserModal()
        fullscreen.dismiss()
        // Preserve the existing tab (including a live renderer or draft) and
        // designate only the tab actually allocated/reused for this arrival.
        if (activeTab.pageAddress != null || page != null || address.text.isNotBlank() || activeTab.failure != null) {
            val previous = activeTab
            newTab()
            if (activeTab === previous) return
        } else removeTabOverview()
        val incomingTab = activeTab
        if (openUrl(url, incomingOAuth = true) || incomingTab.failure != null) {
            externalReturn.claim(incomingTab, returnMode)
            onBackTargetChanged?.invoke()
        }
    }

    fun retireExternalReturn() {
        externalReturn.clear()
        onBackTargetChanged?.invoke()
    }

    private fun returnFromExternalTab(tab: Tab) {
        val exit = onExternalBack ?: return
        if (tab !== activeTab || backDestination() != BackDestination.RETURN_EXTERNAL) return
        val receipt = externalReturn.receiptFor(tab) ?: return
        fun current() = onExternalBack === exit && tab === activeTab &&
            externalReturn.receiptFor(tab) === receipt && backDestination() == BackDestination.RETURN_EXTERNAL
        exit(BrowserExternalBackAttempt(receipt.mode, ::current) {
            if (!current() || externalReturn.take(tab, receipt) == null) false
            else {
                // A committed external Back is terminal. A failed task move
                // leaves the original tab and its receipt intact for retry.
                closeTab(tab, offerUndo = false)
                dismissTabUndo()
                true
            }
        })
    }

    fun navigate(input: String): Boolean {
        if (refuseLocalCallbackNavigation(input)) return false
        val url = BrowserAddress.fromInput(input)
        reviewBrowserGoogleNavigation(input.trim(), url)?.let { return it }
        if (url == null) {
            showFeedback(invalidAddressNotice)
            return false
        }
        return openUrl(url)
    }

    private fun openUrl(url: String, cookieOrigin: String? = BrowserAddress.httpsOrigin(url),
        incomingOAuth: Boolean = false): Boolean {
        retireLocalNavigation()
        if (refuseLocalCallbackNavigation(url)) return false
        reviewBrowserGoogleNavigation(url, url)?.let { return it }
        if (removeBrowserSettings() != null) syncPageLifecycle()
        if (removeDownloadsPanel()) syncPageLifecycle()
        if (tabOverview != null) openTabFromOverview(activeTab)
        val web = page ?: createPage(retryUrl = url) ?: return false
        clearDownloadActivation(activeTab)
        startLoading(activeTab, url, explicitNavigation = true)
        activeTab.oauthLoopback.arm(url, SystemClock.uptimeMillis(), incomingOAuth)
        activeTab.downloadProvenance.authorize(web, url, cookieOrigin)
        web.loadUrl(url)
        return true
    }

    /** Same consumption order as goBack(), without dismissing a panel or navigating the WebView. */
    fun predictiveBackTarget(routeContent: View): PhoneBackTarget {
        val tab = activeTab
        val web = tab.page
        val blocker = popup ?: confirmation ?: pendingModalAction ?: sitePermissionRequest ?: fileSelection
        val settings = browserSettings
        val downloadPanel = downloadsPanel
        val overview = tabOverview
        val destination = when {
            fullscreen.isShowing -> fullscreenPresentation
            settings != null -> settings.screen
            downloadPanel != null -> downloadPanel
            overview != null -> overview
            else -> backDestination()
        }
        val imeOwnsBack = imeVisible ||
            ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        val preview = when {
            panelClosed || !canPresentBrowserUi() || !hasWindowFocus() || blocker != null || imeOwnsBack -> null
            destination == BackDestination.EXIT || destination == BackDestination.RETURN_EXTERNAL -> routeContent
            else -> this
        }
        return PhoneBackTarget(this, BrowserBackKey(tab, web, tab.pageAddress, web?.url,
            tab.loadingOperation, historyRevision, entryRoute, destination, blocker, externalReturn.receiptFor(tab)), preview)
    }

    /** The native history index can change before doUpdateVisitedHistory reaches the host. */
    fun captureBackCommitValidator(target: PhoneBackTarget): (() -> Boolean)? {
        if (target.owner !== this || target.preview == null) return { false }
        val key = target.key as? BrowserBackKey ?: return { false }
        if (key.destination == BackDestination.RETURN_EXTERNAL) {
            return { activeTab === key.tab && page === key.page && page?.canGoBack() != true &&
                key.externalReceipt != null && externalReturn.receiptFor(key.tab) === key.externalReceipt }
        }
        if (key.destination != BackDestination.HISTORY) return null
        val web = key.page ?: return { false }
        val position = historyBackPosition(web) ?: return { false }
        return { historyBackPosition(web) == position }
    }

    private fun historyBackPosition(web: WebView): HistoryBackPosition? {
        val history = runCatching(web::copyBackForwardList).getOrNull() ?: return null
        val index = history.currentIndex
        if (index !in 1 until history.size) return null
        val current = history.currentItem?.url ?: return null
        val previous = history.getItemAtIndex(index - 1)?.url ?: return null
        return HistoryBackPosition(index, history.size, current, previous)
    }

    fun cancelBackEntryTransition() = screenTransition.cancel()

    fun settleBackPreviewIfIdle() {
        if (!screenTransition.isRunning) screenTransition.cancel()
    }

    fun goBack(): Boolean {
        if (fullscreen.dismiss()) return true
        if (downloadsPanel != null) {
            closeDownloadsPanel()
            return true
        }
        if (browserSettings != null) {
            browserSettings?.screen?.takeIf { it.dropdownExpanded }?.let {
                it.dismissDropdown()
                return true
            }
            returnFromBrowserSettings()
            return true
        }
        if (tabOverview != null) {
            returnFromTabOverview()
            return true
        }
        when (backDestination()) {
            BackDestination.RETURN_EXTERNAL -> {
                returnFromExternalTab(activeTab)
                return true
            }
            BackDestination.CLOSE_TAB -> {
                closeTab(activeTab)
                return true
            }
            BackDestination.EXIT -> {
                val exit = onLastBlankBack ?: return false
                exit()
                return true
            }
            BackDestination.HISTORY -> Unit
        }
        return goBackInHistory(page ?: return false)
    }

    /** Menu history actions never fall through to the generic tab-close/exit policy. */
    private fun goBackInHistory(web: WebView): Boolean {
        activeTab.externalNavigation.clear()
        activeTab.retireOAuth()
        cancelSitePermissionRequests()
        cancelFileSelection()
        clearDownloadActivation(activeTab)
        activeTab.pageAddress?.let(::acceptNavigationAddress)
        retireFailure(activeTab)
        invalidateSharedPage()
        web.goBack()
        return true
    }

    fun goForward(): Boolean {
        if (tabOverview != null || browserSettings != null || downloadsPanel != null) return false
        val web = page?.takeIf { it.canGoForward() } ?: return false
        activeTab.externalNavigation.clear()
        activeTab.retireOAuth()
        fullscreen.dismiss(web)
        cancelSitePermissionRequests()
        cancelFileSelection()
        clearDownloadActivation(activeTab)
        activeTab.pageAddress?.let(::acceptNavigationAddress)
        retireFailure(activeTab)
        invalidateSharedPage()
        web.goForward()
        return true
    }

    fun reload(explicitNavigation: Boolean = true): Boolean {
        if (tabOverview != null || browserSettings != null || downloadsPanel != null) return false
        val url = activeTab.pageAddress ?: return false
        if (incomingLocalOAuthCallback(url)) return false
        if (incomingGoogleAuthorizationEndpoint(url))
            return explicitNavigation && reviewBrowserGoogleNavigation(url, url) == true
        val web = page ?: return explicitNavigation && navigate(url)
        clearDownloadActivation(activeTab)
        val retainOAuth = explicitNavigation && activeTab.oauthLoopback.canContinue(url, SystemClock.uptimeMillis())
        startLoading(activeTab, url, explicitNavigation, retainOAuth = retainOAuth)
        if (explicitNavigation && !retainOAuth) activeTab.oauthLoopback.arm(url, SystemClock.uptimeMillis())
        web.reload()
        return true
    }

    fun scrollPage(direction: Int): Boolean {
        if (fullscreen.isShowing || tabOverview != null || browserSettings != null || downloadsPanel != null || activeTab.failure != null ||
            sitePermissionRequest != null || fileSelection != null) return false
        val web = page ?: return false
        return when (direction) {
            -1 -> web.pageUp(false)
            1 -> web.pageDown(false)
            else -> false
        }
    }

    fun dispose() {
        retirePreviewComparisons()
        tabStore?.retirePendingRetries()
        val notifyBackTargetChanged = onBackTargetChanged
        onBackTargetChanged = null
        onControlHome = null
        onLastBlankBack = null
        onExternalBack = null
        externalReturn.clear()
        invalidateRetainedPreview()
        retireFeedback()
        onFeedback = null
        onFeedbackRetired = null
        dismissSuggestions()
        screenTransition.close()
        fullscreen.dismiss()
        dismissBrowserModal()
        removeBrowserSettings()
        removeDownloadsPanel()
        removeTabOverview()
        cancelSitePermissionRequests()
        cancelFileSelection()
        downloads?.dispose()
        tabPreviews.evictAll()
        invalidateSharedPage()
        invalidateCdpPage()
        tabs.forEach(::destroyPage)
        removeStartPage()
        super.close()
        notifyBackTargetChanged?.invoke()
    }

    private fun destroyPage(tab: Tab) {
        retireBrowserAutofill(tab, documentChanged = true)
        tab.reloadWhenVisible = false
        tab.pendingHistoryVisit = false
        retireCaptureOutputs(tab)
        retireFailure(tab, restoreRenderer = false)
        if (tab === activeTab) retireFeedback()
        tab.externalNavigation.clear()
        tab.retireOAuth()
        tab.httpDiagnostic = null
        if (sitePermissionRequest?.tab === tab) cancelSitePermissionRequests()
        if (fileSelection?.web === tab.page) cancelFileSelection()
        clearDownloadActivation(tab)
        tab.attachmentNavigation = null
        tabPreviews.remove(tab)
        invalidateRetainedPreview(tab)
        tab.loadingProgress.end()
        updateTabOverview(tab)
        val web = tab.page ?: return
        fullscreen.dismiss(web)
        tab.page = null
        tab.popupGuard = null
        tab.popupOpenerOrigin = null
        tab.webAuthenticationConfiguration = null
        tab.documentReadiness.clear()
        tab.navigationListener?.let { listener ->
            runCatching {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.NAVIGATION_LISTENER)) {
                    WebViewCompat.removeNavigationListener(web, listener)
                }
            }
        }
        tab.navigationListener = null
        tab.permissionGrants.clear()
        tab.permissionDenials.clear()
        tab.pageReady = false
        tab.committedPermissionUrl = null
        if (resumedPage === web) resumedPage = null
        if (web.parent === pageContainer) pageContainer.removeView(web)
        userscripts.navigationStarted(web)
        web.destroy()
        if (tab === activeTab) onBackTargetChanged?.invoke()
    }

    fun prepareCdpPage(onInvalidated: () -> Unit): Boolean {
        // WebView debugging is process-wide, including detached background tabs.
        if (!canEnableCdp || !canPresentPage() || fullscreen.isShowing || cdpInvalidation != null ||
            sitePermissionRequest != null || fileSelection != null) return false
        val tab = activeTab
        // Keep failed-page recovery explicit; CDP preparation must not replace its renderer.
        if (tab.failure != null) return false
        val document = tab.pageAddress
        val operation = tab.loadingOperation
        val revision = feedbackRevision
        val web = tab.page ?: createPage(tab) ?: return false
        // Only this admitted tab/document may acquire the newly prepared renderer. Attachment and
        // view callbacks must not turn preparation into ownership of a different route or document.
        if (activeTab !== tab || tab.page !== web || tab.pageAddress != document ||
            tab.loadingOperation != operation || feedbackRevision != revision || !canPresentPage()) return false
        cdpInvalidation = onInvalidated
        return true
    }

    fun releaseCdpPage() { cdpInvalidation = null }

    private fun invalidateCdpPage() {
        val callback = cdpInvalidation ?: return
        releaseCdpPage()
        // The CDP owner shuts debugging down and retires its attachment even if shutdown throws.
        callback()
    }

    fun invalidateSharedPage(): Boolean {
        sharing.invalidate()
        return if (::formControls.isInitialized) formControls.invalidate() else false
    }

    /** Capture before an asynchronous action, not when its result arrives. */
    fun feedbackForCurrentPage(): (String) -> Unit {
        val owner = feedbackOwner(activeTab)
        val browser = WeakReference(this)
        return { message -> browser.get()?.deliverFeedback(owner, message); Unit }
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

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val visible = WindowInsetsCompat.toWindowInsetsCompat(insets, this).isVisible(WindowInsetsCompat.Type.ime())
        if (imeVisible != visible) {
            if (!visible) dismissSuggestions()
            imeVisible = visible
            onBackTargetChanged?.invoke()
        }
        return super.onApplyWindowInsets(insets)
    }

    override fun onDetachedFromWindow() {
        retireLocalNavigation()
        revealToolbar()
        imeVisible = false
        cancelSitePermissionRequests()
        cancelFileSelection()
        suspendBrowser()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) {
            dismissSuggestions()
            screenTransition.cancel()
        }
        onBackTargetChanged?.invoke()
        if (hasWindowFocus) {
            refreshStartPageHistory()
            val pending = pendingModalAction
            pendingModalAction = null
            pending?.invoke()
            applyAddressKeyboardHideWhenFocused()
            resolveSitePermissionWhenVisible()
            resolveFileSelectionWhenVisible()
            continueLocalNetworkNavigation()
            restoreRetainedPreview()
            drainDownloadPickerFeedback()
            page?.let {
                resolveOAuthReturn(activeTab, it)
                resolveExternalLink(activeTab, it)
            }
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) {
            downloadsBinding?.setObserved(canPresentBrowserUi())
            refreshStartPageHistory()
            syncPageLifecycle()
            resolveSitePermissionWhenVisible()
            resolveFileSelectionWhenVisible()
            loadSavedPreviews()
            restoreRetainedPreview()
            drainDownloadPickerFeedback()
        } else {
            if (browserForeground) cancelFileSelection()
            suspendBrowser()
        }
        onBackTargetChanged?.invoke()
    }

    internal fun leaveBrowserScreen() {
        retireLocalNavigation()
        captureActiveTabPreview()
        invalidateRetainedPreview()
        retireFeedback()
        cancelSitePermissionRequests()
        // Explicit in-app navigation is not a temporary Activity pause.
        // It must not retain the browser's original receiver authority.
        activeTab.retireOAuth()
    }

    /** Called after the retained PhoneStyle refresh; no navigation or editor/model rebinding. */
    fun refreshAppearance() {
        if (panelClosed) return
        // Every publication path, including SYSTEM configuration changes, silently retires
        // captured-theme menus/confirmations and pending responses before repainting.
        dismissBrowserModal()
        val theme = style.reverbTheme
        bindTheme(theme)
        tabs.forEach { it.page?.let(::applyWebsiteTheme) }
        if (suggestions != null) showSuggestions()
        startPage?.bindTheme(theme)
        failurePage?.bindTheme(theme)
        tabOverview?.bindTheme(theme)
        browserSettings?.screen?.refreshTheme(theme)
        downloadsPanel?.bindTheme(theme)
    }

    fun setBrowserForeground(foreground: Boolean) {
        if (browserForeground == foreground) return
        if (!foreground && tabStore != null) captureActiveTabPreview()
        browserForeground = foreground
        if (foreground) {
            downloadsBinding?.setObserved(canPresentBrowserUi())
            loadSavedPreviews()
            refreshStartPageHistory()
            syncPageLifecycle()
            resolveSitePermissionWhenVisible()
            resolveFileSelectionWhenVisible()
            continueLocalNetworkNavigation()
            restoreRetainedPreview()
            drainDownloadPickerFeedback()
        } else {
            previewWorkEpoch++
            suspendBrowser()
        }
        onBackTargetChanged?.invoke()
    }

    /**
     * Host calls on the UI thread when the app is backgrounded. Drops only disposable tab art;
     * retains the overview, its scroll/focus, tabs and live WebViews. Safe to repeat.
     * Published bitmaps may still be referenced by rendering, so release references, never recycle.
     * Keep at most one bounded encoded historical current preview, never a background renderer.
     */
    @MainThread
    fun trimBackgroundResources() {
        savedPreviewReads.retire()
        previewWorkEpoch++
        retainCurrentPreview()
        retirePreviewComparisons()
        tabPreviews.evictAll()
        tabOverview?.clearPreviews()
    }

    /** Window owner calls false before any secure transition, true only after protection clears. */
    fun setPreviewRetentionAllowed(allowed: Boolean) {
        if (!allowed) {
            previewRetentionAllowed = false
            clearSavedPreviews()
            previewPrivacyEpoch++
            invalidateRetainedPreview()
            tabPreviews.evictAll()
            tabOverview?.clearPreviews()
        } else if (!previewRetentionAllowed) {
            previewRetentionAllowed = true
            previewPrivacyEpoch++
        }
    }

    private fun invalidateRetainedPreview(tab: Tab? = null) {
        if (tab != null && capturedPreviewIdentity?.tab?.get() !== tab && encodedPreview?.identity?.tab?.get() !== tab) return
        savedPreviewReads.retire()
        previewWorkEpoch++
        pendingPreviewEncode?.cancelled?.set(true)
        encodedPreview?.bytes?.fill(0)
        encodedPreview = null
        capturedPreviewIdentity = null
    }

    private fun currentPreviewIdentity(identity: PreviewIdentity): Boolean {
        val web = identity.web.get() ?: return false
        return !panelClosed && !activeTab.oauthPrivacy.historySensitive && previewRetentionAllowed && canUseTabPreviews() &&
            identity.privacyEpoch == previewPrivacyEpoch && identity.tab.get() === activeTab &&
            activeTab.page === web && activeTab.pageAddress == identity.document && web.url == identity.document &&
            activeTab.loadingOperation == identity.operation && activeTab.pageReady && !activeTab.loadingFailed
    }

    private fun previewPresentationUnblocked() = browserSettings == null && downloadsPanel == null && !ControlExports.browserBusy &&
        !fullscreen.isShowing && !chromeModalShowing && sitePermissionRequest == null && fileSelection == null

    @MainThread
    private fun releaseUndeliveredPreviewEncode() {
        val work = pendingPreviewEncode ?: return
        if (work.deliveryFailed.get()) {
            pendingPreviewEncode = null
            previewCodecRunning = false
        }
    }

    @MainThread
    private fun retainCurrentPreview() {
        releaseUndeliveredPreviewEncode()
        val overview = tabOverview
        val identity = capturedPreviewIdentity
        if (overview == null || identity == null || !currentPreviewIdentity(identity) || !previewPresentationUnblocked()) {
            invalidateRetainedPreview()
            return
        }
        // Repeated hidden/stop trims have no bitmap to encode, but keep the same eligible bytes.
        encodedPreview?.let {
            if (it.identity === identity && it.overview.get() === overview) return
            it.bytes.fill(0)
            encodedPreview = null
        }
        pendingPreviewEncode?.let {
            // Only this immediately repeated trim may carry the same work into its new epoch.
            // Other lifecycle/capture/privacy changes still make the eventual completion stale.
            if (!it.cancelled.get() && it.epoch == previewWorkEpoch - 1 &&
                it.identity === identity && it.overview.get() === overview) it.epoch = previewWorkEpoch
            return
        }
        val bitmap = tabPreviews.get(activeTab) ?: return
        if (previewCodecRunning || bitmap.isRecycled || bitmap.width != 256 || bitmap.height !in 1..256 ||
            bitmap.config != Bitmap.Config.ARGB_8888 || bitmap.allocationByteCount > MAX_ENCODED_TAB_PREVIEW_BYTES) return
        var pixels: IntArray? = null
        var started = false
        try {
            // Bounded pixel copy on main. The published bitmap itself never leaves this call.
            val copy = IntArray(256 * bitmap.height).also { pixels = it }
            bitmap.getPixels(copy, 0, 256, 0, 0, 256, bitmap.height)
            val work = PreviewEncodeWork(this, identity, overview, previewWorkEpoch, copy,
                bitmap.height, Handler(Looper.getMainLooper()))
            pendingPreviewEncode = work
            previewCodecRunning = true
            // One in-flight job per owner; no executor queue retaining old snapshots or owners.
            previewEncodeExecutor.execute(work)
            started = true
        } catch (_: RuntimeException) {
            // An unavailable worker cannot prevent releasing published bitmap owners.
        } catch (_: OutOfMemoryError) {
            // A bounded copy can still fail under pressure; optional art fails closed.
        } finally {
            if (!started) {
                pixels?.fill(0)
                pendingPreviewEncode = null
                previewCodecRunning = false
            }
        }
    }

    @MainThread
    private fun finishPreviewEncode(work: PreviewEncodeWork, output: PreviewOutput?) {
        var retained = false
        try {
            if (pendingPreviewEncode !== work) return
            pendingPreviewEncode = null
            previewCodecRunning = false
            if (output == null || work.cancelled.get()) return
            val overview = work.overview.get() ?: return
            if (work.epoch != previewWorkEpoch || tabOverview !== overview ||
                capturedPreviewIdentity !== work.identity || !currentPreviewIdentity(work.identity) ||
                !previewPresentationUnblocked()) return
            encodedPreview = EncodedPreview(work.identity, overview, output.bytes, output.length)
            retained = true
            // A foreground return may precede compression. The existing visibility/focus gates
            // decide whether to restore now; hidden completion only retains bounded encoded bytes.
            restoreRetainedPreview()
        } catch (_: RuntimeException) {
            // Optional history must not disrupt the UI if its owner disappeared meanwhile.
        } catch (_: OutOfMemoryError) {
            // Do not retry allocation under pressure.
        } finally {
            if (!retained) output?.bytes?.fill(0)
        }
    }

    private fun restoreRetainedPreview() {
        releaseUndeliveredPreviewEncode()
        val saved = encodedPreview ?: return
        if (!currentPreviewIdentity(saved.identity) || saved.overview.get() !== tabOverview) {
            invalidateRetainedPreview()
            return
        }
        if (previewCodecRunning || !canPresentBrowserUi() || !hasWindowFocus() ||
            tabOverview == null || !previewPresentationUnblocked()) return
        val overview = tabOverview
        val epoch = previewWorkEpoch
        // Consume once. Even failed decode releases the sole encoded buffer, without a retry loop.
        encodedPreview = null
        var bitmap: Bitmap? = null
        var published = false
        previewCodecRunning = true
        try {
            if (saved.bytes.size > MAX_ENCODED_TAB_PREVIEW_BYTES || saved.length !in 1..saved.bytes.size) return
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true; inScaled = false }
            BitmapFactory.decodeByteArray(saved.bytes, 0, saved.length, bounds)
            if (bounds.outMimeType != "image/png" || bounds.outWidth != 256 || bounds.outHeight !in 1..256) return
            val options = BitmapFactory.Options().apply {
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(saved.bytes, 0, saved.length, options)?.also { bitmap = it } ?: return
            if (decoded.width != bounds.outWidth || decoded.height != bounds.outHeight ||
                decoded.config != Bitmap.Config.ARGB_8888 || decoded.allocationByteCount > MAX_ENCODED_TAB_PREVIEW_BYTES) return
            if (epoch != previewWorkEpoch || tabOverview !== overview || !currentPreviewIdentity(saved.identity) ||
                !canPresentBrowserUi() || !hasWindowFocus() || !previewPresentationUnblocked()) return
            tabPreviews.put(activeTab, decoded)
            published = true
            updateTabOverview(activeTab)
        } catch (_: RuntimeException) {
            // Keep the existing fallback if the native decoder rejects the optional snapshot.
        } catch (_: OutOfMemoryError) {
            // Do not preserve bytes for repeated allocation attempts.
        } finally {
            if (!published) bitmap?.recycle()
            saved.bytes.fill(0)
            previewCodecRunning = false
        }
    }

    private fun canPresentBrowserUi() = browserForeground && isAttachedToWindow && isShown &&
        windowVisibility == View.VISIBLE && !ControlExports.browserBusy

    private fun canPresentPage() = tabOverview == null && browserSettings == null && downloadsPanel == null && canPresentBrowserUi()

    private fun syncPageLifecycle() {
        if (activeTab.pendingRestore && canPresentPage()) {
            activeTab.pendingRestore = false
            activeTab.pageAddress?.takeUnless(::incomingLocalOAuthCallback)?.let { url ->
                createPage()?.let { web ->
                    startLoading(activeTab, url)
                    web.loadUrl(url)
                }
            }
        }
        val visiblePage = page.takeIf { canPresentPage() }
        if (visiblePage !== resumedPage) {
            pauseVisiblePage()
            resumedPage = visiblePage
            visiblePage?.onResume()
        }
        if (visiblePage != null && activeTab.reloadWhenVisible && activeTab.failure == null) {
            activeTab.reloadWhenVisible = false
            reload(explicitNavigation = false)
        }
    }

    private fun pauseVisiblePage() {
        resumedPage?.onPause()
        resumedPage = null
    }

    private fun suspendBrowser() {
        savedPreviewReads.retire()
        incomingGoogleAuthorization?.let(::retireIncomingGoogleAuthorization)
        downloadsBinding?.setObserved(false)
        dismissSuggestions()
        screenTransition.cancel()
        activeTab.externalNavigation.clear()
        activeTab.oauthLoopback.cancelPrompt()
        fullscreen.dismiss()
        clearDownloadActivation(activeTab)
        if (sitePermissionRequest?.confirmed != true) cancelSitePermissionRequests()
        addressKeyboardHidePending = false
        dismissBrowserModal()
        invalidateCdpPage()
        invalidateSharedPage()
        pauseVisiblePage()
    }

    private fun updateTabSelector() {
        val count = tabs.size
        bindTabCount(count, resources.getQuantityString(R.plurals.rc_browser_tab_count, count, count))
    }

    private fun navigationMenuSnapshot(): BrowserNavigationMenuSnapshot {
        val tab = activeTab
        val web = tab.page
        val destination = backDestination()
        val forward = web?.canGoForward() == true
        val history = if (destination == BackDestination.HISTORY || forward) {
            web?.let {
                runCatching {
                    val list = it.copyBackForwardList()
                    val index = list.currentIndex
                    if (index !in 0 until list.size) null else {
                        val current = list.currentItem?.url
                        val previous = if (index > 0) list.getItemAtIndex(index - 1)?.url else null
                        val next = if (index + 1 < list.size) list.getItemAtIndex(index + 1)?.url else null
                        if (current == null || (destination == BackDestination.HISTORY && previous == null) ||
                            (forward && next == null)) null
                        else BrowserNavigationHistoryPosition(index, list.size, current, previous, next)
                    }
                }.getOrNull()
            }
        } else null
        return BrowserNavigationMenuSnapshot(tab, web, historyRevision, destination, forward, history,
            externalReturn.receiptFor(tab))
    }

    /** Only the navigation popup has history-dependent command admission. */
    private fun noteHistoryRevision(tab: Tab, web: WebView) {
        if (tab !== activeTab || web !== tab.page) return
        historyRevision++
        val owner = navigationPopup ?: return
        if (popup === owner) {
            popup = null
            owner.close()
        }
    }

    private fun showNavigationMenu() {
        val tab = activeTab
        val navigation = navigationMenuSnapshot()
        val externalAddress = tab.pageAddress?.takeIf { verifiedSiteOrigin() != null }
        val model = BrowserMenuModel(ReverbBrowserChromeMenuKind.NAVIGATION, context.getString(R.string.rc_browser_menu))
        model.navigation(BrowserSymbol.FORWARD, context.getString(R.string.rc_browser_forward), navigation.forwardEnabled) {
            navigation.dispatchForward(navigationMenuSnapshot()) { goForward() }
        }
        model.navigation(BrowserSymbol.REFRESH, context.getString(R.string.rc_browser_reload), tab.pageAddress != null) { reload() }
        model.row(context.getString(R.string.rc_browser_new_tab), symbol = BrowserSymbol.ADD, action = ::newTab)
        if (closedTab.available) model.row(context.getString(R.string.browser_reopen_closed_tab), symbol = BrowserSymbol.UNDO,
            action = onReopenClosedTab)
        model.navigation(BrowserSymbol.HISTORY, context.getString(R.string.rc_browser_history), true, ::showHistory)
        browserContextLinkAddress(externalAddress)?.takeUnless { tab.oauthPrivacy.currentSensitive(it) }?.let { link ->
            fun current() = tab === activeTab && tab.pageAddress == externalAddress &&
                verifiedSiteOrigin() != null && !tab.oauthPrivacy.currentSensitive(link)
            model.openInNewTab(link, BrowserAddress.httpsOrigin(link), ::current)
            model.navigation(ReverbBrowserChromeIcon.Shared(ReverbIcon.Share),
                context.getString(R.string.browser_download_share_link), true) {
                if (current()) sharePageLink(link)
            }
        }
        if (externalAddress != null && standalone == null) {
            val operation = tab.loadingOperation
            model.row(context.getString(R.string.browser_install_web_app), symbol = BrowserSymbol.INSTALL) {
                val web = tab.page
                fun current() = canPresentPage() && tab === activeTab && tab.page === web &&
                    tab.loadingOperation == operation && tab.pageAddress == externalAddress &&
                    verifiedSiteOrigin() != null && !fullscreen.isShowing && !chromeModalShowing &&
                    fileSelection == null && sitePermissionRequest == null
                if (web != null && current()) requestWebApp(web, externalAddress, ::current) {
                    showFeedback(context.getString(R.string.browser_pin_unavailable), tab)
                }
            }
        }
        model.row(context.getString(R.string.control_userscripts), symbol = BrowserSymbol.SCRIPTS, action = ::showUserscripts)
        model.row(context.getString(R.string.browser_settings), symbol = BrowserSymbol.SETTINGS, action = ::showBrowserSettings)
        onControlHome?.let { home ->
            model.navigation(BrowserSymbol.HOME, context.getString(R.string.browser_control_home), true, home)
        }
        if (downloads != null) {
            model.row(context.getString(R.string.browser_downloads_title), symbol = BrowserSymbol.INSTALL, action = ::showDownloadsPanel)
        }
        if (onBrowserDebugging != null) {
            val web = tab.page
            val document = tab.pageAddress
            val operation = tab.loadingOperation
            fun requestDebugging() {
                if (panelClosed || !canPresentPage() || !hasWindowFocus() || chromeModalShowing || fullscreen.isShowing ||
                    sitePermissionRequest != null || fileSelection != null || activeTab !== tab || tab.page !== web ||
                    tab.pageAddress != document || tab.loadingOperation != operation) return
                // A retained menu may outlive its capability; never reuse its old authorization.
                val request = onBrowserDebugging
                if (request != null) request() else showFeedback(context.getString(R.string.rc_debug_unavailable))
            }
            model.row(context.getString(R.string.rc_browser_debugging), enabled = canEnableCdp) {
                if (hasWindowFocus()) requestDebugging() else pendingModalAction = ::requestDebugging
            }
        }
        showPanel(menu, model, ownerAdmission = { navigation.matches(navigationMenuSnapshot()) }, trackNavigationHistory = true)
    }

    private fun showTabs() {
        if (!canPresentPage() || !hasWindowFocus()) return
        retireFeedback()
        dismissTabUndo()
        activeTab.externalNavigation.clear()
        activeTab.retireOAuth()
        fullscreen.dismiss()
        cancelSitePermissionRequests()
        cancelFileSelection()
        dismissBrowserModal()
        tabSelectorHadFocus = tabSelector.hasFocus()
        saveAddress()
        invalidateCdpPage()
        captureActiveTabPreview()
        invalidateSharedPage()
        if (address.hasFocus()) requestFocus()
        hideAddressKeyboard()
        val overview = BrowserTabOverview(context, style, onBack = ::returnFromTabOverview,
            onNewTab = ::newTab, onMove = ::moveTabFromOverview)
        tabOverview = overview
        bindSafeInsets()
        revealToolbar()
        browserToolbar.visibility = View.GONE
        pageContainer.visibility = View.GONE
        renderLoadingProgress()
        syncPageLifecycle()
        attachBrowserPanel(overview)
        bindTabOverview()
        overview.restoreScrollPosition(tabOverviewScrollY)
        overview.focusBackAction()
        transitionToBrowserRoute(overview)
    }

    private fun moveTabFromOverview(key: Any, targetKey: Any) {
        if (panelClosed || tabOverview == null || !canPresentBrowserUi() || !hasWindowFocus() ||
            browserSettings != null || downloadsPanel != null || fullscreen.isShowing || chromeModalShowing ||
            sitePermissionRequest != null || fileSelection != null) return
        val tab = key as? Tab ?: return
        val target = targetKey as? Tab ?: return
        if (!moveBrowserTab(tabs, tab, target)) return
        saveTabs()
        // Only order changes: activeTab, WebViews, drafts, previews and close-undo keep their identity.
        // Recreation and toolbar navigation already read this same authoritative list.
        bindTabOverview()
    }

    private fun bindTabOverview() {
        val overview = tabOverview ?: return
        val allowPreviews = canUseTabPreviews()
        overview.bind(tabs.map { entry(it, allowPreviews) })
        loadSavedPreviews()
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
        invalidateRetainedPreview()
        dismissTabUndo()
        tabOverviewScrollY = overview.scrollPosition
        tabOverview = null
        tabSelectorHadFocus = false
        removeView(overview)
        overview.close()
        browserToolbar.visibility = View.VISIBLE
        pageContainer.visibility = View.VISIBLE
        bindSafeInsets()
        onBackTargetChanged?.invoke()
    }

    private fun canUseTabPreviews(): Boolean {
        val window = (context as? Activity)?.window ?: return false
        return window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0
    }

    // At most one running comparison and one coalesced newest deferred snapshot.
    // Captures update live tab art immediately; only the optional disk receipt waits.
    @MainThread
    private fun comparisonTab(work: PreviewCompareWork): Tab? {
        val tab = tabs.firstOrNull { it.previewCompareToken === work.token } ?: return null
        return tab.takeIf {
            !work.cancelled.get() && !panelClosed && tabStore === work.store &&
                work.privacyEpoch == previewPrivacyEpoch && previewRetentionAllowed && canUseTabPreviews() &&
                !tab.oauthPrivacy.historySensitive && !tab.oauthPrivacy.currentSensitive(tab.pageAddress) &&
                tab.loadingOperation == work.operation && tab.previewId == work.priorId &&
                tab.previewCapture === work.prior && tabPreviews.get(tab) === work.bitmap
        }
    }

    @MainThread
    private fun retirePreviewComparison(work: PreviewCompareWork) {
        work.cancelled.set(true)
        tabs.firstOrNull { it.previewCompareToken === work.token }?.previewCompareToken = null
    }

    @MainThread
    private fun retirePreviewComparisons() {
        activePreviewComparison?.let {
            retirePreviewComparison(it)
            if (it.deliveryFailed.get()) activePreviewComparison = null
        }
        deferredPreviewComparison?.let(::retirePreviewComparison)
        deferredPreviewComparison = null
    }

    @MainThread
    private fun startNextPreviewComparison() {
        if (activePreviewComparison != null) return
        val work = deferredPreviewComparison ?: return
        deferredPreviewComparison = null
        if (comparisonTab(work) == null) { retirePreviewComparison(work); return }
        activePreviewComparison = work
        try {
            work.store.comparePreview(work)
        } catch (_: RuntimeException) {
            finishPreviewComparison(work, null)
        }
    }

    @MainThread
    private fun finishPreviewComparison(work: PreviewCompareWork, match: BrowserPreviewPixelMatch?) {
        if (activePreviewComparison !== work) return
        activePreviewComparison = null
        val tab = comparisonTab(work)
        retirePreviewComparison(work)
        try {
            if (tab != null) {
                val receipt = work.store.capture(work.bitmap, work.priorId, work.previous, work.prior, match)
                // A proven identical capture keeps the exact previously published raster/receipt.
                if (receipt === work.prior) tabPreviews.put(tab, work.previous)
                tab.previewId = receipt.id
                tab.previewCapture = receipt
                saveTabs()
            }
        } catch (_: RuntimeException) {
            // Optional persisted preview failure must not disrupt the live browser.
        } finally {
            startNextPreviewComparison()
        }
    }

    @MainThread
    private fun queuePreviewComparison(work: PreviewCompareWork, tab: Tab) {
        activePreviewComparison?.takeIf { it.deliveryFailed.get() }?.let {
            retirePreviewComparison(it)
            activePreviewComparison = null
        }
        activePreviewComparison?.takeIf { tab.previewCompareToken === it.token }?.let(::retirePreviewComparison)
        deferredPreviewComparison?.let(::retirePreviewComparison)
        tab.previewCompareToken = work.token
        deferredPreviewComparison = work
        startNextPreviewComparison()
    }

    @MainThread
    private fun captureActiveTabPreview() {
        // isShown alone does not cover a stopped window. Admit captures at the owning browser too.
        val tab = activeTab
        if (tab.oauthPrivacy.historySensitive || tab.oauthPrivacy.currentSensitive(tab.pageAddress)) return
        val web = tab.page ?: return
        val document = tab.pageAddress ?: return
        val operation = tab.loadingOperation
        val workEpoch = previewWorkEpoch
        val privacyEpoch = previewPrivacyEpoch
        fun captureReady() = !tab.oauthPrivacy.historySensitive && previewRetentionAllowed && canPresentPage() && !chromeModalShowing &&
            sitePermissionRequest == null && fileSelection == null &&
            workEpoch == previewWorkEpoch && privacyEpoch == previewPrivacyEpoch &&
            activeTab === tab && tab.page === web && tab.pageAddress == document &&
            tab.loadingOperation == operation && tab.pageReady && !tab.loadingFailed &&
            !fullscreen.isShowing && canUseTabPreviews() && web.url == document &&
            web.parent === pageContainer && web.isShown && web.width > 0 && web.height > 0
        if (!captureReady()) return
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
                return
            }
        } catch (_: RuntimeException) {
            // Capture failed before publication: no cache, card or drawable owns this bitmap.
            bitmap.recycle()
            return
        }
        if (!captureReady()) {
            // Drawing may reenter the host. This unpublished bitmap belongs only to the captured owner.
            bitmap.recycle()
            return
        }
        val prior = tab.previewCapture
        val priorId = tab.previewId
        val store = tabStore
        // A newer snapshot for the same tab compares to the original receipt's raster,
        // not an uncommitted live image from an outstanding comparison.
        val outstanding = activePreviewComparison?.takeIf { tab.previewCompareToken === it.token && it.prior === prior }
            ?: deferredPreviewComparison?.takeIf { tab.previewCompareToken === it.token && it.prior === prior }
        val previous = outstanding?.previous ?: tabPreviews.get(tab)
        // Publication transfers this private capture into shared ownership. Never recycle after it.
        tabPreviews.put(tab, bitmap)
        if (store != null && prior != null && priorId != null && previous != null) {
            queuePreviewComparison(PreviewCompareWork(this, store, previous, bitmap, prior, priorId,
                operation, privacyEpoch), tab)
        } else {
            outstanding?.let(::retirePreviewComparison)
            tab.previewCompareToken = null
            val receipt = store?.capture(bitmap)
            if (receipt != null) {
                tab.previewId = receipt.id
                tab.previewCapture = receipt
                saveTabs()
            }
        }
        invalidateRetainedPreview()
        if (previewRetentionAllowed) {
            capturedPreviewIdentity = PreviewIdentity(tab, web, document, operation, privacyEpoch)
        }
    }

    private fun showHistory() {
        val entries = localHistory.recent()
        val title = context.getString(R.string.rc_browser_history)
        val model = BrowserMenuModel(ReverbBrowserChromeMenuKind.HISTORY, title).apply { heading = title }
        if (entries.isEmpty()) model.detail = context.getString(R.string.rc_browser_history_empty)
        else {
            model.row(context.getString(R.string.rc_browser_clear_history)) {
                confirmBrowserAction(menu, context.getString(R.string.rc_browser_clear_history_title),
                    context.getString(R.string.rc_browser_clear_history_message), context.getString(R.string.rc_browser_clear_history),
                    destructive = true) {
                    localHistory.clear(); closedTab.clear(); dismissTabUndo(); renderStartPage(); showHistory()
                }
            }
            entries.forEach { entry -> model.row(entry.label, entry.origin.takeUnless { it == entry.label }, BrowserSymbol.HISTORY) {
                openUrl(entry.url)
            } }
        }
        showPanel(menu, model)
    }

    private fun blocksAds(origin: String?): Boolean = blocking && (origin == null || origin !in unblockedOrigins)

    private fun showSiteIdentity() {
        if (!canPresentPage()) return
        val tab = activeTab
        val identity = BrowserSiteIdentity(tab.origin, verifiedSiteOrigin())
        val model = BrowserMenuModel(ReverbBrowserChromeMenuKind.SITE, context.getString(R.string.browser_site_information))
        val verified = identity.verifiedOrigin != null
        model.detail = tab.httpDiagnostic
        model.site = ReverbBrowserChromeSite(identity.origin ?: context.getString(R.string.browser_no_site),
            identity.origin?.let { context.getString(if (verified) R.string.browser_secure_connection else R.string.browser_unverified_connection) },
            (if (verified) BrowserSymbol.LOCK else BrowserSymbol.WEB).chromeIcon())
        val document = tab.pageAddress
        browserContextLinkAddress(document)?.takeIf { verified }?.takeUnless(tab.oauthPrivacy::currentSensitive)?.let { link ->
            model.row(context.getString(R.string.browser_context_copy_link), symbol = BrowserSymbol.COPY) {
                if (activeTab === tab && tab.pageAddress == document && identity.canEdit(verifiedSiteOrigin()) &&
                    !tab.oauthPrivacy.currentSensitive(link)) copyContextLink(link)
            }
        }
        model.row(context.getString(R.string.browser_site_settings), symbol = BrowserSymbol.SETTINGS) {
            if (activeTab === tab && tab.origin == identity.origin) showSiteSettings()
        }
        dismissSuggestions()
        showPanel(siteButton, model)
    }

    private fun showDownloadsPanel() {
        val activity = context as? Activity ?: return
        val manager = downloads ?: return
        if (!canPresentPage() || !hasWindowFocus() || !context.phoneActionUnlocked()) return
        retireFeedback()
        dismissTabUndo()
        activeTab.externalNavigation.clear()
        activeTab.retireOAuth()
        clearDownloadActivation(activeTab)
        fullscreen.dismiss()
        dismissBrowserModal()
        cancelSitePermissionRequests()
        cancelFileSelection()
        invalidateSharedPage()
        invalidateCdpPage()
        hideAddressKeyboard()
        val labels = ReverbDownloadLabels(context.getString(R.string.browser_downloads_title),
            context.getString(R.string.browser_back_to_browser), context.getString(R.string.browser_downloads_empty),
            ReverbDownloadAction.entries.associateWith { context.getString(when (it) {
                ReverbDownloadAction.CANCEL -> R.string.browser_download_cancel
                ReverbDownloadAction.PAUSE -> R.string.browser_download_pause_action
                ReverbDownloadAction.RESUME -> R.string.browser_download_resume_action
                ReverbDownloadAction.RETRY -> R.string.browser_download_retry_action
                ReverbDownloadAction.RESTART -> R.string.browser_download_restart_action
                ReverbDownloadAction.READMIT_LINK -> R.string.browser_download_readmit_action
                ReverbDownloadAction.DISCARD -> R.string.browser_download_discard_action
                ReverbDownloadAction.OPEN -> R.string.browser_download_open_collection
                ReverbDownloadAction.REMOVE -> R.string.browser_download_remove_action
                ReverbDownloadAction.REVIEW -> R.string.browser_download_review_action
            }) })
        val panel = ReverbBrowserPanelDownloads(context, style.reverbTheme, labels, compactRoutineStatus = true)
        downloadsPanel = panel
        browserToolbar.visibility = View.GONE
        pageContainer.visibility = View.GONE
        renderLoadingProgress()
        syncPageLifecycle()
        attachBrowserPanel(panel)
        fun current() = downloadsPanel === panel && !panelClosed && canPresentBrowserUi() &&
            hasWindowFocus() && context.phoneActionUnlocked() && !chromeModalShowing &&
            sitePermissionRequest == null && fileSelection == null
        downloadsBinding = BrowserDownloadPanelBinding(panel, BrowserDownloadService.snapshots,
            ::current, ::closeDownloadsPanel) dispatch@{ row, action ->
            if (!current()) return@dispatch
            fun execute() {
                if (downloadsPanel !== panel || !canPresentBrowserUi() || !hasWindowFocus() ||
                    !context.phoneActionUnlocked()) return
                val accepted = manager.dispatch(row.id, row.revision, action) {
                    showBrowserDownloadReviewGuidance(::current) {
                        showFeedback(context.getString(R.string.browser_download_cleanup_error))
                    }
                }
                if (accepted && action == ReverbDownloadAction.READMIT_LINK) {
                    closeDownloadsPanel()
                    showFeedback(context.getString(R.string.browser_download_waiting_link))
                } else if (!accepted) showFeedback(context.getString(R.string.browser_download_action_unavailable))
            }
            if (action == ReverbDownloadAction.DISCARD || action == ReverbDownloadAction.RESTART) {
                confirmBrowserAction(panel, labels.actions.getValue(action), row.name,
                    labels.actions.getValue(action), destructive = true, inDownloads = true, action = ::execute)
            } else execute()
        }
        BrowserDownloadService.recover(activity)
        panel.focusBackAction()
        transitionToBrowserRoute(panel)
    }

    private fun removeDownloadsPanel(): Boolean {
        val panel = downloadsPanel ?: return false
        downloadsPanel = null
        retireFeedback()
        dismissBrowserModal()
        downloadsBinding?.close()
        downloadsBinding = null
        removeView(panel)
        browserToolbar.visibility = View.VISIBLE
        pageContainer.visibility = View.VISIBLE
        renderLoadingProgress()
        transitionToPage()
        onBackTargetChanged?.invoke()
        return true
    }

    private fun closeDownloadsPanel() {
        if (!removeDownloadsPanel()) return
        refreshStartPageHistory()
        syncPageLifecycle()
        menu.requestFocus()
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
                showSettingsFeedback(screen, context.getString(R.string.browser_cookies_unavailable))
                return
            }
            val adsWereBlocked = blocksAds(activeTab.origin)
            if (next.blockAds != previous.blockAds) {
                tabs.filter { it !== activeTab && it.origin !in unblockedOrigins && it.page != null }
                    .forEach { it.reloadWhenVisible = true }
            }
            preferences.edit().putBrowserContentSettings(next).apply()
            contentSettings = next
            draft.applied()
            if (next.javaScript != previous.javaScript || next.blockPopups != previous.blockPopups ||
                next.disableThirdPartyCookies != previous.disableThirdPartyCookies) {
                tabs.forEach { tab ->
                    tab.page?.let { applyContentSettings(tab, it) }
                    if (tab !== activeTab && next.blockPopups != previous.blockPopups) tab.reloadWhenVisible = true
                }
            }
            settings.reloadOnReturn = settings.reloadOnReturn || adsWereBlocked != blocksAds(activeTab.origin) ||
                next.javaScript != previous.javaScript || next.blockPopups != previous.blockPopups ||
                next.allowCookies != previous.allowCookies ||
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
                context.getString(R.string.browser_clear_cookies), inSettings = true, destructive = true) {
                clearSessionCookies(screen)
            }
        }
        val generalSettings = mutableListOf<View>(
            screen.setting(R.string.browser_default_app) {
                if ((context as? Activity)?.chooseDefaultBrowser() != true)
                    showSettingsFeedback(screen, context.getString(R.string.browser_android_settings_unavailable))
            },
            screen.setting(R.string.browser_credentials) {
                if ((context as? Activity)?.chooseBrowserCredentials() != true)
                    showSettingsFeedback(screen, context.getString(R.string.browser_android_settings_unavailable))
            },
        )
        if (downloads != null) generalSettings += screen.settingValue(R.string.browser_download_manager,
            { downloadPreference.label(context) }) { row, refresh ->
                showDownloadPreference(settings, row, refresh)
            }
        screen.group(null, *generalSettings.toTypedArray())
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
            screen.toggle(R.string.browser_bottom_address_bar, checked = { toolbarAtBottom }) { bottom ->
                preferences.edit().putBoolean("bottom_address_bar", bottom).apply()
                positionToolbar(bottom)
            },
            screen.toggle(R.string.browser_website_dark_mode, checked = { websiteDarkMode.enabled },
                enabled = websiteDarkMode.supported) { enabled ->
                if (browserSettings === settings && canPresentBrowserUi() && hasWindowFocus()) {
                    clearSavedPreviews()
                    websiteDarkMode.setEnabled(enabled)
                    tabs.forEach { tab -> tab.page?.let(::applyWebsiteTheme) }
                    invalidateRetainedPreview()
                    tabPreviews.evictAll()
                }
            },
            screen.toggle(R.string.browser_javascript, checked = { draft.pending.javaScript }) {
                updateDraft(draft.pending.copy(javaScript = it))
            },
            screen.toggle(R.string.browser_automatic_popups, checked = { draft.pending.blockPopups }) {
                updateDraft(draft.pending.copy(blockPopups = it))
            },
        )
        screen.searchEngine(current = { draft.pending.searchEngine }) {
            updateDraft(draft.pending.copy(searchEngine = it))
        }
        transitionToBrowserRoute(screen)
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
                        showSettingsFeedback(screen, context.getString(R.string.browser_site_changed))
                    } else {
                        val updated = browserAdExceptionsAfterChange(unblockedOrigins, origin, blockAds = enabled)
                        if (updated == null) {
                            showSettingsFeedback(screen, context.getString(R.string.browser_ad_exceptions_full))
                        } else if (updated != unblockedOrigins) {
                            unblockedOrigins = updated
                            preferences.edit().putStringSet("unblocked_origins", updated).apply()
                            if (blocking) {
                                settings.reloadOnReturn = true
                                tabs.filter { it !== activeTab && it.origin == origin && it.page != null }
                                    .forEach { it.reloadWhenVisible = true }
                            }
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
                        else showSettingsFeedback(screen, context.getString(R.string.browser_site_changed))
                    },
                ) { choice ->
                    if (currentSite()) {
                        setSitePermission(origin, permission, choice)
                    } else {
                        showSettingsFeedback(screen, context.getString(R.string.browser_site_changed))
                        false
                    }
                }
            }
        }
        screen.group(R.string.browser_permissions, *permissions.toTypedArray())
        transitionToBrowserRoute(screen)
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
            showSettingsFeedback(screen, context.getString(R.string.browser_android_settings_unavailable))
        } catch (_: SecurityException) {
            showSettingsFeedback(screen, context.getString(R.string.browser_android_settings_unavailable))
        }
    }

    private fun showUserscripts() {
        val tab = activeTab
        val web = page
        val origin = verifiedSiteOrigin()
        val operation = tab.loadingOperation
        val settings = openBrowserSettings(R.string.control_userscripts, menu) ?: return
        val screen = settings.screen
        fun attach(view: WebView) = screen.attachPage(view)
        // A popup or its editor can share the renderer with other WebViews.
        // Close only this admitted settings presentation; a late callback
        // must never close a replacement route or evaluate JS on the dead view.
        fun rendererLost() {
            if (browserSettings !== settings || panelClosed) return
            finishBrowserSettings()
            showFeedback(context.getString(R.string.rc_browser_page_closed))
        }
        if (origin == null || web == null) {
            attach(userscripts.managerView(null, ::refreshUserscripts, ::rendererLost))
            return
        }
        fun current() = browserSettings === settings && !panelClosed && tab === activeTab && page === web &&
            tab.loadingOperation == operation && verifiedSiteOrigin() == origin
        fun refreshSite() {
            if (!panelClosed) tabs.filter { it.page != null && it.origin == origin }.forEach(::replacePage)
        }
        lateinit var popup: WebView
        var manager: WebView? = null
        val session = BrowserUserscripts.SiteSession(web, origin, ::current, { selection ->
            if (current() && manager == null) {
                popup.visibility = View.GONE
                manager = userscripts.extensionView(origin, null, selection, ::refreshUserscripts, ::rendererLost).also(::attach)
            }
        }, {
            if (current()) {
                finishBrowserSettings()
                refreshSite()
            }
        })
        popup = userscripts.extensionView(origin, session, null, ::refreshSite, ::rendererLost)
        attach(popup)
        var pending = false
        settings.handleBack = {
            val editor = manager
            if (editor != null) {
                manager = null
                screen.removeView(editor)
                popup.visibility = View.VISIBLE
                popup.reload()
            } else if (!pending) {
                pending = true
                popup.evaluateJavascript("window.controlSiteBack?.()") { handled ->
                    pending = false
                    if (browserSettings === settings && handled != "true") finishBrowserSettings()
                }
            }
        }
    }

    private fun openBrowserSettings(title: Int, opener: View): SettingsPresentation? {
        if (!canPresentPage()) return null
        retireFeedback()
        dismissTabUndo()
        activeTab.externalNavigation.clear()
        activeTab.retireOAuth()
        fullscreen.dismiss()
        dismissBrowserModal()
        cancelSitePermissionRequests()
        cancelFileSelection()
        invalidateSharedPage()
        invalidateCdpPage()
        if (address.hasFocus()) requestFocus()
        hideAddressKeyboard()
        val screen = BrowserSettings(context, style, title, ::returnFromBrowserSettings)
        val settings = SettingsPresentation(screen, opener.takeIf { it.hasFocus() })
        browserSettings = settings
        revealToolbar()
        browserToolbar.visibility = View.GONE
        pageContainer.visibility = View.GONE
        renderLoadingProgress()
        syncPageLifecycle()
        attachBrowserPanel(screen)
        screen.focusBackAction()
        return settings
    }

    private fun returnFromBrowserSettings() {
        browserSettings?.handleBack?.invoke() ?: finishBrowserSettings()
    }

    private fun finishBrowserSettings() {
        val settings = removeBrowserSettings() ?: return
        refreshStartPageHistory()
        syncPageLifecycle()
        if (settings.reloadOnReturn) reload(explicitNavigation = false)
        settings.opener?.requestFocus()
    }

    private fun removeBrowserSettings(): SettingsPresentation? {
        val settings = browserSettings ?: return null
        retireFeedback()
        dismissBrowserModal()
        browserSettings = null
        settings.contentDraft?.discard()
        removeView(settings.screen)
        settings.screen.close()
        browserToolbar.visibility = View.VISIBLE
        pageContainer.visibility = View.VISIBLE
        renderLoadingProgress()
        transitionToPage()
        onBackTargetChanged?.invoke()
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
        if (applied != choice) showSitePermissionSaveFailure()
        tabs.filter { it.origin == origin }.forEach { it.permissionDenials.applySiteChoice(permissions, applied) }
        if (applied == BrowserPermissionChoice.ALLOW) return true
        val changed = permissions.filter { previous[it] != applied }
        if (changed.isEmpty()) return true
        invalidateSharedPage()
        // A WebView can retain a grant after navigation. Replace every instance that received it.
        for (tab in tabs.filter { tab -> changed.any { (origin to it) in tab.permissionGrants } }) replacePage(tab)
        return true
    }

    private val userscripts by lazy { BrowserUserscripts(context, style, this) }

    internal fun refreshUserscripts() {
        invalidateSharedPage()
        tabs.filter { it.page != null }.forEach(::replacePage)
    }

    internal fun refreshContentPreferences() {
        val next = readCommittedBrowserContentPreferences(context, preferences)
        val previous = contentSettings
        if (next == previous) return
        contentSettings = next
        // Main Settings can change policy with the browser hidden. Reload each affected
        // document only when it is shown, never start a background navigation.
        for (tab in tabs) {
            val web = tab.page ?: continue
            applyContentSettings(tab, web)
            val origin = tab.origin
            val adPolicyChanged = previous.blockAds != next.blockAds && (origin == null || origin !in unblockedOrigins)
            if (adPolicyChanged || previous.javaScript != next.javaScript || previous.blockPopups != next.blockPopups ||
                previous.disableThirdPartyCookies != next.disableThirdPartyCookies ||
                previous.allowCookies != next.allowCookies) tab.reloadWhenVisible = true
        }
        syncPageLifecycle()
    }

    private fun replacePage(tab: Tab) {
        val saved = saveHistory(tab)
        val url = tab.pageAddress?.takeUnless(::incomingLocalOAuthCallback)
        if (tab === activeTab) invalidateCdpPage()
        destroyPage(tab)
        if (saved?.let { restoreHistory(tab, it.second) } != true && url != null) {
            createPage(tab)?.let { web ->
                startLoading(tab, url)
                web.loadUrl(url)
            }
        }
    }

    private fun showSitePermissionSaveFailure(messageId: Int = R.string.browser_site_permissions_full) {
        val message = context.getString(messageId)
        val settings = browserSettings
        if (settings != null) showSettingsFeedback(settings.screen, message) else showFeedback(message)
    }

    private fun clearSessionCookies(screen: BrowserSettings) {
        invalidateSharedPage()
        val error = context.getString(R.string.browser_cookies_unavailable)
        runCatching { CookieManager.getInstance().removeSessionCookies(null) }
            .onFailure { showSettingsFeedback(screen, error) }
    }

    private fun confirmBrowserAction(
        anchor: View, title: String, detail: String, label: String, inSettings: Boolean = false,
        destructive: Boolean = false, inDownloads: Boolean = false, action: () -> Unit,
    ) {
        val settings = browserSettings
        val downloadOwner = downloadsPanel
        val tab = activeTab
        val web = tab.page
        val document = tab.pageAddress
        val operation = tab.loadingOperation
        fun ownerVisible() = canPresentBrowserUi() && activeTab === tab && tab.page === web &&
            tab.pageAddress == document && tab.loadingOperation == operation &&
            context.phoneActionUnlocked() && browserActionOwnerPresent(anchor) &&
            sitePermissionRequest == null && fileSelection == null &&
            (if (inDownloads) downloadOwner != null && downloadOwner === downloadsPanel
             else if (inSettings) settings != null && settings === browserSettings else canPresentPage())
        dismissBrowserModal()
        if (!ownerVisible() || !hasWindowFocus() || !anchor.isAttachedToWindow || !anchor.isShown) return
        invalidateSharedPage()
        lateinit var sheet: ReverbConfirmationSheet
        sheet = ReverbConfirmationSheet(anchor, style.reverbTheme, title, detail,
            context.getString(R.string.rc_browser_cancel), label,
            destructive = destructive,
            onCancel = { if (confirmation === sheet) confirmation = null },
            onConfirm = {
                if (confirmation === sheet) {
                    confirmation = null
                    if (ownerVisible()) {
                        if (hasWindowFocus()) action()
                        else pendingModalAction = { if (ownerVisible() && hasWindowFocus()) action() }
                    }
                }
            })
        confirmation = sheet
        try { sheet.show() } catch (_: WindowManager.BadTokenException) {
            if (confirmation === sheet) confirmation = null
            sheet.close()
        }
    }

    private fun refreshStartPageHistory() {
        if (startPage == null || !canPresentPage()) return
        val recent = localHistory.recent(4)
        if (recent != startPageHistory) renderStartPage(recent)
    }

    private fun renderStartPage(providedRecent: List<BrowserHistory.Entry>? = null) {
        removeStartPage()
        if (activeTab.failure != null || activeTab.page != null || activeTab.pageAddress != null) return
        val tab = activeTab
        val recent = providedRecent ?: localHistory.recent(4)
        val callbacks = linkedMapOf<String, () -> Unit>()
        val rows = recent.mapIndexed { index, entry ->
            val id = "recent:$index"
            callbacks[id] = { openUrl(entry.url) }
            ReverbBrowserChromeRow(id, entry.label, entry.origin.takeUnless { it == entry.label }, BrowserSymbol.HISTORY.chromeIcon())
        } + ReverbBrowserChromeRow("history", context.getString(if (recent.isEmpty()) R.string.rc_browser_history else R.string.rc_browser_all_history),
            context.getString(R.string.rc_browser_history_empty).takeIf { recent.isEmpty() }, BrowserSymbol.HISTORY.chromeIcon())
        callbacks["history"] = ::showHistory
        lateinit var content: ReverbBrowserChromeStartPage
        content = ReverbBrowserChromeStartPage(context, style.reverbTheme, context.getString(R.string.rc_browser_new_tab),
            context.getString(R.string.rc_browser_recent_visits).takeIf { recent.isNotEmpty() }, rows,
            inputAllowed = { startPage === content && activeTab === tab && tab.page == null && tab.pageAddress == null &&
                canPresentPage() && !chromeModalShowing && sitePermissionRequest == null && fileSelection == null },
            onAction = { id -> callbacks[id]?.invoke() })
        startPage = content
        startPageHistory = recent
        attachStartPage(content)
    }

    private fun removeStartPage() {
        val previous = startPage ?: return
        startPage = null
        startPageHistory = null
        pageContainer.removeView(previous)
        previous.close()
    }

    @Suppress("DEPRECATION")
    private fun verifiedSiteOrigin(): String? {
        val web = page ?: return null
        return verifiedBrowserSiteOrigin(activeTab.pageReady, activeTab.pageAddress, web.url, web.certificate != null)
    }

    private fun updateAddressGlyph() {
        updateAddressDirection()
        if (!address.hasFocus()) address.setSelectAllOnFocus(!activeTab.addressBinding.isDraft(address.text, activeTab.restoredDraft))
        val secure = !address.hasFocus() &&
            !activeTab.addressBinding.isDraft(address.text, activeTab.restoredDraft) && verifiedSiteOrigin() != null
        val icon = if (secure) BrowserSymbol.LOCK else BrowserSymbol.WEB
        val description = when {
            secure -> context.getString(R.string.rc_browser_connection_secure)
            activeTab.pageAddress == null -> context.getString(R.string.rc_browser_no_site)
            else -> context.getString(R.string.rc_browser_connection_unverified)
        }
        bindSiteAction(ReverbBrowserChromeAction("site", context.getString(R.string.browser_site_information), icon.chromeIcon()), description)
    }

    /** Content and callback registry only; the shared popup owns its entire presentation and input session. */
    private class BrowserMenuModel(val kind: ReverbBrowserChromeMenuKind, val title: String) {
        var heading: String? = null
        var detail: String? = null
        var site: ReverbBrowserChromeSite? = null
        private val navigation = mutableListOf<ReverbBrowserChromeAction>()
        private val rows = mutableListOf<ReverbBrowserChromeRow>()
        private val callbacks = linkedMapOf<String, () -> Unit>()
        private fun register(callback: () -> Unit): String = callbacks.size.toString().also { callbacks[it] = callback }
        fun navigation(symbol: BrowserSymbol, label: String, enabled: Boolean, callback: () -> Unit) =
            navigation(symbol.chromeIcon(), label, enabled, callback)
        fun navigation(icon: ReverbBrowserChromeIcon, label: String, enabled: Boolean, callback: () -> Unit) {
            navigation.add(ReverbBrowserChromeAction(register(callback), label, icon, enabled))
        }
        fun row(label: String, detail: String? = null, symbol: BrowserSymbol? = null, enabled: Boolean = true, action: () -> Unit) {
            rows.add(ReverbBrowserChromeRow(register(action), label, detail, symbol?.chromeIcon(), enabled))
        }
        fun content(toolbarAtBottom: Boolean) = ReverbBrowserChromeMenuContent(title, heading, detail,
            navigation.toList(), site, rows.toList(),
            navigationAtBottom = kind == ReverbBrowserChromeMenuKind.NAVIGATION && toolbarAtBottom)
        fun dispatch(id: String) { callbacks[id]?.invoke() }
    }

    private fun dismissBrowserModal() {
        pendingModalAction = null
        val oldPopup = popup
        popup = null
        oldPopup?.close()
        val oldConfirmation = confirmation
        confirmation = null
        oldConfirmation?.close()
    }

    private fun showPanel(anchor: View, model: BrowserMenuModel, ownerAdmission: () -> Boolean = { true },
        onRetired: () -> Unit = {}, trackNavigationHistory: Boolean = false,
        press: BrowserContextLinkPress.Ticket? = null) {
        val tab = activeTab
        val web = tab.page
        val document = tab.pageAddress
        val operation = tab.loadingOperation
        fun ownerVisible() = canPresentPage() && sitePermissionRequest == null && fileSelection == null &&
            activeTab === tab && tab.page === web && tab.pageAddress == document && tab.loadingOperation == operation && ownerAdmission()
        dismissBrowserModal()
        if (!ownerVisible() || !hasWindowFocus() || !anchor.isAttachedToWindow || !anchor.isShown) {
            onRetired()
            return
        }
        invalidateSharedPage()
        lateinit var owner: ReverbBrowserChromePopup
        owner = ReverbBrowserChromePopup(anchor, style.reverbTheme, model.kind, model.content(toolbarAtBottom),
            canUse = { popup === owner && ownerVisible() },
            onAction = { id ->
                if (popup === owner) {
                    popup = null
                    if (ownerVisible()) model.dispatch(id)
                }
            }, onRetired = { if (popup === owner) popup = null; onRetired() })
        if (trackNavigationHistory) navigationPopup = owner
        popup = owner
        if (press == null) owner.show() else owner.showAtPress(press.screenX, press.screenY)
    }

    private class BrowserChooserModel(val heading: String? = null, val detail: String? = null) {
        private val actions = linkedMapOf<String, () -> Unit>()
        private val rows = mutableListOf<NativeToolbarMenuRow>()
        fun row(label: String, detail: String? = null, icon: android.graphics.drawable.Drawable? = null,
                applicationIcon: Boolean = false, action: () -> Unit) {
            val id = actions.size.toString()
            actions[id] = action
            rows += NativeToolbarMenuRow(id, label, detail, icon, applicationIcon)
        }
        fun content() = NativeToolbarMenuModel(rows = rows.toList(), heading = heading, detail = detail)
        fun dispatch(id: String) { actions[id]?.invoke() }
    }

    /** Shared native popup owns icon presentation, sizing and exact input retirement. */
    private fun showChooser(anchor: View, model: BrowserChooserModel, ownerAdmission: () -> Boolean = { true },
                            settingsOwner: SettingsPresentation? = null) {
        val tab = activeTab
        val web = tab.page
        val document = tab.pageAddress
        val operation = tab.loadingOperation
        fun routeVisible() = if (settingsOwner == null) {
            canPresentPage() && activeTab === tab && tab.page === web &&
                tab.pageAddress == document && tab.loadingOperation == operation
        } else {
            canPresentBrowserUi() && browserSettings === settingsOwner && settingsOwner.screen.acceptsNativeInput &&
                context.phoneActionUnlocked() && browserActionOwnerPresent(anchor)
        }
        fun ownerVisible() = routeVisible() && sitePermissionRequest == null && fileSelection == null && ownerAdmission()
        dismissBrowserModal()
        if (!ownerVisible() || !hasWindowFocus() || !anchor.isAttachedToWindow || !anchor.isShown) return
        invalidateSharedPage()
        lateinit var owner: NativeToolbarPopupHost
        val content = NativeToolbarMenuContent(context, style.textDensity, style.fontResolver, style.colors,
            style.appearance, model.content()) { id ->
            owner.acceptAction {
                if (popup === owner) {
                    popup = null
                    if (ownerVisible()) model.dispatch(id)
                }
            }
        }
        owner = NativeToolbarPopupHost(anchor, content, style.textDensity, style.colors, NativeAnchoredMenuRecipe.Default,
            preferredSide = { if (settingsOwner == null && toolbarAtBottom) NativeToolbarPopupSide.ABOVE else NativeToolbarPopupSide.BELOW },
            desiredWidthPx = { style.dp(288) },
            minimumPanelHeightPx = { content.minimumBodyHeightPx + style.dp(16) },
            gapPx = style.dp(4), marginPx = style.dp(8),
            canUse = { popup === owner && ownerVisible() },
            onRetired = { try { content.close() } finally { if (popup === owner) popup = null } })
        popup = owner
        owner.show()
    }

    private fun BrowserChooserModel.appRow(target: BrowserExternalDownloadLink.Target,
        detail: String? = target.component.packageName, action: () -> Unit) =
        row(target.label, detail, target.applicationIcon(context), applicationIcon = true, action = action)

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
            !canPresentPage() || !context.phoneActionUnlocked() || chromeModalShowing || cdpInvalidation != null ||
            tab !== activeTab || web !== tab.page || document != tab.pageAddress || tab.loadingFailed ||
            permissions.any { !supportsSitePermission(it) || sitePermissions.choice(origin, it) == BrowserPermissionChoice.BLOCK }) {
            respond(false)
            return
        }
        val request = SitePermissionRequest(tab, web, key, document, tab.loadingOperation, origin, permissions, respond)
        sitePermissionRequests.addLast(request)
        if (sitePermissionRequest === request) {
            onBackTargetChanged?.invoke()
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
            dialog.show()
        } catch (_: WindowManager.BadTokenException) {
            finishSitePermissionRequest(allowed = false)
        }
    }

    private fun ownsSitePermissionDocument(request: SitePermissionRequest) =
        request.tab === activeTab && request.web === page && request.loadingOperation == request.tab.loadingOperation &&
            request.origin == request.tab.origin && request.document == request.tab.pageAddress &&
            request.document == request.web.url && !request.tab.loadingFailed

    private fun canAnswerSitePermission(request: SitePermissionRequest) =
        context.phoneActionUnlocked() && ownsSitePermissionDocument(request) &&
            canActOnDocument(request.tab, request.web, request.document)

    @Suppress("DEPRECATION")
    private fun canActOnDocument(tab: Tab, web: WebView, document: String) =
        tab === activeTab && web === page && canPresentPage() && !chromeModalShowing && cdpInvalidation == null &&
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
        if (!ownsSitePermissionDocument(request) || !canPresentPage() || chromeModalShowing || cdpInvalidation != null ||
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
            val feedback = feedbackForCurrentPage()
            finishSitePermissionRequest(allowed = false)
            feedback(context.getString(R.string.browser_device_location_off_recovery))
            return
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
            val feedback = feedbackForCurrentPage()
            finishSitePermissionRequest(allowed = false)
            feedback(context.getString(R.string.browser_android_permission_denied))
            return
        }
        if (sitePermissions.setChoices(request.origin, request.permissions, BrowserPermissionChoice.ALLOW) == null) {
            val feedback = feedbackForCurrentPage()
            finishSitePermissionRequest(allowed = false)
            feedback(context.getString(R.string.browser_site_permissions_full))
            return
        }
        finishSitePermissionRequest(allowed = true)
    }

    private fun finishSitePermissionRequest(allowed: Boolean?) {
        val request = sitePermissionRequests.removeFirstOrNull() ?: return
        onBackTargetChanged?.invoke()
        dismissPermissionDialog()
        if (allowed == true) request.permissions.forEach { request.tab.permissionGrants.add(request.origin to it) }
        if (sitePermissionRequests.isNotEmpty()) post { resolveSitePermissionWhenVisible() }
        if (allowed != null) request.respond(allowed)
    }

    private fun cancelSitePermissionRequests() {
        val requests = sitePermissionRequests.toList()
        sitePermissionRequests.clear()
        if (requests.isNotEmpty()) onBackTargetChanged?.invoke()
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
        if (!context.phoneActionUnlocked() || !canActOnDocument(tab, web, document) ||
            !hasWindowFocus() || cancelingFileSelection ||
            fileSelection != null || sitePermissionRequest != null) return false
        val picker = browserFilePickerRequest(params)
        if (picker == null) {
            showFeedback(context.getString(R.string.browser_file_mode_unavailable))
            return false
        }
        val activity = context as? PhoneActivity ?: return false
        val request = FileSelection(tab, web, document, tab.loadingOperation, picker, respond)
        pendingFilePicker.current = request
        onBackTargetChanged?.invoke()
        invalidateSharedPage()
        if (picker.captureMimeType != null &&
            context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            request.awaitingAndroid = true
            val started = activity.requestBrowserPermissions(arrayOf(Manifest.permission.CAMERA)) { granted ->
                if (pendingFilePicker.isCurrent(request)) {
                    request.awaitingAndroid = false
                    if (Manifest.permission.CAMERA !in granted) request.resultReceived = true
                    resolveFileSelectionWhenVisible()
                }
            }
            if (!started) {
                pendingFilePicker.cancel()
                showFeedback(context.getString(R.string.browser_upload_picker_unavailable))
            }
        } else resolveFileSelectionWhenVisible()
        // Ownership transferred even if launching failed synchronously and reported null.
        return true
    }

    private fun launchFileSelection(request: FileSelection) {
        request.launched = true
        val started = try {
            request.capture = request.picker.captureMimeType?.let { BrowserCaptureOutput.create(context, it) }
            val intent = browserFilePickerIntent(request.picker, request.capture?.uri)
            val cancellation = if (intent == null) null else (context as? PhoneActivity)?.launchBrowserFilePicker(intent) { resultCode, data ->
                request.cancelTransport = null
                if (pendingFilePicker.isCurrent(request)) {
                    val capture = request.capture
                    val revoked = capture?.revokeCameraAccess() ?: true
                    request.resultReceived = true
                    request.result = if (resultCode == Activity.RESULT_OK && revoked &&
                        (capture == null || capture.hasContent())) try {
                        browserSelectedDocuments(context, data, request.picker, capture?.uri)
                    } catch (_: RuntimeException) {
                        null
                    } else null
                    request.invalidResult = resultCode == Activity.RESULT_OK && request.result == null
                    if (request.result == null) {
                        capture?.close()
                        request.capture = null
                    }
                    resolveFileSelectionWhenVisible()
                } else {
                    // Cancellation already retired the URI; a late result never becomes a new selection.
                    request.capture?.close()
                    request.capture = null
                }
            }
            if (cancellation != null) {
                // A launch can synchronously retire its request before returning the handle.
                if (pendingFilePicker.isCurrent(request) && !request.resultReceived) request.cancelTransport = cancellation
                else cancellation.close()
            }
            cancellation != null
        } catch (_: IOException) {
            false
        } catch (_: RuntimeException) {
            false
        }
        if (!started && pendingFilePicker.isCurrent(request)) {
            val feedback = feedbackForCurrentPage()
            pendingFilePicker.cancel()
            feedback(context.getString(R.string.browser_upload_picker_unavailable))
        }
    }

    private fun resolveFileSelectionWhenVisible() {
        val request = fileSelection ?: return
        if (request.awaitingAndroid || !canPresentBrowserUi() || !hasWindowFocus()) return
        if (request.tab.loadingOperation != request.loadingOperation ||
            request.tab !== activeTab || request.web !== page || request.tab.loadingFailed) {
            cancelFileSelection()
            return
        }
        request.historyNavigation?.let { history ->
            if (!history.committed || !history.historyObserved) return
            // Rebind only after this exact same-document navigation commits and history agrees.
            // canActOnDocument still requires the exact current URL, certificate and readiness.
            request.document = history.document
            request.historyNavigation = null
        }
        if (!context.phoneActionUnlocked() || !canActOnDocument(request.tab, request.web, request.document)) {
            cancelFileSelection()
            return
        }
        if (!request.resultReceived) {
            if (!request.launched) launchFileSelection(request)
            return
        }
        val feedback = feedbackForCurrentPage()
        if (request.capture?.hasContent() == false) {
            request.result = null
            request.invalidResult = true
        }
        pendingFilePicker.current = null
        onBackTargetChanged?.invoke()
        request.capture?.let { capture ->
            request.capture = null
            if (request.result != null) request.tab.captureOutputs.add(capture) else capture.close()
        }
        request.respond.onReceiveValue(request.result)
        if (request.invalidResult) feedback(context.getString(R.string.browser_upload_invalid_selection))
    }

    private fun cancelFileSelection() = pendingFilePicker.cancel()

    private fun retireCaptureOutputs(tab: Tab) {
        val outputs = tab.captureOutputs.toList()
        tab.captureOutputs.clear()
        outputs.forEach(BrowserCaptureOutput::close)
    }

    private fun openPageWindow(tab: Tab, source: WebView, userGesture: Boolean, result: Message): Boolean {
        val document = source.url ?: return false
        if (!canActOnDocument(tab, source, document) || !hasWindowFocus() ||
            sitePermissionRequest != null || fileSelection != null) return false
        if (contentSettings.blockPopups && rules.suppressPageWindows(BrowserAddress.navigationUri(document)?.host)) {
            // The document-start guard keeps real links in this tab. On legacy
            // providers preserve actual link taps even without script injection.
            if (tab.popupGuard != null || !userGesture ||
                source.hitTestResult.type !in setOf(WebView.HitTestResult.SRC_ANCHOR_TYPE,
                    WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE)) return false
        }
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
        newTab.popupOpenerOrigin = tab.origin
        if (userGesture) newTab.popupTap = tab.origin?.let { BrowserPopupTap(it, SystemClock.uptimeMillis()) }
        val newPage = createPage(newTab) ?: return false
        tabs.add(newTab)
        showTab(newTab)
        transport.webView = newPage
        result.sendToTarget()
        onTabCountChanged()
        return true
    }

    private fun clearDownloadActivation(tab: Tab) {
        tab.downloadProvenance.clear()
        tab.downloadGeneration++
    }

    private fun downloadDocument(): BrowserDownloadConfirmationDocument {
        val tab = activeTab
        val visiblePage = tab.page
        return BrowserDownloadConfirmationDocument(
            tab, visiblePage, visiblePage?.url, tab.pageAddress, tab.loadingOperation, tab.downloadGeneration,
        )
    }

    private fun offerDownload(tab: Tab, web: WebView, url: String?, userAgent: String?, disposition: String?, mime: String?) {
        if (web !== tab.page) return
        val get = tab.downloadProvenance.take(web, url)
        settleAttachmentNavigation(tab, web, url)

        if (downloads == null || tab !== activeTab || !canPresentPage() || !hasWindowFocus() || chromeModalShowing ||
            cdpInvalidation != null || sitePermissionRequest != null || fileSelection != null) return
        val request = get?.let { BrowserDownloadRequest.from(url, userAgent, disposition, mime, it.cookieOrigin) }
        if (request == null) {
            showFeedback(context.getString(R.string.browser_download_unavailable))
            return
        }
        val originalDocument = downloadDocument()
        fun canConfirm() = originalDocument.matches(downloadDocument()) && canPresentPage() &&
            !fullscreen.isShowing && cdpInvalidation == null && context.phoneActionUnlocked()
        fullscreen.dismiss(web)
        revealToolbar()
        // A first-navigation attachment can retire its empty WebView. The toolbar survives.
        browserToolbar.doOnLayout {
            val anchor = menu.takeIf { it.isShown } ?: tab.page ?: browserToolbar
            if (canConfirm() && hasWindowFocus() && !chromeModalShowing && sitePermissionRequest == null &&
                fileSelection == null && anchor.isAttachedToWindow && anchor.isShown) {
                offerDownloadRequest(tab, anchor, request, ::canConfirm)
            }
        }
    }

    private fun showDownloadPreference(settings: SettingsPresentation, anchor: View, refresh: () -> Unit) {
        val options = BrowserChooserModel()
        options.row(context.getString(R.string.browser_download_ask)) {
            downloadPreference.ask()
            refresh()
        }
        options.row(context.getString(R.string.browser_download_builtin), icon = context.getDrawable(BrowserSymbol.INSTALL.drawable)) {
            downloadPreference.useControl()
            refresh()
        }
        for (target in BrowserExternalDownloadLink.installedTargets(context)) {
            options.appRow(target) {
                if (!downloadPreference.useInstalled(context, target))
                    showSettingsFeedback(settings.screen, context.getString(R.string.browser_download_action_unavailable))
                refresh()
            }
        }
        showChooser(anchor, options, settingsOwner = settings)
    }

    private fun reviewExternalDownload(anchor: View, external: BrowserExternalDownloadLink,
        activity: Activity, target: BrowserExternalDownloadLink.Target, canConfirm: () -> Boolean) {
        if (!canConfirm()) return
        val detail = context.getString(if (external.hasQuery) R.string.browser_download_external_query_warning
            else R.string.browser_download_external_warning)
        confirmBrowserAction(anchor, target.label, external.reviewDetail(detail),
            context.getString(R.string.browser_download_external_open)) {
            if (canConfirm() && !external.launchReviewed(activity, target, external.reviewedAddress, canConfirm))
                showFeedback(context.getString(R.string.browser_download_action_unavailable))
        }
    }

    /** Explicit native link GET and WebView's already-proven GET use the same picker, recovery and handoff. */
    private fun offerDownloadRequest(tab: Tab, anchor: View, request: BrowserDownloadRequest,
        canConfirm: () -> Boolean, entry: BrowserDownloadEntry = BrowserDownloadEntry.WEBVIEW, forceBuiltIn: Boolean = false) {
        val manager = downloads ?: return
        if (!canConfirm() || !hasWindowFocus() || chromeModalShowing || sitePermissionRequest != null ||
            fileSelection != null || !anchor.isAttachedToWindow || !anchor.isShown) return
        fun internalDownload() {
            confirmBrowserAction(anchor, context.getString(R.string.browser_confirm_download),
                context.getString(R.string.browser_download_description, request.name, request.sourceOrigin),
                context.getString(R.string.browser_confirm_download_action)) {
                if (canConfirm()) {
                    val owner = feedbackOwner(tab)
                    val failure = BrowserDownloadFailureDelivery(
                        this, tab, PhoneBrowserView::downloadFailureTabs,
                        canDeliver = { browser, _ -> browser.admitDownloadFeedback(owner) },
                        pickerOwnerCurrent = { browser, _ -> browser.matchesDownloadPickerOwner(owner) },
                        showFailure = { browser, _, message -> browser.onFeedback?.invoke(message) },
                    )
                    manager.start(request, failure)
                }
            }
        }
        val external = BrowserExternalDownloadLink.from(request)?.takeUnless {
            tab.oauthPrivacy.currentSensitive(tab.pageAddress)
        }
        val activity = context as? Activity
        if (forceBuiltIn || downloadPreference.builtIn) return internalDownload()
        val targets by lazy { if (activity != null) external?.targets(activity).orEmpty() else emptyList() }
        val selected = downloadPreference.component
        if (selected != null) {
            if (activity != null && external != null) {
                when (external.dispatchConfigured(activity, selected,
                    { canConfirm() && hasWindowFocus() && !chromeModalShowing && !activity.isFinishing &&
                        !activity.isDestroyed && downloadPreference.component == selected },
                    activity::startActivity)) {
                    BrowserExternalDownloadLink.ConfiguredDispatch.STARTED,
                    BrowserExternalDownloadLink.ConfiguredDispatch.RETIRED -> return
                    BrowserExternalDownloadLink.ConfiguredDispatch.FAILED -> {
                        // Do not retry a launch whose effect may be unknown.
                        showFeedback(context.getString(R.string.browser_download_configured_failed, selected.packageName))
                        return
                    }
                    BrowserExternalDownloadLink.ConfiguredDispatch.MISSING ->
                        showFeedback(context.getString(R.string.browser_download_configured_missing, selected.packageName))
                }
            } else {
                showFeedback(context.getString(R.string.browser_download_configured_unshareable, selected.packageName))
            }
        }
        routeBrowserDownloadMenu(if (selected != null) BrowserDownloadEntry.WEBVIEW else entry,
            { targets.isNotEmpty() },
            ::internalDownload) {
            val handoff = checkNotNull(external)
            val owner = checkNotNull(activity)
            val options = BrowserChooserModel(heading = request.name)
            options.row(context.getString(R.string.browser_download_builtin),
                icon = context.getDrawable(BrowserSymbol.INSTALL.drawable), action = ::internalDownload)
            for (target in targets.filter { it.protocol == BrowserExternalDownloadLink.Protocol.TYPED_VIEW }.take(3)) {
                options.appRow(target) { reviewExternalDownload(anchor, handoff, owner, target, canConfirm) }
            }
            options.row(context.getString(R.string.browser_context_copy_link),
                icon = context.getDrawable(BrowserSymbol.COPY.drawable)) {
                if (canConfirm()) copyContextLink(handoff.reviewedAddress)
            }
            val share = context.getString(R.string.browser_download_share_link)
            options.row(share, icon = ReverbIconDrawable(ReverbIcon.Share, style.textDensity.density, style.colors.ink)) {
                if (canConfirm()) shareLink(handoff.reviewedAddress)
            }
            options.row(context.getString(R.string.browser_download_external), icon = context.getDrawable(BrowserSymbol.WEB.drawable)) {
                offerExternalDownloadTarget(anchor, handoff, owner, canConfirm)
            }
            showChooser(anchor, options, canConfirm)
        }
    }

    private fun offerExternalDownloadTarget(anchor: View, external: BrowserExternalDownloadLink,
        activity: Activity, canConfirm: () -> Boolean) {
        if (!canConfirm() || !hasWindowFocus() || chromeModalShowing) return
        val targets = external.targets(activity)
        if (targets.isEmpty()) {
            showFeedback(context.getString(R.string.browser_download_action_unavailable))
            return
        }
        val options = BrowserChooserModel(detail = context.getString(R.string.browser_download_external_choice))
        for (target in targets) {
            val protocol = context.getString(when (target.protocol) {
                BrowserExternalDownloadLink.Protocol.TYPED_VIEW -> R.string.browser_download_external_typed
                BrowserExternalDownloadLink.Protocol.URL_VIEW -> R.string.browser_download_external_url
                BrowserExternalDownloadLink.Protocol.TEXT_SEND -> R.string.browser_download_external_text
            })
            options.appRow(target, protocol + " · " + target.component.packageName) {
                reviewExternalDownload(anchor, external, activity, target, canConfirm)
            }
        }
        showChooser(anchor, options, canConfirm)
    }

    /** The long-click is native WebView input, not a document script or synthetic navigation. */
    private fun installLinkContextMenu(tab: Tab, web: WebView) {
        fun admits(): Boolean {
            val document = web.url ?: return false
            return canActOnDocument(tab, web, document) && hasWindowFocus() && !fullscreen.isShowing &&
                context.phoneActionUnlocked() && sitePermissionRequest == null && fileSelection == null &&
                !hasCurrentPageAuthorizationPrompt(tab, web) && incomingGoogleAuthorization == null &&
                !tab.oauthPrivacy.currentSensitive(document)
        }
        installBrowserContextLinkInput(web, ::downloadDocument, { historyRevision }, ::admits) { press, ticket, link ->
            val document = ticket.document.url ?: return@installBrowserContextLinkInput
            @Suppress("DEPRECATION")
            fun current() = press.current(ticket, downloadDocument(), historyRevision) &&
                canPresentPage() && !fullscreen.isShowing && cdpInvalidation == null &&
                context.phoneActionUnlocked() && sitePermissionRequest == null && fileSelection == null &&
                web.certificate != null && !tab.loadingFailed && !tab.oauthPrivacy.currentSensitive(document)
            if (!current() || !hasWindowFocus() || chromeModalShowing) return@installBrowserContextLinkInput
            val anchor = web
            val model = BrowserMenuModel(ReverbBrowserChromeMenuKind.NAVIGATION,
                context.getString(R.string.browser_context_link))
            model.heading = BrowserAddress.httpsOrigin(link)
            model.openInNewTab(link, BrowserAddress.httpsOrigin(document), ::current)
            model.linkActions(link, ::current)
            model.row(context.getString(R.string.browser_open_in_another_browser), symbol = BrowserSymbol.WEB) {
                if (current() && !openInExternalBrowser(context, link))
                    showFeedback(context.getString(R.string.browser_external_browser_unavailable), tab)
            }
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                MimeTypeMap.getFileExtensionFromUrl(link).lowercase(java.util.Locale.ROOT))
            val request = BrowserDownloadRequest.from(link, web.settings.userAgentString, null, mime,
                BrowserAddress.httpsOrigin(document))
            if (request != null && downloads != null) {
                val external = BrowserExternalDownloadLink.from(request)
                val activity = context as? Activity
                val targets = if (activity == null) emptyList() else external?.targets(activity).orEmpty()
                val preferred = downloadPreference.resolve(targets)?.label
                model.row(context.getString(R.string.browser_context_download_link), preferred, BrowserSymbol.INSTALL) {
                    if (current()) offerDownloadRequest(tab, anchor, request, ::current, BrowserDownloadEntry.CONTEXT_LINK)
                }
                if (external != null && activity != null && targets.isNotEmpty()) {
                    if (preferred != null) model.row(context.getString(R.string.browser_download_builtin), symbol = BrowserSymbol.INSTALL) {
                        if (current()) offerDownloadRequest(tab, anchor, request, ::current, BrowserDownloadEntry.CONTEXT_LINK,
                            forceBuiltIn = true)
                    }
                    model.row(context.getString(R.string.browser_download_external), symbol = BrowserSymbol.WEB) {
                        if (current()) offerExternalDownloadTarget(anchor, external, activity, ::current)
                    }
                }
            }
            showPanel(anchor, model, ::current, press = ticket)
        }
    }

    private fun BrowserMenuModel.openInNewTab(link: String, sourceOrigin: String?, current: () -> Boolean) {
        row(context.getString(R.string.browser_context_open_tab), symbol = BrowserSymbol.TABS) {
            if (!current()) return@row
            val previous = activeTab
            newTab()
            if (previous !== activeTab) openUrl(link, sourceOrigin)
        }
    }

    private fun BrowserMenuModel.linkActions(link: String, current: () -> Boolean) {
        row(context.getString(R.string.browser_context_copy_link), symbol = BrowserSymbol.COPY) {
            if (current()) copyContextLink(link)
        }
        val label = context.getString(R.string.browser_download_share_link)
        row(label) {
            if (!current()) return@row
            shareLink(link)
        }
    }

    private fun shareLink(link: String) {
        val share = browserShareLinkIntent(link) ?: return
        val title = context.getString(R.string.browser_download_share_link)
        runCatching { context.startActivity(Intent.createChooser(share, title)) }
            .onFailure { showFeedback(context.getString(R.string.browser_download_action_unavailable)) }
    }

    private fun sharePageLink(link: String) {
        val chooser = runCatching { browserPageShareChooser(context, link) }.getOrNull() ?: run {
            showFeedback(context.getString(R.string.browser_download_action_unavailable))
            return
        }
        runCatching { context.startActivity(chooser) }
            .onFailure { showFeedback(context.getString(R.string.browser_download_action_unavailable)) }
    }

    private fun copyContextLink(link: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(context.getString(R.string.browser_context_link), link)
        if (Uri.parse(link).encodedQuery != null || Uri.parse(link).encodedFragment != null) {
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        runCatching { clipboard.setPrimaryClip(clip) }
            .onFailure { showFeedback(context.getString(R.string.browser_download_action_unavailable)) }
    }

    private fun downloadFailureTabs(): List<Tab> = if (downloads?.disposed == false) tabs else emptyList()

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
        val addressBefore = tab.pageAddress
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
            if (tab.pageAddress != addressBefore) onBackTargetChanged?.invoke()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun applyContentSettings(tab: Tab, web: WebView) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            if (contentSettings.blockPopups && tab.popupGuard == null) {
                tab.popupGuard = WebViewCompat.addDocumentStartJavaScript(web, rules.popupGuard, setOf("*"))
            } else if (!contentSettings.blockPopups) {
                tab.popupGuard?.remove()
                tab.popupGuard = null
            }
        }
        web.settings.javaScriptEnabled = contentSettings.javaScript
        web.settings.javaScriptCanOpenWindowsAutomatically = contentSettings.allowAutomaticWindows
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, contentSettings.acceptThirdPartyCookies)
    }

    private fun retireBrowserAutofill(tab: Tab, documentChanged: Boolean = false) {
        if (documentChanged) tab.autofillCommitted = false
        tab.autofillGeneration++
        (tab.page as? BrowserAutofillWebView)?.retireAutofill(tab === activeTab)
    }

    @Suppress("DEPRECATION")
    private fun currentAutofillDocument(tab: Tab, web: WebView): BrowserAutofillDocument? {
        if (tab !== activeTab || web !== tab.page || !web.isAttachedToWindow || !canPresentPage() ||
            !tab.autofillCommitted || tab.loadingFailed || tab.failure != null || web.certificate == null) return null
        val url = web.url?.takeIf { it == tab.pageAddress } ?: return null
        val origin = if (tab.navigationListener != null)
            tab.documentReadiness.committedDocumentOrigin(url, tab.pageAddress) { it.url }
        else tab.committedPermissionUrl?.let(BrowserAddress::httpsOrigin)
            ?.takeIf { it == BrowserAddress.httpsOrigin(url) }
        return origin?.let { BrowserAutofillDocument(it,tab.autofillGeneration,url) }
    }

    private fun createPage(tab: Tab = activeTab, retryUrl: String? = tab.pageAddress): WebView? {
        if (ControlExports.browserBusy) return null
        val web = try {
            WebView.setWebContentsDebuggingEnabled(false)
            BrowserAutofillWebView(websiteDarkMode.pageContext(context)) { renderer ->
                currentAutofillDocument(tab, renderer)
            }
        } catch (_: RuntimeException) {
            failLoading(tab, context.getString(R.string.rc_browser_webview_unavailable), retryUrl)
            return null
        }
        userscripts.install(web)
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
        tab.webAuthenticationConfiguration = configureBrowserCredentials(web)
        CookieManager.getInstance().setAcceptCookie(contentSettings.allowCookies)
        applyContentSettings(tab, web)
        applyWebsiteTheme(web)
        web.setOnScrollChangeListener { _, _, y, _, previous ->
            if (tab === activeTab && web === tab.page) {
                invalidateSharedPage()
                if (canPresentPage() && !fullscreen.isShowing && !address.hasFocus() &&
                    !chromeModalShowing && sitePermissionRequest == null && fileSelection == null &&
                    !imeVisible && (y <= 0 || y > previous || web.canScrollVertically(1))) {
                    // Growing the viewport at the document end can clamp scrollY without a reverse gesture.
                    animateToolbarHidden(scrollDirection.hidden(y, previous, browserToolbar.height, toolbarHidden))
                }
            }
        }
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
        installLinkContextMenu(tab, web)
        web.setDownloadListener { url, userAgent, disposition, mime, _ ->
            offerDownload(tab, web, url, userAgent, disposition, mime)
        }
        retireFailure(tab, restoreRenderer = false)
        tab.page = web
        observeDocumentReadiness(tab, web)
        if (tab === activeTab) attachPage(web)
        if (tab === activeTab && canPresentPage()) syncPageLifecycle() else web.onPause()
        if (tab === activeTab) onBackTargetChanged?.invoke()
        return web
    }

    private fun attachPage(web: WebView) {
        removeStartPage()
        attachRenderer(web)
    }

    private fun observeOAuthPrivacy(tab: Tab, url: String) {
        val wasSensitive = tab.oauthPrivacy.historySensitive
        if (tab.oauthLoopback.refusesRendererResponse(url, SystemClock.uptimeMillis())) tab.oauthPrivacy.markHistorySensitive()
        else tab.oauthPrivacy.observe(url)
        if (!wasSensitive && tab.oauthPrivacy.historySensitive) {
            tab.savedAddress = null
            invalidateRetainedPreview(tab)
            tabPreviews.remove(tab)
            tab.previewId = null
        }
    }

    private fun startLoading(
        tab: Tab, url: String, explicitNavigation: Boolean = false, fromWebView: Boolean = false,
        retainOAuth: Boolean = false,
    ) {
        retireBrowserAutofill(tab, documentChanged = true)
        observeOAuthPrivacy(tab, url)
        tab.reloadWhenVisible = false
        val previous = tab.attachmentNavigation?.previousDocument ?: documentBeforeNavigation(tab)
        if (!fromWebView) {
            tab.popupOpenerOrigin = null
            tab.externalNavigation.clear()
            tab.cancelOAuthDelivery()
            if (!retainOAuth) tab.oauthLoopback.clear()
            tab.documentReadiness.expectNavigation()
        }
        if (sitePermissionRequest?.tab === tab) cancelSitePermissionRequests()
        if (fileSelection?.web === tab.page) cancelFileSelection()
        tab.page?.let { fullscreen.dismiss(it) }
        if (tab === activeTab) {
            incomingGoogleAuthorization?.let(::retireIncomingGoogleAuthorization)
            revealToolbar()
            dismissBrowserModal()
            invalidateSharedPage()
        }
        tab.permissionDenials.clear()
        // A WebView start callback can continue the load (including a redirect) after pause.
        tab.pendingHistoryVisit = tab === activeTab && (canPresentPage() ||
            fromWebView && tab.pendingHistoryVisit)
        tab.pageReady = false
        tab.committedPermissionUrl = null
        tab.loadingFailed = false
        tab.httpDiagnostic = null
        retireFailure(tab)
        if (tab === activeTab) retireFeedback()
        if (tab.pageAddress != url) tab.title = null
        tabPreviews.remove(tab)
        invalidateRetainedPreview(tab)
        tab.pendingRestore = false
        if (explicitNavigation) {
            acceptNavigationAddress(url)
            saveTabs()
        } else updateAddress(tab, url)
        updateTabOverview(tab)
        tab.loadingOperation = ++nextLoadingOperation
        tab.attachmentNavigation = PendingAttachmentNavigation(url, tab.loadingOperation, previous)
        tab.loadingProgress.start()
        if (tab === activeTab) {
            renderLoadingProgress()
            onBackTargetChanged?.invoke()
        }
    }

    private fun renderFullscreenChrome() {
        revealToolbar()
        fullscreenPresentation = Any()
        browserToolbar.visibility = if (fullscreen.isShowing || tabOverview != null || browserSettings != null || downloadsPanel != null)
            View.GONE else View.VISIBLE
        if (fullscreen.isShowing) hideAddressKeyboard()
        invalidateSharedPage()
        renderLoadingProgress()
        if (canPresentPage()) transitionToPage()
        onBackTargetChanged?.invoke()
    }

    private fun renderLoadingProgress() {
        val loadingProgress = activeTab.loadingProgress
        val inApp = standalone?.contains(activeTab.pageAddress) == true && tabs.size == 1 && activeTab.failure == null
        val visible = !fullscreen.isShowing && tabOverview == null && browserSettings == null && downloadsPanel == null
        browserToolbar.visibility = if (visible && !inApp) View.VISIBLE else View.GONE
        bindLoading(loadingProgress.value / 100f, activeTab.loadingOperation, loadingProgress.isLoading, visible && !inApp)
    }

    private fun observeDocumentReadiness(tab: Tab, web: WebView) {
        tab.navigationListener = runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.NAVIGATION_LISTENER)) return
            val listener = object : NavigationListener {
                override fun onNavigationStarted(navigation: Navigation) {
                    // A missed provider entry must not reach document/file
                    // navigation state. A start listener can run before the
                    // override callback, so do not consume the prior gesture.
                    if (incomingGoogleAuthorizationEndpoint(navigation.url) ||
                        refusesLocalCallback(tab, navigation.url)) return
                    if (web === tab.page) {
                        if (tab === activeTab) {
                            noteHistoryRevision(tab, web)
                            onBackTargetChanged?.invoke()
                        }
                        val sameDocument = navigation.isSameDocument
                        if (!sameDocument) retireBrowserAutofill(tab, documentChanged = true)
                        observeOAuthPrivacy(tab, navigation.url)
                        if (BrowserAddress.navigationUri(navigation.url) != null) {
                            if (!sameDocument) tab.cancelOAuthDelivery()
                            tab.oauthLoopback.observeHttps(navigation.url, SystemClock.uptimeMillis())
                        }
                        tab.externalNavigation.start(navigation, navigation.url,
                            !sameDocument && navigation.wasInitiatedByPage(), SystemClock.uptimeMillis())
                        tab.documentReadiness.start(navigation, sameDocument)
                        pendingFilePicker.onNavigationStarted(web, sameDocument)
                        if (sameDocument) fileSelection?.takeIf {
                            it.tab === tab && it.web === web && it.loadingOperation == tab.loadingOperation
                        }?.let { request ->
                            request.historyNavigation = FileSelectionHistoryNavigation(navigation, navigation.url,
                                navigation.url == tab.pageAddress && navigation.url == web.url)
                        }
                        if (!sameDocument && sitePermissionRequest?.tab === tab) cancelSitePermissionRequests()
                        // Invalidate pending confirmations before exiting fullscreen, without consuming the observed GET.
                        tab.downloadGeneration =
                            browserDownloadGenerationAfterNavigationStart(tab.downloadGeneration, sameDocument)
                        fullscreen.navigationStarted(web, sameDocument)
                    }
                }

                override fun onNavigationCompleted(navigation: Navigation) {
                    if (web !== tab.page) return
                    if (refusesLocalCallback(tab, navigation.url)) {
                        if (navigation.didCommit() && web.url == navigation.url)
                            refuseEmbeddedLocalCallback(tab, web, navigation.url)
                        return
                    }
                    if (incomingGoogleAuthorizationEndpoint(navigation.url)) {
                        if (navigation.didCommit() && web.url == navigation.url) refuseEmbeddedGoogleNavigation(tab, web)
                        return
                    }
                    tab.externalNavigation.complete(navigation, navigation.didCommit())
                    val newDocument = navigation.didCommit() && !navigation.isSameDocument
                    val page = if (newDocument && !navigation.didCommitErrorPage()) navigation.page else null
                    if (tab.documentReadiness.complete(navigation, newDocument, page, navigation.url)) {
                        // Only the accepted replacement retires files; stale completions cannot own them.
                        if (newDocument) retireCaptureOutputs(tab)
                        restoreDocumentReadiness(tab, web)
                    }
                    val history = fileSelection?.takeIf { it.tab === tab && it.web === web }
                        ?.historyNavigation?.takeIf { it.navigation === navigation }
                    if (history != null) {
                        if (!navigation.isSameDocument || !navigation.didCommit() ||
                            navigation.didCommitErrorPage() || navigation.url != history.document) {
                            cancelFileSelection()
                        } else {
                            history.committed = true
                            resolveFileSelectionWhenVisible()
                        }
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
        val pendingHistoryVisit = tab.pendingHistoryVisit
        tab.pendingHistoryVisit = false
        tab.pageReady = !tab.loadingFailed && BrowserAddress.httpsOrigin(url) != null
        if (tab.pageReady) {
            retireFailure(tab)
            web.title?.let { updateTabTitle(tab, it) }
        }
        if (tab === activeTab) {
            resolveSitePermissionWhenVisible()
            updateAddressGlyph()
            val finishingInBackground = pendingHistoryVisit && !browserForeground && !panelClosed &&
                !ControlExports.browserBusy
            if (!tab.oauthPrivacy.currentSensitive(url) && tab.pageReady && (canPresentPage() || finishingInBackground))
                localHistory.record(url, tab.title)
            // Seed a preview even if the process exits before the user switches tabs.
            if (tabStore != null && tab.pageReady && canPresentPage() && previewRetentionAllowed) {
                val operation = tab.loadingOperation
                val privacy = previewPrivacyEpoch
                web.postVisualStateCallback(operation, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        if (privacy == previewPrivacyEpoch && tab === activeTab && tab.page === web &&
                            requestId == tab.loadingOperation && tab.pageAddress == url && !panelClosed) {
                            captureActiveTabPreview()
                        }
                    }
                })
            }
            // Animate the settled document, not each redirect or loading-progress update.
            if (canPresentPage() && hasWindowFocus() && !chromeModalShowing &&
                sitePermissionRequest == null && fileSelection == null) transitionToPage()
        }
    }

    private fun reconcileLoadingProgress(tab: Tab, web: WebView) {
        if (tab.loadingProgress.reconcile(web.progress, web.url, tab.pageAddress) && tab === activeTab) renderLoadingProgress()
    }

    private fun feedbackOwner(tab: Tab) = BrowserFeedbackLease(
        tab, tab.page, tab.pageAddress, tab.loadingOperation, browserSettings ?: downloadsPanel, feedbackRevision,
    )

    private fun deliverFeedback(owner: BrowserFeedbackLease, message: String) {
        if (panelClosed || activeTab !in tabs || tabOverview != null ||
            !owner.takeIfCurrent(activeTab, activeTab.page, activeTab.pageAddress, activeTab.loadingOperation,
                browserSettings ?: downloadsPanel, feedbackRevision)) return
        // The Activity validates its current route; its controller queues while paused/unfocused.
        onFeedback?.invoke(message)
    }

    private fun canPresentDownloadFeedback() =
        !panelClosed && activeTab in tabs && canPresentPage() && hasWindowFocus() &&
            !fullscreen.isShowing && !chromeModalShowing && sitePermissionRequest == null && fileSelection == null

    private fun matchesDownloadPickerOwner(owner: BrowserFeedbackLease): Boolean =
        !panelClosed && activeTab in tabs && owner.matchesPickerOwner(activeTab, activeTab.page, activeTab.pageAddress,
            activeTab.loadingOperation, browserSettings ?: downloadsPanel, feedbackRevision)

    private fun admitDownloadFeedback(owner: BrowserFeedbackLease): Boolean = owner.takeForDownload(
        activeTab, activeTab.page, activeTab.pageAddress, activeTab.loadingOperation, browserSettings ?: downloadsPanel,
        canPresent = canPresentDownloadFeedback(),
    )

    private fun drainDownloadPickerFeedback() {
        downloads?.drainPickerFeedback(canPresentDownloadFeedback())
    }

    private fun showFeedback(message: String, tab: Tab = activeTab) =
        deliverFeedback(feedbackOwner(tab), message)

    private fun showSettingsFeedback(screen: BrowserSettings, message: String) {
        if (browserSettings?.screen === screen) showFeedback(message)
    }

    private fun retireFeedback() {
        downloads?.retirePickerFeedback()
        feedbackRevision++
        onFeedbackRetired?.invoke()
    }

    private fun removeFailurePage() {
        val previous = failurePage
        failurePage = null
        presentedFailure = null
        if (previous != null) {
            pageContainer.removeView(previous)
            previous.close()
        }
    }

    private fun retireFailure(tab: Tab, restoreRenderer: Boolean = true) {
        tab.failure = null
        if (tab !== activeTab || failurePage == null) return
        removeFailurePage()
        if (restoreRenderer) tab.page?.takeIf { it.parent == null }?.let(::attachPage)
    }

    private fun ownsFailure(tab: Tab, failure: PageFailure) = !panelClosed && tab === activeTab && tab in tabs &&
        tab.failure === failure && tab.page === failure.web && tab.pageAddress == failure.document &&
        tab.loadingOperation == failure.operation

    private fun renderFailurePage() {
        val tab = activeTab
        val failure = tab.failure ?: return
        revealToolbar()
        if (!ownsFailure(tab, failure) || presentedFailure === failure) return
        removeFailurePage()
        removeStartPage()
        tab.page?.takeIf { it.parent === pageContainer }?.let(pageContainer::removeView)
        fun canRetry() = ownsFailure(tab, failure) && canPresentPage() && hasWindowFocus() &&
            !fullscreen.isShowing && !chromeModalShowing && sitePermissionRequest == null && fileSelection == null
        val retryLabel = if (failure.retryUrl == null) R.string.rc_browser_new_tab else R.string.rc_browser_reload
        val content = ReverbBrowserChromeFailurePage(context, style.reverbTheme, failure.message,
            context.getString(retryLabel), inputAllowed = ::canRetry,
            onRetry = {
                if (canRetry()) {
                    when {
                        failure.web != null && failure.retryUrl != null -> reload()
                        failure.retryUrl != null -> openUrl(failure.retryUrl)
                        else -> {
                            // No recoverable URL (for example a lost blank renderer): return to New Tab.
                            destroyPage(tab)
                            renderStartPage()
                        }
                    }
                }
            })
        failurePage = content
        presentedFailure = failure
        attachFailurePage(content)
    }

    private fun failLoading(tab: Tab, message: String, retryUrl: String? = tab.pageAddress) {
        val web = tab.page
        val document = tab.pageAddress
        val operation = tab.loadingOperation
        tab.externalNavigation.clear()
        tab.retireOAuth()
        tab.page?.let { fullscreen.dismiss(it) }
        if (sitePermissionRequest?.tab === tab) cancelSitePermissionRequests()
        if (fileSelection?.web === tab.page) cancelFileSelection()
        // Permission/upload cancellation can synchronously navigate or replace its renderer.
        if (tab.page !== web || tab.pageAddress != document || tab.loadingOperation != operation) return
        retireBrowserAutofill(tab, documentChanged = true)
        clearDownloadActivation(tab)
        tab.attachmentNavigation = null
        if (tab === activeTab) invalidateSharedPage()
        tab.documentReadiness.clear()
        tab.pageReady = false
        tab.loadingFailed = true
        tab.pendingHistoryVisit = false
        tab.loadingProgress.end()
        tabPreviews.remove(tab)
        invalidateRetainedPreview(tab)
        updateTabOverview(tab)
        if (tab === activeTab) {
            renderLoadingProgress()
            updateAddressGlyph()
        }
        val previous = tab.failure
        if (previous == null || previous.message != message || previous.web !== tab.page ||
            previous.document != tab.pageAddress || previous.operation != tab.loadingOperation || previous.retryUrl != retryUrl) {
            tab.failure = PageFailure(message, tab.page, tab.pageAddress, tab.loadingOperation, retryUrl)
        }
        if (tab === activeTab) {
            retireFeedback()
            renderFailurePage()
        }
    }

    /** Defence in depth when the WebView omitted an override/intercept.
     * A request may already have begun; stop current rendering, discard its
     * transient state and never put that URL in the browser-owned document. */
    private fun refuseEmbeddedGoogleNavigation(tab: Tab, view: WebView) {
        refuseEmbeddedAuthorizationNavigation(tab, view, R.string.browser_google_auth_expired)
    }

    private fun refusesLocalCallback(tab: Tab, address: String): Boolean =
        nonReceiverLocalOAuthCallback(address) ||
            tab.oauthLoopback.refusesWrongLoopbackResponse(address, SystemClock.uptimeMillis())

    private fun refuseEmbeddedLocalCallback(tab: Tab, view: WebView, url: String) {
        if (view !== tab.page) return
        val reason = tab.oauthLoopback.refusalReason(url, SystemClock.uptimeMillis())
        retireUnadmittedLocalCallback(tab, url)
        refuseEmbeddedAuthorizationNavigation(tab, view, reason.messageRes())
    }

    private fun retireUnadmittedLocalCallback(tab: Tab, url: String) {
        observeOAuthPrivacy(tab, url)
        tab.retireOAuth()
        tab.externalNavigation.clear()
        clearDownloadActivation(tab)
    }

    private fun refuseEmbeddedAuthorizationNavigation(tab: Tab, view: WebView, message: Int) {
        if (view !== tab.page) return
        val document = tab.pageAddress
        val operation = tab.loadingOperation
        tab.oauthPrivacy.markHistorySensitive()
        tab.savedAddress = null
        tab.previewId = null
        if (tab === activeTab) incomingGoogleAuthorization?.let(::retireIncomingGoogleAuthorization)
        view.stopLoading()
        if (view === tab.page && tab.pageAddress == document && tab.loadingOperation == operation)
            failLoading(tab, context.getString(message),
                retryUrl = tab.oauthPrivacy.stableAddress(document))
    }

    /** A browser entry (including a pasted, normalized callback) is not a
     * receiver authorization. Retire the submitted draft instead of replaying
     * it through the omnibox or ordinary WebView navigation. */
    private fun refuseLocalCallbackNavigation(input: String?, clearDraft: Boolean = false): Boolean {
        val tab = activeTab
        val raw = input?.trim()
        val receiptBound = raw != null && (isRetainedOAuthResponse(raw) ||
            (raw.startsWith("localhost", ignoreCase = true) || raw.startsWith("127.") || raw.startsWith('[')) &&
                isRetainedOAuthResponse("https://$raw"))
        if (!incomingLocalOAuthCallbackInput(input) && !receiptBound) return false
        if (receiptBound) tab.oauthPrivacy.markHistorySensitive()
        if (clearDraft) {
            dismissSuggestions()
            tab.savedAddress = null
            tab.restoredDraft = false
            bindAddress(tab.oauthPrivacy.stableAddress(tab.pageAddress).orEmpty())
            if (address.hasFocus()) requestFocus()
            hideAddressKeyboard()
        }
        if (canPresentPage()) showFeedback(context.getString(R.string.browser_oauth_navigation_not_redirect), tab)
        return true
    }

    private fun updateAddress(tab: Tab, url: String) {
        if (incomingGoogleAuthorizationEndpoint(url) || BrowserAddress.navigationUri(url) == null ||
            tab.oauthLoopback.refusesRendererResponse(url, SystemClock.uptimeMillis())) return
        if (tab.pageAddress != url) {
            retireFailure(tab)
            tab.httpDiagnostic = null
            if (tab === activeTab) retireFeedback()
            val originChanged = tab.origin != BrowserAddress.httpsOrigin(url)
            if (originChanged) tab.page?.let { fullscreen.dismiss(it) }
            tabPreviews.remove(tab)
            invalidateRetainedPreview(tab)
            tab.pageAddress = url
            if (originChanged) tab.title = null
            saveTabs()
            updateTabOverview(tab)
        }
        if (tab === activeTab) {
            syncCommittedAddress()
            if (standalone != null) renderLoadingProgress()
            updateAddressGlyph()
        }
    }

    private fun updateTabTitle(tab: Tab, title: String) {
        val updated = title.browserTitle()
        if (tab.title != updated) {
            tab.title = updated
            saveTabs()
            updateTabOverview(tab)
        }
    }

    private fun bindAddress(url: String) = showBoundAddress(activeTab.addressBinding.bind(url))

    private fun syncCommittedAddress() {
        val url = activeTab.pageAddress ?: return
        val text = activeTab.addressBinding.bindFromPage(url, address.text, address.hasFocus(), activeTab.restoredDraft) ?: return
        showBoundAddress(text)
    }

    private fun setBoundAddressText(text: String) {
        addressTextBindingDepth++
        try { address.setText(text) }
        finally { addressTextBindingDepth-- }
    }

    private fun showBoundAddress(text: String) {
        if (!TextUtils.equals(address.text, text)) setBoundAddressText(text)
        updateAddressDirection()
        alignCommittedAddress()
    }

    private fun updateAddressDirection() {
        bindAddressDirection(activeTab.addressBinding.isDraft(address.text, activeTab.restoredDraft))
    }

    private fun alignCommittedAddress() {
        if (!activeTab.restoredDraft) alignAddressOrigin(activeTab.pageAddress)
    }

    private fun canOfferExternalLink(tab: Tab, view: WebView) =
        tab === activeTab && view === tab.page && canPresentPage() && !fullscreen.isShowing &&
            sitePermissionRequest == null && fileSelection == null && cdpInvalidation == null && !tab.loadingFailed

    private fun canContinuePausedIncomingOAuth(tab: Tab, view: WebView, verifiedIncoming: Boolean): Boolean =
        browserPausedIncomingOAuthAllowed(
            browserForeground = browserForeground,
            verifiedIncoming = verifiedIncoming,
            retainedOwner = !panelClosed && tab === activeTab && view === tab.page,
            // Activity visibility itself is intentionally not a requirement.
            // The actual renderer must still be attached to the active page host.
            attachedPage = isAttachedToWindow && view.isAttachedToWindow &&
                view.parent === pageContainer && pageContainer.visibility == View.VISIBLE &&
                view.visibility == View.VISIBLE,
            unobstructedPage = tabOverview == null && browserSettings == null && downloadsPanel == null &&
                !ControlExports.browserBusy && !fullscreen.isShowing && !chromeModalShowing &&
                sitePermissionRequest == null && fileSelection == null && cdpInvalidation == null &&
                !tab.loadingFailed && tab.failure == null,
        )

    private fun externalPromptSource(tab: Tab, view: WebView): String? = runCatching {
        val current = view.copyBackForwardList().currentItem?.url
        // A new window has no committed document until its first navigation succeeds.
        if (current == null || current == "about:blank") tab.popupOpenerOrigin else current
    }.getOrNull()

    private fun offerExternalLink(tab: Tab, view: WebView, source: String, link: BrowserExternalLink) {
        if (BrowserAddress.httpsOrigin(source) == null) return
        yieldIncomingGoogleReviewToPageAction(tab)
        val ticket = tab.externalNavigation.stagePrompt(source, link, SystemClock.uptimeMillis())
        post { resolveExternalLink(tab, view, ticket) }
        // The timer retains only the small exact ticket and releases its URL on expiry.
        postDelayed({ ticket.retire() }, ticket.remaining(SystemClock.uptimeMillis()))
    }

    private fun resolveExternalLink(tab: Tab, view: WebView,
        expected: BrowserExternalNavigation.Prompt? = null) {
        fun currentSource() = externalPromptSource(tab, view)
        val navigation = tab.externalNavigation
        val ticket = navigation.nextPrompt(expected, ::currentSource, canOfferExternalLink(tab, view),
            hasWindowFocus(), !chromeModalShowing, SystemClock.uptimeMillis()) ?: return
        fun current() = navigation.ownsPrompt(ticket, ::currentSource, canOfferExternalLink(tab, view),
            SystemClock.uptimeMillis())
        val origin = BrowserAddress.httpsOrigin(ticket.source) ?: run { navigation.discardPrompt(ticket); return }
        val link = ticket.contents() ?: return
        val title = context.getString(R.string.browser_external_link_title)
        val model = BrowserMenuModel(ReverbBrowserChromeMenuKind.EXTERNAL_LINK, title).apply {
            heading = title
            detail = origin
        }
        fun confirmed(): BrowserExternalLink? = navigation.confirmPrompt(ticket, ::currentSource,
            canOfferExternalLink(tab, view), hasWindowFocus(), SystemClock.uptimeMillis())
        link.target?.let { target ->
            model.row(context.getString(R.string.browser_external_link_open_app, target.label)) {
                // Shared popup delivers only after input retirement and anchor focus return.
                val accepted = confirmed()
                if (accepted?.target != null) {
                    navigation.clear()
                    val launched = openExternalLink(context, accepted.target)
                    if (launched != BrowserExternalLaunch.OPENED) {
                        showFeedback(context.getString(if (launched == BrowserExternalLaunch.NO_APP)
                            R.string.browser_external_link_no_app else R.string.browser_external_link_permission), tab)
                        accepted.fallback?.let {
                            if (canOfferExternalLink(tab, view) && currentSource() == ticket.source && !chromeModalShowing)
                                offerExternalLink(tab, view, ticket.source, BrowserExternalLink(null, it))
                        }
                    }
                }
            }
        }
        link.fallback?.let { fallback ->
            model.row(context.getString(R.string.browser_external_link_open_site, BrowserAddress.httpsOrigin(fallback))) {
                val accepted = confirmed()
                accepted?.fallback?.let { address -> navigation.clear(); openUrl(address) }
            }
        }
        model.row(context.getString(android.R.string.cancel)) { navigation.discardPrompt(ticket) }
        revealToolbar()
        showPanel(menu, model, ::current, onRetired = { navigation.discardPrompt(ticket) })
    }

    private fun offerOAuthReturn(tab: Tab, view: WebView, ticket: BrowserOAuthLoopback.Ticket) {
        yieldIncomingGoogleReviewToPageAction(tab)
        post { resolveOAuthReturn(tab, view, ticket) }
        // Only the ticket (not the tab) is captured; expiry also releases its query.
        postDelayed({ ticket.retire() }, ticket.remaining(SystemClock.uptimeMillis()))
    }

    private fun resolveOAuthReturn(tab: Tab, view: WebView, expected: BrowserOAuthLoopback.Ticket? = null) {
        fun providerOrigin() = BrowserAddress.httpsOrigin(view.url.orEmpty())?.takeIf {
            it == BrowserAddress.httpsOrigin(tab.pageAddress.orEmpty())
        }
        val ticket = tab.oauthLoopback.nextPrompt(expected, ::providerOrigin, canOfferExternalLink(tab, view),
            hasWindowFocus(), !chromeModalShowing, SystemClock.uptimeMillis()) ?: return
        fun current() = tab.oauthLoopback.owns(ticket, SystemClock.uptimeMillis()) &&
            canOfferExternalLink(tab, view) && providerOrigin() == ticket.provider
        val title = context.getString(R.string.browser_oauth_return_title)
        val model = BrowserMenuModel(ReverbBrowserChromeMenuKind.EXTERNAL_LINK, title).apply {
            heading = title
            detail = ticket.provider + "\n" + ticket.authority
        }
        model.row(context.getString(R.string.browser_oauth_return_action)) {
            if (current() && hasWindowFocus()) {
                val callback = tab.oauthLoopback.confirm(ticket, SystemClock.uptimeMillis())
                if (callback != null) {
                    dispatchOAuthReturn(tab, view, callback)
                }
            }
        }
        model.row(context.getString(android.R.string.cancel)) { tab.oauthLoopback.discard(ticket) }
        showPanel(menu, model, ::current, onRetired = { tab.oauthLoopback.discard(ticket) })
    }

    /** Already admitted original incoming OAuth redirect; native HTTP is
     * required because the renderer intentionally rejects all cleartext.
     * No external activity, cookie, renderer history or second prompt. */
    private fun dispatchOAuthReturn(tab: Tab, view: WebView, callback: BrowserOAuthCallback) {
        val operation = tab.loadingOperation
        tab.cancelOAuthDelivery()
        val submission = BrowserOAuthLoopbackWorker.submit(callback) { owner, result ->
            post {
                if (tab.oauthDelivery === owner) {
                    tab.oauthDelivery = null
                    if (tab === activeTab && tab.page === view && tab.loadingOperation == operation &&
                        canPresentPage()) result.feedback(context)?.let { showFeedback(it, tab) }
                }
            }
        }
        tab.oauthDelivery = (submission as? OAuthSubmission.Started)?.owner
        when (submission) {
            is OAuthSubmission.Started -> Unit
            OAuthSubmission.Busy -> showFeedback(context.getString(R.string.browser_oauth_worker_busy), tab)
            OAuthSubmission.WorkerUnavailable -> showFeedback(context.getString(R.string.browser_oauth_worker_unavailable), tab)
        }
    }

    private inner class BrowserClient(private val tab: Tab) : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val address = request.url.toString()
            val tap = if (view === tab.page && request.isForMainFrame)
                tab.popupTap.also { tab.popupTap = null } else null
            if (refusesLocalCallback(tab, address)) {
                if (view === tab.page && request.isForMainFrame) {
                    val reason = tab.oauthLoopback.refusalReason(address, SystemClock.uptimeMillis())
                    retireUnadmittedLocalCallback(tab, address)
                    if (canOfferExternalLink(tab, view))
                        showFeedback(context.getString(reason.messageRes()), tab)
                }
                return true
            }
            val unsupported = BrowserAddress.navigationUri(address) == null
            val google = BrowserIncomingLink.googlePageEntry(address, view === tab.page,
                request.isForMainFrame, request.method)
            // Refuse stale/non-main/POST exact authorization before generic
            // renderer/ad handling, which must never retain that raw target.
            if (google == BrowserIncomingLink.GooglePageEntry.REFUSE) return true
            if (view !== tab.page) return unsupported
            val now = SystemClock.uptimeMillis()
            fun directSource() = view.url?.takeIf {
                request.hasGesture() && !request.isRedirect && request.method == "GET" &&
                    canActOnDocument(tab, view, it) && hasWindowFocus()
            }
            if (google == BrowserIncomingLink.GooglePageEntry.REVIEW) {
                // The prior admitted current-page user action may request
                // the existing explicit external-browser review only.
                // Never preempt an already owned callback or other modal.
                if (canOfferExternalLink(tab, view) && hasWindowFocus() &&
                    !chromeModalShowing && !hasCurrentPageAuthorizationPrompt(tab, view)) {
                    val document = tab.externalNavigation.intercept(address, directSource(), request.isRedirect, now)
                    fun currentSource() = runCatching { view.copyBackForwardList().currentItem?.url }.getOrNull()
                    reviewBrowserGoogleNavigation(address, address, owner = {
                        document != null && BrowserAddress.httpsOrigin(document) != null &&
                            currentSource() == document && canOfferExternalLink(tab, view)
                    })
                } else if (canOfferExternalLink(tab, view))
                    showFeedback(context.getString(R.string.browser_google_auth_expired), tab)
                return true
            }
            if (!unsupported && blockAd(view, request, pageInitiated = true)) {
                if (request.isForMainFrame) {
                    tab.externalNavigation.clear()
                    clearDownloadActivation(tab)
                }
                return true
            }
            if (!request.isForMainFrame) return unsupported
            val source = directSource()
            val popupSource = tap?.take(tab.popupOpenerOrigin, request.method, request.isRedirect, now)
                ?.takeIf { canOfferExternalLink(tab, view) && hasWindowFocus() && pageActionChromeAvailable() }
            val linkSource = source ?: popupSource
            // Keep ordinary web navigation available when no user gesture owns this link.
            val store = if (request.method == "GET" && (linkSource != null || request.isRedirect))
                playStoreTarget(address) else null
            if (store != null && canOfferExternalLink(tab, view) && pageActionChromeAvailable()) {
                val document = tab.externalNavigation.intercept(address, linkSource, request.isRedirect, now)
                if (document != null) {
                    tab.oauthLoopback.clear()
                    yieldIncomingGoogleReviewToPageAction(tab)
                    val pending = tab.attachmentNavigation?.takeIf { it.previousDocument?.url == document }
                    if (pending != null) settleAttachmentNavigation(tab, view, pending.redirectedUrl ?: pending.url)
                    offerExternalLink(tab, view, document, BrowserExternalLink(store, address))
                    return true
                }
            }
            if (unsupported) {
                val incomingProvider = tab.oauthLoopback.incomingSource(tab.pageAddress, view.url, now)
                val provider = incomingProvider ?: BrowserAddress.httpsOrigin(view.url.orEmpty())?.takeIf {
                    it == BrowserAddress.httpsOrigin(tab.pageAddress.orEmpty())
                }
                // A temporary Activity cover may pause the active renderer while
                // an already-authorized app sign-in is receiving its redirect.
                // Only that original verified incoming receipt may continue on
                // the still-attached active page; manual prompts remain foreground.
                // The same one-shot validator retains all route/state/provider/GET checks.
                val foregroundAdmission = canOfferExternalLink(tab, view) &&
                    (incomingProvider != null || pageActionChromeAvailable())
                val pausedIncomingAdmission = !foregroundAdmission && incomingProvider != null &&
                    canContinuePausedIncomingOAuth(tab, view, verifiedIncoming = true)
                val admission = if (foregroundAdmission || pausedIncomingAdmission)
                    tab.oauthLoopback.intercept(address, provider, request.isRedirect, request.isForMainFrame,
                        request.method, now, incomingSourceVerified = incomingProvider != null)
                    else if (tab.oauthLoopback.isCallbackCandidate(address, request.isRedirect, now))
                        OAuthAdmission.Rejected(OAuthAdmissionFailure.CHROME_UNAVAILABLE)
                    else OAuthAdmission.NotCallback
                if (admission is OAuthAdmission.Admitted) {
                    val ticket = admission.ticket
                    yieldIncomingGoogleReviewToPageAction(tab)
                    observeOAuthPrivacy(tab, address)
                    tab.externalNavigation.clear()
                    val pending = tab.attachmentNavigation
                    if (pending != null && pending.previousDocument?.url?.let(BrowserAddress::httpsOrigin) == ticket.provider)
                        settleAttachmentNavigation(tab, view, pending.redirectedUrl ?: pending.url)
                    if (ticket.incoming) {
                        // The originally opened app authorization has already opted into
                        // this response route. The exact one-shot callback is enough.
                        tab.oauthLoopback.takeIncoming(ticket, now)?.let { dispatchOAuthReturn(tab, view, it) }
                    } else offerOAuthReturn(tab, view, ticket)
                    return true
                }
                tab.oauthLoopback.clear()
                val document = tab.externalNavigation.intercept(address, linkSource, request.isRedirect, now)
                // A previously admitted user redirect may reach this callback
                // during a transient native focus gap. Only the already
                // authorized document can retain a ticket; never auto-launch.
                val link = document?.takeIf { canOfferExternalLink(tab, view) && pageActionChromeAvailable() }
                    ?.let { browserExternalLink(address) }
                if (link == null || document == null) {
                    val message = when {
                        admission is OAuthAdmission.Rejected -> admission.reason.messageRes()
                        document == null -> R.string.browser_external_link_no_gesture
                        !canOfferExternalLink(tab, view) || !pageActionChromeAvailable() -> R.string.browser_external_link_unavailable
                        else -> R.string.browser_external_link_unsupported
                    }
                    if (canPresentPage()) showFeedback(context.getString(message), tab)
                } else {
                    // The exact gesture/redirect and target are admitted;
                    // retire the unstarted incoming review before staging.
                    yieldIncomingGoogleReviewToPageAction(tab)
                    val pending = tab.attachmentNavigation?.takeIf {
                        it.previousDocument?.url == document
                    }
                    if (pending != null) settleAttachmentNavigation(tab, view, pending.redirectedUrl ?: pending.url)
                    offerExternalLink(tab, view, document, link)
                }
                return true
            }
            observeOAuthPrivacy(tab, address)
            if (source == null || !tab.oauthLoopback.arm(address, now))
                tab.oauthLoopback.observeHttps(address, now)
            if (!request.isRedirect) {
                if (linkSource == null) tab.externalNavigation.clear()
                else tab.externalNavigation.userLink(linkSource, address, now)
            }
            if (sitePermissionRequest?.tab === tab) cancelSitePermissionRequests()
            if (fileSelection?.web === view) cancelFileSelection()
            if (request.isRedirect) {
                tab.downloadGeneration++
                tab.downloadProvenance.redirect(view, address, request.method)
                val pending = tab.attachmentNavigation?.takeIf {
                    it.operation == tab.loadingOperation && sameBrowserDownloadUrl(it.url, tab.pageAddress)
                }
                if (pending != null) tab.attachmentNavigation = pending.copy(redirectedUrl = address)
            } else clearDownloadActivation(tab)
            if (tab === activeTab && (request.hasGesture() || popupSource != null)) {
                if (!request.isRedirect && request.method == "GET") {
                    val initiator = view.url?.takeIf { canActOnDocument(tab, view, it) }?.let(BrowserAddress::httpsOrigin)
                    tab.downloadProvenance.authorize(view, address, initiator ?: popupSource)
                }
                tab.pageAddress?.let(::acceptNavigationAddress)
            }
            return false
        }

        private fun blockAd(view: WebView, request: WebResourceRequest, pageInitiated: Boolean): Boolean {
            val opener = tab.popupOpenerOrigin
            if (!blocksAds(opener ?: tab.origin)) return false
            val main = request.isForMainFrame
            if (main && !pageInitiated && opener == null) return false
            val source = opener ?: tab.pageAddress ?: tab.origin ?: return false
            val type = when {
                main && opener != null -> "popup"
                main -> "document"
                else -> rules.resourceType(request.url.path, request.requestHeaders)
            }
            if (rules.matchingDomain(request.url.host, main, pageInitiated = true) == null &&
                !BrowserFilterEngine.matches(request.url.toString(), source, type, request.method)) return false
            if (opener != null && request.isForMainFrame) {
                val target = request.url.toString()
                // Never destroy a WebView inside its navigation callback or close
                // a tab which has since navigated elsewhere.
                view.post {
                    if (tab.page === view && tab.popupOpenerOrigin == opener &&
                        (tab.pageAddress == null || tab.pageAddress == target || tab.pageAddress == "about:blank")) {
                        closeTab(tab, offerUndo = false)
                    }
                }
            }
            return true
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            // Android may omit shouldOverrideUrlLoading for POST or certain
            // subframe navigations. Refuse the exact provider endpoint, never
            // recreate a request or launch a browser from this worker callback.
            val address = request.url.toString()
            if (incomingGoogleAuthorizationEndpoint(address) || incomingLocalOAuthCallback(address) ||
                tab.oauthLoopback.refusesRendererResponse(address, SystemClock.uptimeMillis())) return emptyResponse()
            when (request.url.scheme) {
                "http", "file", "content" -> return emptyResponse()
            }
            // WebView skips shouldOverrideUrlLoading for form POSTs.
            if (blockAd(view, request, request.method != "GET" || request.isRedirect)) return emptyResponse()
            if (request.isForMainFrame) {
                tab.downloadProvenance.observe(view, address, request.method, request.hasGesture())
            }
            return null
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            if (view === tab.page && error.url == tab.pageAddress) {
                failLoading(tab, context.getString(R.string.rc_browser_secure_connection_failed))
            }
        }

        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
            if (view !== tab.page) return
            if (refusesLocalCallback(tab, url)) {
                refuseEmbeddedLocalCallback(tab, view, url)
                return
            }
            // No callback or missed Google entry enters address/history.
            if (incomingGoogleAuthorizationEndpoint(url)) {
                refuseEmbeddedGoogleNavigation(tab, view)
                return
            }
            if (localOAuthCallbackAddress(url)) return
            if (BrowserAddress.navigationUri(url) != null) {
                if (tab.navigationListener == null) tab.cancelOAuthDelivery()
                tab.oauthLoopback.observeHttps(url, SystemClock.uptimeMillis())
            }
            userscripts.navigationStarted(view)
            if (tab.navigationListener == null) {
                // On older providers this can bind an already observed user link, but cannot create one.
                tab.externalNavigation.start(Any(), url, pageInitiated = true, SystemClock.uptimeMillis())
            }
            startLoading(tab, url, fromWebView = true)
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            if (view === tab.page && refusesLocalCallback(tab, url)) {
                if (view.url == url) refuseEmbeddedLocalCallback(tab, view, url)
                return
            }
            if (view === tab.page && incomingGoogleAuthorizationEndpoint(url)) {
                if (view.url == url) refuseEmbeddedGoogleNavigation(tab, view)
                return
            }
            if (view === tab.page && view.url == url && tab.pageAddress == url && !tab.loadingFailed) {
                if (tab.navigationListener == null) retireCaptureOutputs(tab)
                tab.externalNavigation.clear()
                if (tab.origin != null) tab.popupOpenerOrigin = null
                tab.committedPermissionUrl = url
                tab.autofillCommitted = BrowserAddress.httpsOrigin(url) != null && view.certificate != null
                tab.attachmentNavigation = null
                clearDownloadActivation(tab)
                if (tab === activeTab) resolveSitePermissionWhenVisible()
            }
        }

        private fun hideAds(view: WebView, url: String) {
            if (!BrowserFilterEngine.ready || !contentSettings.javaScript || !blocksAds(tab.origin) || tab.origin == null) return
            val operation = tab.loadingOperation
            view.evaluateJavascript("""
                (() => {
                  const classes = new Set(), ids = new Set();
                  const nodes = document.getElementsByTagName('*');
                  for (let i = 0; i < Math.min(nodes.length, 2000); i++) {
                    const el = nodes[i];
                    if (el.id && el.id.length <= 96 && ids.size < 512) ids.add(el.id);
                    if (classes.size < 512) for (const name of el.classList) {
                      if (name.length <= 96) classes.add(name);
                      if (classes.size >= 512) break;
                    }
                  }
                  return {classes:[...classes],ids:[...ids]};
                })()
            """.trimIndent()) { value ->
                if (view !== tab.page || tab.loadingOperation != operation || view.url != url ||
                    !blocksAds(tab.origin)) return@evaluateJavascript
                val keys = runCatching { JSONObject(value) }.getOrNull()
                fun names(key: String): List<String> {
                    val list = keys?.optJSONArray(key) ?: return emptyList()
                    return List(minOf(list.length(), 512)) { list.optString(it).take(96) }
                }
                val selectors = BrowserFilterEngine.selectors(url, names("classes"), names("ids"))
                    .asSequence().filter { it.length in 1..1024 && it.none { c -> c in "{}" } }
                    .take(2048).toList()
                if (selectors.isEmpty()) return@evaluateJavascript
                // Only install selectors as inert CSS. Filter list contents are never executable script.
                view.evaluateJavascript("""
                    (() => {
                      if (location.href !== ${JSONObject.quote(url)}) return;
                      const style = document.createElement('style');
                      document.documentElement.appendChild(style);
                      const sheet = style.sheet;
                      if (!sheet) return;
                      for (const selector of ${org.json.JSONArray(selectors)}) {
                        try { sheet.insertRule(selector + '{display:none!important}'); } catch {}
                      }
                    })()
                """.trimIndent(), null)
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (view !== tab.page || incomingGoogleAuthorizationEndpoint(url) || incomingLocalOAuthCallback(url) ||
                tab.oauthLoopback.refusesRendererResponse(url, SystemClock.uptimeMillis())) return
            if (view.url != url || tab.pageAddress != url) {
                restoreDocumentReadiness(tab, view)
                reconcileLoadingProgress(tab, view)
                return
            }
            finishDocument(tab, view, url)
            hideAds(view, url)
            if (tab.loadingProgress.finish(url, view.url, tab.pageAddress)) {
                if (tab === activeTab) renderLoadingProgress()
            } else {
                reconcileLoadingProgress(tab, view)
            }
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            if (view !== tab.page || localOAuthCallbackAddress(url)) return
            if (refusesLocalCallback(tab, url)) {
                if (view.url == url) refuseEmbeddedLocalCallback(tab, view, url)
                return
            }
            if (incomingGoogleAuthorizationEndpoint(url)) {
                if (view.url == url) refuseEmbeddedGoogleNavigation(tab, view)
                return
            }
            observeOAuthPrivacy(tab, url)
            noteHistoryRevision(tab, view)
            val history = fileSelection?.takeIf {
                it.tab === tab && it.web === view && it.loadingOperation == tab.loadingOperation
            }?.historyNavigation?.takeIf { !isReload && it.document == url }
            history?.historyObserved = true
            if (tab === activeTab && url != tab.pageAddress) {
                tab.cancelOAuthDelivery()
                tab.oauthLoopback.observeHttps(url, SystemClock.uptimeMillis())
                tab.externalNavigation.clear()
                cancelSitePermissionRequests()
                // Without an explicit same-document navigation, retain conservative cancellation.
                if (history == null) cancelFileSelection()
                invalidateSharedPage()
            }
            updateAddress(tab, url)
            if (tab === activeTab) onBackTargetChanged?.invoke()
            restoreDocumentReadiness(tab, view)
            reconcileLoadingProgress(tab, view)
            resolveFileSelectionWhenVisible()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (view === tab.page && request.isForMainFrame && request.url.toString() == tab.pageAddress) {
                failLoading(tab, context.getString(R.string.rc_browser_page_load_failed))
            }
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
            if (view === tab.page && request.isForMainFrame && request.url.toString() == tab.pageAddress) {
                // Keep the server's useful error document. Diagnostics belong to Site Details.
                tab.httpDiagnostic = context.getString(R.string.rc_browser_http_error, errorResponse.statusCode)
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

/** Map existing browser content to canonical shared glyphs; retain resources only for missing glyphs. */
private fun BrowserSymbol.chromeIcon(): ReverbBrowserChromeIcon = when (this) {
    BrowserSymbol.BACK -> ReverbBrowserChromeIcon.Shared(ReverbIcon.Back)
    BrowserSymbol.REFRESH -> ReverbBrowserChromeIcon.Shared(ReverbIcon.Reset)
    BrowserSymbol.UNDO -> ReverbBrowserChromeIcon.Shared(ReverbIcon.Undo)
    BrowserSymbol.CLOSE -> ReverbBrowserChromeIcon.Shared(ReverbIcon.Close)
    BrowserSymbol.ADD -> ReverbBrowserChromeIcon.Shared(ReverbIcon.Add)
    BrowserSymbol.WEB -> ReverbBrowserChromeIcon.Shared(ReverbIcon.Browser)
    BrowserSymbol.SETTINGS -> ReverbBrowserChromeIcon.Shared(ReverbIcon.Settings)
    else -> ReverbBrowserChromeIcon.Resource(drawable)
}
