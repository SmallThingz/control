package app.smallthingz.injector

import android.app.ActivityOptions
import android.content.Intent
import android.graphics.Bitmap
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.core.view.doOnPreDraw
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import smallthingz.ui.components.NativeThemeMode
import smallthingz.ui.injector.InjectDesign

abstract class InjectorActivity : ComponentActivity() {
    // Admission is sticky for this instance; a denied resume cannot restart its UI owners.
    internal var entryAdmitted = false
        private set
    private var screenCreated = false
    private var screenId = ""
    private var screenSourceId: String? = null
    private var screenHost: FrameLayout? = null
    private var screenMotion: ActivityScreenTransition? = null
    private var entrySnapshot: Bitmap? = null
    private var animateEntry = false
    private var contentMotion = false
    private var finishingScreen = false
    private var screenDisposed = false
    private val route get() = screenMotionRoute(javaClass.name, intent.getBooleanExtra("onboarding", false))
    private var inflatedThemeMode = NativeThemeMode.SYSTEM
    private var inflatedDark = false
    private val themeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var selectedThemeJob: Job? = null
    private var systemNightJob: Job? = null
    private var appearanceConfiguration: Configuration? = null
    private var appearanceInvalidated = false
    private var observingTheme = false
    private var themeRecreationPending = false
    private val statusBarProtection by lazy { InjectDesign.statusBarProtection(this, injectorTheme(this)) }
    private var statusBarHost: View? = null
    private val recreateForTheme = Runnable {
        if (entryAdmitted && observingTheme && !isFinishing && !isDestroyed && needsThemeRecreation()) {
            recreate()
        } else {
            // A rapid selection/rollback may already match this instance again.
            themeRecreationPending = false
        }
    }

