package app.smallthingz.injector

import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.os.Bundle
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.lifecycle.ViewModelProvider
import smallthingz.ui.components.NativeFloatingActionRecipe
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.injector.InjectHeaderAction
import smallthingz.ui.injector.InjectProductTopBar
import smallthingz.ui.injector.InjectIcon
import smallthingz.ui.injector.InjectDesign
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.style.TextOverflow
import smallthingz.ui.text.view.NativePlainTextViewGeometry
import smallthingz.ui.text.view.NativeSourceAccessibilityNode
import smallthingz.ui.text.view.NativeTextSemanticsClip
import smallthingz.ui.text.view.ParagraphView
import smallthingz.ui.text.view.PlainTextAccessibilityWindowScope
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/** One manager for user-installed plugins; capabilities and integrations live in Settings. */
open class MainActivity : InjectorActivity() {
    private var contentCreated = false
    private val ui by lazy { InjectorAppearance(this) }
    private val store by lazy { PluginStore(applicationContext) }
    private val runtime by lazy { PluginRuntime(applicationContext) }
    // Hosted discovery belongs to the host's repository UI; installed sessions stay native.
    private val legacyCatalogEnabled get() = !PluginHost.isHosted(this)
    private val catalog by lazy { PluginCatalog(applicationContext) }
    private val installedWorker = idleUiExecutor()
    private val catalogWorker = idleUiExecutor()
    private val iconWorker = idleUiExecutor(2)
    private val catalogArtwork = CatalogArtworkOwner(
        host = { root },
        execute = { iconWorker.execute(it) },
        dispatch = { runOnUiThread(it) },
        load = { entry ->
            if (legacyCatalogEnabled) catalog.icon(entry)?.let { BitmapDrawable(resources, it) } else null
        },
    )
    private lateinit var root: FrameLayout
    private lateinit var homeRoot: FrameLayout
    private var settingsOwner: MainSettingsOwner? = null
    private var homeRendered = false
    private var homeAdmitted = false
    private val mainPresentationActive: Boolean
        get() = entryAdmitted && resumed && (settingsOwner?.homeActive ?: true)
    private lateinit var entries: LinearLayout
    private lateinit var scroll: ScrollView
    private var restoredScroll = 0
    private var homeScroll = 0
    private var catalogScroll = 0
    private var listScrollRevision = 0L
    private lateinit var notice: ParagraphView
    private lateinit var catalogStatus: ParagraphView
    private lateinit var retryHost: LinearLayout
    private var homeTopBar: InjectProductTopBar? = null
    private var restoredAboutScroll: Int? = null
    private var homeLoading: View? = null
    private var incidentAlert = false
    private val incidentAlertReadsOwner = lazy {
        IncidentReadController(
            read = { hasUnacknowledgedPluginIncidents(runtime.incidents()) },
            execute = { installedWorker.execute(it) },
            dispatch = { runOnUiThread(it) },
            schedule = { delay, action ->
                val task = Runnable { action() }
                root.postDelayed(task, delay)
                AutoCloseable { root.removeCallbacks(task) }
            },
            onResult = { result ->
                // A failed read preserves the last known alert while the controller retries.
                result.onSuccess { value ->
                    if (mainPresentationActive && !browsing && !isDestroyed) {
                        incidentAlert = value
                        homeTopBar?.let(::bindHomeToolbar)
                    }
                }
            })
    }
    private val incidentAlertReads by incidentAlertReadsOwner
    private var legacyCatalogBack: OnBackPressedCallback? = null
    private var browsing = false
    private var resumed = false
    private var catalogRefreshing = false
    @Volatile private var refreshVersion = 0
    private val owned = mutableListOf<AutoCloseable>()
    private var runtimeSubscription: java.io.Closeable? = null
    private var runtimeObservationGeneration = 0L
    private val observedInstallations = mutableMapOf<String, String>()
    private val refreshBrowsingCatalog = Runnable {
        if (legacyCatalogEnabled && browsing) refreshCatalog()
    }
    private val addTileAction = TileAddMenuAction()
    private val installedCards = mutableMapOf<String, PluginHomeCard>()
    private val expandedInstallations = mutableSetOf<String>()
    private var installedGroup: NativeGroupLayout? = null
    private var reloadInstalledModels = false
    @Volatile private var catalogVersion = 0
    private var shownCatalog: CatalogDiscovery? = null
    private var showingEmpty = false
    private val importPackage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (contentCreated && entryAdmitted && legacyCatalogEnabled && !isFinishing && uri != null)
            startActivity(PluginDetailActivity.zipIntent(this, uri))
    }
    // Keep OpenDocument at its original generated registry key across restoration. The new
    // battery launcher is still eager, even when this Activity never constructs Settings.
    private val settingsResults = SettingsPermissionHost(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!entryAdmitted) return
        contentCreated = true
        settingsResults.restoreState(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        root = FrameLayout(this).apply {
            background = ui.defaults.backdrops.pageBackground(ui.scheme)
            if (Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
        }
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        browsing = legacyCatalogEnabled &&
            (this is PluginCatalogActivity || savedInstanceState?.getBoolean("browsing") == true)
        if (this !is PluginCatalogActivity) {
            settingsOwner = MainSettingsOwner(this, ui, settingsResults, root, ::onHomeAdmission)
            homeRoot = checkNotNull(settingsOwner).home
            if (!browsing) settingsOwner?.restore(savedInstanceState?.getBundle("main_settings"))
        } else homeRoot = root
        expandedInstallations.addAll(savedInstanceState?.getStringArrayList("expandedInstallations").orEmpty())
        val legacyScroll = if (!legacyCatalogEnabled && savedInstanceState?.getBoolean("browsing") == true) 0
            else savedInstanceState?.getInt("scroll") ?: 0
        homeScroll = savedInstanceState?.getInt("homeScroll", if (browsing) 0 else legacyScroll) ?: 0
        catalogScroll = savedInstanceState?.getInt("catalogScroll", if (browsing) legacyScroll else 0) ?: 0
        restoredScroll = if (browsing) catalogScroll else homeScroll
        restoredAboutScroll = if (!browsing && savedInstanceState?.getBoolean("aboutOpen") == true)
            savedInstanceState.getInt("aboutScroll").coerceAtLeast(0) else null
        render()
        // The standalone catalog uses the base content-motion predictive return.
        // Retain the legacy in-Activity catalog/Home navigation only for Main itself.
        if (legacyCatalogEnabled && this !is PluginCatalogActivity) {
            legacyCatalogBack = object : OnBackPressedCallback(browsing) {
                override fun handleOnBackPressed() = leaveCatalog()
            }.also { onBackPressedDispatcher.addCallback(this, it) }
        }
        if (!PluginHost.isHosted(this) && this !is PluginCatalogActivity && savedInstanceState == null &&
            !DeviceTweaks.prefs(this).getBoolean("onboarding_done", false)) {
            startActivity(Intent(this, PermissionsActivity::class.java).putExtra("onboarding", true))
        }
    }

    private fun navigate(browse: Boolean) {
        if (browse && !legacyCatalogEnabled) return
        if (browsing == browse) return
        rememberDestinationScroll()
        homeRoot.beginScreenTransition(forward = browse)
        browsing = browse
        legacyCatalogBack?.isEnabled = browsing
        if (browsing) {
            if (incidentAlertReadsOwner.isInitialized()) incidentAlertReads.stop()
        } else scheduleIncidentAlert()
        restoredScroll = if (browsing) catalogScroll else homeScroll
        render()
    }

    private fun leaveCatalog() {
        if (this is PluginCatalogActivity) finish() else navigate(browse = false)
    }

    private fun rememberDestinationScroll() {
        val offset = maxOf(restoredScroll, scroll.scrollY)
        if (browsing) catalogScroll = offset else homeScroll = offset
    }

    internal fun tileMenuCallback(plugin: InstalledPlugin?): (() -> Unit)? {
        val action = addTileAction.menuCallback(this, plugin) ?: return null
        // A retained Home callback cannot dispatch into a later Settings visit.
        val expected = refreshVersion
        return { if (mainPresentationActive && !browsing && expected == refreshVersion) action() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!contentCreated || !entryAdmitted) return
        settingsOwner?.onWindowFocusChanged(hasFocus)
        if (hasFocus) restoreAboutIfReady()
        if (hasFocus && browsing) catalogArtwork.restore()
        if (hasFocus && mainPresentationActive && !browsing) addTileAction.dispatchWhenFocused(this)
    }

    override fun onStart() {
        super.onStart()
        if (!contentCreated || !entryAdmitted) return
        catalogArtwork.start()
        settingsOwner?.onStart()
    }

    override fun onPause() {
        if (!contentCreated) { super.onPause(); return }
        resumed = false
        if (settingsOwner != null) settingsOwner?.onPause() else suspendMainPresentation()
        super.onPause()
    }

    private fun suspendMainPresentation() {
        addTileAction.cancel()
        if (!resumed) homeTopBar?.aboutScrollPosition()?.let { restoredAboutScroll = it }
        homeTopBar?.closeAbout()
        installedCards.values.forEach { it.pause(); it.detach() }
        if (incidentAlertReadsOwner.isInitialized()) incidentAlertReads.stop()
        stopObservingInstallations()
        root.removeCallbacks(refreshBrowsingCatalog)
        ++catalogVersion
        ++refreshVersion
        catalogRefreshing = false
    }

    override fun onStop() {
        if (!contentCreated) { super.onStop(); return }
        catalogArtwork.stop()
        settingsOwner?.onStop()
        if (settingsOwner == null) installedCards.values.forEach { it.detach() }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (!contentCreated || !entryAdmitted) return
        resumed = true
        if (settingsOwner != null) settingsOwner?.onResume() else resumeMainPresentation()
        if (BuildConfig.DEBUG && javaClass == MainActivity::class.java && !browsing) {
            // Theme recreation can restore Settings with Home inactive. Observe that new host
            // too; the Home admission gate would otherwise hide its context and painted range.
            val screen = if (settingsOwner?.settingsShown == true) "retained_settings" else "home"
            SettingsThemeDiagnostic.observeContextsAfterResume(this, root, screen)
        }
    }

    private fun onHomeAdmission(active: Boolean) {
        if (!homeRendered || homeAdmitted == active) return
        homeAdmitted = active
        if (active) resumeMainPresentation() else suspendMainPresentation()
    }

    private fun resumeMainPresentation() {
        if (!mainPresentationActive || !homeRendered) return
        root.post { restoreAboutIfReady() }
        if (browsing) {
            catalogArtwork.restore()
            observeInstallations()
            scheduleBrowsingCatalogRefresh()
        } else {
            reloadInstalledModels = true
            scheduleIncidentAlert()
            refreshPlugins()
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        if (!contentCreated || !entryAdmitted) { super.onSaveInstanceState(outState); return }
        settingsOwner?.let { owner -> outState.putBundle("main_settings", Bundle().also(owner::saveState)) }
        settingsResults.saveState(outState)
        outState.putBoolean("browsing", browsing)
        outState.putStringArrayList("expandedInstallations", ArrayList(expandedInstallations))
        rememberDestinationScroll()
        outState.putInt("homeScroll", homeScroll)
        outState.putInt("catalogScroll", catalogScroll)
        val aboutScroll = homeTopBar?.aboutScrollPosition() ?: restoredAboutScroll
        if (!browsing && aboutScroll != null) {
            outState.putBoolean("aboutOpen", true)
            outState.putInt("aboutScroll", aboutScroll)
        }
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (!contentCreated || !entryAdmitted) return
        settingsResults.onRequestPermissionsResult(requestCode)
    }

    private fun render() {
        catalogArtwork.clear()
        if (browsing) restoredAboutScroll = null
        homeTopBar?.closeAbout()
        homeTopBar = null
        homeLoading = null
        addTileAction.cancel()
        root.removeCallbacks(refreshBrowsingCatalog)
        ++refreshVersion
        ++catalogVersion
        catalogRefreshing = false
        shownCatalog = null
        showingEmpty = false
        closeInstalledCards()
        owned.asReversed().forEach { it.close() }
        owned.clear()
        // Only the Home/catalog render slot is rebuilt. Settings and its live motion host
        // remain siblings outside this teardown and outside the Home owned-resource list.
        homeRoot.removeAllViews()
        val page = column()
        homeRoot.addView(page, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val cursor = PlainTextAccessibilityWindowScope(root)
        val geometry = NativePlainTextViewGeometry(root, clips = { NativeTextSemanticsClip.Unclipped })
        val source: (View) -> NativeSourceAccessibilityNode = { view -> NativeSourceAccessibilityNode.fromView(view) }
        if (browsing) {
            val toolbar = availableCatalogToolbar(this, ui, root, cursor, geometry, source, owned,
                onBack = ::leaveCatalog,
                onInstallZip = { if (legacyCatalogEnabled) root.withScreenTransitionInput {
                    importPackage.launch(arrayOf("application/zip", "application/octet-stream"))
                } },
                onManageCatalogs = { if (legacyCatalogEnabled) root.withScreenTransitionInput {
                    startActivity(Intent(this, PermissionsActivity::class.java).putExtra("section", "catalogs"))
                } })
            page.addView(responsiveCatalogToolbar(toolbar), item())
        } else {
            val toolbar = ui.homeToolbar(root).also(::bindHomeToolbar)
            homeTopBar = toolbar
            page.addView(toolbar, item())
        }
        val content = column().apply { setPadding(dp(ui.spacing.HORIZONTAL_DP), dp(ui.spacing.SECTION_VERTICAL_DP), dp(ui.spacing.HORIZONTAL_DP), dp(ui.spacing.BOTTOM_DP)) }
        notice = body("").apply { visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        content.addView(notice, item(12))
        if (browsing) {
            catalogStatus = body("").apply {
                visibility = View.GONE
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            catalogStatus.setPadding(0, dp(8), 0, dp(8))
            // Full catalog failures must scroll so they cannot displace results and recovery.
            content.addView(catalogStatus, item())
        }
        entries = column()
        content.addView(entries, item())
        retryHost = column()
        content.addView(retryHost, item())
        scroll = ScrollView(this).apply { ui.bindScrollAppearance(this); isFillViewport = true; addView(content) }
        page.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        if (browsing) {
            showCatalogLoading()
            if (mainPresentationActive) {
                observeInstallations()
                scheduleBrowsingCatalogRefresh()
            }
        } else {
            showHomeLoading()
            if (legacyCatalogEnabled) {
                // The base window-content motion raises the complete catalog from the bottom.
                // Home keeps its own Activity, data subscriptions and scroll restoration.
                val add = ui.addPluginButton {
                    if (legacyCatalogEnabled && mainPresentationActive)
                        startActivity(Intent(this, PluginCatalogActivity::class.java))
                }
                owned += add
                val floating = NativeFloatingActionRecipe.Default
                homeRoot.addView(add.view, floating.layoutParams(this))
                owned += floating.bindScrollClearance(add.view, content)
            }
            if (mainPresentationActive) {
                reloadInstalledModels = true
                refreshPlugins()
            }
        }
        homeRendered = true
    }

    private fun responsiveCatalogToolbar(toolbar: AvailableCatalogToolbar): View {
        val style = ui.defaults.toolbars
        val density = resources.displayMetrics.density
        val inlineTitle = toolbar.titleView
        inlineTitle.setTextLayout(softWrap = false, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val compactTitle = ui.paragraph(inlineTitle.getText(), style.selectionTitleRole, style.contentColor(ui.scheme)).apply {
            isAccessibilityHeading = true
            setTextLayout(softWrap = false, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val inset = (style.selectionEdgeInsetDp * density).roundToInt()
        return object : LinearLayout(this) {
            init {
                orientation = VERTICAL
                addView(toolbar, item())
                addView(compactTitle, item().apply { marginStart = inset; marginEnd = inset })
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                // Ask the shared multi-action layout for its actual title allocation, including RTL
                // and any future slot/gutter changes, before choosing the secondary title row.
                measureChildWithMargins(toolbar, widthMeasureSpec, 0, heightMeasureSpec, 0)
                val compact = inlineTitle.measuredWidth < inlineTitle.maxIntrinsicTextWidth()
                inlineTitle.visibility = if (compact) View.INVISIBLE else View.VISIBLE
                compactTitle.visibility = if (compact) View.VISIBLE else View.GONE
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
    }

    private fun showHomeLoading() {
        if (homeLoading != null || entries.childCount != 0) return
        notice.visibility = View.GONE
        setRetry(null)
        homeLoading = pluginActionSpinner(this, ui.scheme.primary).apply {
            contentDescription = "Loading plugins"
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }.also {
            entries.addView(it, LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
        }
    }

    private fun refreshPlugins() {
        if (!mainPresentationActive || browsing || isDestroyed) return
        showHomeLoading()
        val expected = ++refreshVersion
        installedWorker.execute {
            val result = runCatching { store.list() }
            runOnUiThread {
                if (isDestroyed || !mainPresentationActive || browsing || expected != refreshVersion) return@runOnUiThread
                homeLoading?.let(entries::removeView)
                homeLoading = null
                result.fold(onSuccess = { plugins ->
                    notice.visibility = View.GONE
                    setRetry(null)
                    val scrollY = maxOf(restoredScroll, scroll.scrollY)
                    bindInstalledPlugins(plugins)
                    restoreListScroll(expected, scrollY)
                    observeInstallations()
                    if (legacyCatalogEnabled) refreshCatalog(plugins)
                }, onFailure = { error ->
                    showNotice(errorText(error, "Could not load plugins."))
                    setRetry(::refreshPlugins)
                })
            }
        }
    }

    private fun bindInstalledPlugins(plugins: List<InstalledPlugin>) {
        val generations = plugins.mapTo(mutableSetOf()) { it.installationId }
        expandedInstallations.retainAll(generations)
        (installedCards.keys - generations).forEach { generation ->
            val removed = requireNotNull(installedCards.remove(generation))
            removed.close()
            installedGroup?.removeRow(removed.view)
        }
        if (plugins.isEmpty()) {
            entries.removeAllViews()
            entries.addView(body("No plugins installed."), item())
            installedGroup = null
        } else {
            val group = installedGroup ?: ui.group().also {
                entries.removeAllViews()
                entries.addView(it, item())
                installedGroup = it
            }
            val models = ViewModelProvider(this)
            plugins.forEachIndexed { index, plugin ->
                val generation = plugin.installationId
                val card = installedCards.getOrPut(generation) {
                    val model = models.get("home-plugin/$generation", PluginDetailModel::class.java)
                    PluginHomeCard(this, ui, plugin, model, generation in expandedInstallations,
                        onExpanded = { if (it) expandedInstallations.add(generation) else expandedInstallations.remove(generation) },
                        onRemoved = ::refreshPlugins,
                    ).also { group.addRow(index, it.view, joinedRowParams(index)) }
                }
                val params = card.view.layoutParams as NativeGroupLayout.LayoutParams
                if (params.dividerTop != (index > 0)) card.view.layoutParams = joinedRowParams(index)
                card.attach(reloadInstalledModels)
            }
        }
        reloadInstalledModels = false
    }

    private fun bindHomeToolbar(toolbar: InjectProductTopBar) {
        InjectDesign.bindHomeToolbar(toolbar, theme = ui.theme,
            launcherIcon = applicationInfo.icon,
            aboutLabel = getString(R.string.about_sheet_title, getString(R.string.injector_app_name)),
            onAbout = ::showAbout,
            incidents = InjectHeaderAction(if (incidentAlert) "Incidents, unacknowledged incidents" else "Incidents", {
                if (mainPresentationActive) startActivity(Intent(this, PluginIncidentsActivity::class.java))
            }, icon = InjectIcon.Incidents, alert = incidentAlert),
            settings = InjectHeaderAction("Settings", {
                if (mainPresentationActive && settingsOwner?.open() != true)
                    startActivity(Intent(this, PermissionsActivity::class.java))
            }))
    }

    private fun scheduleIncidentAlert() {
        if (!mainPresentationActive || browsing || isDestroyed) return
        incidentAlertReads.start()
        incidentAlertReads.refresh()
    }

    private fun joinedRowParams(index: Int) =
        NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { dividerTop = index > 0 }

    private fun observeInstallations() {
        if (runtimeSubscription != null || !mainPresentationActive || isDestroyed) return
        val observation = ++runtimeObservationGeneration
        val pending = InstallationObservation(
            execute = { installedWorker.execute(it) },
            dispatch = { runOnUiThread(it) },
            subscribe = { runtime.observe(observer = it) },
            receive = receive@{ snapshot ->
                if (observation != runtimeObservationGeneration || !mainPresentationActive || isDestroyed) return@receive
                if (!browsing) scheduleIncidentAlert()
                val generation = snapshot.installationId
                val previous = if (generation == null) observedInstallations.remove(snapshot.id)
                    else observedInstallations.put(snapshot.id, generation)
                if (browsing) {
                    if (previous != generation) scheduleBrowsingCatalogRefresh()
                } else {
                    val known = installedCards.values.firstOrNull { it.pluginId == snapshot.id }
                    if (known?.installationId != generation) refreshPlugins()
                }
            },
            onRegistered = {
                if (observation == runtimeObservationGeneration && mainPresentationActive && !isDestroyed) {
                    // An installation removed before registration is absent from its initial events.
                    // Reconcile the earlier list only after those events, without another main read.
                    if (browsing) scheduleBrowsingCatalogRefresh()
                    else if (observedInstallations != installedCards.values.associate { it.pluginId to it.installationId })
                        refreshPlugins()
                }
            },
            onFailure = { failure ->
                if (observation == runtimeObservationGeneration) {
                    runtimeSubscription = null
                    if (mainPresentationActive && !isDestroyed) {
                        showNotice(errorText(failure, "Could not observe plugins."))
                        setRetry {
                            if (observation == runtimeObservationGeneration && mainPresentationActive && !isDestroyed) {
                                notice.visibility = View.GONE
                                setRetry(null)
                                observeInstallations()
                            }
                        }
                    }
                }
            },
        )
        // Own pending work before enqueueing: initial main events can precede the returned handle.
        runtimeSubscription = pending
        pending.start()
    }

    private fun scheduleBrowsingCatalogRefresh() {
        if (!legacyCatalogEnabled) return
        // Invalidate both cached and revalidated results before coalescing the next disk-first refresh.
        ++catalogVersion
        catalogRefreshing = false
        root.removeCallbacks(refreshBrowsingCatalog)
        root.post(refreshBrowsingCatalog)
    }

    private fun stopObservingInstallations() {
        ++runtimeObservationGeneration
        val subscription = runtimeSubscription
        runtimeSubscription = null
        subscription?.close()
        observedInstallations.clear()
    }

    private fun closeInstalledCards() {
        installedCards.values.forEach { it.close() }
        installedCards.clear()
        installedGroup = null
    }

    private fun refreshCatalog(homePlugins: List<InstalledPlugin>? = null) {
        if (!legacyCatalogEnabled || !mainPresentationActive || isDestroyed || (browsing && catalogRefreshing)) return
        val expected = ++catalogVersion
        val browsingCatalog = browsing
        if (!browsingCatalog && homePlugins.orEmpty().none { it.sourcePin != null }) return
        catalogRefreshing = true
        if (browsing) {
            setRetry(null)
            showCatalogLoading()
        }
        catalogWorker.execute {
            if (!legacyCatalogEnabled || expected != catalogVersion) return@execute
            val errors = mutableListOf<Pair<String?, String>>()
            val installed = runCatching { (homePlugins ?: store.list()).associateBy { it.manifest.id } }
            val installedPlugins = installed.getOrElse { failure ->
                runOnUiThread {
                    finishCatalog(expected, null, listOf(null to errorText(failure, "Could not load installed plugins.")),
                        usingPrevious = false, retryAt = 0L)
                }
                return@execute
            }
            val generations = installedPlugins.mapValues { it.value.installationId }
            val pins = installedPlugins.mapNotNull { (id, plugin) ->
                plugin.sourcePin?.let { id to it }
            }.toMap()
            val sources = runCatching { catalog.sources() }.getOrElse { failure ->
                runOnUiThread {
                    finishCatalog(expected, null, listOf(null to errorText(failure, "Could not load catalogs.")),
                        usingPrevious = false, retryAt = 0L)
                }
                return@execute
            }
            val installedRepositories = pins.values.mapTo(mutableSetOf()) { it.repository.lowercase() }
            var usingPrevious = false
            var retryAt = 0L
            var cachedDiscoveryStale = false
            fun discover(listings: Map<CatalogSource, CatalogListing>, cachedOnly: Boolean): CatalogDiscovery {
                fun <T> lookup(label: String, subject: String, fallback: T, read: ((CatalogHttpBytes) -> Unit) -> T): T {
                    if (expected != catalogVersion) return fallback
                    return runCatching {
                        read { response ->
                            if (cachedOnly) cachedDiscoveryStale = true
                            else {
                                usingPrevious = true
                                errors += label to (response.refreshError ?: "Could not refresh $subject.")
                                retryAt = maxOf(retryAt, response.retryAtMillis ?: 0L)
                            }
                        }
                    }.getOrElse { failure ->
                        if (!cachedOnly) {
                            errors += label to errorText(failure, "Could not verify $subject.")
                            retryAt = maxOf(retryAt, (failure as? CatalogHttpException)?.retryAtMillis ?: 0L)
                        }
                        fallback
                    }
                }
                val candidates = listings.values.flatMap { it.entries }.filter {
                    browsingCatalog || it.release.repository.lowercase() in installedRepositories
                }
                return discoverCatalog(candidates, pins, installedIds = installedPlugins.keys,
                    compare = { comparison ->
                        lookup(comparison.repository, "the release comparison", CatalogCommitRelation.UNKNOWN) {
                            catalog.discoveryCommitRelation(comparison, cachedOnly, it)
                        }
                    }) { entry ->
                    lookup(entry.name, "the plugin manifest", null) { onStale ->
                        catalog.discoveryManifestId(entry, cachedOnly, onStale)
                    }
                }.bindUpdateOffers(generations)
            }
            val cached = mutableMapOf<CatalogSource, CatalogListing>()
            for (source in sources) {
                if (expected != catalogVersion) return@execute
                runCatching { catalog.cachedListing(source) }.getOrNull()?.let { cached[source] = it }
            }
            // Fresh disk chains can finish without network revalidation.
            val revalidating = sources.filterTo(mutableSetOf()) { cached[it]?.stale != false }
            val pendingRevalidations = AtomicInteger(revalidating.size)
            val cachedDiscovery = discover(cached, cachedOnly = true)
            runOnUiThread {
                if (!isCatalogCurrent(expected)) return@runOnUiThread
                if (!browsing) {
                    bindUpdateBadges(cachedDiscovery, pins)
                    return@runOnUiThread
                }
                val scrollY = maxOf(restoredScroll, scroll.scrollY)
                val anchor = captureCatalogAnchor()
                showCachedCatalog(cachedDiscovery, cachedDiscoveryStale || cached.values.any { it.stale })
                restoreListScroll(refreshVersion, scrollY, keepIfClamped = true, anchor = anchor)
                if (pendingRevalidations.get() > 0) {
                    catalogStatus.postDelayed({
                        if (isCatalogCurrent(expected) && catalogRefreshing && pendingRevalidations.get() > 0) {
                            showCatalogStatus("Refreshing…")
                        }
                    }, 250L)
                }
            }
            val results = linkedMapOf<CatalogSource, CatalogListing>()
            for (source in sources) {
                if (expected != catalogVersion) return@execute
                val label = source.url.removePrefix("https://").take(72)
                runCatching { catalog.loadListing(source) }.fold(onSuccess = { listing ->
                    results[source] = listing
                    if (listing.stale) {
                        usingPrevious = true
                        errors += label to (listing.refreshError ?: "Could not refresh the catalog.")
                        retryAt = maxOf(retryAt, listing.retryAtMillis ?: 0L)
                    }
                }, onFailure = { failure ->
                    errors += label to errorText(failure, "Could not refresh the catalog.")
                    retryAt = maxOf(retryAt, (failure as? CatalogHttpException)?.retryAtMillis ?: 0L)
                })
                if (source in revalidating) pendingRevalidations.decrementAndGet()
            }
            val discovery = discover(results, cachedOnly = false)
            runOnUiThread {
                if (!isCatalogCurrent(expected)) return@runOnUiThread
                if (!browsing) bindUpdateBadges(discovery, pins)
                finishCatalog(expected, discovery, errors.distinct(), usingPrevious, retryAt)
            }
        }
    }

    private fun bindUpdateBadges(discovery: CatalogDiscovery, pins: Map<String, GithubReleasePin>) {
        installedCards.values.forEach { card ->
            card.showUpdate(card.pluginId in discovery.updates && card.sourcePin == pins[card.pluginId])
        }
    }

    private fun isCatalogCurrent(expected: Int) = legacyCatalogEnabled && !isDestroyed &&
        mainPresentationActive && expected == catalogVersion

    private fun finishCatalog(
        expected: Int,
        discovery: CatalogDiscovery?,
        errors: List<Pair<String?, String>>,
        usingPrevious: Boolean,
        retryAt: Long,
    ) {
        if (!isCatalogCurrent(expected)) return
        val scrollY = maxOf(restoredScroll, scroll.scrollY)
        val anchor = captureCatalogAnchor()
        catalogRefreshing = false
        if (!browsing) return
        showCatalogListings(discovery, showEmpty = errors.isEmpty())
        if (errors.isEmpty()) showCatalogStatus(null, preservePosition = false)
        else {
            val delay = retryAt - System.currentTimeMillis()
            val feedback = buildList {
                if (usingPrevious) add("Showing previous catalog results.")
                add(catalogErrorText(errors))
                if (delay > 0) {
                    val whenToRetry = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT,
                        resources.configuration.locales[0]).format(Date(retryAt))
                    add("Try again after $whenToRetry.")
                }
            }
            showCatalogStatus(feedback.joinToString("\n"), error = true, preservePosition = false)
            if (delay <= 0) setRetry { refreshCatalog() }
            else catalogStatus.postDelayed({
                if (isCatalogCurrent(expected)) setRetry { refreshCatalog() }
            }, delay)
        }
        restoreListScroll(refreshVersion, scrollY, keepIfClamped = errors.isNotEmpty(), anchor = anchor)
    }

    private fun showCatalogListings(discovery: CatalogDiscovery?, showEmpty: Boolean) {
        val empty = discovery?.showEmpty(showEmpty) == true
        if (shownCatalog == discovery && showingEmpty == empty) return
        shownCatalog = discovery
        showingEmpty = empty
        catalogArtwork.clear()
        entries.removeAllViews()
        if (discovery == null) return
        if (empty) entries.addView(body("No plugins available."), item())
        if (discovery.updates.isNotEmpty()) {
            catalogHeading("Updates available")
            addCatalogGroup(discovery.updates.entries.sortedBy { it.value.name.lowercase() }.map { (id, entry) ->
                entry to discovery.updateOffers.getValue(id)
            })
        }
        if (discovery.available.isNotEmpty()) {
            if (discovery.updates.isNotEmpty()) catalogHeading("Other plugins")
            addCatalogGroup(discovery.available.map { it to null })
        }
    }

    private fun catalogHeading(label: String) {
        entries.addView(body(label).apply { isAccessibilityHeading = true },
            item(8).apply { if (entries.childCount > 0) topMargin = dp(16) })
    }

    private fun addCatalogGroup(display: List<Pair<CatalogEntry, CatalogUpdateOffer?>>) {
        entries.addView(ui.group {
            display.forEachIndexed { index, (entry, offer) ->
                val description = pluginDescription(entry.name, entry.description)?.take(160)
                val open = { startActivity(PluginDetailActivity.catalogIntent(this@MainActivity, entry, offer)) }
                val fallback = getDrawable(catalogPluginIcon(entry))
                val row = pluginListRow(this@MainActivity, ui, 72f).apply {
                    bind(entry.name, description, icon = fallback, onClick = open)
                }
                addRow(row, joinedRowParams(index))
                if (entry.icon.path != null) catalogArtwork.retain(row, entry, description, fallback, open)
            }
        }, item())
        catalogArtwork.restore()
    }

    private fun showCachedCatalog(discovery: CatalogDiscovery, stale: Boolean) {
        // Retire only the first local-read status; retain later refresh/error feedback.
        if (shownCatalog == null) showCatalogStatus(null, preservePosition = false)
        showCatalogListings(discovery, showEmpty = false)
        if (catalogStatus.visibility != View.VISIBLE && stale) {
            showCatalogStatus("Showing previous catalog results.", error = true, preservePosition = false)
        }
    }

    private fun showCatalogLoading() {
        // Use the same shared paragraph/live region as refresh and failure feedback, never a
        // second loading surface over cached results. This runs before any local disk work.
        if (shownCatalog == null) showCatalogStatus("Loading catalog…", preservePosition = false)
    }

    private fun showCatalogStatus(text: String?, error: Boolean = false, preservePosition: Boolean = true) {
        val scrollY = maxOf(restoredScroll, scroll.scrollY)
        val anchor = if (preservePosition) captureCatalogAnchor() else null
        catalogStatus.setText(text.orEmpty())
        catalogStatus.setTextColor(if (error) ui.scheme.error else ui.scheme.ink)
        catalogStatus.visibility = if (text == null) View.GONE else View.VISIBLE
        if (preservePosition) restoreListScroll(refreshVersion, scrollY, keepIfClamped = true, anchor = anchor)
    }

    private fun errorText(failure: Throwable, fallback: String): String =
        uiFailureReason(failure, fallback).lineSequence().first().take(160)

    private fun showAbout() {
        if (!mainPresentationActive || browsing) return
        homeTopBar?.let { showAboutSheet(it, ui.theme) }
    }

    private fun restoreAboutIfReady() {
        val position = restoredAboutScroll ?: return
        val toolbar = homeTopBar ?: return
        if (!mainPresentationActive || browsing || isFinishing || isDestroyed) return
        // The shared header admits opening only after its anchor is attached and focused.
        // Keep the saved offset if a window-focus callback arrives before the anchor is ready.
        if (showAboutSheet(toolbar, ui.theme, position)) restoredAboutScroll = null
    }

    private fun captureCatalogAnchor(): CatalogScrollAnchor<View>? {
        if (!browsing || !entries.isLaidOut || restoredScroll > scroll.scrollY) return null
        val rows = entries.getChildAt(0) ?: return null
        return CatalogScrollAnchor.capture(rows, scroll.scrollY, entries.top, entries.bottom)
    }

    private fun restoreListScroll(expected: Int, y: Int, keepIfClamped: Boolean = false,
        anchor: CatalogScrollAnchor<View>? = null) {
        val revision = ++listScrollRevision
        scroll.doOnLayout {
            if (!isDestroyed && expected == refreshVersion && revision == listScrollRevision) {
                val target = anchor?.restore(entries.getChildAt(0), entries.top) ?: y
                scroll.scrollTo(0, target)
                restoredScroll = if (keepIfClamped && scroll.scrollY < target) target else 0
            }
        }
    }
    private fun setRetry(onClick: (() -> Unit)?) {
        retryHost.removeAllViews()
        if (onClick != null) retryHost.addView(ui.group {
            addRow(ui.settingsRow().apply { bind("Retry", onClick = onClick) }, joinedRowParams(0))
        }, item().apply { topMargin = dp(12) })
    }
    private fun showNotice(text: String) { notice.setText(text.take(8192)); notice.visibility = View.VISIBLE }
    private fun body(text: String) = ui.paragraph(text, NativeTypographyRole.BODY_MEDIUM)
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun item(bottom: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(bottom) }

    override fun onDestroy() {
        if (!contentCreated) {
            installedWorker.shutdownNow()
            catalogWorker.shutdownNow()
            iconWorker.shutdownNow()
            super.onDestroy()
            return
        }
        catalogArtwork.close()
        settingsOwner?.close()
        settingsOwner = null
        if (incidentAlertReadsOwner.isInitialized()) incidentAlertReads.destroy()
        homeTopBar?.closeAbout()
        homeTopBar = null
        stopObservingInstallations()
        root.removeCallbacks(refreshBrowsingCatalog)
        closeInstalledCards()
        owned.asReversed().forEach { it.close() }
        installedWorker.shutdownNow()
        catalogWorker.shutdownNow()
        iconWorker.shutdownNow()
        super.onDestroy()
    }
}

/** Retain catalog row identity while retiring only reconstructible artwork at Activity stop. */
internal class CatalogArtworkOwner(
    private val host: () -> View,
    private val execute: (Runnable) -> Unit,
    private val dispatch: (() -> Unit) -> Unit,
    private val load: (CatalogEntry) -> Drawable?,
) {
    private class Binding(
        val row: NativeSettingsRow,
        val entry: CatalogEntry,
        val description: String?,
        val fallback: Drawable?,
        val open: () -> Unit,
    ) {
        var loaded = false
        var work: FutureTask<Unit>? = null

        // The shared row has no icon-only setter. Preserve every original binding argument,
        // including the exact action instance; never replace the row or its accessory.
        fun publish(icon: Drawable?) = row.bind(entry.name, description, icon = icon, onClick = open)
        fun visible() = row.isAttachedToWindow && row.isShown && row.windowVisibility == View.VISIBLE
    }

    private val bindings = mutableListOf<Binding>()
    private var started = false
    @Volatile private var generation = 0L
    private var visibilityHost: View? = null
    private var visibilityObserver: ViewTreeObserver? = null
    private val visibilityDraw = ViewTreeObserver.OnPreDrawListener {
        stopWaitingForVisibility()
        restore()
        true
    }
    private val visibilityAttachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = waitForVisibility()
        override fun onViewDetachedFromWindow(view: View) {
            visibilityObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(visibilityDraw)
            visibilityObserver = null
        }
    }

    fun retain(row: NativeSettingsRow, entry: CatalogEntry, description: String?, fallback: Drawable?, open: () -> Unit) {
        bindings += Binding(row, entry, description, fallback, open)
    }

    fun start() {
        started = true
        restore()
    }

    // Pause deliberately leaves artwork and read-only publication alive for visible floating UI.
    fun stop() {
        started = false
        cancelLoads()
        bindings.forEach { binding ->
            if (binding.loaded) binding.publish(binding.fallback)
            binding.loaded = false
        }
    }

    fun clear() {
        cancelLoads()
        bindings.clear() // Render/replacement must not retain obsolete rows or their actions.
    }

    fun close() {
        started = false
        clear()
    }

    private fun cancelLoads() {
        ++generation
        stopWaitingForVisibility()
        bindings.forEach { binding ->
            binding.work?.cancel(false)
            binding.work = null
        }
    }

    fun restore() {
        if (!started || bindings.isEmpty()) return
        val root = host()
        if (!root.isAttachedToWindow || !root.isShown || root.windowVisibility != View.VISIBLE) {
            waitForVisibility()
            return
        }
        stopWaitingForVisibility()
        bindings.forEach { binding ->
            if (binding.loaded || binding.work != null || !binding.visible()) return@forEach
            val expected = generation
            lateinit var work: FutureTask<Unit>
            work = FutureTask {
                if (expected == generation) {
                    val icon = runCatching { load(binding.entry) }.getOrNull()
                    if (expected == generation) dispatch {
                        if (expected == generation && binding.work === work) {
                            binding.work = null
                            if (started && icon != null && binding.visible()) {
                                binding.publish(icon)
                                binding.loaded = true
                            } else if (started && icon != null) {
                                waitForVisibility()
                            }
                        }
                    }
                }
                Unit
            }
            binding.work = work
            try {
                execute(work)
            } catch (_: RejectedExecutionException) {
                binding.work = null
                work.cancel(false)
            }
        }
    }

    // One owner-level retry survives start/resume before a hidden window becomes visible.
    // It needs no focus gain and is removed on the next draw, stop, replacement or destruction.
    private fun waitForVisibility() {
        val root = host()
        if (visibilityHost !== root) {
            stopWaitingForVisibility()
            visibilityHost = root
            root.addOnAttachStateChangeListener(visibilityAttachment)
        }
        if (root.isAttachedToWindow && visibilityObserver == null) {
            visibilityObserver = root.viewTreeObserver
            visibilityObserver?.addOnPreDrawListener(visibilityDraw)
        }
    }

    private fun stopWaitingForVisibility() {
        visibilityObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(visibilityDraw)
        visibilityObserver = null
        visibilityHost?.removeOnAttachStateChangeListener(visibilityAttachment)
        visibilityHost = null
    }
}

/** Keep the same point in unchanged results when the status above them changes height. */
internal data class CatalogScrollAnchor<T : Any>(private val rows: T, private val offset: Int) {
    fun restore(currentRows: T?, resultsTop: Int): Int? =
        if (currentRows === rows) (resultsTop + offset).coerceAtLeast(0) else null

    companion object {
        fun <T : Any> capture(rows: T, scrollY: Int, resultsTop: Int, resultsBottom: Int): CatalogScrollAnchor<T>? =
            if (scrollY >= resultsTop && scrollY < resultsBottom) CatalogScrollAnchor(rows, scrollY - resultsTop)
            else null
    }
}
