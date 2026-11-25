package dev.aicore.app.phone.qa

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import org.junit.Assert.*
import smallthingz.ui.components.NativeChip
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeGrainPreset
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSegmentedChoice
import smallthingz.ui.components.NativeSegmentedControl
import smallthingz.ui.components.NativeSegmentedPresentation
import smallthingz.ui.controls.ControlPalette
import smallthingz.ui.graphics.NoiseDrawable
import smallthingz.ui.graphics.NoiseTexture
import smallthingz.ui.reverb.ReverbDesign
import java.util.Arrays

/**
 * Finite mounted visibility/retirement regression in the existing positively owned window.
 * The current compiled Reverb recipe supplies both subject and reference palettes/geometry.
 * Automatic sampling is observed before any explicit first-visible software draw. Pixel equality
 * below qualifies the public software drawing path, not private ink fields or compositor pixels.
 * The window-not-visible branch is deliberately not exercised: this fixture cannot hide a window.
 */
internal class ControlSelectionVisibilityFixture(
    private val runner: ControlPhysicalRunner,
    private val activity: Activity,
) {
    private var fixture: Fixture? = null
    private var task = -1
    private var nonce: String? = null
    private var decor: View? = null
    private var originalUiMode = 0

    fun verify() {
        var primary: Throwable? = null
        try {
            main {
                assertSame(activity, runner.readyActivity())
                task = activity.taskId
                nonce = requireNotNull(runner.taskNonce(activity))
                decor = activity.window.decorView
                originalUiMode = activity.resources.configuration.uiMode
                NoiseTexture.prepare()
            }
            await("shared grain available for exact selection pixels") {
                guard()
                NoiseTexture.shader(NoiseDrawable.SEED_BACKGROUND) != null
            }
            main {
                guard()
                val f = Fixture(activity)
                fixture = f // Retain cleanup ownership before attaching anything.
                activity.addContentView(f.mount, ViewGroup.LayoutParams(-1, -1))
                f.mountParent = f.mount.parent as ViewGroup
            }
            val f = requireNotNull(fixture)
            await("selection fixture naturally laid out in the owned window") {
                guard()
                f.control.isLaidOut && !f.control.isLayoutRequested &&
                    f.mount.isAttachedToWindow && f.mount.hasWindowFocus()
            }
            draw(f)
            var previous = main {
                guard()
                assertFullyVisible(f)
                pixels(f.control).also { f.presentation.reset() }
            }
            draw(f, observe = { assertSampled(f, "visible automatic positive control") })

            for (hidden in intArrayOf(View.GONE, View.INVISIBLE)) {
                draw(f, change = { f.ancestor.visibility = hidden })
                main {
                    guard()
                    assertTrue(f.control.isAttachedToWindow)
                    assertFalse(f.control.isShown)
                    f.dark = !f.dark
                    f.palette = ReverbDesign.theme(activity, f.dark).palette.settingsControls
                    f.selected = if (f.selected == "one") "two" else "one"
                    f.options = listOf(NativeChoice("one", "One $hidden"), NativeChoice("two", "Two $hidden"))
                    f.control.bind(f.options, f.selected, f.palette)
                    // Bind may legitimately do synchronous work. Only subsequent real window
                    // traversals are counted as automatic hidden work.
                    f.presentation.reset()
                }
                repeat(3) { draw(f) }
                main {
                    guard()
                    assertTrue(f.control.isAttachedToWindow)
                    assertFalse(f.control.isShown)
                    assertNoSamples(f, "hidden ancestor $hidden")
                }
                var first: Snapshot? = null
                draw(f, change = { f.ancestor.visibility = View.VISIBLE }, observe = {
                    assertFullyVisible(f)
                    // OnDraw follows real window pre-draw. Test this before pixels(): that
                    // explicit public draw also prepares and must not masquerade as automatic work.
                    assertSampled(f, "first visible pre-draw after $hidden")
                    assertSelection(f.control, f)
                    first = snapshot(f.control)
                })
                main {
                    guard()
                    val actual = requireNotNull(first)
                    withReference(f, f.palette) { reference ->
                        val expected = snapshot(reference)
                        assertEquals(expected.selected, actual.selected)
                        assertEquals(expected.labels, actual.labels)
                        assertArrayEquals("First-visible state: exact matched-library software pixels",
                            expected.pixels, actual.pixels)
                    }
                    assertFalse("Hidden palette/selection/label changes must affect pixels",
                        Arrays.equals(previous, actual.pixels))
                    withReference(f, f.palette.copy(surfacePreset = NativeGrainPreset(0f, 0f))) { flat ->
                        assertFalse("The reference must exercise real shared grain",
                            Arrays.equals(pixels(flat), actual.pixels))
                    }
                    assertEquals(0, f.requests)
                    previous = actual.pixels
                }
            }

            val retainedWidth = main {
                guard()
                assertFullyVisible(f)
                val width = f.control.width
                f.ancestor.removeView(f.control)
                assertFalse(f.control.isAttachedToWindow)
                f.presentation.reset()
                width
            }
            repeat(2) { draw(f) }
            main {
                guard()
                assertNoSamples(f, "detached observer retirement")
                f.dark = !f.dark
                f.palette = ReverbDesign.theme(activity, f.dark).palette.settingsControls
                f.selected = "two"
                f.control.bind(f.options, f.selected, f.palette)
                layoutDetached(f.control, retainedWidth)
                f.presentation.reset()
                val explicit = snapshot(f.control)
                assertSampled(f, "detached explicit drawing remains supported")
                assertSelection(f.control, f)
                withReference(f, f.palette) { reference ->
                    val expected = snapshot(reference)
                    assertEquals(expected.selected, explicit.selected)
                    assertEquals(expected.labels, explicit.labels)
                    assertArrayEquals(expected.pixels, explicit.pixels)
                }
                f.presentation.reset()
                f.ancestor.addView(f.control, FrameLayout.LayoutParams(-1, -2))
            }
            draw(f, observe = {
                assertFullyVisible(f)
                assertSampled(f, "reattachment restores automatic preparation")
            })
            main {
                guard()
                f.control.close()
                f.retired = true
                f.presentation.reset()
            }
            repeat(2) { draw(f) }
            main {
                guard()
                assertNoSamples(f, "closed attached owner")
                pixels(f.control)
                assertNoSamples(f, "explicit drawing must not revive a closed owner")
                assertEquals(0, f.requests)
            }
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            try {
                // Even after a readiness failure, clean only the exact fixture objects we own.
                // Do not require renewed focus, close an Activity, or touch a replacement window.
                main {
                    fixture?.let { f ->
                        try {
                            val parent = f.mount.parent
                            if (parent != null) {
                                assertSame("Temporary fixture must not move to another parent", f.mountParent, parent)
                                (parent as ViewGroup).removeView(f.mount)
                            }
                            assertFalse(f.mount.isAttachedToWindow)
                        } finally {
                            if (!f.retired) { f.control.close(); f.retired = true }
                        }
                    }
                }
            } catch (cleanup: Throwable) {
                val failed = primary
                if (failed == null) throw cleanup else failed.addSuppressed(cleanup)
            }
        }
    }

    /** Public grouped Settings recipe, with independently counted surface and range suppliers. */
    private class CountedPresentation(context: Context) : NativeSegmentedPresentation {
        override val surface = NativeGroupLayout(context,
            ReverbDesign.appearance.settingsSelectors.segmented.surfaceRadiusDp)
        var colorReads = 0
        var rangeReads = 0
        override fun setContent(content: View) = surface.addRow(content, NativeGroupLayout.LayoutParams(-1, -2))
        override fun bindSurface(palette: ControlPalette) {
            surface.setSurfacePreset(palette.surfacePreset)
            surface.setPalette(palette.surface, palette.outline)
        }
        override val paintedSurfaceColor: Int get() { colorReads++; return surface.paintedFillColor }
        override val paintedTextSurface: Long get() { rangeReads++; return surface.paintedTextSurface }
        fun reset() { colorReads = 0; rangeReads = 0 }
    }

    private class Fixture(activity: Activity) {
        var dark = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        var palette = ReverbDesign.theme(activity, dark).palette.settingsControls
        var options = listOf(NativeChoice("one", "One"), NativeChoice("two", "Two"))
        var selected = "one"
        var requests = 0
        var retired = false
        val presentation = CountedPresentation(activity)
        val control = NativeSegmentedControl(activity, palette,
            ReverbDesign.appearance.settingsSelectors.segmented,
            activity.resources.displayMetrics.density, { true }, presentation).apply {
            bind(options, selected, palette)
            onSelectionRequest = { requests++; false }
        }
        val ancestor = FrameLayout(activity).apply { addView(control, FrameLayout.LayoutParams(-1, -2)) }
        val mount = FrameLayout(activity).apply {
            // Keep the actual app's keyboard focus untouched; both pixel fixtures are idle.
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            isFocusable = false
            addView(ancestor, FrameLayout.LayoutParams(-1, -2))
        }
        var mountParent: ViewGroup? = null
    }

    private data class Snapshot(val pixels: IntArray, val selected: String, val labels: List<String>)

    private fun choices(control: NativeSegmentedControl): NativeSegmentedChoice {
        val found = ArrayList<NativeSegmentedChoice>()
        fun visit(view: View) {
            if (view is NativeSegmentedChoice) found.add(view)
            if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
        }
        visit(control)
        assertEquals("One public choice container", 1, found.size)
        return found[0]
    }

    private fun assertSelection(control: NativeSegmentedControl, f: Fixture) {
        val row = choices(control)
        assertEquals(f.selected, row.selectedId)
        assertEquals(f.options.size, row.childCount)
        var checked = 0
        for (index in 0 until row.childCount) {
            val chip = row.getChildAt(index) as? NativeChip ?: error("Expected public NativeChip")
            assertEquals(f.options[index].label.toString(), chip.text.toString())
            val node = requireNotNull(chip.createAccessibilityNodeInfo())
            try { assertTrue(node.isCheckable); assertEquals(chip.isChecked, node.isChecked) }
            finally { node.recycle() }
            if (chip.isChecked) checked++
        }
        assertEquals(1, checked)
    }

    private fun snapshot(control: NativeSegmentedControl): Snapshot {
        val row = choices(control)
        val labels = ArrayList<String>()
        for (index in 0 until row.childCount) {
            val chip = row.getChildAt(index) as? NativeChip ?: error("Expected public NativeChip")
            labels.add(chip.text.toString())
        }
        return Snapshot(pixels(control), requireNotNull(row.selectedId), labels)
    }

    private fun withReference(f: Fixture, palette: ControlPalette, block: (NativeSegmentedControl) -> Unit) {
        val reference = ReverbDesign.appearance.settingsSelectors.createSegmentedControl(activity, palette)
        try {
            reference.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            reference.bind(f.options, f.selected, palette)
            reference.layoutDirection = f.control.layoutDirection
            layoutDetached(reference, f.control.width)
            block(reference)
        } finally { reference.close() }
    }

    private fun layoutDetached(view: View, width: Int) {
        assertFalse("Manual layout is permitted only for detached owned references", view.isAttachedToWindow)
        assertTrue(width > 0)
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun pixels(view: View): IntArray {
        assertTrue(view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        return try {
            view.draw(Canvas(bitmap))
            IntArray(view.width * view.height).also { bitmap.getPixels(it, 0, view.width, 0, 0, view.width, view.height) }
        } finally { bitmap.recycle() }
    }

    private fun assertSampled(f: Fixture, why: String) {
        assertTrue("$why: surface supplier", f.presentation.colorReads > 0)
        assertTrue("$why: range supplier", f.presentation.rangeReads > 0)
    }
    private fun assertNoSamples(f: Fixture, why: String) {
        assertEquals("$why: surface supplier", 0, f.presentation.colorReads)
        assertEquals("$why: range supplier", 0, f.presentation.rangeReads)
    }
    private fun assertFullyVisible(f: Fixture) {
        assertTrue(f.control.isAttachedToWindow && f.control.isShown && f.control.hasWindowFocus())
        assertEquals(View.VISIBLE, f.control.windowVisibility)
        val visible = Rect()
        assertTrue(f.control.getGlobalVisibleRect(visible))
        assertEquals(f.control.width, visible.width())
        assertEquals(f.control.height, visible.height())
    }

    /** Observe a real window traversal; never invoke a foreground listener or pretend attachment. */
    private fun draw(f: Fixture, change: () -> Unit = {}, observe: () -> Unit = {}) {
        var done = false
        var seen = false
        var failure: Throwable? = null
        var observer: ViewTreeObserver? = null
        val completion = Runnable { done = true }
        val listener = ViewTreeObserver.OnDrawListener {
            if (!seen) {
                seen = true
                try { guard(); observe() } catch (caught: Throwable) { failure = caught }
                if (!f.mount.post(completion)) {
                    if (failure == null) failure = AssertionError("Owned draw completion was not posted")
                    done = true
                }
            }
        }
        try {
            main {
                guard()
                assertTrue(f.mount.isAttachedToWindow && f.mount.isShown)
                observer = f.mount.viewTreeObserver
                requireNotNull(observer).addOnDrawListener(listener)
                change()
                f.mount.postInvalidateOnAnimation()
            }
            await("real selection fixture window draw") { guard(); done }
            main { failure?.let { throw it } }
        } finally {
            main {
                observer?.takeIf { it.isAlive }?.removeOnDrawListener(listener)
                f.mount.removeCallbacks(completion)
            }
        }
    }

    private fun guard() {
        assertSame("Only the same presently ready owner may advance the fixture", activity, runner.readyActivity())
        assertFalse(activity.isDestroyed)
        assertEquals(task, activity.taskId)
        assertEquals(nonce, runner.taskNonce(activity))
        assertSame(decor, activity.window.decorView)
        assertEquals(originalUiMode, activity.resources.configuration.uiMode)
    }
    private fun await(label: String, predicate: () -> Boolean) = ControlPhysicalUi.await(runner, label, predicate)
    private fun <T> main(operation: () -> T): T = ControlPhysicalUi.main(runner, operation)
}
