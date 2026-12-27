package dev.aicore.app.phone.qa

import android.animation.ValueAnimator
import android.app.Activity
import android.app.NotificationManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.system.Os
import android.system.OsConstants
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.aicore.app.R
import dev.aicore.app.phone.AgentRequests
import dev.aicore.app.phone.PhoneActivity
import dev.aicore.app.phone.PhoneMcpProviderSettings
import dev.aicore.app.phone.PhonePermissionCard
import dev.aicore.app.phone.PhonePermissionRows
import dev.aicore.app.phone.PhonePermissionScreen
import dev.aicore.app.phone.PhoneStyle
import dev.aicore.app.phone.PhoneTheme
import dev.aicore.app.phone.RetainedSettingsIntegrationConsent
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativePermissionRow
import smallthingz.ui.components.NativeThemeMode
import smallthingz.ui.components.NativeAdaptiveThemeSelector
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeThemeSelector
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.components.NativeToolbarActionTone
import smallthingz.ui.controls.textSurfaceForeground
import smallthingz.ui.graphics.NoiseDrawable
import smallthingz.ui.reverb.*
import smallthingz.ui.reverb.settings.ReverbSettingsPermissionReviewRow
import smallthingz.ui.text.view.ParagraphView
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Actual PhoneActivity routes/theme transaction; synthetic permission component evidence is
 * explicitly separated below. No editor inspection, private reflection, shell or global input.
 * Requires control-major-ui-regression-v2: one owned Activity, zero recreation tickets.
 * Preview, normal Undo and normal Apply retain that Activity; presentation Views may rebind.
 * Exact-original restoration is certified only on success. Failures report durable restoration
 * debt without claiming preservation: no recovery write, retry or fourth Apply.
 * Fixture finally blocks close only temporary components; the runner owns Activity cleanup.
 */
@RunWith(AndroidJUnit4::class)
class ControlMajorUiRegressionTest {
    private val artworkExport = ControlArtworkExport()
    private val runner: ControlPhysicalRunner
        get() = InstrumentationRegistry.getInstrumentation() as? ControlPhysicalRunner
            ?: error("Exact physical QA runner required")

    @Test
    fun launcherDockRoutesAndThemePreviewApplyRestoreInPlace() {
        val r = runner
        var campaignFailure: Throwable? = null
        var capturedOriginal: NativeThemeMode? = null
        var lastVerifiedCurrent: NativeThemeMode? = null
        var normalRestoreVerified = false
        var campaignSucceeded = false
        var themeEditAttempted = false
        var applyActionAttempted = false
        var capturedEffectiveNight: Int? = null
        val artworkFailures = ControlArtworkFailureDeferral()
        val completedStages = ArrayList<String>()
        try {
            val current = r.launch()
            await("initial owned PhoneActivity ready") {
                r.readyActivity() === current && frame(current).isLaidOut
            }
            val original = main {
                assertTrue(current is PhoneActivity)
                PhoneTheme.mode(current)
            }
            capturedOriginal = original
            // Application resources have not received PhoneTheme.wrap's Activity-only override.
            val originalSystemNight = main { night(current.applicationContext.resources.configuration) }
            val originalEffectiveNight = expectedNight(original, originalSystemNight)
            capturedEffectiveNight = originalEffectiveNight
            val nonce = main { requireNotNull(r.taskNonce(current)) }
            val task = main { current.taskId }
            val ownerFrame = main { frame(current) }
            main {
                assertTrue(nonce.isNotEmpty())
                assertCommitted(current, original, originalEffectiveNight)
                lastVerifiedCurrent = original
                // Detached synthetic contract; the live artwork predicates below remain exact.
                ControlLauncherRasterHistoryFixture.verify(current)
                completedStages.add("synthetic_raster_and_failure_retention_controls")
                assertLauncherIdentity(current) { failure ->
                    artworkFailures.retain(failure)
                    completedStages.add("initial_artwork_failed")
                }
                assertHomeDock(current)
                completedStages.add("initial_identity_geometry_and_home")
            }

            openSettings(current)
            main { assertEqualSettingsRoute(current) }
            backHome(current)
            openSettings(current)
            completedStages.add("settings_home_settings_round_trip")

            val visits = listOf(NativeThemeMode.LIGHT, NativeThemeMode.DARK, NativeThemeMode.SYSTEM)
                .filter { it != original } + original
            assertEquals(3, visits.size)
            var applies = 0
            for (mode in visits) {
                // No pre-existing dirty draft is admitted; only the Theme selector is edited.
                await("normal Settings clean and theme editable") {
                    assertSame("Campaign lost its admitted owner", current, r.readyActivity())
                    selector(current).acceptsNativeInput &&
                        !action(settingsHeader(current), current.getString(R.string.rc_settings_apply)).isEnabled
                }
                val saved = main { PhoneTheme.mode(current) }
                val savedNight = expectedNight(saved, originalSystemNight)
                awaitPresented(current, savedNight)
                val before = main { appearance(current) }
                main {
                    assertNotEquals(saved, mode)
                    assertOwnedInPlace(current, task, nonce, originalSystemNight, ownerFrame)
                }
                // A semantic request can replace every presentation View. Helpers reacquire them.
                themeEditAttempted = true // Conservative debt even if semantic dispatch fails.
                selectTheme(current, mode)
                awaitPresented(current, expectedNight(mode, originalSystemNight))
                main {
                    assertOwnedInPlace(current, task, nonce, originalSystemNight, ownerFrame)
                    assertSelected(current, mode)
                    assertEquals("Preview must not persist", saved, PhoneTheme.mode(current))
                    assertPresented(current, expectedNight(mode, originalSystemNight))
                    completedStages.add("preview_${mode.name}_in_place_verified")
                    click(current, action(settingsHeader(current), current.getString(R.string.rc_settings_undo)))
                }
                awaitPresented(current, savedNight)
                await("Undo restores clean Settings in place") {
                    assertSame("Undo lost its admitted owner", current, r.readyActivity())
                    selector(current).acceptsNativeInput &&
                        !action(settingsHeader(current), current.getString(R.string.rc_settings_apply)).isEnabled
                }
                main {
                    assertOwnedInPlace(current, task, nonce, originalSystemNight, ownerFrame)
                    assertSelected(current, saved)
                    assertCommitted(current, saved, savedNight)
                    assertEquals("Undo restores actual prior appearance", before, appearance(current))
                    completedStages.add("undo_${mode.name}_in_place_verified")
                }
                // Undo is deliberately global, so this campaign admitted no unrelated dirty draft.
                selectTheme(current, mode)
                awaitPresented(current, expectedNight(mode, originalSystemNight))
                await("normal Apply enabled for theme-only preview") {
                    assertSame("Preview lost its admitted owner", current, r.readyActivity())
                    action(settingsHeader(current), current.getString(R.string.rc_settings_apply)).isEnabled
                }
                main {
                    assertOwnedInPlace(current, task, nonce, originalSystemNight, ownerFrame)
                    assertEquals("Reselected preview must not persist", saved, PhoneTheme.mode(current))
                    assertSelected(current, mode)
                    assertPresented(current, expectedNight(mode, originalSystemNight))
                    val apply = action(settingsHeader(current), current.getString(R.string.rc_settings_apply))
                    assertClickable(current, apply)
                    applyActionAttempted = true
                    assertTrue("Normal Apply accessibility action", apply.performAccessibilityAction(
                        AccessibilityNodeInfo.ACTION_CLICK, null))
                    applies++
                }
                await("Apply persists and returns HOME on the same owner") {
                    assertSame("Apply lost its admitted owner", current, r.readyActivity())
                    PhoneTheme.mode(current) == mode &&
                        productHeader(current).isShown && frame(current).isLaidOut && !frame(current).isTransitionRunning
                }
                awaitPresented(current, expectedNight(mode, originalSystemNight))
                main {
                    assertOwnedInPlace(current, task, nonce, originalSystemNight, ownerFrame)
                    assertCommitted(current, mode, expectedNight(mode, originalSystemNight))
                    lastVerifiedCurrent = mode
                    assertHomeDock(current)
                    assertSettled(frame(current))
                }
                openSettings(current)
                awaitPresented(current, expectedNight(mode, originalSystemNight))
                main {
                    assertOwnedInPlace(current, task, nonce, originalSystemNight, ownerFrame)
                    assertSelected(current, mode)
                    assertFalse(action(settingsHeader(current), current.getString(R.string.rc_settings_apply)).isEnabled)
                    assertEqualSettingsRoute(current)
                    completedStages.add("apply_${applies}_in_place_and_settings_verified")
                }
            }
            main {
                assertEquals(3, applies)
                assertOwnedInPlace(current, task, nonce, originalSystemNight, ownerFrame)
                assertCommitted(current, original, originalEffectiveNight)
                assertSelected(current, original)
                assertFalse(action(settingsHeader(current), current.getString(R.string.rc_settings_apply)).isEnabled)
                normalRestoreVerified = true
                completedStages.add("original_presented_and_committed_mode_verified_three_applies_one_owner")
            }
            backHome(current)
            checkIntegrationDraftWhileDiscoveryLoads(current)
            checkPermissionComponentEvidence(current)
            completedStages.add("synthetic_permission_component")
            checkDetachedFrameInsets(current)
            completedStages.add("detached_frame_insets")
            checkDetachedBrowserPreview(current)
            completedStages.add("detached_browser_preview")
            ControlSelectionVisibilityFixture(r, current).verify()
            completedStages.add("attached_selection_visibility_and_retirement")
            main {
                assertOwnedInPlace(current, task, nonce, originalSystemNight, ownerFrame)
                assertCommitted(current, original, originalEffectiveNight)
                assertLauncherIdentity(current) { failure ->
                    artworkFailures.retain(failure)
                    completedStages.add("restored_artwork_failed")
                }
                completedStages.add("restored_identity_geometry")
            }
            artworkFailures.finish() // Either artwork failure still fails the entire JUnit method.
            campaignSucceeded = true
        } catch (failure: Throwable) {
            artworkFailures.attachTo(failure)
            try {
                val detail = StringBuilder("Major UI completed stages (not campaign acceptance): ")
                var firstStage = true
                for (stage in completedStages) {
                    if (!firstStage) detail.append(',')
                    detail.append(stage)
                    firstStage = false
                }
                failure.addSuppressed(AssertionError(detail.toString()))
            } catch (_: Throwable) { /* Diagnostic allocation must not mask the primary failure. */ }
            val reported = AssertionError("Major UI campaign failed; original-theme restoration is not certified. " +
                "See restoration debt and hold for a fresh safe normal-UI reconciliation; no recovery Apply is attempted.", failure)
            campaignFailure = reported
            throw reported
        } finally {
            var finalizationFailure = campaignFailure
            fun retainFailure(failure: Throwable) {
                val primary = finalizationFailure
                if (primary == null) finalizationFailure = failure else primary.addSuppressed(failure)
            }
            try {
                val evidence = restorationEvidence(capturedOriginal, lastVerifiedCurrent, normalRestoreVerified,
                    campaignSucceeded, themeEditAttempted, applyActionAttempted, capturedEffectiveNight)
                val required = evidence.getBoolean("restoration_required")
                if (required && finalizationFailure == null) retainFailure(AssertionError(
                    "Theme restoration is unverified: root must hold for a fresh safe normal-UI restore"))
                // phase sends status only. Attempt durable results and status independently.
                try { r.addResults(evidence) } catch (failure: Throwable) { retainFailure(failure) }
                try { r.phase(if (required) "major_ui_theme_restoration_required" else
                    "major_ui_theme_restoration", evidence) } catch (failure: Throwable) { retainFailure(failure) }
            } catch (failure: Throwable) { retainFailure(failure) }
            finally {
                // Runner owns Activity cleanup; perform it even if reporting fails, before testFinished.
                try { r.finishOwnedActivities() } catch (failure: Throwable) { retainFailure(failure) }
            }
            // Same-UID export only after restoration reporting and attempted owned cleanup.
            try { artworkExport.export(r) } catch (failure: Throwable) { retainFailure(failure) }
            // Never mask the original campaign failure with a reporting/cleanup failure.
            if (campaignFailure == null) finalizationFailure?.let { throw it }
        }
    }

