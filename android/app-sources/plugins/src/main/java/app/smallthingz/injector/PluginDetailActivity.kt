package app.smallthingz.injector

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.viewModels
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import smallthingz.ui.inject.InjectPluginDetailRow
import smallthingz.ui.inject.appendPluginCatalogPreview
import smallthingz.ui.inject.appendPluginInfo
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.components.NativePageTransition
import smallthingz.ui.components.NativeFeedbackTone
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt

/** Retained controls in a navigation destination. Only destructive actions require confirmation. */
class PluginDetailActivity : InjectorActivity() {
    private var contentCreated = false
    private val modelOwner = viewModels<PluginDetailModel>()
    private val model by modelOwner
    private val ui by lazy { InjectorAppearance(this) }
    private lateinit var panels: InjectorPanels
    private lateinit var toolbar: PluginDetailToolbar
    private lateinit var status: ParagraphView
    private lateinit var statusSurface: NativeGroupLayout
    private lateinit var detail: LinearLayout
    private lateinit var secondary: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var detailViewport: ScrollView
    private lateinit var pageHost: FrameLayout
    private lateinit var pageMotion: NativePageTransition.Panels
    private lateinit var pageBackPreview: PageBackPreview
    private var committingPagePreview = false
    private val secondaryRoutes = mutableMapOf<View, Pair<String, String?>>()
    private lateinit var applicationsHost: FrameLayout
    private var applicationPage: PluginApplicationPage? = null
    private var applicationUiState: Bundle? = null
    private val owned = mutableListOf<AutoCloseable>()
    private var installButton: ActionButton? = null
    private var replaceButton: ActionButton? = null
    private var refreshApplicationsButton: ActionButton? = null
    private val deferredReplaceReview = PluginReplaceConfirmation<PluginManifest>()
    private val refreshRequest = PluginRefreshRequest()
    private val secondaryScroll = PluginDetailScroll()
    private var editor: InlinePluginEditor? = null
    private var finalBackEdits: MutableMap<String, Any>? = null
    private var pendingInputBack = false
    private var monitorStarted = false
    private var editorResumed = false
    private var editorHost: LinearLayout? = null
    private var settingsRecovery: PluginSettingsRecovery? = null
    private var screenKey: String? = null
    private var restoredCompletedUpdate = false
    private val homeAction by lazy { PluginActionPage.fromWireName(intent.getStringExtra(HOME_ACTION_PAGE)) }
    private var page = "detail"
    private var returnPage = "detail"
    private var fileItems: List<Pair<String, String>>? = null
    private var filePath: String? = null
    private var fileAttempted = false
    private var filesRetryButton: ActionButton? = null
    private var detailScroll = 0
    private var fileListScroll = 0
    private var restoredScroll = 0
    private var secondaryKey: String? = null
    private var linkError: String? = null
    private var pendingAction: String? = null
    private val addTileAction = TileAddMenuAction()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!entryAdmitted) return
        if (isHostedCatalogRequest(savedInstanceState)) {
            finish()
            return
        }
        contentCreated = true
        applicationUiState = savedInstanceState?.getBundle("applicationPage")
        pendingAction = if (savedInstanceState != null) savedInstanceState.getString("pendingAction") else intent.getStringExtra("plugin_action")
        restoredScroll = savedInstanceState?.getInt("scroll") ?: 0
        detailScroll = savedInstanceState?.getInt("detailScroll") ?: 0
        fileListScroll = savedInstanceState?.getInt("fileListScroll") ?: 0
        page = savedInstanceState?.getString("page")?.takeIf { it in setOf("detail", "files", "logs") }
            ?: homeAction?.wireName ?: "detail"
        returnPage = savedInstanceState?.getString("returnPage")?.takeIf { it in setOf("detail", "files", "logs") } ?: "detail"
        filePath = savedInstanceState?.getString("filePath")
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val root = FrameLayout(this).apply {
            background = ui.defaults.backdrops.pageBackground(ui.scheme)
            if (Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
        }
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        panels = InjectorPanels(root, ui)
        val layout = column()
        root.addView(layout, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        toolbar = PluginDetailToolbar(this, ui, root, ::navigateBack, ::showPluginMenu, ::setPluginEnabled)
        layout.addView(toolbar.view, item())
        val body = column().apply { setPadding(dp(ui.spacing.HORIZONTAL_DP), dp(ui.spacing.SECTION_VERTICAL_DP), dp(ui.spacing.HORIZONTAL_DP), dp(ui.spacing.BOTTOM_DP)) }
        status = ui.paragraph("", NativeTypographyRole.BODY_MEDIUM).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        statusSurface = feedbackSurface(status).apply { visibility = View.GONE }
        detail = column()
        body.addView(statusSurface, item(ui.spacing.SECTION_VERTICAL_DP)); body.addView(detail, item())
        pageHost = FrameLayout(this)
        layout.addView(pageHost, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        pageMotion = pageHost.screenPanels()
        pageBackPreview = PageBackPreview(pageHost, pageMotion, root)
        detailViewport = viewport(body)
        scroll = detailViewport
        pageHost.addView(detailViewport, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        secondary = column()
        applicationsHost = FrameLayout(this).apply {
            visibility = View.GONE
            background = ui.defaults.backdrops.pageBackground(ui.scheme)
        }
        pageHost.addView(applicationsHost, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (page != "detail") createSecondaryViewport()
        onBackPressedDispatcher.addCallback(this, screenBackCallback(
            onBack = { if (!pageBackPreview.commit()) navigateBack() },
            beginInternal = ::beginPageBackPreview,
            progressInternal = pageBackPreview::progress,
            cancelInternal = pageBackPreview::cancel,
            pagePreview = pageBackPreview,
            exitsScreen = ::exitsScreenOnBack))
        restoredCompletedUpdate = savedInstanceState?.getBoolean("completedCatalogUpdate") == true
        val entry = runCatching { if (restoredCompletedUpdate) null else catalogEntry(intent) }.getOrElse {
            bindStatus(it.message?.lineSequence()?.firstOrNull().orEmpty(), error = true)
            return
        }
        val offer = if (restoredCompletedUpdate) null else intent.getStringExtra(UPDATE_GENERATION)?.let { generation ->
            CatalogUpdateOffer(intent.getStringExtra(UPDATE_PLUGIN_ID).orEmpty(), generation)
        }
        model.open(savedInstanceState?.getString("installedId") ?: intent.getStringExtra("pluginId"), entry, intent.data, offer)
    }

    private fun isHostedCatalogRequest(savedInstanceState: Bundle?): Boolean {
        if (!PluginHost.isHosted(this)) return false
        if (savedInstanceState?.getBoolean("completedCatalogUpdate") == true) return true
        if (listOf("repository", "commit", "tag", "asset", "sha256", "manifestPath",
                UPDATE_PLUGIN_ID, UPDATE_GENERATION).any { intent.hasExtra(it) }) return true
        return savedInstanceState?.getString("installedId") == null &&
            intent.getStringExtra("pluginId") == null && intent.data == null
    }

    override fun onStart() {
        super.onStart()
        if (!contentCreated || !entryAdmitted) return
        monitorStarted = true
        applicationPage?.onStart()
        model.onChanged = ::render
        render()
    }

    override fun onResume() {
        super.onResume()
        if (!contentCreated || !entryAdmitted) return
        editorResumed = true
        model.setForegroundActivity(this)
        model.revalidateInstallation()
        render()
    }

    override fun onPause() {
        if (!contentCreated) { super.onPause(); return }
        cancelPendingInputBack()
        if (::pageBackPreview.isInitialized) pageBackPreview.stop()
        // The Activity owns ordinary navigation settlement; an idle Back preview does not.
        if (::pageMotion.isInitialized) pageMotion.cancel()
        editorResumed = false
        applicationPage?.pause()
        addTileAction.cancel()
        deferredReplaceReview.cancel()
        refreshRequest.cancel()
        editor?.flush()
        if (modelOwner.isInitialized()) model.setForegroundActivity(null)
        super.onPause()
    }

    override fun onStop() {
        if (!contentCreated) { super.onStop(); return }
        pageMotion.cancel()
        monitorStarted = false
        applicationPage?.onStop()
        editor?.setMonitorActive(false)
        editor?.flush()
        if (modelOwner.isInitialized()) model.onChanged = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (!contentCreated || !entryAdmitted) { super.onSaveInstanceState(outState); return }
        outState.putBundle("applicationPage", applicationPage?.save() ?: applicationUiState)
        outState.putString("pendingAction", pendingAction)
        val savedScroll = if (page == "detail") scroll.scrollY
            else secondaryScroll.savedOffset(scroll.scrollY, restoredScroll)
        outState.putInt("scroll", savedScroll)
        outState.putInt("detailScroll", detailScroll)
        outState.putInt("fileListScroll", if (page == "files" && filePath == null) savedScroll else fileListScroll)
        outState.putString("page", page)
        outState.putString("returnPage", returnPage)
        outState.putString("filePath", filePath)
        outState.putBoolean("completedCatalogUpdate", restoredCompletedUpdate || model.completedCatalogUpdate)
        model.state.installed?.manifest?.id?.let { outState.putString("installedId", it) }
        super.onSaveInstanceState(outState)
    }

    private fun render() {
        if (!contentCreated || !entryAdmitted || isFinishing) return
        val state = model.state
        if (pendingInputBack) {
            val inputBackStatus = model.inputBackStatus
            if (!editorResumed || page != "detail" || inputBackStatus == null) cancelPendingInputBack()
            else if (inputBackStatus == PluginInputBackStatus.READY) {
                cancelPendingInputBack()
                finish()
                return
            }
        }
        if (state.removed) {
            editor?.setMonitorActive(false)
            finish()
            return
        }
        val manifest = state.manifest
        val plugin = state.installed
        val applicationMode = page == "detail" && plugin?.manifest?.hasApplicationPage() == true &&
            state.replacement == null && !state.staleUpdateOffer
        pageMotion.bindIdleVisibility(detailViewport, page == "detail" && !applicationMode)
        pageMotion.bindIdleVisibility(applicationsHost, applicationMode)
        val title = when (page) {
            "info" -> manifest?.name ?: "Plugin information"
            "files" -> filePath ?: "Plugin files"
            "logs" -> "Plugin logs"
            else -> if (plugin == null) "Install plugin" else manifest?.name ?: intent.getStringExtra("name") ?: "Plugin"
        }
        val progress = pluginActionProgress(state.loading, state.receipt).takeIf { page == "detail" }
        val checked = state.switchChecked()
        toolbar.bind(title, manifest, page == "detail" && plugin != null && !state.staleUpdateOffer,
            plugin != null, checked, canToggle(state, checked), progress)
        // Secondary routes retain the departing detail presentation until panel settlement.
        // Only the current detail binding below may replace its feedback (including on Back).
        if (page != "detail") {
            editor?.setMonitorActive(false)
            renderSecondary(state)
            return
        }
        val feedback = pluginSettingsFeedback(state, model.inputDrafts.isNotEmpty() || model.rawInputDrafts.isNotEmpty())
            .takeIf { progress == null }
        bindStatus(feedback, state.error || state.inputError != null || state.receipt?.status in setOf("fail", "unknown"))
        if (manifest == null || state.staleUpdateOffer) {
            editor?.setMonitorActive(false)
            detail.removeAllViews()
            if (state.loading == null) detail.addView(ui.group {
                if (state.staleUpdateOffer) add("Back to catalog") { navigateBack() }
                else add("Retry") { model.reload() }
            }, item())
            return
        }
        val key = (plugin?.installationId ?: "catalog") + ":" + state.replacement?.hashCode()
        if (screenKey != key) buildDetail(state, key)
        if (plugin == null) {
            installButton?.view?.button?.bind("Install", !state.busy, ui.scheme.buttonPalette)
            return
        }
        replaceButton?.view?.button?.bind("Replace", state.canReviewReplacement && !state.busy && !state.waiting &&
            state.receipt?.status != "unknown", ui.scheme.buttonPalette)
        refreshApplicationsButton?.view?.let { view ->
            view.visibility = if (state.showsApplicationRefresh) View.VISIBLE else View.GONE
            view.button.bind("Refresh applications", editorResumed && model.canRefreshApplications(), ui.scheme.buttonPalette)
        }
        val hasEditor = !manifest.hasApplicationPage() && (!manifest.ui?.inputs.isNullOrEmpty() || manifest.ui?.monitor == "cpu")
        if (hasEditor && state.inputs != null && editor == null) {
            editorHost?.removeAllViews()
            editor = InlinePluginEditor(this, ui, plugin, state.inputs, model.inputDrafts, model.rawInputDrafts,
                rootAuthorized = { model.cpuMonitorMayReadRoot(plugin) }, onDraftChanged = ::cancelPendingInputBack) {
                if (model.state.installed?.installationId == plugin.installationId) {
                    val batch = finalBackEdits
                    if (batch == null) model.saveInputs(it) else batch.putAll(it)
                }
            }.also { editorHost?.addView(it.view, item()) }
            restoreScroll()
        }
        settingsRecovery?.bind(state, visible = true, showMessage = feedback == null && progress == null)
        // Saving does not replace/disable controls. The model serializes edits while execution is pending.
        editor?.bind(!state.corruptInputs && !state.replacing, state.inputs, state.error || state.receipt?.status == "unknown")
        editor?.bindMonitorExecution(plugin.enabled, state.receipt)
        showPendingReplaceConfirmation()
        dispatchPendingRefresh()
        if (pendingAction != null && !state.busy &&
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            val action = pendingAction; pendingAction = null
            when (action) {
                "files", "logs" -> openPage(action)
                "delete" -> confirmRemove(plugin)
                "menu" -> showPluginMenu()
            }
        }
        editor?.setMonitorActive(monitorStarted && page == "detail" &&
            pendingAction != "files" && pendingAction != "logs")
    }

    private fun buildDetail(state: PluginDetailState, key: String) {
        applicationPage?.let { applicationUiState = it.save(); it.close() }
        applicationPage = null
        applicationsHost.removeAllViews()
        editor?.close(); editor = null
        owned.asReversed().forEach { it.close() }; owned.clear()
        detail.removeAllViews(); screenKey = key
        replaceButton = null
        refreshApplicationsButton = null
        installButton = null
        settingsRecovery = null
        fileItems = null; filePath = null; fileAttempted = false; secondaryKey = null
        val manifest = requireNotNull(state.manifest)
        val plugin = state.installed
        if (plugin == null) {
            val metadata = buildList {
                add(InjectPluginDetailRow("Version", value = manifest.version))
                manifest.author?.let { add(InjectPluginDetailRow("Author", value = it)) }
                add(InjectPluginDetailRow("Access", value = when (manifest.backend) {
                    "root" -> "Root"; "shizuku" -> "Shizuku"; else -> "App"
                }))
                intent.getStringExtra("repository")?.takeIf { Uri.parse(it).scheme == "https" }?.let { source ->
                    add(InjectPluginDetailRow("Source", detail = source.removePrefix("https://github.com/")) {
                        openLink(source)
                    })
                }
            }
            installButton = ui.appendPluginCatalogPreview(detail, pluginIcon(manifest), manifest.name,
                pluginDescription(manifest.name, manifest.description), metadata, "Install", model::install).also {
                owned += it
            }
            restoreScroll()
            return
        }
        if (manifest.hasApplicationPage() && state.replacement == null) {
            applicationPage = PluginApplicationPage(this, ui, plugin, window.decorView, applicationUiState).also {
                if (monitorStarted) it.onStart()
                applicationsHost.addView(it.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
            return
        }
        editorHost = column().also { detail.addView(it, item()) }
        if (manifest.ui?.inputs.isNullOrEmpty() && manifest.ui?.monitor != "cpu" &&
            state.replacement == null && !plugin.manifest.supportsApplicationRefresh()) {
            detail.addView(messageSurface("No settings for this plugin.", empty = true), item())
        }
        settingsRecovery = PluginSettingsRecovery(this, ui, panels, { model.state },
            { model.reload() }, { model.resetInputs() }).also { detail.addView(it.view, item()) }
        if (plugin.manifest.supportsApplicationRefresh()) {
            refreshApplicationsButton = ui.filledButton("Refresh applications", MaterialRoundedIcon.RestartAlt) {
                if (editorResumed) {
                    refreshRequest.request(model.state) { editor?.flush() }
                    dispatchPendingRefresh()
                }
            }.also {
                owned += it
                detail.addView(it.view, item(16))
            }
        }
        state.replacement?.let { candidate ->
            detail.addView(ui.paragraph("${candidate.name} · ${candidate.version}", NativeTypographyRole.BODY_MEDIUM), item(8))
            replaceButton = ui.filledButton("Replace", MaterialRoundedIcon.RestartAlt) { confirmReplace(plugin, candidate) }.also {
                owned += it; detail.addView(it.view, item())
            }
        }
        restoreScroll()
    }

    private fun canToggle(state: PluginDetailState, checked: Boolean): Boolean =
        editorResumed && state.installed != null && state.canToggle(checked) &&
            (checked || (!state.corruptInputs &&
                (state.manifest?.ui?.inputs.isNullOrEmpty() || state.inputs != null)))

    private fun setPluginEnabled(enabled: Boolean) {
        val state = model.state
        if (state.installed == null) return
        val checked = state.switchChecked()
        if (enabled == checked || !canToggle(state, checked)) return
        cancelPendingInputBack()
        deferredReplaceReview.cancel()
        refreshRequest.cancel()
        if (applicationPage != null) applicationPage?.setEnabled(enabled)
        else if (!enabled) model.execute("disable")
        else if (editor != null) editor?.submit { model.saveInputs(it, enable = true) }
        else if (state.manifest?.ui?.inputs.isNullOrEmpty()) model.execute("enable")
    }

    private fun shortcutAction(plugin: InstalledPlugin): (() -> Unit)? {
        val shortcuts = getSystemService(android.content.pm.ShortcutManager::class.java) ?: return null
        if (!shortcuts.isRequestPinShortcutSupported) return null
        return pin@{
            if (model.state.installed?.installationId != plugin.installationId || isFinishing) return@pin
            val manifest = plugin.manifest
            val expectedPage = page
            fun current() = model.state.installed?.installationId == plugin.installationId &&
                page == expectedPage && monitorStarted && !isFinishing && !isDestroyed
            pinControlShortcut(this, "app.${manifest.id}", manifest.tileLabel(), pluginIcon(manifest),
                installedIntent(this, plugin).setAction(Intent.ACTION_VIEW), ui.scheme.primary, ui.scheme.onPrimary,
                ::current) { bindStatus("Launcher could not add the shortcut.", true) }
        }
    }

    private fun showPluginMenu() {
        cancelPendingInputBack()
        deferredReplaceReview.cancel()
        refreshRequest.cancel()
        val state = model.state
        val manifest = state.manifest ?: return
        showPluginActions(panels, ui, manifest, pluginDeleteReason(state),
            onRestore = model.restoreAction(state.installed?.installationId),
            filesReason = { pluginFilesReason(model.state) },
            onFiles = { openPage("files") }, onLogs = { openPage("logs") },
            onDelete = { model.state.installed?.let(::confirmRemove) },
            onPinShortcut = state.installed?.let(::shortcutAction),
            onAddTile = addTileAction.menuCallback(this, state.installed), placement = PanelPlacement.TOP)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!contentCreated || !entryAdmitted) return
        if (hasFocus && editorResumed && page == "detail") addTileAction.dispatchWhenFocused(this)
    }

    private fun openPage(destination: String) {
        if (destination == page && filePath == null) return
        if (destination == "files" && pluginFilesReason(model.state) != null) {
            // Direct callers receive the same unavailable row as a stale menu selection.
            showPluginMenu()
            return
        }
        cancelPendingInputBack()
        applicationPage?.pause()
        deferredReplaceReview.cancel()
        refreshRequest.cancel()
        editor?.flush()
        if (page == "detail") detailScroll = scroll.scrollY
        transitionPage(NativePageTransition.Direction.FORWARD) {
            returnPage = page
            page = destination; secondaryKey = null; restoredScroll = 0
            secondaryScroll.request(0)
        }
    }

    private fun renderSecondary(state: PluginDetailState) {
        if (page == "files" && fileItems == null && !fileAttempted && state.installed != null && !state.busy) {
            requestFiles(); return
        }
        val manifest = state.manifest
        val key = listOf(page, filePath, fileItems?.hashCode(), state.loading, state.error, state.message,
            state.receipt, state.installed?.enabled, manifest).joinToString("|")
        if (key == secondaryKey) return
        secondaryKey = key
        val position = secondaryScroll.capture(scroll.scrollY, restoredScroll,
            contentReady = page != "files" || fileItems != null)
        secondary.removeAllViews()
        when (page) {
            "info" -> if (manifest != null) {
                val metadata = buildList {
                    manifest.author?.let { add(InjectPluginDetailRow("Author", value = it)) }
                    add(InjectPluginDetailRow("Version", value = manifest.version))
                    val currentStatus = pluginLiveStatus(state.loading, state.error, state.receipt, state.message)
                    if (manifest.backend != "root" || currentStatus?.contains("root", ignoreCase = true) != true)
                        add(InjectPluginDetailRow("Access", value = when (manifest.backend) {
                            "root" -> "Root required"; "shizuku" -> "Shizuku required"; else -> "App"
                        }))
                    add(InjectPluginDetailRow("Current status", value = currentStatus
                        ?: if (state.installed == null) "Not installed" else if (state.installed.enabled) "On" else "Off"))
                    if (state.installed != null) add(InjectPluginDetailRow("Files") { openPage("files") })
                    manifest.homepage?.takeIf { Uri.parse(it).scheme == "https" }?.let { url ->
                        add(InjectPluginDetailRow("Homepage", detail = url) { openLink(url) })
                    }
                    intent.getStringExtra("repository")?.takeIf { it != manifest.homepage && Uri.parse(it).scheme == "https" }?.let { url ->
                        add(InjectPluginDetailRow("Repository", detail = url) { openLink(url) })
                    }
                }
                ui.appendPluginInfo(secondary, linkError, pluginInfoDescriptions(manifest), metadata)
            }
            "logs" -> {
                val failure = state.message?.takeIf { state.error && it.isNotBlank() }
                val text = failure ?: state.receipt?.message?.takeIf(String::isNotBlank)
                val error = text != null && (failure != null || state.receipt?.status in setOf("fail", "unknown"))
                if (text == null) addSecondaryStatus(state.loading ?: "No logs yet.", empty = state.loading == null)
                else secondary.addView(ui.paragraph(text, NativeTypographyRole.BODY_MEDIUM,
                    if (error) ui.scheme.error else ui.scheme.ink), item())
            }
            "files" -> {
                val files = fileItems
                if (files == null) {
                    val text = when {
                        state.error -> state.message?.trim()?.takeIf(String::isNotEmpty) ?: "Could not read files."
                        state.loading != null -> state.loading
                        state.installed == null -> "Files are available after installation."
                        else -> "Loading files…"
                    }
                    addSecondaryStatus(text, error = state.error)
                    if (state.error && state.installed != null) {
                        val retry = filesRetryButton ?: ui.textButton("Retry", MaterialRoundedIcon.RestartAlt, ::requestFiles).also { filesRetryButton = it }
                        retry.view.button.bind("Retry", !state.busy, ui.scheme.buttonPalette)
                        (retry.view.parent as? android.view.ViewGroup)?.removeView(retry.view)
                        secondary.addView(retry.view, item().apply {
                            topMargin = dp(ui.defaults.settingsSelectors.retentionSection.bodyGapDp)
                        })
                    }
                } else if (filePath != null) {
                    val text = files.firstOrNull { it.first == filePath }?.second
                    when {
                        text == null -> addSecondaryStatus("File unavailable.", error = true)
                        text.isEmpty() -> addSecondaryStatus("File is empty.", empty = true)
                        else -> secondary.addView(ui.paragraph(text, NativeTypographyRole.BODY_MEDIUM), item())
                    }
                } else if (files.isEmpty()) addSecondaryStatus("No files.", empty = true)
                else secondary.addView(ui.group {
                    files.forEach { (name, _) ->
                        add(name) { navigateFile(name) }
                    }
                }, item())
            }
        }
        val viewport = scroll
        viewport.doOnLayout {
            if (scroll !== viewport) return@doOnLayout
            secondaryScroll.restore(position) { offset ->
                viewport.scrollTo(0, offset)
                restoredScroll = 0
            }
        }
    }

    private fun addSecondaryStatus(message: String, error: Boolean = false, empty: Boolean = false) {
        secondary.addView(messageSurface(message, error, empty), item())
    }

    private fun openLink(url: String) {
        linkError = try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            null
        } catch (_: android.content.ActivityNotFoundException) {
            "No browser is available."
        } catch (_: SecurityException) {
            "Android blocked this link."
        }
        secondaryKey = null
        render()
    }

    private fun requestFiles() {
        fileAttempted = true
        model.loadFiles { result ->
            if (isFinishing || isDestroyed) return@loadFiles
            result.onSuccess { fileItems = it; secondaryKey = null; render() }
        }
    }

    private fun confirmReplace(plugin: InstalledPlugin, candidate: PluginManifest) {
        if (model.state.busy) return
        deferredReplaceReview.request(plugin.installationId, candidate, model.state.inputRevision) { editor?.flush() }
        showPendingReplaceConfirmation()
    }

    private fun dispatchPendingRefresh() {
        refreshRequest.dispatch(model.state, active = editorResumed && page == "detail",
            saving = model.hasPendingInputWork,
            ready = model.canRefreshApplications(), run = model::refreshApplications)
    }

    private fun showPendingReplaceConfirmation() {
        val state = model.state
        val plugin = state.installed
        val review = deferredReplaceReview.resolve(plugin?.installationId, state.replacement, state.inputRevision,
            active = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) && page == "detail",
            ready = state.canReviewReplacement && !state.busy && !state.waiting && !state.replacing &&
                state.receipt?.status != "unknown",
            saving = state.loading == "Saving…" || model.hasPendingInputEdits, failed = state.error) ?: return
        val candidate = review.candidate
        panels.show("Replace ${candidate.name}?", showClose = false, manifest = candidate) { column, close, dialogOwned ->
            model.state.replacementSource?.let { source ->
                column.addView(ui.paragraph(source, NativeTypographyRole.BODY_MEDIUM), item(12))
            }
            val consequence = if (model.inputDrafts.isNotEmpty() || model.rawInputDrafts.isNotEmpty())
                "Saved data is kept. Unsaved edits are not transferred." else "Saved data is kept."
            column.addView(ui.paragraph(consequence, NativeTypographyRole.BODY_MEDIUM), item(12))
            val rejection = ui.paragraph("", NativeTypographyRole.BODY_MEDIUM, ui.scheme.error).apply {
                visibility = View.GONE
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            column.addView(rejection, item(12))
            val actions = ui.dialogActions(dialogOwned, "Replace", close, MaterialRoundedIcon.RestartAlt) {
                val reason = model.replace(review.installationId, candidate)
                if (reason == null) close() else {
                    rejection.setText(reason)
                    rejection.visibility = View.VISIBLE
                }
            }
            column.addView(actions, item())
        }
    }

    private fun confirmRemove(plugin: InstalledPlugin) {
        confirmPluginDelete(panels, ui, plugin.manifest) {
            val state = model.state
            if (state.installed?.installationId != plugin.installationId) "Plugin changed. Close and review it again."
            else pluginDeleteReason(state) ?: run { model.remove(); null }
        }
    }

    private fun navigateFile(path: String?) {
        if (filePath == null) fileListScroll = secondaryScroll.savedOffset(scroll.scrollY, restoredScroll)
        transitionPage(if (path == null) NativePageTransition.Direction.BACK else NativePageTransition.Direction.FORWARD) {
            filePath = path
            secondaryKey = null
            restoredScroll = 0
            secondaryScroll.request(if (path == null) fileListScroll else 0)
        }
    }

    private fun beginPageBackPreview() {
        val action = pluginDetailBack(page, filePath != null, homeAction)
        if (action == PluginDetailBack.FINISH) return
        val destination = if (action == PluginDetailBack.FILE_LIST) "files" else returnPage
        val previous = if (destination == "detail") {
            val state = model.state
            if (state.installed?.manifest?.hasApplicationPage() == true &&
                state.replacement == null && !state.staleUpdateOffer) applicationsHost else detailViewport
        } else secondaryRoutes.entries.lastOrNull { it.value == (destination to null) }?.key
        val outgoing = currentPanel()
        val previewPage = page
        val previewFilePath = filePath
        val previewReturnPage = returnPage
        val installationId = model.state.installed?.installationId
        pageBackPreview.begin(previous?.takeIf { it !== outgoing }, outgoing, current = {
            val state = model.state
            entryAdmitted && !isFinishing && !isDestroyed && hasWindowFocus() &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                page == previewPage && filePath == previewFilePath && returnPage == previewReturnPage &&
                state.installed?.installationId == installationId && !state.removed &&
                currentPanel() === outgoing && outgoing.parent === pageHost && outgoing.isAttachedToWindow &&
                pageHost.windowVisibility == View.VISIBLE
        }, admitCommit = { PluginHost.canEnter(this) }) {
            committingPagePreview = true
            try { navigateBack() } finally { committingPagePreview = false }
        }
    }

    private fun exitsScreenOnBack(): Boolean {
        if (pluginDetailBack(page, filePath != null, homeAction) != PluginDetailBack.FINISH) return false
        if (pendingInputBack || page != "detail" || !modelOwner.isInitialized()) return true
        return model.inputBackCandidate() == null ||
            (!model.hasPendingInputEdits && editor?.hasPendingValidatedEdits != true)
    }

    private fun cancelPendingInputBack() {
        pendingInputBack = false
        if (modelOwner.isInitialized()) model.cancelInputBack()
    }

    private fun navigateBack() {
        deferredReplaceReview.cancel()
        refreshRequest.cancel()
        val action = pluginDetailBack(page, filePath != null, homeAction)
        if (action == PluginDetailBack.FINISH && page == "detail") {
            if (pendingInputBack) {
                cancelPendingInputBack()
                finish()
                return
            }
            val candidate = model.inputBackCandidate()
            flushInputsForFinalBack()
            if (candidate != null && model.trackInputBack(candidate)) {
                pendingInputBack = true
                return
            }
        } else {
            cancelPendingInputBack()
            editor?.flush()
        }
        when (action) {
            PluginDetailBack.FILE_LIST -> navigateFile(null)
            PluginDetailBack.PREVIOUS_PAGE -> {
                transitionPage(NativePageTransition.Direction.BACK) {
                    page = returnPage; returnPage = "detail"; secondaryKey = null
                    restoredScroll = 0
                    secondaryScroll.request(if (page == "detail") detailScroll else 0)
                }
                if (page == "detail") detailViewport.doOnLayout {
                    if (page == "detail" && scroll === detailViewport) detailViewport.scrollTo(0, detailScroll)
                }
            }
            PluginDetailBack.FINISH -> finish()
        }
    }

    private fun flushInputsForFinalBack() {
        val currentEditor = editor ?: return
        val state = model.state
        val plugin = state.installed
        if (plugin == null || plugin.enabled || state.busy || state.waiting || model.hasPendingInputWork) {
            currentEditor.flush()
            return
        }

        // The model lets a started mutation finish after this screen closes. Submit the
        // validated debounce callbacks together so every edit is in that mutation.
        val edits = linkedMapOf<String, Any>()
        finalBackEdits = edits
        try { currentEditor.flush() } finally { finalBackEdits = null }
        if (edits.isNotEmpty() && model.state.installed?.installationId == plugin.installationId) {
            model.saveInputs(edits)
        }
    }

    private fun viewport(content: View) = ui.scrollViewport(content, fill = true).apply {
        background = ui.defaults.backdrops.pageBackground(ui.scheme)
    }

    private fun createSecondaryViewport() {
        secondary = column().apply {
            setPadding(dp(ui.spacing.HORIZONTAL_DP), dp(ui.spacing.SECTION_VERTICAL_DP),
                dp(ui.spacing.HORIZONTAL_DP), dp(ui.spacing.BOTTOM_DP))
        }
        scroll = viewport(secondary)
        secondaryRoutes[scroll] = page to filePath
        pageHost.addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun currentPanel(): View =
        if (page == "detail" && applicationsHost.visibility == View.VISIBLE) applicationsHost else scroll

    /** Each file route owns a complete viewport, so replacing its rows cannot erase the exit panel. */
    private fun transitionPage(direction: NativePageTransition.Direction, update: () -> Unit) {
        if (!committingPagePreview) pageBackPreview.stop()
        // Let the shared owner rebase an in-flight return between these same retained roots.
        val outgoing = currentPanel()
        update()
        val retained: ScrollView? = (pageMotion.reversalTarget(outgoing, direction) as? ScrollView)
            ?: (secondaryRoutes.entries.lastOrNull {
                it.value == (page to filePath) && it.key !== outgoing && it.key.parent === pageHost
            }?.key as? ScrollView)
        when {
            page == "detail" -> scroll = detailViewport
            retained != null && secondaryRoutes[retained] == (page to filePath) -> {
                scroll = retained
                secondary = retained.getChildAt(0) as LinearLayout
            }
            else -> createSecondaryViewport()
        }
        render()
        val incoming = currentPanel()
        val cleanup = {
            // Keep a previous file/list/log viewport for the predictive return. Back releases only
            // the departed child; forward reuse is keyed by the existing presentation route.
            if (direction == NativePageTransition.Direction.BACK &&
                outgoing !== detailViewport && outgoing !== applicationsHost) {
                secondaryRoutes.remove(outgoing)
                pageHost.removeView(outgoing)
            }
        }
        if (committingPagePreview) {
            outgoing.visibility = View.GONE
            incoming.visibility = View.VISIBLE
            pageHost.bringChildToFront(incoming)
            cleanup()
        } else pageMotion.show(incoming, outgoing, direction, cleanup)
    }

    private fun bindStatus(message: String?, error: Boolean) {
        status.setText(message.orEmpty())
        val tone = if (error) NativeFeedbackTone.ERROR else NativeFeedbackTone.INFO
        status.setTextColor(ui.defaults.groupSurfaces.feedback.bind(statusSurface, ui.scheme, tone))
        statusSurface.visibility = if (message == null) View.GONE else View.VISIBLE
    }

    private fun feedbackSurface(message: ParagraphView): NativeGroupLayout {
        val recipe = ui.defaults.groupSurfaces.feedback
        return recipe.create(this).apply {
            message.setPaddingRelative(dp(recipe.contentStartDp), dp(recipe.contentVerticalInsetDp),
                dp(recipe.contentStartDp), dp(recipe.contentVerticalInsetDp))
            addRow(message, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private fun messageSurface(message: String, error: Boolean = false, empty: Boolean = false): NativeGroupLayout {
        val paragraph = ui.paragraph(message, NativeTypographyRole.BODY_MEDIUM).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        if (empty) {
            val recipe = ui.defaults.groupSurfaces.emptyLibrary
            return recipe.create(this).apply {
                recipe.bindImmediately(this, ui.scheme)
                val inset = dp(ui.defaults.detailCards.paddingDp)
                paragraph.setPadding(inset, inset, inset, inset)
                addRow(paragraph, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }
        return feedbackSurface(paragraph).apply {
            val tone = if (error) NativeFeedbackTone.ERROR else NativeFeedbackTone.INFO
            paragraph.setTextColor(ui.defaults.groupSurfaces.feedback.bind(this, ui.scheme, tone))
        }
    }

    private fun NativeGroupLayout.add(label: String, enabled: Boolean = true, value: String? = null,
        detail: String? = null, click: (() -> Unit)? = null) {
        addRow(ui.settingsRow().apply { bind(label, detail, value = value, onClick = if (enabled) click else null) },
            NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { dividerTop = pointerContent.childCount > 0 })
    }
    private fun restoreScroll() {
        if (restoredScroll > 0) {
            val y = restoredScroll
            val viewport = scroll
            viewport.doOnLayout {
                if (scroll === viewport && restoredScroll == y) {
                    viewport.scrollTo(0, y)
                    restoredScroll = 0
                }
            }
        }
    }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun dp(value: Float) = (value * resources.displayMetrics.density).roundToInt()
    private fun item(bottom: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(bottom) }

    override fun onDestroy() {
        if (!contentCreated) { super.onDestroy(); return }
        cancelPendingInputBack()
        deferredReplaceReview.cancel()
        refreshRequest.cancel()
        pageBackPreview.close()
        pageMotion.close()
        panels.close(); editor?.close(); applicationPage?.close(); toolbar.close()
        filesRetryButton?.close()
        owned.asReversed().forEach { it.close() }
        super.onDestroy()
    }

    companion object {
        private const val HOME_ACTION_PAGE = "home_action_page"
        private const val UPDATE_PLUGIN_ID = "update_plugin_id"
        private const val UPDATE_GENERATION = "update_generation"

        fun installedIntent(context: Context, plugin: InstalledPlugin) = Intent(context, PluginDetailActivity::class.java)
            .putExtra("pluginId", plugin.manifest.id).putExtra("name", plugin.manifest.name)

        internal fun homeActionIntent(context: Context, plugin: InstalledPlugin, page: PluginActionPage) =
            installedIntent(context, plugin).putExtra(HOME_ACTION_PAGE, page.wireName)

        fun zipIntent(context: Context, uri: Uri) = Intent(context, PluginDetailActivity::class.java)
            .setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra("name", "Install ZIP")
        internal fun catalogIntent(context: Context, entry: CatalogEntry, offer: CatalogUpdateOffer?) =
            Intent(context, PluginDetailActivity::class.java)
                .putExtra("name", entry.name).putExtra("description", entry.description)
                .putExtra("repository", entry.release.repository).putExtra("commit", entry.release.commit)
                .putExtra("tag", entry.release.tag).putExtra("asset", entry.release.asset)
                .putExtra("sha256", entry.release.sha256).putExtra("manifestPath", entry.release.manifestPath)
                .apply {
                    offer?.let {
                        putExtra(UPDATE_PLUGIN_ID, it.pluginId)
                        putExtra(UPDATE_GENERATION, it.generation)
                    }
                }
        private fun catalogEntry(intent: Intent): CatalogEntry? {
            if (intent.hasExtra("pluginId") || intent.data != null) return null
            fun field(name: String) = requireNotNull(intent.getStringExtra(name)) { "Missing $name" }
            return CatalogEntry(field("name"), field("description"),
                GithubReleasePin(field("repository"), field("commit"), field("tag"), field("asset"), field("sha256"), field("manifestPath")), CatalogIcon())
        }
    }
}