    override fun attachBaseContext(newBase: Context) {
        inflatedThemeMode = InjectorThemePreferences.read(newBase)
        val night = InjectorThemePreferences.nightMode(inflatedThemeMode, injectorSystemUiMode(newBase))
        inflatedDark = night == Configuration.UI_MODE_NIGHT_YES
        super.attachBaseContext(newBase)
        // System uses the independent display source when available. Below API32 / on observer
        // failure, leave System resources unpinned so Android can deliver normal night changes.
        if (inflatedThemeMode != NativeThemeMode.SYSTEM ||
            PluginHost.displayNightObserver(newBase) != null) {
            // Override only night resources; density, locale and font scale stay configuration-owned.
            applyOverrideConfiguration(Configuration().apply { uiMode = night })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(if (inflatedDark) smallthingz.ui.R.style.NativeDefaultAmoledHostTheme
            else smallthingz.ui.R.style.NativeDefaultLightHostTheme)
        entryAdmitted = entryAllowed()
        super.onCreate(if (entryAdmitted) savedInstanceState else null)
        if (!entryAdmitted) { super.finish(); return }
        screenCreated = true
        screenId = savedInstanceState?.getString(ScreenMotionSources.ID_STATE) ?: java.util.UUID.randomUUID().toString()
        screenSourceId = intent.getStringExtra(ScreenMotionSources.SOURCE)
        ScreenMotionSources.register(screenId, this)
        entrySnapshot = ScreenMotionSources.take(intent.getStringExtra(ScreenMotionSources.HANDOFF))
        contentMotion = route != null
        animateEntry = contentMotion && savedInstanceState == null
        // Added before screen-specific handlers: file/editor, selection and onboarding Back win.
        onBackPressedDispatcher.addCallback(this, screenBackCallback(::finish) { true }.apply {
            isEnabled = contentMotion
        })
        appearanceConfiguration = Configuration(resources.configuration)
        window.setBackgroundDrawable(InjectDesign.windowBackdrop(injectorColorScheme(this)))
        configureWindowAppearance()
        if (contentMotion) configureScreenWindowTransition()
    }

    private fun entryAllowed(): Boolean = PluginHost.canEnter(this) &&
        !(PluginHost.isHosted(this) && (this is IntegrationsActivity ||
            this is PluginCatalogActivity || this is ControlConsentActivity ||
            this is PermissionsActivity && intent.getBooleanExtra("onboarding", false)))

    private fun recheckEntry(): Boolean {
        if (!entryAdmitted || !entryAllowed()) {
            entryAdmitted = false
            // Denial never waits for the outgoing screen animation.
            super.finish()
            return false
        }
        return true
    }

    /** Internal editors keep Back priority; an Activity-root Back forwards predictive events here. */
    protected fun screenBackCallback(
        onBack: () -> Unit,
        beginInternal: () -> Unit = {},
        progressInternal: (Float) -> Unit = {},
        cancelInternal: () -> Unit = {},
        exitsScreen: () -> Boolean,
    ): OnBackPressedCallback =
        ScreenBackCallback(exitsScreen,
            begin = { screenMotion?.beginBack(::finishScreenNow) },
            progress = { screenMotion?.seekBack(it) },
            cancel = { screenMotion?.cancelBack() },
            commit = { if (!exitsScreen()) screenMotion?.stop(); onBack() },
            beginInternal = { screenMotion?.stop(); beginInternal() },
            progressInternal = progressInternal, cancelInternal = cancelInternal)

    /** Existing Activity stack/lifecycles stay intact; only same-task explicit app launches opt in. */
    override fun startActivity(intent: Intent, options: Bundle?) {
        if (!entryAdmitted) return
        val target = intent.component
        val separateTaskFlags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
            Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP
        val internalRoute = target != null && target.packageName == packageName &&
            screenMotionRoute(target.className, intent.getBooleanExtra("onboarding", false)) != null
        if (!internalRoute || intent.flags and separateTaskFlags != 0 || options != null ||
            !canHandoffOwnScreen()) {
            super.startActivity(intent, options)
            return
        }
        screenMotion?.stop()
        val handoff = ScreenMotionSources.stage(screenId, captureScreen())
        val launch = Intent(intent).putExtra(ScreenMotionSources.SOURCE, screenId)
            .putExtra(ScreenMotionSources.HANDOFF, handoff)
        try {
            super.startActivity(launch, ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle())
            suppressPendingScreenTransition()
        } catch (error: RuntimeException) {
            ScreenMotionSources.clearPending(screenId, this)
            throw error
        }
    }

    override fun setContentView(view: View?) = setContentView(view, ViewGroup.LayoutParams(-1, -1))

    override fun setContentView(view: View?, params: ViewGroup.LayoutParams?) {
        if (!entryAdmitted) return
        screenMotion?.close()
        screenMotion = null
        if (view == null) {
            screenHost = null
            entrySnapshot?.recycle(); entrySnapshot = null
            // Keep Android's null-content contract; never invent a page to animate.
            super.setContentView(view, params)
            return
        }
        val contentParams = params ?: ViewGroup.LayoutParams(-1, -1)
        val host = smallthingz.ui.components.NativePageTransition.InputRoot(this).apply {
            addView(view, FrameLayout.LayoutParams(contentParams.width, contentParams.height))
        }
        screenHost = host
        super.setContentView(host)
        val mode = route
        screenMotion = if (contentMotion && mode != null) ActivityScreenTransition(host, view, mode,
            source = { sourceActivity()?.takeIf { compatibleSource(it, host) }?.captureScreen() },
            panelProgress = if (mode == ScreenMotionRoute.END_PANEL) ::onScreenPanelProgress else null)
            else null
        host.doOnPreDraw {
            val captured = entrySnapshot
            entrySnapshot = null
            if (animateEntry && !screenDisposed && !isFinishing) {
                val usable = sourceActivity()?.let { compatibleSource(it, host) } == true
                if (!usable) captured?.recycle()
                screenMotion?.open(if (usable) captured else null)
            } else captured?.recycle()
            animateEntry = false
        }
    }

    protected open fun onScreenPanelProgress(progress: Float) = Unit

    private fun sourceActivity(): InjectorActivity? = ScreenMotionSources.find(screenSourceId)?.takeIf {
        it !== this && !it.isFinishing && !it.isDestroyed && it.taskId == taskId
    }

    private fun compatibleSource(source: InjectorActivity, host: View): Boolean =
        source.screenHost?.let { it.width == host.width && it.height == host.height } == true &&
            source.inflatedThemeMode == inflatedThemeMode && source.inflatedDark == inflatedDark &&
            source.resources.configuration.uiMode == resources.configuration.uiMode &&
            source.resources.configuration.densityDpi == resources.configuration.densityDpi &&
            source.resources.configuration.layoutDirection == resources.configuration.layoutDirection

    /** Eligibility for an already-authorized launch to copy only this Activity's visible content. */
    private fun canHandoffOwnScreen(): Boolean {
        val host = screenHost ?: return false
        return !screenDisposed && !isFinishing && !isDestroyed && host.isAttachedToWindow &&
            host.isLaidOut && host.isShown && host.windowVisibility == View.VISIBLE &&
            host.width > 0 && host.height > 0
    }

    private fun captureScreen(): Bitmap? {
        if (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 ||
            !android.animation.ValueAnimator.areAnimatorsEnabled()) return null
        return screenHost?.takeIf { it.isAttachedToWindow }?.let(ScreenMotionSources::capture)
    }

    override fun finish() {
        if (finishingScreen || screenDisposed) { super.finish(); return }
        if (screenMotion?.finish(::finishScreenNow) != true) {
            // There is no between-screen presentation before a page exists, or at root Home.
            super.finish()
        }
    }

    private fun finishScreenNow() {
        if (screenDisposed || finishingScreen) return
        finishingScreen = true
        super.finish()
        suppressPendingScreenTransition()
    }

    @Suppress("DEPRECATION")
    private fun suppressPendingScreenTransition() { overridePendingTransition(0, 0) }

    private fun configureScreenWindowTransition() {
        // These affect only system window transitions. All page direction/timing lives in Views,
        // so freeform task transition selection cannot bypass our content-motion owner.
        window.setWindowAnimations(0)
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
    }

    @Suppress("DEPRECATION")
    private fun configureWindowAppearance() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        statusBarProtection.applyWindowAppearance(window)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars =
            !injectorDarkTheme(this)
    }