    /** Reads only a presently ready positive owner, before runner cleanup. UNKNOWN is never SYSTEM. */
    private fun restorationEvidence(original: NativeThemeMode?, lastVerified: NativeThemeMode?,
        restored: Boolean, succeeded: Boolean, edited: Boolean, applyAttempted: Boolean,
        originalEffectiveNight: Int?): Bundle {
        var current: NativeThemeMode? = null
        var originalPresentationVerified = false
        var observation = "NO_READY_OWNED_ACTIVITY"
        try {
            main {
                val owner = runner.readyActivity()
                if (owner is PhoneActivity) {
                    current = PhoneTheme.mode(owner)
                    if (originalEffectiveNight != null) {
                        assertPresented(owner, originalEffectiveNight)
                        originalPresentationVerified = true
                    }
                    observation = "READY_OWNED_ACTIVITY"
                }
            }
        } catch (_: Throwable) {
            current = null
            observation = "OWNERSHIP_OR_MODE_OBSERVATION_FAILED"
        }
        val required = (edited || applyAttempted) &&
            (!succeeded || !restored || original == null || current == null || current != original ||
                !originalPresentationVerified)
        return Bundle().apply {
            putString("original_choice", original?.name ?: "UNKNOWN")
            putString("current_choice", current?.name ?: "UNKNOWN")
            putString("last_verified_current_choice", lastVerified?.name ?: "UNKNOWN")
            putString("current_observation", observation)
            putBoolean("original_observed", original != null)
            putBoolean("normal_restore_verified", restored)
            putBoolean("campaign_body_succeeded", succeeded)
            putBoolean("theme_edit_attempted", edited)
            putBoolean("apply_ticket_attempted", false)
            putBoolean("apply_action_attempted", applyAttempted)
            putBoolean("original_presentation_verified", originalPresentationVerified)
            putString("theme_test_contract", "control-major-ui-regression-v2")
            putBoolean("restoration_required", required)
            putBoolean("root_fresh_safe_restore_hold", required)
            putString("restoration_action", if (required) "HOLD_FOR_ROOT_FRESH_SAFE_NORMAL_UI_RESTORE" else
                if (succeeded && restored && current == original) "ORIGINAL_VERIFIED" else "NO_EDIT_ATTEMPTED")
        }
    }

    private fun openSettings(activity: Activity) {
        await("HOME Settings action ready") {
            runner.readyActivity() === activity && productHeader(activity).isShown &&
                action(productHeader(activity), activity.getString(R.string.rc_settings_title)).isEnabled
        }
        main {
            click(activity, action(productHeader(activity), activity.getString(R.string.rc_settings_title)))
            if (!ValueAnimator.areAnimatorsEnabled()) assertSettled(frame(activity))
        }
        await("SETTINGS route settled") {
            settingsHeader(activity).isShown && selector(activity).isShown && !frame(activity).isTransitionRunning
        }
        main {
            assertSame(activity, runner.readyActivity())
            assertFalse(productHeader(activity).isShown)
            assertSettled(frame(activity))
            assertEquals(View.GONE, frame(activity).primaryActionDock.visibility)
            assertClickable(activity, action(settingsHeader(activity), activity.getString(R.string.rc_back_to_control)))
        }
    }

    private fun backHome(activity: Activity) {
        main { click(activity, action(settingsHeader(activity), activity.getString(R.string.rc_back_to_control))) }
        await("HOME route settled") { productHeader(activity).isShown && !frame(activity).isTransitionRunning }
        main {
            assertFalse(settingsHeader(activity).isShown)
            assertSettled(frame(activity))
            assertHomeDock(activity)
            assertClickable(activity, action(productHeader(activity), activity.getString(R.string.rc_settings_title)))
        }
    }

    private fun checkIntegrationDraftWhileDiscoveryLoads(activity: Activity) = main {
        PhoneMcpProviderSettings(
            activity, PhoneStyle(activity),
            consentWorker = { throw AssertionError("Unexpected consent work while discovery is loading") },
            available = { true }, canEdit = { true }, onChanged = {},
            onDraftEdited = {}, onFeedback = {},
        ).use { providers ->
            // Discovery posts to this same UI thread, so the result cannot arrive within this block.
            providers.refresh()
            assertFalse(providers.readyForDraftApply)
            assertFalse(providers.hasDraft)
            var verified: Map<String, String?>? = null
            providers.verifyDraft { verified = it }
            assertEquals(emptyMap<String, String?>(), verified)

            val pending = RetainedSettingsIntegrationConsent(mapOf("synthetic-provider" to false), emptyMap())
            providers.restoreDraft(pending)
            assertTrue(providers.hasDraft)
            assertFalse(providers.readyForDraftApply)
            providers.verifyDraft { verified = it }
            assertNull(verified)
            assertEquals(pending, providers.retainDraft())
        }
    }

    private fun assertEqualSettingsRoute(activity: Activity) {
        val frame = frame(activity)
        val back = action(settingsHeader(activity), activity.getString(R.string.rc_back_to_control))
        frame.transitionTo("SETTINGS") // Actual host uses this public key after normal navigation.
        assertSettled(frame)
        assertSame(back, action(settingsHeader(activity), activity.getString(R.string.rc_back_to_control)))
        assertClickable(activity, back)
    }

