package dev.aicore.app.phone.browser

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.descendants
import dev.aicore.app.phone.PhoneStyle
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import smallthingz.ui.components.NativeChip
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeRangeSlider
import smallthingz.ui.components.NativeSegmentedChoice
import smallthingz.ui.components.NativeSlider
import smallthingz.ui.components.NativeThemeMode
import smallthingz.ui.components.NativeToggleRow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w380dp-h640dp-port-mdpi",
    instrumentedPackages = ["smallthingz.ui.animation.view"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class DrawingAppPageHostTest {
    private val source = """
        {"layout":"detail","submit":"Preview","groups":[{"id":"message","label":"Message"}],"inputs":[
          {"id":"name","label":"Name","type":"text","group":"message","default":"Ada"},
          {"id":"upper","label":"Uppercase","type":"toggle","default":false},
          {"id":"ratio","label":"Ratio","type":"number","min":0,"max":2,"default":1.5},
          {"id":"tone","label":"Tone","type":"choice","default":"quiet","options":[
            {"label":"Quiet","value":"quiet"},{"label":"Loud","value":"loud"}]},
          {"id":"copies","label":"Copies","type":"slider","min":2,"max":8,"step":2,"default":4}
        ]}
    """.trimIndent()

    private val rangeForm = """
        {"submit":"Apply","inputs":[
          {"id":"stop","label":"Stop","type":"slider","min":0,"max":10,"step":2,"default":6},
          {"id":"title","label":"Title","type":"text","default":"Initial"},
          {"id":"resume","label":"Resume","type":"slider","min":0,"max":10,"step":2,"default":2}
        ],"ranges":[{"id":"window","label":"Window","lower":"resume","upper":"stop","minGap":2,"unit":"%"}]}
    """.trimIndent()

    private class Endpoint {
        val submissions = mutableListOf<Map<String, String>>()
        val replies = mutableListOf<(Result<String>) -> Unit>()
        var cancellations = 0

        fun submit(values: Map<String, String>, reply: (Result<String>) -> Unit): Closeable {
            submissions.add(values.toMap())
            replies.add(reply)
            return Closeable { cancellations++ }
        }
    }

    private fun mount(activity: Activity, source: String, endpoint: Endpoint,
                      width: Int = 380, height: Int = 640, mode: NativeThemeMode = NativeThemeMode.LIGHT): DrawingAppPage {
        val style = PhoneStyle(activity, mode)
        activity.window.setBackgroundDrawable(style.background())
        val page = DrawingAppPage(activity, style,
            DrawingAppSpec.parse(source), { true }, endpoint::submit)
        activity.setContentView(page.view)
        val decor = activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, width, height)
        shadowOf(Looper.getMainLooper()).idle()
        return page
    }

    private val DrawingAppPage.button get() = view.descendants.filterIsInstance<NativeMaterialButtonView>().single()
    private fun DrawingAppPage.reveal(target: View): Rect {
        assertTrue(target.width > 0 && target.height > 0)
        target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height), true)
        shadowOf(Looper.getMainLooper()).idle()
        val visible = Rect()
        val viewport = Rect()
        assertTrue(view.getGlobalVisibleRect(viewport))
        assertTrue(target.getGlobalVisibleRect(visible))
        assertEquals(target.width, visible.width())
        assertEquals(target.height, visible.height())
        assertTrue("The full target fits inside the form viewport", viewport.contains(visible))
        return visible
    }

    private fun DrawingAppPage.click(target: View = button): Boolean {
        reveal(target)
        return target.performClick()
    }

    private fun DrawingAppPage.hasResult(value: String) =
        view.descendants.filterIsInstance<TextView>().any { it.isShown && it.text.toString() == value }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h420dp-port-night-mdpi")
    fun compactDarkFormAcceptsImeInputAndScrollsToPaintedActionAtDoubleFontScale() {
        RuntimeEnvironment.setFontScale(2f)
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = owner.get()
        val endpoint = Endpoint()
        try {
            assertEquals(2f, activity.resources.configuration.fontScale, 0f)
            // Put the text editor in the first section, with the remaining controls between it and Preview.
            val compactForm = source.replace("\"group\":\"message\",", "")
            mount(activity, compactForm, endpoint, 320, 420, NativeThemeMode.DARK).use { page ->
                owner.topActivityResumed(true).windowFocusChanged(true)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
                assertTrue(page.view.isAttachedToWindow && page.view.isLaidOut && page.view.hasWindowFocus())
                page.setSubmissionEnabled(true)
                val editor = page.view.descendants.filterIsInstance<EditText>().single { it.text.toString() == "Ada" }
                page.reveal(editor)
                assertTrue(editor.requestFocusFromTouch())
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
                assertSame(editor, activity.window.decorView.findFocus())
                assertTrue(editor.hasWindowFocus())
                val input = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
                try {
                    editor.selectAll()
                    assertTrue(input.commitText("Grace", 1))
                    assertEquals("Grace", editor.text.toString())
                } finally { input.closeConnection() }
                assertTrue(endpoint.submissions.isEmpty())

                val action = page.button
                val before = Rect()
                assertFalse("The submit target starts outside or clipped by the compact viewport",
                    action.getGlobalVisibleRect(before) && before.height() == action.height)
                val startY = page.view.scrollY
                val bounds = page.reveal(action)
                assertTrue("Public reveal scrolled the form to Preview", page.view.scrollY > startY)
                val viewport = Rect()
                assertTrue(page.view.getGlobalVisibleRect(viewport))
                captureAction(activity.window.decorView, viewport, bounds)
                assertTrue(action.performClick())
                assertEquals("Grace", endpoint.submissions.single()["name"])
            }
        } finally { owner.pause().stop().destroy() }
    }

    private fun captureAction(decor: View, viewport: Rect, bounds: Rect) {
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        try {
            decor.draw(Canvas(bitmap))
            assertEquals(320, bitmap.width)
            assertEquals(420, bitmap.height)
            assertTrue(Rect(0, 0, bitmap.width, bitmap.height).contains(viewport))
            var darkSamples = 0
            var samples = 0
            for (y in viewport.top until viewport.bottom step 8) for (x in viewport.left until viewport.right step 8) {
                val pixel = bitmap.getPixel(x, y)
                if (Color.alpha(pixel) == 255 && Color.luminance(pixel) < 0.2f) darkSamples++
                samples++
            }
            assertTrue("The rendered form has a dark surface", darkSamples > samples / 2)
            var minInk = 255
            var maxInk = 0
            for (y in bounds.top until bounds.bottom) for (x in bounds.left until bounds.right) {
                val pixel = bitmap.getPixel(x, y)
                if (Color.alpha(pixel) == 0) continue
                val ink = (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel)) / 3
                minInk = minOf(minInk, ink)
                maxInk = maxOf(maxInk, ink)
            }
            assertTrue("The visible action paints contrasting pixels", maxInk - minInk > 32)
            System.getProperty("control.drawing.output")?.let { directory ->
                Files.newOutputStream(Path.of(directory, "drawing-compact-dark-font2.png")).use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        } finally { bitmap.recycle() }
    }

    @Test fun actualControlsSubmitEditedValuesOnlyOnExplicitAction() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible().windowFocusChanged(true)
        val endpoint = Endpoint()
        try {
            mount(owner.get(), source, endpoint).use { page ->
                assertFalse(page.button.isEnabled)
                page.click()
                page.setSubmissionEnabled(true)
                val name = page.view.descendants.filterIsInstance<EditText>().single { it.text.toString() == "Ada" }
                val number = page.view.descendants.filterIsInstance<EditText>().single { it.text.toString() == "1.5" }
                name.setText("Grace")
                number.setText("3")
                page.view.descendants.filterIsInstance<NativeSlider>().single().progress = 3
                assertTrue(page.click(page.view.descendants.filterIsInstance<NativeToggleRow>().single()))
                val choice = page.view.descendants.filterIsInstance<NativeSegmentedChoice>().single()
                assertTrue(page.click(choice.descendants.filterIsInstance<NativeChip>().single { it.text.toString() == "Loud" }))
                assertTrue(endpoint.submissions.isEmpty())
                page.click()
                assertTrue("Number outside bounds", endpoint.submissions.isEmpty())
                number.setText("0.5")
                assertTrue(page.click())
                page.click()
                assertEquals(listOf(mapOf("name" to "Grace", "upper" to "true", "ratio" to "0.5",
                    "tone" to "loud", "copies" to "8")), endpoint.submissions)
                endpoint.replies.single()(Result.success("Hello Grace"))
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue(page.hasResult("Hello Grace"))
                assertTrue(page.button.isEnabled)
            }
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun recreatedFormRestoresTypedDraftsIncludingUnfinishedNumberWithoutSubmitting() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible().windowFocusChanged(true)
        val endpoint = Endpoint()
        try {
            val saved = mount(owner.get(), source, endpoint).use { page ->
                page.setSubmissionEnabled(true)
                val editors = page.view.descendants.filterIsInstance<EditText>()
                editors.single { it.text.toString() == "Ada" }.setText("Lin")
                editors.single { it.text.toString() == "1.5" }.setText("-")
                assertTrue(page.click(page.view.descendants.filterIsInstance<NativeToggleRow>().single()))
                val loud = page.view.descendants.filterIsInstance<NativeChip>().single { it.text.toString() == "Loud" }
                assertTrue(page.click(loud))
                page.view.descendants.filterIsInstance<NativeSlider>().single().progress = 2
                page.snapshotDraft()
            }
            val parcel = Parcel.obtain()
            val draft = try {
                parcel.writeBundle(saved)
                parcel.setDataPosition(0)
                requireNotNull(parcel.readBundle())
            } finally { parcel.recycle() }

            mount(owner.get(), source, endpoint).use { page ->
                page.setSubmissionEnabled(true)
                val name = page.view.descendants.filterIsInstance<EditText>().single { it.text.toString() == "Ada" }
                val number = page.view.descendants.filterIsInstance<EditText>().single { it.text.toString() == "1.5" }
                val defaults = page.snapshotDraft()
                for (bad in listOf(
                    Bundle(draft).apply { putString("text/name", "x".repeat(DrawingAppSpec.MAX_TEXT + 1)) },
                    Bundle(draft).apply { remove("number/ratio"); putString("text/ratio", "-") },
                    Bundle(draft).apply { remove("text/name"); putString("text/other", "Lin") },
                    Bundle(draft).apply { putString("choice/tone", "unknown") },
                    Bundle(draft).apply { putString("slider/copies", "5") },
                    Bundle(draft).apply { putString("toggle/upper", "1") },
                )) {
                    assertFalse(page.restoreDraft(bad))
                    val current = page.snapshotDraft()
                    for (key in defaults.keySet()) assertEquals(defaults.getString(key), current.getString(key))
                }
                assertTrue(page.restoreDraft(draft))
                assertEquals("Lin", name.text.toString())
                assertEquals("-", number.text.toString())
                assertNull(number.error)
                assertTrue(page.view.descendants.filterIsInstance<NativeChip>().single { it.text.toString() == "Loud" }.isChecked)
                assertEquals(2, page.view.descendants.filterIsInstance<NativeSlider>().single().progress)
                assertTrue(endpoint.submissions.isEmpty())
                page.click()
                assertTrue("Unfinished numeric draft still fails submit validation", endpoint.submissions.isEmpty())
                number.setText("2")
                assertTrue(page.click())
                assertEquals(mapOf("name" to "Lin", "upper" to "true", "ratio" to "2", "tone" to "loud", "copies" to "6"),
                    endpoint.submissions.single())
            }
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun cancelledReplyAndQueuedOldRevisionReplyCannotReplaceCurrentResult() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible().windowFocusChanged(true)
        val endpoint = Endpoint()
        try {
            mount(owner.get(), source, endpoint).use { old ->
                old.setSubmissionEnabled(true)
                assertTrue(old.click())
                old.setSubmissionEnabled(false)
                assertEquals(1, endpoint.cancellations)
                old.setSubmissionEnabled(true)
                endpoint.replies[0](Result.success("late after cancellation"))
                shadowOf(Looper.getMainLooper()).idle()
                assertFalse(old.hasResult("late after cancellation"))
                assertEquals(1, endpoint.submissions.size)

                assertTrue(old.click())
                endpoint.replies[1](Result.success("reply for old revision"))
                // The network callback has posted delivery. Replace the actual page before main runs.
                old.close()
                assertEquals(2, endpoint.cancellations)
                mount(owner.get(), source.replace("Ada", "Lin"), endpoint).use { current ->
                    current.setSubmissionEnabled(true)
                    assertEquals(2, endpoint.submissions.size)
                    assertFalse(current.hasResult("reply for old revision"))
                    assertFalse(old.view.descendants.filterIsInstance<TextView>().any {
                        it.text.toString() == "reply for old revision"
                    })
                    assertTrue(current.click())
                    assertEquals("Lin", endpoint.submissions.last()["name"])
                    endpoint.replies[2](Result.success("Hello Lin"))
                    shadowOf(Looper.getMainLooper()).idle()
                    assertTrue(current.hasResult("Hello Lin"))
                }
            }
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun pairedSliderUsesTwoThumbsAndRestoresBothEndpointIdsBeforeExplicitSubmit() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible().windowFocusChanged(true)
        val endpoint = Endpoint()
        try {
            val saved = mount(owner.get(), rangeForm, endpoint).use { page ->
                page.setSubmissionEnabled(true)
                val slider = page.view.descendants.filterIsInstance<NativeRangeSlider>().single()
                assertFalse(page.view.descendants.any { it is NativeSlider })
                page.reveal(slider)
                fun setThumb(label: String, target: Float) {
                    val thumb = slider.descendants.single { it.contentDescription == label }
                    assertTrue(thumb.isFocusable)
                    assertTrue(thumb.performAccessibilityAction(
                        AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                        Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, target) }))
                }
                setThumb("Window, Stop %", 10f)
                setThumb("Window, Resume %", 10f)
                assertEquals(8..10, slider.lower..slider.upper)
                assertTrue(page.hasResult("Window  8–10%"))
                page.view.descendants.filterIsInstance<EditText>().single().setText("Edited")
                page.snapshotDraft()
            }
            mount(owner.get(), rangeForm, endpoint).use { page ->
                page.setSubmissionEnabled(true)
                val slider = page.view.descendants.filterIsInstance<NativeRangeSlider>().single()
                val title = page.view.descendants.filterIsInstance<EditText>().single()
                for (invalid in listOf("10", "12", "9", "08")) {
                    assertFalse(page.restoreDraft(Bundle(saved).apply { putString("slider/resume", invalid) }))
                    assertEquals(2..6, slider.lower..slider.upper)
                    assertEquals("Initial", title.text.toString())
                }
                assertTrue(page.restoreDraft(saved))
                assertEquals(8..10, slider.lower..slider.upper)
                assertTrue(page.hasResult("Window  8–10%"))
                assertTrue(endpoint.submissions.isEmpty())
                assertTrue(page.click())
                assertEquals(listOf(mapOf("resume" to "8", "stop" to "10", "title" to "Edited")),
                    endpoint.submissions)
            }
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun rangeSchemaRequiresDistinctCompatibleSliderEndpointsAndFeasibleDefaults() {
        fun rejected(mutate: (JSONObject, JSONObject, JSONObject) -> Unit) {
            val form = JSONObject(rangeForm)
            mutate(form, form.getJSONArray("ranges").getJSONObject(0), form.getJSONArray("inputs").getJSONObject(2))
            assertThrows(IllegalArgumentException::class.java) { DrawingAppSpec.parse(form.toString()) }
        }
        rejected { _, range, _ -> range.put("lower", "missing") }
        rejected { _, range, _ -> range.put("lower", "title") }
        rejected { _, range, _ -> range.put("lower", "stop") }
        rejected { form, range, _ -> form.getJSONArray("ranges").put(JSONObject(range.toString()).put("id", "other")) }
        rejected { form, _, low ->
            form.put("groups", org.json.JSONArray().put(JSONObject().put("id", "g").put("label", "Group")))
            low.put("group", "g")
        }
        rejected { _, _, low -> low.put("max", 11) }
        rejected { _, _, low -> low.put("step", 1) }
        rejected { form, _, low -> low.put("max", 11); form.getJSONArray("inputs").getJSONObject(0).put("max", 11) }
        rejected { _, range, _ -> range.put("minGap", -2) }
        rejected { _, range, _ -> range.put("minGap", 1) }
        rejected { _, range, _ -> range.put("minGap", 6) }
        rejected { _, _, low -> low.put("default", 8) }
        val optional = JSONObject(rangeForm)
        optional.getJSONArray("ranges").getJSONObject(0).apply { remove("minGap"); remove("unit") }
        optional.getJSONArray("inputs").getJSONObject(2).put("default", 6)
        val range = DrawingAppSpec.parse(optional.toString()).ranges.single()
        assertEquals(6..6, range.initial)
        assertEquals(0, range.minGap)
        assertEquals("", range.unit)
    }

    @Test fun rejectsMalformedOversizedAndUnsupportedFormsBeforeRendering() {
        val invalid = listOf(source + " trailing", source.replace("1.5", "3.5"),
            source.replace("\"type\":\"text\",", ""), source.replace("\"type\":\"text\"", "\"type\":null"),
            source.replace("\"type\":\"text\"", "\"type\":42"), source.replace("\"type\":\"text\"", "\"type\":\"script\""),
            source.replace("\"ratio\"", "\"upper\""), source.replace("\"message\",\"default\"", "\"missing\",\"default\""),
            source.replace("\"default\":4", "\"default\":5"), source.replace("\"quiet\",\"options\"", "\"other\",\"options\""),
            source.replace("\"detail\"", "\"accordion\""), source.replace("\"submit\":", "\"monitor\":\"cpu\",\"submit\":"),
            " ".repeat(DrawingAppSpec.MAX_BYTES) + source)
        for (input in invalid) assertThrows(IllegalArgumentException::class.java) { DrawingAppSpec.parse(input) }
    }
}
