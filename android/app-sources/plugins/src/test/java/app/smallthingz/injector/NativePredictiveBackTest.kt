package app.smallthingz.injector

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.Button
import android.widget.FrameLayout
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.core.view.descendants
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.android.controller.ActivityController
import org.robolectric.util.ReflectionHelpers
import org.robolectric.shadows.ShadowApplication
import smallthingz.ui.components.NativePageTransition
import smallthingz.ui.components.NativeThemeMode
import smallthingz.ui.components.NativeTopBarAction
import smallthingz.ui.injector.InjectMainSettingsMotion

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w360dp-h640dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class NativePredictiveBackTest {
    private fun event(progress: Float) = BackEventCompat(0f, 0f, progress, BackEventCompat.EDGE_LEFT)
    private fun animator(owner: Any): ValueAnimator = ReflectionHelpers.getField(owner, "animator")

    private fun withViewport(scale: Float = 1f, block: (NativePageTransition.InputRoot, FrameLayout) -> Unit) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val outer = NativePageTransition.InputRoot(activity.get())
        val viewport = FrameLayout(activity.get())
        outer.addView(viewport, FrameLayout.LayoutParams(-1, -1))
        activity.get().setContentView(outer)
        activity.visible().windowFocusChanged(true)
        repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)) }
        val attachInfo = ReflectionHelpers.getField<Any>(outer, "mAttachInfo")
        val originalVisibility = viewport.windowVisibility
        val original = ValueAnimator.getDurationScale()
        val setScale = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
            .apply { isAccessible = true }
        try {
            // Robolectric leaves this attached, focused plain Activity window GONE.
            ReflectionHelpers.setField(attachInfo, "mWindowVisibility", View.VISIBLE)
            setScale.invoke(null, scale)
            layout(outer)
            val state = "attached=${viewport.isAttachedToWindow} laidOut=${viewport.isLaidOut} shown=${viewport.isShown} " +
                "focused=${viewport.hasWindowFocus()} window=${viewport.windowVisibility} size=${viewport.width}x${viewport.height} " +
                "scale=${ValueAnimator.getDurationScale()}"
            assertTrue(state, viewport.isAttachedToWindow && viewport.isLaidOut && viewport.isShown &&
                viewport.hasWindowFocus() && viewport.windowVisibility == View.VISIBLE && viewport.width > 0 && viewport.height > 0)
            assertEquals(state, scale, ValueAnimator.getDurationScale(), 0f)
            block(outer, viewport)
        } finally {
            ReflectionHelpers.setField(attachInfo, "mWindowVisibility", originalVisibility)
            setScale.invoke(null, original)
            activity.close()
        }
    }

    private fun layout(view: View) {
        view.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 360, 600)
    }

    private fun saveFrame(content: View, name: String) {
        val path = System.getProperty("native.back.frames") ?: return
        val directory = java.io.File(path).canonicalFile
        assertTrue(directory.isDirectory)
        val bitmap = Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888)
        try {
            content.draw(Canvas(bitmap))
            java.io.File(directory, name).outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }

    @Test fun retainedSettingsRestartKeepsPoseFenceAndFocusUntilCancel() = withViewport { outer, viewport ->
        val home = MainSettingsSurface(viewport.context)
        val settings = MainSettingsSurface(viewport.context)
        viewport.addView(settings)
        viewport.addView(home)
        val button = Button(viewport.context).apply { isFocusableInTouchMode = true }
        settings.addView(button)
        val host = MainSettingsHost(viewport, home, settings) { _, _ -> }
        try {
            host.restore(true)
            host.setResumed(true)
            layout(outer)
            assertTrue(button.requestFocus())
            assertTrue(host.beginBack())
            host.progressBack(.75f)
            host.progressBack(.4f)
            assertEquals(.6f * viewport.height, home.translationY, .01f)
            host.cancelBack()
            layout(outer)
            viewport.viewTreeObserver.dispatchOnPreDraw()
            val motion: InjectMainSettingsMotion = ReflectionHelpers.getField(host, "motion")
            val retired = animator(motion)
            retired.currentPlayTime = 60
            val pose = home.translationY
            assertTrue(pose in 1f..(viewport.height - 1f))
            assertTrue("A new Back can take over the returning Settings panel", host.beginBack())
            assertEquals(pose, home.translationY, .01f)
            retired.end()
            assertFalse(outer.admitsSurfaceInput(settings))
            host.progressBack(.5f)
            assertEquals(pose * .5f, home.translationY, .01f)
            host.cancelBack()
            layout(outer)
            viewport.viewTreeObserver.dispatchOnPreDraw()
            animator(motion).end()
            assertTrue(host.settingsActive && outer.admitsSurfaceInput(settings))
            assertSame(button, settings.findFocus())
        } finally { host.close() }
    }

    @Test fun internalRestartReusesPlaceholderAndShieldFromPresentedPose() = withViewport { outer, viewport ->
        val page = FrameLayout(viewport.context)
        val button = Button(viewport.context).apply { isFocusableInTouchMode = true }
        page.addView(button)
        viewport.addView(page)
        layout(outer)
        val panels = NativePageTransition.Panels(viewport, Gravity.END, pager = true)
        val back = PageBackPreview(viewport, panels, outer)
        try {
            assertTrue(button.requestFocus())
            assertTrue(back.begin(null, page) { fail("Cancelled Back") })
            val placeholder = (0 until viewport.childCount).map(viewport::getChildAt).single { it !== page && !it.isClickable }
            back.progress(.7f)
            back.cancel()
            val retired = animator(panels)
            retired.currentPlayTime = 60
            val pose = page.translationX
            assertTrue(pose in 1f..(viewport.width - 1f))
            assertTrue(back.begin(null, page) { fail("Second Back also cancelled") })
            assertEquals("Restart must take over the visible pose", pose, page.translationX, .01f)
            assertSame(viewport, placeholder.parent)
            retired.end()
            assertFalse(outer.admitsSurfaceInput(button))
            back.progress(.9f)
            back.progress(.2f)
            assertEquals(pose + (viewport.width - pose) * .2f, page.translationX, .01f)
            back.cancel()
            animator(panels).end()
            assertEquals(1, viewport.childCount)
            assertTrue(outer.admitsSurfaceInput(button))
            assertSame(button, page.findFocus())
        } finally { back.close(); panels.close() }
    }

    @Test fun changedSetupOwnerAtSettlementKeepsPageAndReleasesInput() = withViewport { outer, viewport ->
        val first = View(viewport.context).apply { visibility = View.GONE }
        val second = View(viewport.context)
        viewport.addView(first)
        viewport.addView(second)
        layout(outer)
        val panels = NativePageTransition.Panels(viewport, Gravity.END, pager = true)
        val back = PageBackPreview(viewport, panels, outer)
        var eligible = true
        var navigation = 0
        try {
            assertTrue(back.begin(first, second, { eligible }) { navigation++ })
            back.progress(.6f)
            assertTrue(back.commit())
            eligible = false
            animator(panels).end()
            assertEquals(0, navigation)
            assertEquals(View.VISIBLE, second.visibility)
            assertEquals(View.GONE, first.visibility)
            assertEquals(0f, second.translationX, 0f)
            assertTrue(outer.admitsSurfaceInput(second))
        } finally { back.close(); panels.close() }
    }

    @Test fun invalidInternalOwnerIsConsumedBeforeSynchronousMismatchCancellation() = withViewport(0f) { outer, viewport ->
        val first = View(viewport.context).apply { visibility = View.GONE }
        val second = View(viewport.context)
        viewport.addView(first)
        viewport.addView(second)
        layout(outer)
        val panels = NativePageTransition.Panels(viewport)
        val back = PageBackPreview(viewport, panels, outer)
        var eligible = true
        var navigation = 0
        val callback = ScreenBackCallback({ !eligible }, {}, {}, {}, { if (!back.commit()) navigation++ },
            beginInternal = { back.begin(first, second, { eligible }) { navigation++ } },
            progressInternal = back::progress, cancelInternal = back::cancel, captureInternalOwner = back::captureOwner)
        try {
            callback.handleOnBackStarted(event(0f))
            callback.handleOnBackProgressed(event(.8f))
            assertEquals(0f, second.translationY, 0f)
            assertFalse(outer.admitsSurfaceInput(second))
            eligible = false
            callback.handleOnBackPressed()
            assertEquals(0, navigation)
            assertEquals(View.VISIBLE, second.visibility)
            assertTrue(outer.admitsSurfaceInput(second))
            callback.handleOnBackPressed()
            assertEquals(1, navigation)
        } finally { back.close(); panels.close() }
    }

    @Test fun liveRootToDeferredDetailCancelsAndCommitsCurrentDecisionOnce() {
        var exits = true
        val actions = mutableListOf<String>()
        val callback = ScreenBackCallback({ exits }, { actions += "preview" }, {}, { actions += "cancel" },
            { actions += if (exits) "finish" else "defer" })
        callback.handleOnBackStarted(event(0f))
        exits = false
        callback.handleOnBackPressed()
        assertEquals(listOf("preview", "cancel", "defer"), actions)
    }

    @Test fun admissionRunsOnlyOnInvokeAndSettlementAndDenialKeepsOutgoingPage() = withViewport { outer, viewport ->
        val previous = View(viewport.context).apply { visibility = View.GONE }
        val page = View(viewport.context)
        viewport.addView(previous)
        viewport.addView(page)
        layout(outer)
        val panels = NativePageTransition.Panels(viewport)
        val back = PageBackPreview(viewport, panels, outer)
        var allowed = false
        var checks = 0
        var navigations = 0
        val callback = ScreenBackCallback({ false }, {}, {}, {}, { if (!back.commit()) navigations++ },
            beginInternal = {
                back.begin(previous, page, current = { true }, admitCommit = { checks++; allowed }) { navigations++ }
            },
            progressInternal = back::progress, cancelInternal = back::cancel, captureInternalOwner = back::captureOwner)
        fun assertOutgoingAdmitted() {
            assertEquals(0, navigations)
            assertFalse(panels.isRunning)
            assertTrue(outer.admitsSurfaceInput(page))
            assertEquals(View.VISIBLE, page.visibility)
            assertEquals(View.GONE, previous.visibility)
            assertEquals(0f, page.translationY, 0f)
        }
        try {
            callback.handleOnBackStarted(event(0f))
            callback.handleOnBackProgressed(event(.7f))
            callback.handleOnBackProgressed(event(.2f))
            callback.handleOnBackCancelled()
            animator(panels).end()
            assertEquals(0, checks)
            assertOutgoingAdmitted()

            callback.handleOnBackStarted(event(0f))
            callback.handleOnBackProgressed(event(.5f))
            callback.handleOnBackPressed()
            allowed = true
            assertEquals(1, checks)
            assertOutgoingAdmitted()

            callback.handleOnBackStarted(event(0f))
            callback.handleOnBackProgressed(event(.6f))
            callback.handleOnBackPressed()
            val beforeSettlement = checks
            assertTrue(beforeSettlement > 1)
            allowed = false
            animator(panels).end()
            assertEquals(beforeSettlement + 1, checks)
            assertOutgoingAdmitted()
        } finally { back.close(); panels.close() }
    }

    class HostedApplication : Application() {
        override fun onCreate() {
            super.onCreate()
            PluginHost.install(this, { NativeThemeMode.SYSTEM }, { true })
        }
    }

    private class Recorder : OnBackInvokedDispatcher {
        val callbacks = linkedMapOf<OnBackInvokedCallback, Int>()
        val default get() = callbacks.entries.single { it.value == OnBackInvokedDispatcher.PRIORITY_DEFAULT }.key as OnBackAnimationCallback
        override fun registerOnBackInvokedCallback(priority: Int, callback: OnBackInvokedCallback) {
            assertNull(callbacks.put(callback, priority))
        }
        override fun unregisterOnBackInvokedCallback(callback: OnBackInvokedCallback) {
            assertNotNull("Each platform identity is removed once", callbacks.remove(callback))
        }
    }

    @Test fun androidXMissingTerminalAllowsFreshPlatformAndDirectBackButIgnoresRetiredIdentities() {
        val platform = Recorder()
        var ready = true
        val bridge = ScreenBackInput(platform) { ready }
        val dispatcher = OnBackPressedDispatcher()
        dispatcher.setOnBackInvokedDispatcher(bridge)
        var starts = 0
        var cancels = 0
        var commits = 0
        var progress = 0f
        val callback = ScreenBackCallback({ true }, { starts++ }, { progress = it }, { cancels++ },
            { commits++ }, onPlatformDispatch = bridge::claim)
        dispatcher.addCallback(callback)
        val event = BackEvent(0f, 10f, .6f, BackEvent.EDGE_LEFT)
        val first = platform.default
        first.onBackInvoked()
        first.onBackInvoked()
        assertEquals("The first no-start invocation claims its epoch exactly once", 1, commits)
        val missing = platform.default
        assertNotSame(first, missing)
        missing.onBackStarted(event)
        assertEquals(1, starts)
        callback.retireGesture()
        ready = false
        bridge.retire()
        assertTrue(platform.callbacks.isEmpty())
        ready = true
        bridge.rearm()
        val fresh = platform.default
        assertNotSame(missing, fresh)
        fresh.onBackInvoked() // Old platform start never received its terminal.
        assertEquals(2, commits)
        dispatcher.onBackPressed()
        assertEquals(3, commits)
        fresh.onBackInvoked() // Duplicate from the already accepted registration.
        assertEquals(3, commits)
        val cancelled = platform.default
        cancelled.onBackStarted(event)
        missing.onBackCancelled()
        missing.onBackProgressed(event)
        missing.onBackInvoked()
        assertEquals(0f, progress, 0f)
        assertEquals(0, cancels)
        cancelled.onBackProgressed(event)
        assertEquals(.6f, progress, 0f)
        cancelled.onBackCancelled()
        assertEquals(1, cancels)
        cancelled.onBackInvoked()
        assertEquals(3, commits)
        platform.default.onBackInvoked()
        assertEquals(4, commits)
    }

    @Test fun selectionReceivesRealUnfocusedCancelAndOverlayKeepsPlatformPriority() {
        val platform = Recorder()
        var ready = true
        val bridge = ScreenBackInput(platform) { ready }
        val dispatcher = OnBackPressedDispatcher()
        dispatcher.setOnBackInvokedDispatcher(bridge)
        var rootBack = 0
        var selectedBack = 0
        var cancels = 0
        dispatcher.addCallback(ScreenBackCallback({ true }, {}, {}, {}, { rootBack++ }, onPlatformDispatch = bridge::claim))
        val selection = object : OnBackPressedCallback(true) {
            override fun handleOnBackCancelled() { cancels++ }
            override fun handleOnBackPressed() { selectedBack++ }
        }
        dispatcher.addCallback(selection)
        val overlay = OnBackInvokedCallback {}
        bridge.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, overlay)
        assertEquals(OnBackInvokedDispatcher.PRIORITY_OVERLAY, platform.callbacks[overlay])
        val selected = platform.default
        selected.onBackStarted(BackEvent(0f, 4f, 0f, BackEvent.EDGE_LEFT))
        ready = false
        bridge.retire()
        selected.onBackCancelled()
        assertEquals(1, cancels)
        ready = true
        bridge.rearm()
        platform.default.onBackInvoked()
        assertEquals(1, selectedBack)
        assertEquals(0, rootBack)
        selection.isEnabled = false
        platform.default.onBackInvoked()
        assertEquals(1, rootBack)
        bridge.unregisterOnBackInvokedCallback(overlay)
        assertFalse(platform.callbacks.containsKey(overlay))
    }

    @Test fun reentrantInvalidationDrainsAfterAndroidXStartAndHonorsUnregisterDuringCancel() {
        val platform = Recorder()
        val bridge = ScreenBackInput(platform) { true }
        val dispatcher = OnBackPressedDispatcher()
        dispatcher.setOnBackInvokedDispatcher(bridge)
        var commits = 0
        lateinit var callback: ScreenBackCallback
        callback = ScreenBackCallback({ true }, { callback.retireGesture(); bridge.retire() }, {}, {}, { commits++ },
            onPlatformDispatch = bridge::claim)
        dispatcher.addCallback(callback)
        val old = platform.default
        old.onBackStarted(BackEvent(0f, 1f, .2f, BackEvent.EDGE_LEFT))
        assertNotSame(old, platform.default)
        old.onBackInvoked()
        platform.default.onBackInvoked()
        assertEquals(1, commits)
        callback.remove()

        lateinit var raw: OnBackAnimationCallback
        var cancels = 0
        raw = object : OnBackAnimationCallback {
            override fun onBackStarted(backEvent: BackEvent) { bridge.claim(callback) }
            override fun onBackCancelled() { cancels++; bridge.unregisterOnBackInvokedCallback(this) }
            override fun onBackInvoked() { fail("Detached callback was invoked") }
        }
        bridge.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, raw)
        val removed = platform.default
        removed.onBackStarted(BackEvent(0f, 1f, .3f, BackEvent.EDGE_LEFT))
        bridge.retire()
        assertEquals(1, cancels)
        assertTrue(platform.callbacks.isEmpty())
        removed.onBackInvoked()
        bridge.rearm()
        assertTrue(platform.callbacks.isEmpty())
    }

    @Implements(Application::class)
    class MainProcess : ShadowApplication() {
        companion object {
            @JvmStatic @Implementation fun getProcessName(): String = RuntimeEnvironment.getApplication().packageName
        }
    }

    private fun withInstalledMainActivity(block: (ActivityController<MainActivity>) -> Unit) {
        val app = RuntimeEnvironment.getApplication()
        val info = app.applicationInfo
        assertEquals(36, android.os.Build.VERSION.SDK_INT)
        assertEquals(37, info.targetSdkVersion)
        // The library test host has no launcher icon. Supply one like the installed app.
        if (info.icon == 0) info.icon = R.drawable.ic_plugin_generic
        val config = java.util.Properties()
        checkNotNull(javaClass.getResourceAsStream("/com/android/tools/test_config.properties")).use(config::load)
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val manifest = factory.newDocumentBuilder().parse(java.io.File(config.getProperty("android_merged_manifest")))
        val android = "http://schemas.android.com/apk/res/android"
        val application = manifest.getElementsByTagName("application").item(0) as org.w3c.dom.Element
        val activities = application.getElementsByTagName("activity")
        val main = (0 until activities.length).map { activities.item(it) as org.w3c.dom.Element }
            .single { it.getAttributeNS(android, "name") == MainActivity::class.java.name }
        val callbackAttribute = "enableOnBackInvokedCallback"
        if (application.hasAttributeNS(android, callbackAttribute)) {
            assertEquals("true", application.getAttributeNS(android, callbackAttribute))
        } else {
            val flags = Class.forName("com.android.internal.hidden_from_bootclasspath.com.android.window.flags.Flags")
            assertTrue(ReflectionHelpers.callStaticMethod(flags, "predictiveBackDefaultEnableSdk36"))
        }
        if (main.hasAttributeNS(android, callbackAttribute)) {
            assertEquals("true", main.getAttributeNS(android, callbackAttribute))
        }

        // Represent the installed application metadata when Robolectric's legacy parser omits it.
        val original = ReflectionHelpers.callInstanceMethod<Boolean>(info, "isOnBackInvokedCallbackEnabled")
        fun setFlag(value: Boolean) = ReflectionHelpers.callInstanceMethod<Void?>(info, "setEnableOnBackInvokedCallback",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, value))
        try {
            if (!original) setFlag(true)
            Robolectric.buildActivity(MainActivity::class.java).use(block)
        } finally {
            if (!original) setFlag(original)
        }
    }

    @Test
    @Config(application = HostedApplication::class, shadows = [MainProcess::class], instrumentedPackages = ["smallthingz.ui.platform"])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun retainedSettingsOwnerReleasesParentForImeAndDiscardsPausedGesture() = withInstalledMainActivity { controller ->
        val activity = controller.create().get()
        assertTrue(activity.entryAdmitted)
        var ime = false
        val root = object : FrameLayout(activity) {
            override fun getRootWindowInsets(): WindowInsets? = if (ime) {
                WindowInsets.Builder().setVisible(WindowInsets.Type.ime(), true).build()
            } else super.getRootWindowInsets()
        }
        val outer = activity.findViewById<FrameLayout>(android.R.id.content).getChildAt(0) as NativePageTransition.InputRoot
        outer.addView(root, FrameLayout.LayoutParams(-1, -1))
        val owner = MainSettingsOwner(activity, InjectorAppearance(activity), SettingsPermissionHost(activity), root) { }
        val back: OnBackPressedCallback = ReflectionHelpers.getField(owner, "back")
        val panels: MainSettingsHost = ReflectionHelpers.getField(owner, "panels")
        val scale = ValueAnimator.getDurationScale()
        val setScale = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
            .apply { isAccessible = true }
        try {
            controller.start().resume().visible().windowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idle()
            owner.onStart()
            owner.onResume()
            setScale.invoke(null, 0f)
            assertTrue(owner.open())
            layout(outer)
            outer.viewTreeObserver.dispatchOnPreDraw()
            assertTrue(panels.settingsActive)
            setScale.invoke(null, 1f)
            back.handleOnBackStarted(event(0f))
            back.handleOnBackProgressed(event(.6f))
            assertFalse(outer.admitsSurfaceInput(root))
            ime = true
            back.handleOnBackPressed()
            assertTrue(panels.settingsActive)
            assertTrue(outer.admitsSurfaceInput(root))
            ime = false
            back.handleOnBackStarted(event(0f))
            owner.onPause()
            owner.onResume()
            back.handleOnBackPressed()
            assertTrue("A late invoke belongs to the paused gesture", panels.settingsActive)
            owner.onPause()
            owner.onStop()
            owner.close()
            outer.removeView(root)

            fun platformBack(): OnBackAnimationCallback {
                val viewRoot: Any = ReflectionHelpers.callInstanceMethod(activity.window.decorView, "getViewRootImpl")
                val dispatcher: Any = ReflectionHelpers.callInstanceMethod(viewRoot, "getOnBackInvokedDispatcher")
                val top: Any? = ReflectionHelpers.callInstanceMethod(dispatcher, "getTopCallback")
                if (top is OnBackAnimationCallback) {
                    assertEquals(true, dispatcher.javaClass.getDeclaredMethod("isOnBackInvokedCallbackEnabled")
                        .apply { isAccessible = true }.invoke(dispatcher))
                    return top
                }
                fun id(value: Any?) = value?.let { "${it.javaClass.name}@${System.identityHashCode(it)}" }
                fun field(owner: Any?, name: String): Any? =
                    owner?.let { runCatching { ReflectionHelpers.getField<Any?>(it, name) }.getOrNull() }
                val bridge = activity.onBackInvokedDispatcher
                val proxy = field(bridge, "platform")
                val registrations = field(bridge, "registrations") as? Map<*, *>
                val callbacks = field(dispatcher, "mAllCallbacks") as? Map<*, *>
                val info = field(activity, "mActivityInfo")
                fun enabled(owner: Any?) = owner?.let {
                    runCatching { ReflectionHelpers.callInstanceMethod<Boolean>(it, "isOnBackInvokedCallbackEnabled") }.getOrNull()
                }
                fun contextEnabled(context: android.content.Context) = runCatching {
                    dispatcher.javaClass.getDeclaredMethod("isOnBackInvokedCallbackEnabled", android.content.Context::class.java)
                        .apply { isAccessible = true }.invoke(null, context)
                }.getOrNull()
                val feature = runCatching { ReflectionHelpers.getStaticField<Boolean>(dispatcher.javaClass, "ENABLE_PREDICTIVE_BACK") }.getOrNull()
                throw AssertionError("Expected window Back animation callback. top=${id(top)} activity=${id(activity)} window=${id(activity.window)} " +
                    "viewRoot=${id(viewRoot)} rootDispatcher=${id(dispatcher)} feature=$feature " +
                    "proxy=${id(proxy)} actual=${id(field(proxy, "mActualDispatcher"))} " +
                    "registered=${registrations?.map { (raw, entry) -> listOf(id(raw), field(entry, "requested"), id(field(entry, "epoch"))) }} " +
                    "windowCallbacks=${callbacks?.map { (callback, priority) -> id(callback) to priority }} " +
                    "activityEnabled=${contextEnabled(activity)} appEnabled=${contextEnabled(activity.application)} " +
                    "activityInfoFlag=${enabled(info)} appInfoFlag=${enabled(activity.applicationInfo)} target=${activity.applicationInfo.targetSdkVersion} " +
                    "resumed=${field(activity, "backResumed")} admitted=${activity.entryAdmitted} " +
                    "focused=${outer.hasWindowFocus()} attached=${outer.isAttachedToWindow}")
            }
            val realOwner: MainSettingsOwner = ReflectionHelpers.getField(activity, "settingsOwner")
            val realHost: MainSettingsHost = ReflectionHelpers.getField(realOwner, "panels")
            setScale.invoke(null, 0f)
            assertTrue(realOwner.open())
            layout(outer)
            outer.viewTreeObserver.dispatchOnPreDraw()
            assertTrue(realHost.settingsActive)
            val control = realHost.settings.descendants.filterIsInstance<NativeTopBarAction>().first().accessibilityAction
            assertTrue(control.requestFocusFromTouch())
            fun frame(name: String, homeFraction: Float, admitted: Boolean) {
                val expected = homeFraction * realHost.settings.height
                val focus = outer.findFocus()
                assertEquals(expected, realHost.home.translationY, .01f)
                assertEquals(admitted, outer.admitsSurfaceInput(control))
                saveFrame(outer, name)
                assertEquals(expected, realHost.home.translationY, .01f)
                assertEquals(admitted, outer.admitsSurfaceInput(control))
                assertSame(focus, outer.findFocus())
            }
            setScale.invoke(null, 1f)
            val gesture = platformBack()
            gesture.onBackStarted(BackEvent(0f, 40f, 0f, BackEvent.EDGE_LEFT))
            gesture.onBackProgressed(BackEvent(0f, 40f, .7f, BackEvent.EDGE_LEFT))
            frame("settings-back-70.png", .3f, false)
            gesture.onBackProgressed(BackEvent(0f, 40f, .3f, BackEvent.EDGE_LEFT))
            frame("settings-back-30.png", .7f, false)
            gesture.onBackCancelled()
            layout(outer)
            outer.viewTreeObserver.dispatchOnPreDraw()
            animator(ReflectionHelpers.getField<InjectMainSettingsMotion>(realHost, "motion")).end()
            assertSame(control, realHost.settings.findFocus())
            frame("settings-back-cancelled.png", 1f, true)
            val oldPlatform = platformBack()
            val event = BackEvent(0f, 40f, .5f, BackEvent.EDGE_LEFT)
            oldPlatform.onBackStarted(event)
            oldPlatform.onBackProgressed(event)
            assertFalse(outer.admitsSurfaceInput(control))
            controller.pause()
            assertTrue(outer.admitsSurfaceInput(control))
            controller.resume().visible().windowFocusChanged(true)
            val freshPlatform = platformBack()
            assertNotSame(oldPlatform, freshPlatform)
            setScale.invoke(null, 0f)
            freshPlatform.onBackInvoked()
            assertTrue("Fresh platform no-start Back closes the current visit", realOwner.homeActive)
            oldPlatform.onBackInvoked()
            assertFalse(activity.isFinishing)
        } finally {
            if (root.parent === outer) {
                owner.onPause()
                owner.onStop()
                owner.close()
            }
            setScale.invoke(null, scale)
        }
    }
}