    private fun assertSettled(frame: ReverbControlScreenFrame) {
        assertFalse(frame.isTransitionRunning)
        assertEquals(1f, frame.content.alpha, 0f)
        assertEquals(0f, frame.content.translationY, 0f)
        assertTrue(frame.content.isEnabled)
        assertNotEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, frame.content.importantForAccessibility)
    }

    private fun assertHomeDock(activity: Activity) {
        val frame = frame(activity)
        val dock = frame.primaryActionDock
        assertTrue(dock.isShown && dock.isAttachedToWindow)
        val dockBounds = relativeBounds(frame, dock)
        assertEquals(frame.height - frame.browserSafeInsets.bottom, dockBounds.bottom)
        assertEquals(frame.paddingLeft, dockBounds.left)
        assertEquals(frame.width - frame.paddingRight, dockBounds.right)
        val scroll = views(frame.content).first { it.isShown && (it is ScrollView || it is android.widget.ListView) }
        val scrollLocation = IntArray(2)
        val frameLocation = IntArray(2)
        scroll.getLocationInWindow(scrollLocation)
        frame.getLocationInWindow(frameLocation)
        assertEquals("The Home viewport extends behind the primary action to the window bottom",
            frameLocation[1] + frame.height, scrollLocation[1] + scroll.height)
        // The container still spans the safe frame; only the painted/clickable action is inset.
        assertDockActionInsets(dock)
        assertEquals(28f * activity.resources.displayMetrics.density, dock.topCornerRadiusPx, 0.01f)
        assertEquals(dock.height - dock.safeBottomInset, dock.action.bottom)
        assertEquals(0, dock.action.top)
        assertTrue(dock.action.height >= dock.minimumActionHeightPx)
        val node = requiredNode(dock.action)
        try { assertTrue(node.isClickable); assertTrue(node.isVisibleToUser) } finally { node.recycle() }
    }

    /** Both callers consume side safe-insets outside this dock; the shared design gutter remains. */
    private fun assertDockActionInsets(dock: ReverbBottomActionDock) {
        val gutter = dp(dock, ReverbDesign.appearance.settingsSelectors.retentionSection.sideInsetDp)
        assertTrue("Shared Settings gutter must be nonzero", gutter > 0)
        assertTrue("Qualified fixture must leave positive action width", dock.width > 2 * gutter)
        assertEquals("Action begins after one shared gutter", gutter, dock.action.left)
        assertEquals("Action ends before one shared gutter", dock.width - gutter, dock.action.right)
        assertEquals(dock.width - 2 * gutter, dock.action.width)
    }

    private data class Foreground(val tint: Int, val expectedTint: Int, val underlay: Long) {
        val ink get() = textSurfaceForeground(underlay, tint)
    }
    private data class Appearance(val night: Int, val surface: Long, val foreground: Foreground)

    private fun appearance(activity: Activity): Appearance {
        val night = night(activity.resources.configuration)
        val theme = ReverbDesign.theme(activity, night == Configuration.UI_MODE_NIGHT_YES)
        return Appearance(night, (frame(activity).background as NoiseDrawable).paintedTextSurface,
            foreground(activity, theme))
    }

    private fun foreground(activity: Activity, theme: ReverbTheme): Foreground {
        val header = settingsHeader(activity)
        if (!header.isShown) {
            val button = action(productHeader(activity), activity.getString(R.string.rc_settings_title))
                as NativeMaterialButtonView
            assertClickable(activity, button)
            val surface = generateSequence(button.parent as? View) { it.parent as? View }
                .filterIsInstance<NativeGroupLayout>().first()
            // Bind an independent shared ICON to the expected theme. The material renderer applies
            // its grain/contrast rule before publishing the glyph tint, including on a transparent fill.
            var expected: Int? = null
            val probe = object : ColorDrawable() {
                override fun setTint(tintColor: Int) { expected = tintColor }
            }
            ReverbApplicationWidgets(activity, theme).icon(probe, "") {}.close()
            return Foreground(settingsGlyphTint(button), checkNotNull(expected), surface.paintedTextSurface)
        }
        val labels = setOf(activity.getString(R.string.rc_back_to_control), activity.getString(R.string.rc_settings_undo))
        val semantic = views(header).filter { view ->
            if (!view.isClickable || !visible(view)) false else {
                val node = requiredNode(view)
                try { labels.any { node.text?.toString() == it || node.contentDescription?.toString() == it } }
                finally { node.recycle() }
            }
        }.single()
        val control = views(header).filterIsInstance<ReverbToolbarActionView>()
            .single { it.accessibilityAction === semantic }
        assertClickable(activity, semantic)
        assertTrue(control.visual.isAttachedToWindow && visible(control.visual))
        return Foreground(control.sampledIconTint,
            ReverbDesign.appearance.toolbars.actionTint(theme.palette, NativeToolbarActionTone.MUTED),
            ReverbTextSurface.sample(control.visual))
    }

    /** Capture the shared Settings glyph's actual tinted mask before the button paints focus or ripple. */
    private fun settingsGlyphTint(button: NativeMaterialButtonView): Int {
        val drawing = Bitmap.createBitmap(button.width, button.height, Bitmap.Config.ARGB_8888)
        val glyph = Bitmap.createBitmap(button.width, button.height, Bitmap.Config.ARGB_8888)
        try {
            val glyphCanvas = Canvas(glyph)
            button.draw(object : Canvas(drawing) {
                override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: Rect, paint: Paint?) {
                    super.drawBitmap(bitmap, src, dst, paint)
                    if (bitmap.config == Bitmap.Config.ALPHA_8) glyphCanvas.drawBitmap(bitmap, src, dst, paint)
                }
            })
            val pixels = IntArray(glyph.width * glyph.height)
            glyph.getPixels(pixels, 0, glyph.width, 0, 0, glyph.width, glyph.height)
            return checkNotNull(pixels.firstOrNull { it ushr 24 == 255 }) {
                "Visible Home Settings action painted no opaque glyph ink"
            }
        } finally {
            glyph.recycle()
            drawing.recycle()
        }
    }

    private fun selectTheme(activity: Activity, mode: NativeThemeMode) {
        await("responsive theme control rendered") { themeChoiceOrTrigger(activity, mode) != null }
        main {
            assertSame(activity, runner.readyActivity())
            val control = checkNotNull(themeChoiceOrTrigger(activity, mode))
            control.requestRectangleOnScreen(Rect(0, 0, control.width, control.height), true)
        }
        await("current theme choice visible") {
            assertSame("Preview campaign lost its admitted owner", activity, runner.readyActivity())
            themeChoiceOrTrigger(activity, mode)?.let(::visible) == true
        }
        val narrow = main {
            val control = checkNotNull(themeChoiceOrTrigger(activity, mode))
            click(activity, control)
            control is NativeDropdown<*>
        }
        if (narrow) {
            await("current theme dropdown option visible") { themeDropdownOption(activity, mode) != null }
            main { click(activity, checkNotNull(themeDropdownOption(activity, mode))) }
        }
    }

    private fun themeChoiceOrTrigger(activity: Activity, mode: NativeThemeMode): View? =
        views(selector(activity)).filterIsInstance<NativeThemeSelector>().singleOrNull { it.isShown }
            ?.let { action(it, activity.getString(mode.labelRes)) } ?: visibleThemeTrigger(activity)

    private fun visibleThemeTrigger(activity: Activity): NativeDropdown<*>? =
        views(selector(activity)).filterIsInstance<NativeDropdown<*>>().singleOrNull { it.isShown }

    /** Only inspect native dropdown option nodes; never credential-editor accessibility text. */
    private fun themeDropdownOption(activity: Activity, mode: NativeThemeMode): View? =
        views(activity.findViewById<View>(android.R.id.content)).filterIsInstance<NativeDropdown<*>>()
            .filter { it.isClickable && visible(it) }.singleOrNull { option ->
                val node = option.createAccessibilityNodeInfo() ?: return@singleOrNull false
                try { node.contentDescription?.toString() == activity.getString(mode.labelRes) }
                finally { node.recycle() }
            }

    /** Observe normal shared color settling; never disable animations or mutate palette state. */
    private fun awaitPresented(activity: Activity, effectiveNight: Int) {
        await("in-place canonical resource and paint presentation") {
            assertSame("Preview campaign lost its admitted owner", activity, runner.readyActivity())
            val currentFrame = frame(activity)
            if (!currentFrame.isLaidOut || currentFrame.isTransitionRunning ||
                night(activity.resources.configuration) != effectiveNight) false else {
                val theme = ReverbDesign.theme(activity, effectiveNight == Configuration.UI_MODE_NIGHT_YES)
                val foreground = foreground(activity, theme)
                (currentFrame.background as NoiseDrawable).paintedTextSurface ==
                    ReverbDesign.appearance.backdrops.pageBackground(theme.palette).paintedTextSurface &&
                    foreground.tint == foreground.expectedTint
            }
        }
    }

    private fun assertOwnedInPlace(activity: Activity, task: Int, nonce: String, systemNight: Int,
        ownerFrame: ReverbControlScreenFrame) {
        assertSame(activity, runner.readyActivity())
        assertTrue(activity is PhoneActivity)
        assertFalse(activity.isDestroyed || activity.isFinishing)
        assertSame("Retained screen frame owner", ownerFrame, frame(activity))
        assertEquals(task, activity.taskId)
        assertEquals(nonce, runner.taskNonce(activity))
        assertEquals(systemNight, night(activity.applicationContext.resources.configuration))
        assertEquals(1, runner.ownLifecycleDiagnostics().getInt("physical_owned_count"))
    }

    private fun assertCommitted(activity: Activity, mode: NativeThemeMode, effectiveNight: Int) {
        assertEquals(mode, PhoneTheme.mode(activity))
        assertPresented(activity, effectiveNight)
    }

    private fun assertPresented(activity: Activity, effectiveNight: Int) {
        assertSame(activity, runner.readyActivity()) // runner requires resumed, attached, shown and focused.
        assertEquals(effectiveNight, night(activity.resources.configuration))
        val palette = ReverbDesign.theme(activity, effectiveNight == Configuration.UI_MODE_NIGHT_YES).palette
        val expected = ReverbDesign.appearance.backdrops.pageBackground(palette).paintedTextSurface
        assertTrue(frame(activity).isShown)
        val actual = appearance(activity)
        assertEquals("Actual painted page palette", expected, actual.surface)
        val foreground = actual.foreground
        assertEquals("Actual settled visible action foreground", foreground.expectedTint, foreground.tint)
        assertEquals("Actual visible glyph contrast against its current painted surface",
            textSurfaceForeground(foreground.underlay, foreground.expectedTint), foreground.ink)
        // SYSTEM can legitimately resolve to the preceding palette; no inequality is required.
    }

    private fun assertSelected(activity: Activity, mode: NativeThemeMode) {
        val wide = views(selector(activity)).filterIsInstance<NativeThemeSelector>().singleOrNull { it.isShown }
        if (wide != null) {
            for (candidate in NativeThemeMode.entries) {
                val node = requiredNode(action(wide, activity.getString(candidate.labelRes)))
                try { assertEquals(candidate == mode, node.isSelected || node.isChecked) } finally { node.recycle() }
            }
        } else {
            val trigger = checkNotNull(visibleThemeTrigger(activity))
            assertTrue(visible(trigger))
            val labels = views(trigger).filterIsInstance<ParagraphView>().filter { it.isShown }.map { it.getText() }.toSet()
            for (candidate in NativeThemeMode.entries) {
                assertEquals(candidate == mode, activity.getString(candidate.labelRes) in labels)
            }
        }
    }

    private fun assertLauncherIdentity(activity: Activity, recordArtworkFailure: (AssertionError) -> Unit) {
        val about = action(productHeader(activity), activity.getString(R.string.rc_about_control))
        assertClickable(activity, about)
        val mark = views(about).filterIsInstance<ImageView>().single { it.isShown && it.drawable != null }
        assertNull(mark.imageTintList)
        assertNull(mark.colorFilter)
        assertEquals(255, mark.imageAlpha)
        assertEquals(1f, mark.alpha, 0f)
        assertEquals(R.mipmap.ic_launcher, activity.applicationInfo.icon)
        val actualDrawable = requireNotNull(mark.drawable)
        assertTrue("Home retains the complete adaptive launcher icon", actualDrawable is AdaptiveIconDrawable)
        // Both full icons use application/system resources, never the forced Activity theme.
        val launcherResources = activity.applicationContext.resources
        val launcher = launcherResources.getDrawable(activity.applicationInfo.icon, null) as AdaptiveIconDrawable
        val canonicalForegroundDrawable = requireNotNull(launcherResources.getDrawable(R.drawable.ic_rc_foreground, null))
        val canonicalBackgroundDrawable = requireNotNull(launcherResources.getDrawable(
            smallthingz.ui.R.drawable.native_amoled_foreground_background, null))
        val canonicalDrawable = AdaptiveIconDrawable(canonicalBackgroundDrawable, canonicalForegroundDrawable)
        val actual = renderDrawable(actualDrawable)
        val expected = renderDrawable(launcher)
        val canonical = renderDrawable(canonicalDrawable)
        try {
            assertTrue("Manifest icon retains the canonical foreground and textured library background",
                canonical.sameAs(expected))
            try {
                assertTrue("Home retains the complete launcher icon, including background and texture",
                    actual.sameAs(expected))
            } catch (failure: AssertionError) {
                // Observe only after the exact full-icon oracle fails; retain these exact three samples.
                val retained = retainLauncherRenderArtifacts(activity, mark, actual, expected, canonical,
                    actualDrawable, launcher, canonicalDrawable)
                val diagnosed = try {
                    AssertionError(launcherRenderDiagnostic(activity, mark, actual, expected, canonical,
                        actualDrawable, launcher, canonicalDrawable) + "; artifacts=" + retained, failure)
                } catch (_: Throwable) {
                    failure
                }
                // Only this exact pixel assertion is deferred; record before later geometry can fail.
                recordArtworkFailure(diagnosed)
            }
        } finally { actual.recycle(); expected.recycle(); canonical.recycle() }
        // Check each unmasked layer too: the adaptive mask must not hide a changed foreground
        // or a missing background color/texture. No tint, crop, normalization or pixel tolerance.
        val foreground = renderDrawable(launcher.foreground)
        val canonicalForeground = renderDrawable(canonicalForegroundDrawable)
        try {
            assertTrue("Canonical foreground vector remains the launcher foreground",
                canonicalForeground.sameAs(foreground))
        } finally { foreground.recycle(); canonicalForeground.recycle() }
        val background = renderDrawable(launcher.background)
        val canonicalBackground = renderDrawable(canonicalBackgroundDrawable)
        try {
            assertTrue("Launcher background retains the canonical library color and texture",
                canonicalBackground.sameAs(background))
        } finally { background.recycle(); canonicalBackground.recycle() }
        assertEquals(ImageView.ScaleType.FIT_CENTER, mark.scaleType)
        assertTrue("Full-icon identity slot is at least48dp wide", mark.width >= dp(mark, 48))
        assertTrue("Full-icon identity slot is at least48dp high", mark.height >= dp(mark, 48))
        assertTrue(actualDrawable.intrinsicWidth > 0 && actualDrawable.intrinsicHeight > 0)
        val icon = RectF(0f, 0f, actualDrawable.intrinsicWidth.toFloat(), actualDrawable.intrinsicHeight.toFloat())
        mark.imageMatrix.mapRect(icon)
        icon.offset(mark.paddingLeft.toFloat(), mark.paddingTop.toFloat())
        assertTrue("Complete adaptive icon is contained without cropping",
            icon.left >= mark.paddingLeft - 1f && icon.top >= mark.paddingTop - 1f &&
                icon.right <= mark.width - mark.paddingRight + 1f &&
                icon.bottom <= mark.height - mark.paddingBottom + 1f)
        assertEquals("Full icon is horizontally centered", mark.width / 2f, icon.centerX(), 1f)
        assertEquals("Full icon is vertically centered", mark.height / 2f, icon.centerY(), 1f)
        assertTrue("Full icon fills at least48dp", min(icon.width(), icon.height()) >= dp(mark, 48) - 1f)
        val markBounds = relativeBounds(productHeader(activity), mark)
        assertEquals("Identity is centered in the product header", productHeader(activity).width / 2f,
            markBounds.exactCenterX(), 1f)
    }

    // Failure-only export. No live View/Drawable draw, sample write, clone or normalization.
    // Public current state cannot reconstruct previous framework/native raster history.
    private fun retainLauncherRenderArtifacts(
        activity: Activity, mark: ImageView, actual: Bitmap, expected: Bitmap, canonical: Bitmap,
        actualDrawable: Drawable, expectedDrawable: Drawable, canonicalDrawable: Drawable,
    ): String {
        var directory: File? = null
        return try {
            fun digest(bytes: ByteArray): String {
                val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
                val hex = "0123456789abcdef"
                val result = StringBuilder(hash.size * 2)
                for (byte in hash) {
                    val value = byte.toInt() and 255
                    result.append(hex[value ushr 4]).append(hex[value and 15])
                }
                return result.toString()
            }
            fun nativePixels(bitmap: Bitmap): ByteArray = ByteArray(bitmap.byteCount).also {
                bitmap.copyPixelsToBuffer(ByteBuffer.wrap(it))
            }
            fun drawableState(drawable: Drawable) = JSONObject()
                .put("class", drawable.javaClass.name).put("alpha", drawable.alpha)
                .put("restored_bounds", drawable.bounds.toShortString())
                .put("intrinsic_width", drawable.intrinsicWidth).put("intrinsic_height", drawable.intrinsicHeight)
                .put("level", drawable.level).put("layout_direction", drawable.layoutDirection)
                .put("color_filter_class", drawable.colorFilter?.javaClass?.name ?: JSONObject.NULL)
                .put("state", JSONArray().also { values ->
                    for (value in drawable.state) values.put(value)
                })
            val names = arrayOf("actual", "expected", "canonical")
            val samples = arrayOf(actual, expected, canonical)
            for (bitmap in samples) {
                check(bitmap.width == 96 && bitmap.height == 96 &&
                    bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.byteCount <= 96 * 96 * 8)
            }
            val observedAt = SystemClock.elapsedRealtimeNanos()
            val generations = IntArray(samples.size) { samples[it].generationId }
            val before = Array(samples.size) { nativePixels(samples[it]) }
            val matrix = FloatArray(9).also { mark.imageMatrix.getValues(it) }
            val metadata = JSONObject()
                .put("schema", "control-launcher-render-artifacts-v1")
                .put("observation", "after_failed_exact_oracle_before_recycle_drawable_bounds_restored")
                .put("historical_render_state_captured", false)
                .put("history_limit", "Current public geometry is not a record or bound of prior native raster history")
                .put("observed_elapsed_realtime_ns", observedAt).put("task_id", activity.taskId)
                .put("activity_class", activity.javaClass.name)
                .put("view", JSONObject().put("width", mark.width).put("height", mark.height)
                    .put("left", mark.left).put("top", mark.top).put("right", mark.right).put("bottom", mark.bottom)
                    .put("padding", JSONArray(listOf(mark.paddingLeft, mark.paddingTop, mark.paddingRight, mark.paddingBottom)))
                    .put("scale_type", mark.scaleType.name).put("image_matrix", JSONArray().also { values ->
                        for (value in matrix) values.put(value.toDouble())
                    })
                    .put("image_alpha", mark.imageAlpha).put("view_alpha", mark.alpha)
                    .put("hardware_accelerated", mark.isHardwareAccelerated).put("laid_out", mark.isLaidOut)
                    .put("image_tint_present", mark.imageTintList != null)
                    .put("color_filter_class", mark.colorFilter?.javaClass?.name ?: JSONObject.NULL))
                .put("mark_ui_mode", mark.resources.configuration.uiMode)
                .put("mark_density_dpi", mark.resources.configuration.densityDpi)
                .put("activity_ui_mode", activity.resources.configuration.uiMode)
                .put("activity_density_dpi", activity.resources.configuration.densityDpi)
                .put("actual_drawable", drawableState(actualDrawable))
                .put("expected_drawable", drawableState(expectedDrawable))
                .put("canonical_drawable", drawableState(canonicalDrawable))
            val app = activity.applicationContext
            val noBackup = app.noBackupFilesDir
            val parent = noBackup.canonicalFile
            val data = File(app.applicationInfo.dataDir).canonicalFile
            check(parent.toPath().startsWith(data.toPath()) && parent != data &&
                OsConstants.S_ISDIR(Os.lstat(noBackup.path).st_mode) &&
                Os.lstat(parent.path).st_uid == Process.myUid())
            val dir = File(parent, "control-launcher-render-" + UUID.randomUUID())
            Os.mkdir(dir.path, 0x1c0) // 0700, exclusive; preserve partial output on any failure.
            directory = dir
            val observation = artworkExport.register(dir)
            val files = JSONArray()
            fun writeArtifact(name: String, write: (FileOutputStream) -> Unit) {
                val file = File(dir, name)
                check(file.createNewFile())
                Os.chmod(file.path, 0x180) // 0600
                FileOutputStream(file).use { output -> write(output); output.fd.sync() }
                files.put(JSONObject().put("name", name).put("bytes", file.length())
                    .put("sha256", digest(Files.readAllBytes(file.toPath()))))
            }
            val sampleMetadata = JSONArray()
            var unchanged = true
            for (index in samples.indices) {
                val name = names[index]
                val bitmap = samples[index]
                writeArtifact("$name.native-pixels") { it.write(before[index]) }
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val argb = ByteArray(pixels.size * 4)
                for (i in pixels.indices) for (channel in 0..3) {
                    argb[i * 4 + channel] = (pixels[i] ushr (24 - channel * 8)).toByte()
                }
                writeArtifact("$name.argb") { it.write(argb) }
                writeArtifact("$name.png") {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                sampleMetadata.put(JSONObject().put("name", name).put("width", bitmap.width)
                    .put("height", bitmap.height).put("config", bitmap.config?.name ?: JSONObject.NULL)
                    .put("row_bytes", bitmap.rowBytes).put("byte_count", bitmap.byteCount)
                    .put("density", bitmap.density).put("premultiplied", bitmap.isPremultiplied)
                    .put("has_alpha", bitmap.hasAlpha()).put("color_space", bitmap.colorSpace?.name ?: JSONObject.NULL)
                    .put("generation_before", generations[index])
                    .put("native_before_sha256", digest(before[index])).put("argb_sha256", digest(argb)))
            }
            // The nine original sample files are already retained. This bounded independent
            // software probe cannot alter the original assertion, artifact order or cleanup path.
            try {
                metadata.put("current_geometry_probe", ControlLauncherCurrentGeometryProbe.observe(
                    mark, actual, expected, canonical))
            } catch (_: Throwable) {
                // Missing probe metadata means unavailable; original sample checks still run below.
            }
            // Re-read all three after every export; validate raw bytes, not another render or tolerance.
            for (index in samples.indices) {
                val bitmap = samples[index]
                val after = nativePixels(bitmap)
                val same = before[index].contentEquals(after) && generations[index] == bitmap.generationId
                unchanged = unchanged && same
                sampleMetadata.getJSONObject(index).put("generation_after", bitmap.generationId)
                    .put("native_after_sha256", digest(after)).put("unchanged_after_export", same)
            }
            metadata.put("native_format", "Bitmap.copyPixelsToBuffer bytes including row stride; native byte order")
                .put("native_byte_order", ByteOrder.nativeOrder().toString())
                .put("argb_format", "Bitmap.getPixels row-major A,R,G,B unsigned bytes, unpremultiplied")
                .put("png_role", "Lossless visual export; raw native samples remain the exact pixel-buffer evidence")
                .put("samples", sampleMetadata).put("files", files)
                .put("samples_unchanged_after_export", unchanged)
                .put("artifact_collection_complete", true)
            // Commit the manifest last; an absent manifest means incomplete collection, never success.
            val manifest = metadata.toString(2).toByteArray(StandardCharsets.UTF_8)
            writeArtifact("metadata.json") { it.write(manifest) }
            observation.complete(unchanged)
            "${dir.absolutePath}; samplesUnchanged=$unchanged"
        } catch (failure: Throwable) {
            // Export problems cannot replace, waive or interrupt deferral of the original assertion.
            "incomplete:${directory?.absolutePath ?: "directory_not_created"}:${failure.javaClass.name}"
        }
    }

    // Failure-only observation of the existing renders; no drawable normalization or extra draw.
    private fun launcherRenderDiagnostic(
        activity: Activity, mark: ImageView, actual: Bitmap, expected: Bitmap, canonical: Bitmap,
        actualDrawable: Drawable, expectedDrawable: Drawable, canonicalDrawable: Drawable,
    ): String {
        fun pixels(bitmap: Bitmap): IntArray = IntArray(bitmap.width * bitmap.height).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }
        fun argb(pixel: Int): String {
            val hex = Integer.toHexString(pixel)
            return "00000000".substring(hex.length) + hex
        }
        // Fixed row-major A,R,G,B bytes, independent of the bitmap's native byte order.
        fun sha256(pixels: IntArray): String {
            val bytes = ByteArray(pixels.size * 4)
            for (i in pixels.indices) {
                for (channel in 0..3) bytes[i * 4 + channel] = (pixels[i] ushr (24 - channel * 8)).toByte()
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val hex = "0123456789abcdef"
            return buildString {
                for (byte in digest) {
                    val value = byte.toInt() and 255
                    append(hex[value ushr 4]); append(hex[value and 15])
                }
            }
        }
        fun nontransparent(pixels: IntArray): Int {
            var count = 0
            for (pixel in pixels) if ((pixel ushr 24) != 0) count++
            return count
        }
        fun drawableState(drawable: Drawable): String = buildString {
            append("class=").append(drawable.javaClass.name)
            append(",alpha=").append(drawable.alpha)
            append(",restoredBounds=").append(drawable.bounds)
            append(",intrinsic=").append(drawable.intrinsicWidth).append('x').append(drawable.intrinsicHeight)
            append(",level=").append(drawable.level).append(",layoutDirection=").append(drawable.layoutDirection)
            append(",colorFilterClass=").append(drawable.colorFilter?.javaClass?.name)
            val state = drawable.state
            append(",stateCount=").append(state.size).append(",stateFirst16=[")
            for (i in 0 until min(state.size, 16)) {
                if (i > 0) append(',')
                append(state[i])
            }
            append(']')
        }
        val a = pixels(actual)
        val e = pixels(expected)
        val c = pixels(canonical)
        var differingPixels = 0
        var differingAlpha = 0
        var maxChannelDelta = 0
        val firstMismatches = StringBuilder()
        for (i in a.indices) {
            if ((a[i] ushr 24) != (e[i] ushr 24)) differingAlpha++
            for (channel in 0..3) {
                val shift = channel * 8
                val delta = ((a[i] ushr shift) and 255) - ((e[i] ushr shift) and 255)
                val magnitude = if (delta < 0) -delta else delta
                if (magnitude > maxChannelDelta) maxChannelDelta = magnitude
            }
            if (a[i] != e[i]) {
                if (differingPixels < 8) {
                    if (differingPixels > 0) firstMismatches.append(';')
                    firstMismatches.append('(').append(i % actual.width).append(',').append(i / actual.width)
                        .append(")=").append(argb(a[i])).append('/').append(argb(e[i]))
                }
                differingPixels++
            }
        }
        return buildString {
            append("Header retains colored launcher artwork; diagnostic only, post-render state")
            append("; bitmapSize=").append(actual.width).append('x').append(actual.height)
            append("; differingPixels=").append(differingPixels)
            append("; differingAlpha=").append(differingAlpha)
            append("; maxChannelDeltaARGB=").append(maxChannelDelta)
            append("; first8ActualExpectedARGB=[").append(firstMismatches).append(']')
            append("; nontransparentActualExpectedCanonical=").append(nontransparent(a)).append('/')
                .append(nontransparent(e)).append('/').append(nontransparent(c))
            append("; pixelSHA256RowMajorARGB actual=").append(sha256(a))
                .append(" expected=").append(sha256(e)).append(" canonical=").append(sha256(c))
            append("; actualDrawable{").append(drawableState(actualDrawable)).append('}')
            append("; expectedDrawable{").append(drawableState(expectedDrawable)).append('}')
            append("; canonicalDrawable{").append(drawableState(canonicalDrawable)).append('}')
            append("; imageAlpha=").append(mark.imageAlpha)
            val markResources = mark.context.resources
            val activityResources = activity.resources
            append("; markContext uiMode=").append(markResources.configuration.uiMode)
                .append(",densityDpi=").append(markResources.configuration.densityDpi)
                .append(",density=").append(markResources.displayMetrics.density)
            append("; activity uiMode=").append(activityResources.configuration.uiMode)
                .append(",densityDpi=").append(activityResources.configuration.densityDpi)
                .append(",density=").append(activityResources.displayMetrics.density)
        }
    }

    private fun renderDrawable(drawable: Drawable): Bitmap {
        val bounds = Rect(drawable.bounds)
        return Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also { bitmap ->
            try { drawable.setBounds(0, 0, bitmap.width, bitmap.height); drawable.draw(Canvas(bitmap)) }
            finally { drawable.bounds = bounds }
        }
    }

    private fun checkPermissionComponentEvidence(activity: Activity) {
        // Actual public hierarchy: route visibility and parentage, without reading permission editors
        // or changing real grants. Supplied missing-state/action evidence is isolated below.
        val census = main {
            permissionCensus(frame(activity)).also {
                assertTrue("All five permission rows must be hidden on Home", it.all.none { row -> row.isShown })
            }
        }
        val actualRows = census.all
        openSettings(activity)
        main {
            assertEquals("Route entry must retain all semantic permission handles", census, permissionCensus(frame(activity)))
            val page = actualRows.map { permissionPage(it) }.distinct().single()
            actualRows.forEach { row ->
                assertTrue(ancestors(row).any { it === frame(activity).controlsContent })
                assertTrue(ancestors(row).any { it === page })
                assertFalse(row.parent === frame(activity))
            }
            census.general.values.forEach { row ->
                assertEquals("General rows hide individually when access is allowed", row.visibility == View.VISIBLE, row.isShown)
            }
            checkActualRequestPermissionVisibility(activity, census)
        }
        backHome(activity)
        main {
            assertEquals(census, permissionCensus(frame(activity)))
            assertTrue("Returning Home hides all five permission actions", actualRows.none { it.isShown })
        }

        lateinit var notices: PhonePermissionRows
        lateinit var mount: FrameLayout
        lateinit var page: ScrollView
        lateinit var body: LinearLayout
        lateinit var following: TextView
        val requests = ArrayList<ReverbPermissionOnboardingKind>()
        val capturedActions = linkedMapOf<ReverbPermissionOnboardingKind, View>()
        val kinds = ReverbPermissionOnboardingKind.entries
        main {
            val configured = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
                fontScale = 2f
            })
            val context = ContextThemeWrapper(configured, android.R.style.Theme_Material_Light_NoActionBar)
            val style = PhoneStyle(context)
            notices = PhonePermissionRows(context, style,
                { requests.add(ReverbPermissionOnboardingKind.NOTIFICATIONS) },
                { requests.add(ReverbPermissionOnboardingKind.ACCESSIBILITY) },
                { requests.add(ReverbPermissionOnboardingKind.BATTERY) })
            notices.bind(false, false, false, canOpen = true)
            following = TextView(context).apply {
                text = "Synthetic following Settings section"
                minimumHeight = dp(this, 842)
            }
            body = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(notices.view, LinearLayout.LayoutParams(-1, -2))
                addView(following, LinearLayout.LayoutParams(-1, -2))
            }
            page = ScrollView(context).apply { addView(body) }
            mount = FrameLayout(context).apply { addView(page, FrameLayout.LayoutParams(-1, -1)) }
            activity.addContentView(mount, ViewGroup.LayoutParams(-1, min(dp(mount, 421), frame(activity).height)))
        }
        try {
            await("direct permission rows attached and laid out") {
                mount.isAttachedToWindow && mount.hasWindowFocus() && !notices.view.isLayoutRequested && page.height > 0
            }
            main {
                checkDirectPermissionOnboarding(mount.context, PhoneStyle(mount.context))
                checkRequestPermissionCardVisibility(mount.context, PhoneStyle(mount.context))
                assertEquals(2f, mount.resources.configuration.fontScale, 0f)
                assertTrue(views(notices.view).none { it is ScrollView || it is androidx.core.widget.NestedScrollView })
                val rows = kinds.map { requireNotNull(notices.noticeView(it)) }
                assertEquals(3, rows.distinct().size)
                assertEquals("Only the three direct permission blocks; no summary row", 3, notices.view.pointerContent.childCount)
                assertEquals(rows, views(notices.view).filterIsInstance<ReverbSettingsPermissionReviewRow>().toList())
                rows.forEachIndexed { index, row ->
                    assertEquals(View.VISIBLE, row.visibility)
                    assertTrue(row.width > 0 && row.height > 0)
                    assertSame(page, permissionPage(row))
                    assertEquals(index > 0, (row.layoutParams as NativeGroupLayout.LayoutParams).dividerTop)
                    if (index > 0) {
                        val previous = relativeBounds(body, rows[index - 1])
                        assertTrue("Joined permission rows must not overlap", previous.bottom <= relativeBounds(body, row).top)
                    }
                }
                assertTrue(page.canScrollVertically(1))
            }
            for (kind in kinds) {
                val row = main { requireNotNull(notices.noticeView(kind)) }
                main { page.scrollTo(0, relativeBounds(body, row).top) }
                await("direct permission action reachable: $kind") {
                    visible(row) && !page.isLayoutRequested
                }
                main {
                    val request = action(row, permissionActionLabel(activity, kind))
                    val viewport = Rect().also { assertTrue(page.getGlobalVisibleRect(it)) }
                    val target = Rect().also { assertTrue(request.getGlobalVisibleRect(it)) }
                    assertEquals(request.width, target.width())
                    assertEquals(request.height, target.height())
                    assertTrue(viewport.contains(target))
                    click(activity, request)
                    assertEquals(kind, requests.last())
                    capturedActions[kind] = request
                    val accepted = requests.size
                    notices.bind(false, false, false, canOpen = false)
                    request.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
                    assertEquals(accepted, requests.size)
                    notices.bind(false, false, false, canOpen = true)
                }
            }
            main { assertEquals(kinds.toList(), requests) }
            val beforeScroll = main {
                page.scrollTo(0, 0)
                Triple(page.scrollY, screenTop(notices.view), screenTop(following))
            }
            main { page.scrollTo(0, body.height) }
            await("host page scroll moves permission group away") { page.scrollY > beforeScroll.first }
            main {
                val delta = page.scrollY - beforeScroll.first
                assertEquals(beforeScroll.second - delta, screenTop(notices.view))
                assertEquals(beforeScroll.third - delta, screenTop(following))
                assertFalse("No pinned reminder remains when page scrolls past it", notices.view.getGlobalVisibleRect(Rect()))
                assertTrue(following.getGlobalVisibleRect(Rect()))
                val count = requests.size
                notices.bind(false, false, false, canOpen = false)
                kinds.forEach { kind ->
                    val request = capturedActions.getValue(kind)
                    request.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
                }
                assertEquals(count, requests.size)
                notices.bind(true, true, true, canOpen = true)
                assertEquals(View.GONE, notices.view.visibility)
                notices.bind(false, false, false, canOpen = true, shown = false)
                assertEquals(View.GONE, notices.view.visibility)
                assertEquals(count, requests.size)
            }
            for (unknown in listOf(ReverbPermissionOnboardingKind.ACCESSIBILITY, ReverbPermissionOnboardingKind.BATTERY)) {
                main {
                    notices.bind(true, if (unknown == ReverbPermissionOnboardingKind.ACCESSIBILITY) null else true,
                        if (unknown == ReverbPermissionOnboardingKind.BATTERY) null else true, canOpen = true)
                    page.scrollTo(0, 0)
                }
                await("unknown permission remains visible but unavailable: $unknown") {
                    !notices.view.isLayoutRequested && visible(requireNotNull(notices.noticeView(unknown)))
                }
                main {
                    kinds.forEach { kind ->
                        assertEquals(if (kind == unknown) View.VISIBLE else View.GONE,
                            requireNotNull(notices.noticeView(kind)).visibility)
                    }
                    val row = requireNotNull(notices.noticeView(unknown))
                    assertFalse((row.layoutParams as NativeGroupLayout.LayoutParams).dividerTop)
                    val request = capturedActions.getValue(unknown)
                    assertTrue(visible(request))
                    assertFalse(request.isEnabled)
                    val node = requiredNode(request)
                    try {
                        assertFalse(node.isEnabled)
                        assertFalse(node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
                    } finally { node.recycle() }
                    val count = requests.size
                    request.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
                    assertEquals(count, requests.size)
                }
            }
        } finally {
            main { (mount.parent as? ViewGroup)?.removeView(mount); notices.close() }
        }
    }

    private enum class RequestPermissionKind(val titleResource: Int, val actionDescriptionResource: Int) {
        NOTIFICATIONS(R.string.rc_settings_request_notification_access, R.string.rc_settings_request_notification_access_detail),
        OVERLAY(R.string.rc_settings_overlay_access, R.string.rc_settings_overlay_access_detail),
    }

    private data class PermissionCensus(
        val general: Map<ReverbPermissionOnboardingKind, ReverbSettingsPermissionReviewRow>,
        val requests: Map<RequestPermissionKind, ReverbSettingsPermissionReviewRow>,
    ) {
        val all get() = general.values.toList() + requests.values
    }

    /** Public row type plus localized title; stable even when a whole warning card is GONE. */
    private fun permissionRow(root: View, titleResource: Int): ReverbSettingsPermissionReviewRow {
        val title = root.context.getString(titleResource)
        return views(root).filterIsInstance<ReverbSettingsPermissionReviewRow>().single { row ->
            views(row).filterIsInstance<ParagraphView>().any { it.getText().toString() == title }
        }
    }

    private fun permissionSurface(row: View) = ancestors(row).filterIsInstance<NativeGroupLayout>().first()

    private fun permissionTitleResource(kind: ReverbPermissionOnboardingKind): Int = when (kind) {
        ReverbPermissionOnboardingKind.NOTIFICATIONS -> R.string.rc_notifications_permission
        ReverbPermissionOnboardingKind.ACCESSIBILITY -> R.string.rc_accessibility_permission
        ReverbPermissionOnboardingKind.BATTERY -> R.string.rc_battery_optimization_exemption
    }

    private fun permissionCensus(root: View): PermissionCensus {
        val census = PermissionCensus(
            ReverbPermissionOnboardingKind.entries.associateWith { permissionRow(root, permissionTitleResource(it)) },
            RequestPermissionKind.entries.associateWith { permissionRow(root, it.titleResource) },
        )
        assertEquals("Three general permission kinds", 3, census.general.size)
        assertEquals("Two feature-specific permission kinds", 2, census.requests.size)
        assertEquals("Every permission kind has a distinct row", 5, census.all.toSet().size)
        val actual = views(root).filterIsInstance<ReverbSettingsPermissionReviewRow>().toList()
        assertEquals("No extra or missing permission rows", 5, actual.size)
        assertEquals(actual.toSet(), census.all.toSet())
        val generalSurface = census.general.values.map(::permissionSurface).distinct().single()
        val requestSurfaces = census.requests.values.map(::permissionSurface)
        assertEquals("Request cards must have separate surfaces", 2, requestSurfaces.distinct().size)
        requestSurfaces.forEach { assertNotSame("Request cards must not join the general group", generalSurface, it) }
        return census
    }

    /** Observe displayed preferences through public switch semantics; never toggle them. */
    private fun permissionPreferenceChecked(activity: Activity, titleResource: Int): Boolean {
        val title = activity.getString(titleResource)
        val row = views(frame(activity)).filterIsInstance<NativeToggleRow>().single { toggle ->
            views(toggle).filterIsInstance<TextView>().any { it.text.toString() == title }
        }
        val page = permissionPage(row)
        val scrollX = page.scrollX
        val scrollY = page.scrollY
        try {
            // Standalone semantics exist only inside the visible viewport. Reveal the
            // named switch without changing its state, then restore the page position.
            row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true)
            val node = requiredNode(row)
            return try { assertTrue(node.isCheckable); node.isChecked } finally { node.recycle() }
        } finally { page.scrollTo(scrollX, scrollY) }
    }

    private fun checkActualRequestPermissionVisibility(activity: Activity, census: PermissionCensus) {
        // openSettings establishes ordinary Settings, not first connection setup. Read-only
        // platform observations are used only when root runs this Android campaign.
        val enabled = permissionPreferenceChecked(activity, R.string.rc_settings_agent_requests)
        val overlayEnabled = permissionPreferenceChecked(activity, R.string.rc_settings_agent_overlays)
        val notifications = activity.getSystemService(NotificationManager::class.java)
        val appAllowed = runCatching { notifications?.areNotificationsEnabled() == true }.getOrDefault(false)
        val channelAllowed = runCatching {
            appAllowed && notifications?.getNotificationChannel(AgentRequests.CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }.getOrNull()
        val overlayAllowed = runCatching { Settings.canDrawOverlays(activity) }.getOrNull()
        val expected = mapOf(
            RequestPermissionKind.NOTIFICATIONS to (enabled && appAllowed && channelAllowed != true),
            RequestPermissionKind.OVERLAY to (enabled && overlayEnabled && overlayAllowed != true),
        )
        census.requests.forEach { (kind, row) ->
            val shown = expected.getValue(kind)
            assertEquals("$kind card visibility follows displayed preference and observed access",
                if (shown) View.VISIBLE else View.GONE, permissionSurface(row).visibility)
            // Child visibility can remain VISIBLE inside a GONE warning card.
            assertEquals("$kind effective visibility includes its card", shown, row.isShown)
        }
    }

    /** Synthetic state only: no permission launch, real toggle, or grant mutation. */
    private fun checkRequestPermissionCardVisibility(context: android.content.Context, style: PhoneStyle) {
        RequestPermissionKind.entries.forEach { kind ->
            var requests = 0
            val card = PhonePermissionCard(context, style, kind.titleResource, kind.actionDescriptionResource) { requests++ }
            try {
                val row = permissionRow(card.view, kind.titleResource)
                assertSame(card.view, permissionSurface(row))
                // Standalone accessibility nodes require attachment. Keep the public action
                // description handle for this deliberately detached synthetic fixture.
                val request = views(row).single {
                    it.contentDescription?.toString() == context.getString(kind.actionDescriptionResource)
                }
                for (allowed in listOf<Boolean?>(null, false, true)) {
                    for (shown in listOf(false, true)) {
                        for (canOpen in listOf(false, true)) {
                            card.bind(allowed, canOpen, shown)
                            assertSame("Binding must retain the semantic row", row, permissionRow(card.view, kind.titleResource))
                            assertEquals(if (shown && allowed != true) View.VISIBLE else View.GONE, card.view.visibility)
                            assertEquals(shown && allowed == false && canOpen, request.isEnabled)
                            request.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
                            assertEquals("Detached permission actions never dispatch", 0, requests)
                        }
                    }
                }
            } finally { card.close() }
        }
    }

    private fun ancestors(view: View): Sequence<View> =
        generateSequence(view.parent as? View) { it.parent as? View }

    private fun permissionPage(row: View): ScrollView {
        assertTrue(ancestors(row).none { it is androidx.core.widget.NestedScrollView })
        return ancestors(row).filterIsInstance<ScrollView>().single()
    }

    private fun screenTop(view: View): Int = IntArray(2).also(view::getLocationOnScreen)[1]

    private fun permissionActionLabel(activity: Activity, kind: ReverbPermissionOnboardingKind): String =
        activity.getString(when (kind) {
            ReverbPermissionOnboardingKind.NOTIFICATIONS -> R.string.rc_cross_app_notification_settings
            ReverbPermissionOnboardingKind.ACCESSIBILITY -> R.string.rc_cross_app_accessibility_settings
            ReverbPermissionOnboardingKind.BATTERY -> R.string.rc_battery_optimization_exemption
        })

    /** Detached app onboarding composition; callbacks are synthetic, never OS requests. */
    private fun checkDirectPermissionOnboarding(context: android.content.Context, style: PhoneStyle) {
        var requests = 0
        var continues = 0
        val onboarding = PhonePermissionScreen(context, style, { requests++ }, { requests++ }, { requests++ }, { continues++ })
        onboarding.bind(false, false, false, canRequest = true, canContinue = true)
        measure(onboarding, dp(onboarding, 538), dp(onboarding, 421))
        val page = views(onboarding).filterIsInstance<ScrollView>().single()
        val rows = views(onboarding).filterIsInstance<NativePermissionRow>().toList()
        // Current adapter coverage only: the missing overlay onboarding offer is tracked as P16-02.
        assertEquals("Current Control adapter presents its three supplied kinds without an expander", 3, rows.size)
        assertTrue(views(onboarding).none { it is androidx.core.widget.NestedScrollView })
        val titles = listOf(R.string.rc_notifications_permission, R.string.rc_accessibility_permission,
            R.string.rc_battery_optimization_exemption)
        rows.forEachIndexed { index, row ->
            assertEquals(View.VISIBLE, row.visibility)
            assertTrue(row.width > 0 && row.height > 0)
            assertSame(page, permissionPage(row))
            assertTrue(views(row).filterIsInstance<ParagraphView>().any { it.getText().toString() == context.getString(titles[index]) })
        }
        assertTrue(page.height > 0)
        assertEquals(0, requests)
        assertEquals(0, continues)
    }

    private fun checkDetachedFrameInsets(activity: Activity) = main {
        val theme = ReverbDesign.theme(activity, night(activity.resources.configuration) == Configuration.UI_MODE_NIGHT_YES)
        val sections = ReverbControlScreenSections(activity, ReverbEnvironment(activity,
            night(activity.resources.configuration) == Configuration.UI_MODE_NIGHT_YES).forSettings())
        val primary = sections.action("Synthetic primary", primary = true) { error("No synthetic primary activation") }
        val fixture = ReverbControlScreenFrame(activity, theme, View(activity), View(activity), ScrollView(activity),
            View(activity), View(activity), primary)
        try {
            fixture.layoutDirection = View.LAYOUT_DIRECTION_LTR
            fixture.applySafeInsets(Insets.of(11, 19, 23, 31))
            fixture.showPrimaryAction(false)
            measure(fixture, dp(fixture, 538), dp(fixture, 421))
            assertFalse(fixture.isAttachedToWindow)
            assertEquals(11, fixture.paddingLeft)
            assertEquals(19, fixture.paddingTop)
            assertEquals(23, fixture.paddingRight)
            assertEquals(0, fixture.paddingBottom)
            assertEquals(Insets.of(0, 0, 0, 31), fixture.browserSafeInsets)
            assertEquals(31, (fixture.primaryActionDock.layoutParams as FrameLayout.LayoutParams).bottomMargin)
            fixture.transitionTo("HOME")
            fixture.transitionTo("SETTINGS")
            fixture.transitionTo("SETTINGS")
            assertSettled(fixture) // Detached fallback only; mounted route assertions are above.
        } finally { fixture.cancelTransition(); primary.close() }
    }

    /** Detached geometry only: no navigation, accessibility admission or device configuration writes. */
    private fun checkDetachedBrowserPreview(activity: Activity) = main {
        for (fontScale in listOf(1f, 2f)) for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            val configuration = Configuration(activity.resources.configuration).apply {
                densityDpi = 421
                this.fontScale = fontScale
            }
            val context = ContextThemeWrapper(activity.createConfigurationContext(configuration),
                android.R.style.Theme_Material_Light_NoActionBar)
            val theme = ReverbDesign.theme(context, night(configuration) == Configuration.UI_MODE_NIGHT_YES)
            val preview = Bitmap.createBitmap(120, 480, Bitmap.Config.ARGB_8888)
            val panel = ReverbBrowserPanelTabs<String>(context, theme, "Synthetic tabs", "Back", "New")
            try {
                panel.layoutDirection = direction
                panel.bindTabs("Synthetic tabs", listOf(ReverbBrowserPanelTab("fixture", "Synthetic tab", null,
                    preview, null, true, "Current synthetic tab", "Close synthetic tab")))
                assertEquals(421, panel.resources.configuration.densityDpi)
                assertEquals(fontScale, panel.resources.configuration.fontScale, 0f)
                // These are pixels at the fixture's private 421dpi, not dp or a runtime fit claim.
                // The tall reference is synthetic: it does not change the admitted phone window.
                val tall = checkBrowserPreviewGeometry(panel, 1600, 31, direction, requirePreview = true)
                val short = checkBrowserPreviewGeometry(panel, 782, 31, direction, requirePreview = fontScale == 1f)
                assertTrue("Short host must reduce preview height", short.preview.height() < tall.preview.height())
                val tallAgain = checkBrowserPreviewGeometry(panel, 1600, 31, direction, requirePreview = true)
                assertEquals("Height-only resize must recover preview geometry", tall, tallAgain)
                val noInset = checkBrowserPreviewGeometry(panel, 782, 0, direction, requirePreview = fontScale == 1f)
                val withInset = checkBrowserPreviewGeometry(panel, 782, 31, direction, requirePreview = fontScale == 1f)
                assertEquals("Returning to short host must not retain a stale budget", short, withInset)
                assertEquals("Bottom inset does not enlarge the floating action", noInset.footer.height(), withInset.footer.height())
                assertEquals("Bottom inset moves the floating action above navigation once", 31,
                    noInset.footer.bottom - withInset.footer.bottom)
                assertEquals("Scroll viewport extends behind the floating action and navigation", noInset.viewport, withInset.viewport)
                assertTrue(withInset.preview.height() <= noInset.preview.height())
            } finally { panel.close(); preview.recycle() }
        }
    }

    private data class BrowserPreviewGeometry(val preview: Rect, val viewport: Rect, val footer: Rect)

    private fun checkBrowserPreviewGeometry(panel: ReverbBrowserPanelTabs<String>, height: Int,
        bottomInset: Int, direction: Int, requirePreview: Boolean): BrowserPreviewGeometry {
        panel.applySafeInsets(Insets.of(0, 0, 0, bottomInset))
        measure(panel, 1000, height)
        assertFalse(panel.isAttachedToWindow)
        assertEquals(1000, panel.width)
        assertEquals(height, panel.height)
        val preview = requireNotNull(panel.tabPreviewBounds("fixture"))
        assertTrue(preview.width() > 0)
        assertTrue(preview.height() >= 0)
        if (requirePreview) assertTrue("Usable preview required in this host", preview.height() > 0)

        // Detached hosts expose no accessibility nodes. Use named public components and their
        // public parent relationships; both the target and its action visual must fill 48dp.
        val close = views(panel).filterIsInstance<ReverbStandardIconButtonView>().single {
            it.visual.glyph.contentDescription?.toString() == "Close synthetic tab"
        }
        val row = views(panel).filterIsInstance<ReverbBrowserPanelSettingRow>().single {
            it.titleView.text.toString() == "Synthetic tab"
        }
        val header = row.parent as? FrameLayout ?: error("SELECT must belong to its header")
        val cardContent = close.parent as? FrameLayout ?: error("Close must belong to common card content")
        assertTrue("Common card content contains the SELECT header", ancestors(header).any { it === cardContent })
        assertTrue("Common card content contains CLOSE", ancestors(close).any { it === cardContent })
        assertEquals(direction, header.layoutDirection)
        val closeBounds = relativeBounds(panel, close)
        val rowBounds = relativeBounds(panel, row)
        val titleBounds = relativeBounds(panel, row.titleView)
        val headerBounds = relativeBounds(panel, header)
        assertEquals(dp(panel, 48), closeBounds.width())
        assertEquals(dp(panel, 48), closeBounds.height())
        assertEquals("The actual CLOSE input visual fills its complete target", closeBounds, relativeBounds(panel, close.visual))
        assertEquals(dp(panel, 48), close.visual.width)
        assertEquals(dp(panel, 48), close.visual.height)
        assertEquals("Title retains compact 14sp at the configured font scale",
            android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 14f,
                panel.resources.displayMetrics), row.titleView.textSize, .05f)
        assertEquals(dp(panel, 24), close.visual.glyph.width)
        assertEquals(dp(panel, 24), close.visual.glyph.height)
        assertEquals("Only the glyph scales to 20dp", 20f / 24f, close.visual.glyph.scaleX, 0f)
        assertEquals(20f / 24f, close.visual.glyph.scaleY, 0f)
        assertEquals("Compact SELECT reserves only the adjacent 48dp CLOSE slot",
            headerBounds.width() - closeBounds.width(), rowBounds.width())
        assertEquals(dp(panel, 8), row.paddingStart)
        assertEquals(0, row.paddingEnd)
        assertEquals(dp(panel, 2), row.paddingTop)
        assertEquals(dp(panel, 2), row.paddingBottom)
        assertEquals(dp(panel, 48), row.minimumHeight)
        assertEquals("Header grows with actual text, not a fixed 64dp budget",
            maxOf(rowBounds.height(), closeBounds.height()), headerBounds.height())
        assertTrue(headerBounds.contains(closeBounds))
        assertTrue(rowBounds.width() > 0 && rowBounds.height() > 0)
        assertTrue(titleBounds.width() > 0 && titleBounds.height() > 0)
        assertTrue(headerBounds.contains(rowBounds))
        assertTrue(rowBounds.contains(titleBounds))
        assertFalse("SELECT must not overlap CLOSE", Rect.intersects(rowBounds, closeBounds))
        assertFalse("Title must not run under CLOSE", Rect.intersects(titleBounds, closeBounds))
        if (direction == View.LAYOUT_DIRECTION_RTL) {
            assertEquals("RTL close is flush with logical END", headerBounds.left, closeBounds.left)
            assertEquals("No extra RTL SELECT/CLOSE gap", closeBounds.right, rowBounds.left)
        } else {
            assertEquals("LTR close is flush with logical END", headerBounds.right, closeBounds.right)
            assertEquals("No extra LTR SELECT/CLOSE gap", rowBounds.right, closeBounds.left)
        }
        assertTrue("Close remains above the actual image region", closeBounds.bottom <= preview.top)
        assertEquals("Preview starts below the complete header", headerBounds.bottom, preview.top)

        val body = header.parent as? ViewGroup ?: error("Header must belong to a card body")
        val card = generateSequence(body.parent as? View) { it.parent as? View }
            .filterIsInstance<NativeGroupLayout>().firstOrNull()
            ?: error("Body must belong to the public group surface")
        assertSame("Body belongs to the group's public content layer", card.pointerContent, body.parent)
        assertSame("Rounded surface and CLOSE share common card content", cardContent, card.parent)
        assertFalse("CLOSE must be outside the rounded surface's pointer clip", ancestors(close).any { it === card })
        val gesture = cardContent.parent as? ViewGroup ?: error("Card content must belong to its gesture container")
        val grid = gesture.parent as? GridLayout ?: error("Card must belong to the tab grid")
        val scroll = grid.parent as? ScrollView ?: error("Tab grid must be scrollable")
        val footer = views(panel).filterIsInstance<ReverbBottomActionDock>().single()
        val viewport = relativeBounds(panel, scroll).apply {
            left += scroll.paddingLeft; top += scroll.paddingTop
            right -= scroll.paddingRight; bottom -= scroll.paddingBottom
        }
        val footerBounds = relativeBounds(panel, footer)
        assertSame("Scroll and action share an overlay host", scroll.parent, footer.parent)
        assertEquals("The scroll viewport extends behind the action", height, viewport.bottom)
        assertTrue("Floating action overlays the scroll viewport", footerBounds.top < viewport.bottom)
        assertEquals(height - bottomInset, footerBounds.bottom)
        assertEquals("Legacy overlay clearance includes the safe bottom margin once",
            panel.footerHeight, footerBounds.height() + bottomInset)
        assertEquals("Navigation is a margin, not dock paint", 0, footer.safeBottomInset)
        assertDockActionInsets(footer)
        assertEquals(0, footer.action.top)
        assertEquals(footer.height, footer.action.bottom)
        assertTrue(footer.action.height >= footer.minimumActionHeightPx)
        assertEquals("Only the scroll tail reserves the measured floating action",
            dp(panel, 8) + panel.footerHeight, grid.paddingBottom)
        val margins = gesture.layoutParams as ViewGroup.MarginLayoutParams
        val available = Rect(viewport).apply {
            left += grid.paddingLeft + margins.leftMargin
            top += grid.paddingTop + margins.topMargin
            right -= grid.paddingRight + margins.rightMargin
            bottom -= grid.paddingBottom + margins.bottomMargin
        }
        val cardBounds = relativeBounds(panel, card)
        assertEquals("First row starts inside the viewport", available.top, cardBounds.top)
        assertTrue(cardBounds.left >= available.left && cardBounds.right <= available.right)
        if (available.height() >= headerBounds.height()) {
            assertTrue("First card fits above the floating action when its header fits", cardBounds.bottom <= available.bottom)
            assertTrue(preview.bottom <= available.bottom)
        } else {
            // Large fonts may leave only the header. Preserve its full target and allow scrolling;
            // do not pretend every natural row must simultaneously fit inside the clipped viewport.
            assertEquals("No preview may consume space needed by the header", 0, preview.height())
            assertTrue(cardBounds.height() >= headerBounds.height())
        }
        val image = views(body).filterIsInstance<ImageView>().single { it.scaleType == ImageView.ScaleType.MATRIX }
        assertSame("Public preview bounds describe the actual image region", body, image.parent.parent)
        assertEquals(preview, relativeBounds(panel, image))
        if (preview.height() > 0) {
            val matrix = FloatArray(9)
            image.imageMatrix.getValues(matrix)
            assertEquals("Tall preview keeps its top edge", 0f, matrix[Matrix.MTRANS_Y], 0f)
            assertTrue(matrix[Matrix.MSCALE_X] > 0f)
            assertEquals(matrix[Matrix.MSCALE_X], matrix[Matrix.MSCALE_Y], 0f)
        }
        return BrowserPreviewGeometry(Rect(preview), viewport, footerBounds)
    }

    private fun frame(activity: Activity) = views(activity.window.decorView)
        .filterIsInstance<ReverbControlScreenFrame>().single()
    private fun productHeader(activity: Activity) =
        views(frame(activity)).single { it.tag == "control-product-header" } as ViewGroup
    private fun settingsHeader(activity: Activity) = views(frame(activity)).filterIsInstance<ReverbSettingsTopBar>().single()
    private fun selector(activity: Activity) = views(frame(activity)).filterIsInstance<NativeAdaptiveThemeSelector>().single()
    private fun views(root: View): Sequence<View> = sequenceOf(root) +
        ((root as? ViewGroup)?.descendants ?: emptySequence())

    /** Restricted to named header/selector/synthetic roots; never builds nodes for credential editors. */
    private fun action(root: View, label: String): View = views(root).filter { view ->
        if (!view.isClickable) false else {
            val node = view.createAccessibilityNodeInfo() ?: return@filter false
            try { node.text?.toString() == label || node.contentDescription?.toString() == label }
            finally { node.recycle() }
        }
    }.single()

    private fun visible(view: View) = view.isShown && view.getGlobalVisibleRect(Rect()) && view.width > 0 && view.height > 0
    private fun assertClickable(activity: Activity, view: View) {
        assertSame(activity, runner.readyActivity())
        assertTrue(view.isAttachedToWindow && visible(view) && view.isEnabled)
        val node = requiredNode(view)
        try { assertTrue(node.isEnabled && node.isClickable && node.isVisibleToUser) } finally { node.recycle() }
    }
    private fun requiredNode(view: View): AccessibilityNodeInfo =
        checkNotNull(view.createAccessibilityNodeInfo()) { "Required public action has no accessibility node" }
    private fun click(activity: Activity, view: View) {
        assertClickable(activity, view)
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
    }
    private fun relativeBounds(parent: ViewGroup, child: View) = Rect(0, 0, child.width, child.height).also {
        parent.offsetDescendantRectToMyCoords(child, it)
    }
    private fun night(config: Configuration) = config.uiMode and Configuration.UI_MODE_NIGHT_MASK
    private fun expectedNight(mode: NativeThemeMode, system: Int) = when (mode) {
        NativeThemeMode.LIGHT -> Configuration.UI_MODE_NIGHT_NO
        NativeThemeMode.DARK -> Configuration.UI_MODE_NIGHT_YES
        NativeThemeMode.SYSTEM -> system
    }
    private fun dp(view: View, value: Int) = (value * view.resources.displayMetrics.density).roundToInt()
    private fun exact(value: Int) = View.MeasureSpec.makeMeasureSpec(value, View.MeasureSpec.EXACTLY)
    private fun measure(view: View, width: Int, height: Int) {
        view.measure(exact(width), exact(height)); view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }
    private fun await(condition: String, predicate: () -> Boolean) = ControlPhysicalUi.await(runner, condition, predicate)
    private fun <T> main(operation: () -> T): T = ControlPhysicalUi.main(runner, operation)
}

/** Two existing artwork observation sites only; no generic soft-assertion or retry facility. */
internal class ControlArtworkFailureDeferral {
    private val failures = ArrayList<AssertionError>(2)

    fun retain(failure: AssertionError) {
        check(failures.size < 2) { "Only the initial and restored artwork observations may be deferred" }
        failures.add(failure)
    }

    fun attachTo(primary: Throwable) {
        // Suppression is diagnostic: never replace a later ownership/geometry/cleanup failure.
        try {
            for (failure in failures) {
                if (failure !== primary && primary.suppressed.none { it === failure }) {
                    primary.addSuppressed(failure)
                }
            }
        } catch (_: Throwable) { /* Preserve primary if diagnostic aggregation cannot complete. */ }
    }

    fun finish() {
        if (failures.isEmpty()) return
        val primary = failures[0]
        attachTo(primary)
        throw primary
    }
}
