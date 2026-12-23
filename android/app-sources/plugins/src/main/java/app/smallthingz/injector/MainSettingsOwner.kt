package app.smallthingz.injector

import android.os.Bundle
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import smallthingz.ui.components.configureNativeFocusParking

/** Activity-owned retained presentation; each ordinary Settings visit has its own permission owner. */
internal class MainSettingsOwner(
    private val activity: MainActivity,
    private val ui: InjectorAppearance,
    private val resultHost: SettingsPermissionHost,
    private val root: FrameLayout,
    private val onHomeAdmission: (Boolean) -> Unit,
) : AutoCloseable {
    private val viewport = FrameLayout(activity)
    val home = MainSettingsSurface(activity).apply {
        background = ui.defaults.backdrops.pageBackground(ui.scheme)
    }
    private val settings = MainSettingsSurface(activity).apply {
        background = ui.defaults.backdrops.pageBackground(ui.scheme)
    }
    private var content: SettingsContent? = null
    private var session: SettingsPermissionSession? = null
    private var presentation: SettingsContent.Presentation? = null
    private var themePixelSample: AutoCloseable? = null
    private var started = false
    private var resumed = false
    private var closed = false
    private var restoredScroll = 0
    private var childBack = false
    private var gestureVisit: SettingsPermissionSession? = null
    private lateinit var panels: MainSettingsHost
    private val back = ScreenBackCallback(exitsScreen = { true },
        begin = {
            gestureVisit = session
            childBack = hasNestedBack()
            if (!childBack) panels.beginBack()
        },
        progress = { if (gestureVisit === session && !childBack) panels.progressBack(it) },
        cancel = {
            if (gestureVisit === session && !childBack) panels.cancelBack()
            childBack = false
            gestureVisit = null
        },
        commit = {
            val owner = gestureVisit
            val nestedGesture = childBack
            gestureVisit = null
            childBack = false
            if (owner == null || owner === session) {
                if (nestedGesture || hasNestedBack()) {
                    panels.stopPreview()
                    consumeNestedBack()
                } else requestBack()
            }
        },
        canStart = { !closed && resumed && panels.settingsShown && session != null && root.hasWindowFocus() },
        onPlatformDispatch = activity::claimBackInput
    ).apply { isEnabled = false }
    private val ownerInvalidation = activity.observeBackInvalidation(::retireBack)

    private fun retireBack() {
        back.retireGesture()
        gestureVisit = null
        childBack = false
        panels.stopPreview()
    }
    val settingsShown: Boolean get() = panels.settingsShown
    val homeActive: Boolean get() = panels.homeActive

    init {
        root.addView(viewport, FrameLayout.LayoutParams(-1, -1))
        viewport.addView(settings, FrameLayout.LayoutParams(-1, -1))
        viewport.addView(home, FrameLayout.LayoutParams(-1, -1))
        panels = MainSettingsHost(viewport, home, settings, ::admissionChanged)
        activity.onBackPressedDispatcher.addCallback(activity, back)
    }

    private fun ensureContent(): SettingsContent {
        content?.let { return it }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            configureNativeFocusParking()
        }
        val dialog = if (PluginHost.isHosted(activity)) null else
            ViewModelProvider(activity)[CatalogAddModel::class.java].dialog
        return SettingsContent(activity, ui, column, dialog,
            SettingsPermissionSession.services, SettingsPermissionSession.androidPermissions,
            onBack = ::requestBack,
            onRecovery = { if (panels.settingsActive && presentation?.isActive == true) session?.recover() },
            onRequest = { capability ->
                if (panels.settingsActive && presentation?.isActive == true) session?.requestManually(capability)
            }).also {
            // Constructor compatibility remains active for standalone Settings; retained roots
            // explicitly revoke it before attachment or any asynchronous presentation can run.
            it.setActive(false)
            content = it
            settings.addView(column, FrameLayout.LayoutParams(-1, -1))
        }
    }

    private fun createVisit(saved: Bundle? = null) {
        check(session == null)
        ensureContent()
        val next = SettingsPermissionSession(activity, settings, resultHost,
            savedState = saved, publish = {})
        session = next
        next.setPresentation(null)
        next.initialize()
        if (started) next.onStart()
        if (resumed) next.onResume()
    }

    /** Matching result-owner restoration happens before STARTED/result delivery. */
    fun restore(saved: Bundle?) {
        if (saved == null) return
        restoredScroll = saved.getInt("scroll").coerceAtLeast(0)
        if (saved.getBoolean("open")) {
            createVisit(saved.getBundle("permission_visit"))
            panels.restore(true)
        }
    }

    fun saveState(out: Bundle) {
        out.putBoolean("open", panels.settingsShown)
        out.putInt("scroll", content?.scrollPosition ?: restoredScroll)
        if (panels.settingsShown) session?.let { visit ->
            out.putBundle("permission_visit", Bundle().also(visit::saveState))
        }
    }

    /** False permits the unchanged standalone route when an old result key is still occupied. */
    fun open(): Boolean {
        if (closed || !resumed) return true
        if (panels.settingsShown) return true
        if (!panels.homeActive) return true
        if (!resultHost.canOpenVisit) return false
        createVisit()
        // Bind pending grant observations before revealing the retained surface. The coalesced
        // passive read runs off-main; neither opening nor Back waits for Android grant checks.
        session?.refresh()
        panels.open()
        updateBack()
        return true
    }

    private fun admissionChanged(homeActive: Boolean, settingsActive: Boolean) {
        if (presentation?.isActive == true) restoredScroll = content?.scrollPosition ?: restoredScroll
        if (!settingsActive) {
            themePixelSample?.close()
            // Input is revoked before motion. A visible moving Settings page can still receive
            // current presentation through a new publication-only token, never an old callback.
            session?.setPresentation(null)
            presentation = null
            content?.setActive(false)
        }
        val showing = ::panels.isInitialized && panels.settingsShown
        if (homeActive || (!showing && ::panels.isInitialized)) {
            session?.close()
            session = null
        }
        onHomeAdmission(homeActive)
        if (showing && resumed && !closed) {
            val retained = ensureContent()
            if (presentation?.isActive != true) {
                val token = retained.preparePresentation()
                presentation = token
                // Captured once: no late completion ever retrieves a replacement visit token.
                session?.setPresentation { state ->
                    if (token.isActive) {
                        state.rows.forEach { token.bindCapability(it.capability, it.state, it.busy, it.enabled) }
                        token.showRecovery(state.recovery)
                        token.showNotice(state.notice)
                    }
                }
                retained.restoreScrollPosition(restoredScroll)
                token.refreshSections {}
            }
            if (settingsActive) retained.setActive(true)
        }
        // One bounded debug sample per Light owner, from the opaque visible Settings surface.
        // Keep the closed handle so pause/Back/reopen cannot restart an exhausted observation.
        if (BuildConfig.DEBUG && settingsActive && themePixelSample == null) {
            themePixelSample = SettingsThemeDiagnostic.observeLightWindow(activity, settings, "retained_settings")
        }
        updateBack()
    }

    private fun updateBack() {
        back.isEnabled = !closed && resumed && ::panels.isInitialized && panels.settingsShown
    }

    private fun hasNestedBack(): Boolean = content?.hasOpenPanel == true ||
        ViewCompat.getRootWindowInsets(root)?.isVisible(WindowInsetsCompat.Type.ime()) == true

    private fun consumeNestedBack(): Boolean {
        // Native modal windows own their own Back. Never use this callback to close the route
        // under a sheet, including a predictive gesture that began while its IME was shown.
        if (content?.hasOpenPanel == true) return true
        if (ViewCompat.getRootWindowInsets(root)?.isVisible(WindowInsetsCompat.Type.ime()) == true) {
            ViewCompat.getWindowInsetsController(root)?.hide(WindowInsetsCompat.Type.ime())
            return true
        }
        return false
    }

    private fun requestBack() {
        if (closed || !resumed || !panels.settingsShown || consumeNestedBack()) return
        restoredScroll = content?.scrollPosition ?: restoredScroll
        panels.returnHome()
        updateBack()
    }

    fun onStart() {
        started = true
        session?.onStart()
        prepareStartedSettings()
    }
    fun onResume() {
        resumed = true
        session?.onResume()
        // Show unmeasured grants as Unknown while the returning visit is sampled.
        if (panels.settingsShown) session?.refresh()
        panels.setResumed(true)
        updateBack()
    }
    fun onPause() {
        resumed = false
        restoredScroll = content?.scrollPosition ?: restoredScroll
        session?.setPresentation(null)
        session?.onPause()
        panels.setResumed(false)
        retireBack()
        prepareStartedSettings()
        updateBack()
    }
    // Selected Settings can remain visible behind a floating Activity. Keep only read-only
    // presentation current; discard the token and leave the permission publisher detached.
    private fun prepareStartedSettings() {
        if (started && panels.settingsShown && !closed) content?.preparePresentation()
    }
    fun onStop() {
        started = false
        panels.stop()
        // stop() can deduplicate admission after pause, so retire presentation explicitly.
        content?.setActive(false)
        session?.onStop()
    }
    fun onWindowFocusChanged(hasFocus: Boolean) { session?.onWindowFocusChanged(hasFocus) }

    override fun close() {
        if (closed) return
        closed = true
        ownerInvalidation.close()
        themePixelSample?.close()
        back.remove()
        session?.setPresentation(null)
        session?.close()
        session = null
        panels.close()
        content?.close()
        content = null
    }
}
