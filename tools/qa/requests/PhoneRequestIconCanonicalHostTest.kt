package dev.aicore.app.phone

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.PixelFormat
import android.graphics.ColorFilter
import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import androidx.core.graphics.PathParser
import android.graphics.drawable.Drawable
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.ImageView
import dev.aicore.app.R
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import org.junit.runner.RunWith
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import smallthingz.ui.components.CachedPathIconDrawable
import smallthingz.ui.components.NativePermissionDialog
import smallthingz.ui.components.NativeThemeMode

/** Supplemental Reverb pixel oracle; original 34db strict legacy-RGBA failure is preserved.
 * Independent retained SVG path -> ALPHA_8 -> SrcIn -> 1:1 composite, through
 * real ImageView FIT_CENTER. Does not call the shared renderer for its oracle.
 * Legacy VectorDrawable differences are diagnostic only; geometry is pinned independently.
 * Exact shared-pipeline RGBA, opaque ink, resize and cache-enlargement controls are mandatory.
 * No Activity/dialog/provider/physical-device acceptance is implied.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "en-rUS-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class PhoneRequestIconCanonicalHostTest {
    @Test fun requestBellMatchesIndependentReverbPipeline() {
        bind(PhoneStyle::class.java, "appJar")
        bind(R::class.java, "appJar")
        bind(CachedPathIconDrawable::class.java, "sharedJar")
        bind(NativePermissionDialog::class.java, "sharedJar")
        val bellSource = Files.readAllBytes(Path.of(required("bellSource")))
        assertEquals("4b375e46499e19f1a68804e169ec7c44a7fbfa6d32415674449f95a7074fe795",
            MessageDigest.getInstance("SHA-256").digest(bellSource).joinToString("") { "%02x".format(it.toInt() and 255) })
        val pathSource = Files.readAllBytes(Path.of(required("pathSource")))
        assertEquals("0c03f804852644750815e4b16625b1f4523392f562bbf0b706666ae4435f50be",
            MessageDigest.getInstance("SHA-256").digest(pathSource).joinToString("") { "%02x".format(it.toInt() and 255) })
        assertTrue(String(pathSource, Charsets.UTF_8).contains(">" + BELL_PATH + "</string>"))
        val output = Path.of(required("output"))
        assertTrue(Files.isDirectory(output))
        val differences = mutableListOf<String>()
        var compared = 0
        var negativeControls = 0
        for (dark in listOf(false, true)) for (density in listOf(1f, 1.5f, 2f, 3f)) {
            val mode = if (dark) NativeThemeMode.DARK else NativeThemeMode.LIGHT
            val config = Configuration(RuntimeEnvironment.getApplication().resources.configuration).apply {
                densityDpi = (160 * density).roundToInt()
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            val context = ContextThemeWrapper(RuntimeEnvironment.getApplication().createConfigurationContext(config),
                if (dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
            assertEquals(density, context.resources.displayMetrics.density, 0f)
            assertEquals("Packaged canonical path resolves without formatting", BELL_PATH, context.getString(R.string.rc_notifications_path))
            val xml = context.resources.getXml(R.drawable.rc_notifications)
            try {
                var paths = 0
                var event = xml.eventType
                while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    if (event == org.xmlpull.v1.XmlPullParser.START_TAG && xml.name == "path") {
                        paths++
                        val reference = xml.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "pathData", 0)
                        assertEquals("Packaged VectorDrawable references the canonical resource", R.string.rc_notifications_path, reference)
                        assertEquals(BELL_PATH, context.getString(reference))
                    }
                    event = xml.next()
                }
                assertEquals("One canonical bell path", 1, paths)
            } finally { xml.close() }
            val style = PhoneStyle(context, mode)
            // Both previous call sites must resolve the same ink as the new helper.
            assertEquals(style.colors.ink, style.reverbTheme.palette.ink)
            val current = requireNotNull(style.requestIcon())
            assertEquals(-1, current.intrinsicWidth)
            assertEquals(-1, current.intrinsicHeight)
            val previous = requireNotNull(context.getDrawable(R.drawable.rc_notifications)).mutate().apply {
                setTint(style.colors.ink)
            }
            val shapes = listOf(24 to 24, 40 to 40, 56 to 40, 24 to 24)
            for ((index, shape) in shapes.withIndex()) {
                val width = (shape.first * density).roundToInt()
                val height = (shape.second * density).roundToInt()
                val old = render(context, previous, width, height)
                val next = render(context, current, width, height)
                val oracle = render(context, IndependentBell(style.colors.ink), width, height)
                assertTrue("Current glyph must rasterize at measured bounds", next.matrixIdentity)
                val tag = "${if (dark) "dark" else "light"}-${density}-${index}-${width}x${height}"
                val a = pixels(old.bitmap)
                val b = pixels(next.bitmap)
                val expected = pixels(oracle.bitmap)
                val oracleMismatch = expected.indices.count { expected[it] != b[it] }
                var mismatch = 0
                var maskMismatch = 0
                var opaque = 0
                var wrongInk = 0
                var maximumAlphaDelta = 0
                for (p in a.indices) {
                    if (a[p] != b[p]) mismatch++
                    val alpha = Color.alpha(b[p])
                    val delta = kotlin.math.abs(Color.alpha(a[p]) - alpha)
                    if (delta != 0) maskMismatch++
                    maximumAlphaDelta = maxOf(maximumAlphaDelta, delta)
                    if (alpha == 255) {
                        opaque++
                        if (b[p] != style.colors.ink) wrongInk++
                    }
                }
                assertTrue("Nonempty opaque bell: $tag", opaque > 0)
                assertEquals("Opaque pixels use actual style ink: $tag", 0, wrongInk)
                println("GLYPH $tag pixels=${a.size} rgbaMismatch=$mismatch maskMismatch=$maskMismatch maxAlphaDelta=$maximumAlphaDelta opaque=$opaque ink=${style.colors.ink.toUInt().toString(16)}")
                println("REVERB_ORACLE $tag exactRGBAMismatch=$oracleMismatch legacyAlphaMismatch=$maskMismatch opaqueWrongInk=$wrongInk")
                if (oracleMismatch != 0) differences += "$tag reverbRGBA=$oracleMismatch legacyAlphaDiagnostic=$maskMismatch"
                if (shape.first == 40) {
                    save(output.resolve("$tag-reference.png"), old.bitmap)
                    save(output.resolve("$tag-current.png"), next.bitmap)
                    save(output.resolve("$tag-independent-reverb.png"), oracle.bitmap)
                    val bell = requireNotNull(context.getDrawable(R.drawable.rc_notifications)).mutate()
                    bell.setBounds(0, 0, 24, 24)
                    val superseded = CachedPathIconDrawable(density, style.colors.ink) { canvas, _ -> bell.draw(canvas) }
                    val negative = render(context, superseded, width, height)
                    assertFalse("Negative control must expose 24dp cache enlargement: $tag", negative.matrixIdentity)
                    val n = pixels(negative.bitmap)
                    val changed = n.indices.count { n[it] != b[it] }
                    println("NEGATIVE_DEFAULT_INTRINSIC $tag rgbaMismatch=$changed")
                    assertTrue("Native pixels detect superseded cache enlargement: $tag", changed > 0)
                    negativeControls++
                }
                compared++
            }
        }
        assertEquals(32, compared)
        assertEquals(8, negativeControls)
        assertTrue("Exact independent Reverb RGBA differences: ${differences.joinToString("; ")}", differences.isEmpty())
        println("NATIVE_GLYPH_EQUIVALENCE pairs=$compared negativeControls=$negativeControls")
    }

    /** Fresh mask for every draw: independent of production cache/fit/asset callback. */
    private class IndependentBell(private val ink: Int) : Drawable() {
        private val geometry = requireNotNull(PathParser.createPathFromPathData(BELL_PATH))
        override fun getIntrinsicWidth() = -1
        override fun getIntrinsicHeight() = -1
        override fun draw(canvas: Canvas) {
            val side = minOf(bounds.width(), bounds.height())
            if (side <= 0) return
            val mask = Bitmap.createBitmap(side, side, Bitmap.Config.ALPHA_8)
            mask.density = Bitmap.DENSITY_NONE
            val target = Canvas(mask)
            target.scale(side / 24f, side / 24f)
            target.drawPath(geometry, Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                color = Color.WHITE
            })
            val composite = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = 255
                colorFilter = BlendModeColorFilter(ink, BlendMode.SRC_IN)
            }
            val saved = canvas.save()
            try {
                canvas.translate((bounds.left + (bounds.width() - side) / 2f).roundToInt().toFloat(),
                    (bounds.top + (bounds.height() - side) / 2f).roundToInt().toFloat())
                canvas.drawBitmap(mask, Rect(0, 0, side, side), Rect(0, 0, side, side), composite)
            } finally {
                canvas.restoreToCount(saved)
            }
        }
        override fun setAlpha(alpha: Int) { require(alpha == 255) }
        override fun setColorFilter(filter: ColorFilter?) { require(filter == null) }
        @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private data class Rendered(val bitmap: Bitmap, val matrixIdentity: Boolean)
    private fun render(context: Context, drawable: Drawable, width: Int, height: Int): Rendered {
        val image = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(3, 5, 3, 5)
            setImageDrawable(drawable)
        }
        val w = width + 6
        val h = height + 10
        image.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        image.layout(0, 0, w, h)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bitmap.density = Bitmap.DENSITY_NONE
        image.draw(Canvas(bitmap))
        return Rendered(bitmap, image.imageMatrix.isIdentity)
    }
    private fun pixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }
    private fun save(path: Path, bitmap: Bitmap) {
        Files.newOutputStream(path).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
    private fun required(name: String) = requireNotNull(System.getProperty("control.requestIcon.$name"))
    private fun bind(type: Class<*>, property: String) {
        val jar = Path.of(required(property)).toRealPath()
        val entry = type.name.replace('.', '/') + ".class"
        val resource = requireNotNull(type.getResource("/$entry"))
        assertEquals("jar:${jar.toUri().toURL()}!/$entry", resource.toExternalForm())
        java.util.zip.ZipFile(jar.toFile()).use { zip ->
            val expected = zip.getInputStream(zip.getEntry(entry)).use { it.readBytes() }
            val actual = resource.openStream().use { it.readBytes() }
            assertArrayEquals(expected, actual)
        }
    }
    companion object {
        private const val BELL_PATH = "M12,22C13.1,22 14,21.1 14,20H10C10,21.1 10.89,22 12,22ZM18,16V11C18,7.93 16.36,5.36 13.5,4.68V4C13.5,3.17 12.83,2.5 12,2.5C11.17,2.5 10.5,3.17 10.5,4V4.68C7.63,5.36 6,7.92 6,11V16L4,18V19H20V18Z"
        @JvmStatic fun main(args: Array<String>) {
            require(args.isEmpty())
            var assumptions = 0
            val core = JUnitCore()
            core.addListener(object : RunListener() {
                override fun testAssumptionFailure(failure: Failure) { assumptions++ }
            })
            val result = core.run(Request.method(PhoneRequestIconCanonicalHostTest::class.java, "requestBellMatchesIndependentReverbPipeline"))
            result.failures.forEach { System.err.println(it.trace) }
            println("GLYPH_RESULT run=${result.runCount} failures=${result.failureCount} ignored=${result.ignoreCount} assumptions=$assumptions")
            System.exit(if (result.wasSuccessful() && result.runCount == 1 && result.ignoreCount == 0 && assumptions == 0) 0 else 1)
        }
    }
}