    override fun onContentChanged() {
        super.onContentChanged()
        if (!entryAdmitted) return
        val host = window.decorView.findViewById<View>(android.R.id.content) ?: return
        if (statusBarHost === host) return
        statusBarHost = host
        host.foreground = host.foreground?.let { LayerDrawable(arrayOf(it, statusBarProtection)) }
            ?: statusBarProtection
        // Observe before each screen's inset handling; keep its padding and consumption unchanged.
        ViewCompat.setOnApplyWindowInsetsListener(host) { _, insets ->
            statusBarProtection.updateInsets(insets)
            insets
        }
        ViewCompat.requestApplyInsets(host)
    }

    override fun onStart() {
        val admitted = recheckEntry()
        super.onStart()
        if (!admitted) return
        observingTheme = true
        selectedThemeJob = PluginHost.themeController(this)?.let { controller ->
            themeScope.launch { controller.state.collect { refreshThemeSelection() } }
        }
        systemNightJob = PluginHost.displayNightObserver(this)?.let { observer ->
            themeScope.launch { observer.dark.collect { refreshThemeSelection() } }
        }
        refreshThemeSelection()
    }

    override fun onPause() {
        if (!screenCreated) { super.onPause(); return }
        animateEntry = false
        entrySnapshot?.recycle(); entrySnapshot = null
        // A committed Back has hidden the page and left only its decorative source image.
        // Keep that presentation while the finishing window is still visible; onStop owns cleanup.
        if (!finishingScreen) screenMotion?.stop()
        super.onPause()
    }

    override fun onStop() {
        if (!screenCreated) { super.onStop(); return }
        screenMotion?.stop()
        entrySnapshot?.recycle(); entrySnapshot = null
        ScreenMotionSources.clearPending(screenId, this)
        observingTheme = false
        selectedThemeJob?.cancel(); selectedThemeJob = null
        systemNightJob?.cancel(); systemNightJob = null
        window.decorView.removeCallbacks(recreateForTheme)
        themeRecreationPending = false
        super.onStop()
    }

    override fun onResume() {
        val admitted = recheckEntry()
        super.onResume()
        if (!admitted) return
        // Resample delivered token resources; deferred platform changes still arrive via the flow.
        PluginHost.displayNightObserver(this)?.resample()
        refreshThemeSelection()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (screenCreated && entryAdmitted) outState.putString(ScreenMotionSources.ID_STATE, screenId)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        entryAdmitted = false
        screenDisposed = true
        screenMotion?.close(); screenMotion = null
        entrySnapshot?.recycle(); entrySnapshot = null
        if (screenCreated) ScreenMotionSources.unregister(screenId, this)
        themeScope.cancel()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        screenMotion?.stop()
        super.onConfigurationChanged(newConfig)
        if (!screenCreated || !entryAdmitted) return
        val previous = appearanceConfiguration
        val changed = previous?.diff(newConfig) ?: 0
        val uiModeTypeChanged = previous != null &&
            ((previous.uiMode xor newConfig.uiMode) and Configuration.UI_MODE_NIGHT_MASK.inv()) != 0
        appearanceConfiguration = Configuration(newConfig)
        // We handle uiMode so the asynchronous starting-window mirror cannot independently
        // relaunch a page already rebuilt for the selected theme. Night changes are judged
        // against the effective selection below; other uiMode types still invalidate the page.
        val appearanceChanges = ActivityInfo.CONFIG_DENSITY or
            ActivityInfo.CONFIG_FONT_SCALE or ActivityInfo.CONFIG_LOCALE or
            ActivityInfo.CONFIG_LAYOUT_DIRECTION or ActivityInfo.CONFIG_COLOR_MODE
        if (uiModeTypeChanged || changed and appearanceChanges != 0) {
            appearanceInvalidated = true
        }
        refreshThemeSelection()
    }

    private fun needsThemeRecreation(): Boolean =
        appearanceInvalidated || InjectorThemePreferences.read(this) != inflatedThemeMode ||
            injectorDarkTheme(this) != inflatedDark

    private fun refreshThemeSelection() {
        if (entryAdmitted && needsThemeRecreation()) requestThemeRecreation()
    }

    private fun requestThemeRecreation() {
        if (!observingTheme || themeRecreationPending || isFinishing || isDestroyed) return
        themeRecreationPending = true
        window.decorView.post(recreateForTheme)
    }
}
