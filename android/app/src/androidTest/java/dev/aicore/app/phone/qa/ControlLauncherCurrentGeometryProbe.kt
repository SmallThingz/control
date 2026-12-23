package dev.aicore.app.phone.qa

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.VectorDrawable
import android.widget.ImageView
import dev.aicore.app.R
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs

/** Failure-only software experiment. Never draws, clones, binds or changes the live artwork.
 * Current public geometry supplies ONE history, not a recovered historical cache maximum.
 * All comparison operands come from this invocation; no historical hashes or tolerance.
 */
internal object ControlLauncherCurrentGeometryProbe {
    private class Sample(val bitmap: Bitmap) {
        val generation = bitmap.generationId
        val native = nativeBytes(bitmap)
        val argb = argbBytes(bitmap)
        fun unchanged() = generation == bitmap.generationId &&
            native.contentEquals(nativeBytes(bitmap)) && argb.contentEquals(argbBytes(bitmap))
        fun metadata() = JSONObject().put("width", bitmap.width).put("height", bitmap.height)
            .put("row_bytes", bitmap.rowBytes).put("byte_count", bitmap.byteCount)
            .put("config", bitmap.config?.name ?: JSONObject.NULL).put("density", bitmap.density)
            .put("premultiplied", bitmap.isPremultiplied).put("has_alpha", bitmap.hasAlpha())
            .put("color_space", bitmap.colorSpace?.name ?: JSONObject.NULL)
            .put("generation", generation).put("native_sha256", digest(native)).put("argb_sha256", digest(argb))
        fun sameRepresentation(other: Sample) = bitmap.width == other.bitmap.width && bitmap.height == other.bitmap.height &&
            bitmap.rowBytes == other.bitmap.rowBytes && bitmap.byteCount == other.bitmap.byteCount &&
            bitmap.config == other.bitmap.config && bitmap.density == other.bitmap.density &&
            bitmap.isPremultiplied == other.bitmap.isPremultiplied && bitmap.hasAlpha() == other.bitmap.hasAlpha() &&
            bitmap.colorSpace?.name == other.bitmap.colorSpace?.name
        fun compare(other: Sample) = JSONObject()
            .put("representation_equal", sameRepresentation(other))
            .put("native_equal", native.contentEquals(other.native))
            .put("argb_equal", argb.contentEquals(other.argb))
    }

    fun observe(mark: ImageView, actual: Bitmap, expected: Bitmap, canonical: Bitmap): JSONObject {
        val result = JSONObject().put("schema", "control-launcher-current-geometry-probe-v1")
            .put("status", "UNAVAILABLE")
            .put("native_byte_order", ByteOrder.nativeOrder().toString())
            .put("scope", "one_declared_software_history_only_not_captured_past_native_gpu_state")
            .put("omissions", "ancestor transforms, prior sizes/layouts/animations, hardware raster/cache history")
        val original = arrayOf(actual, expected, canonical)
        val names = arrayOf("actual", "expected", "canonical")
        val snapshots = ArrayList<Sample>(3)
        // Only newly allocated synthetic bitmaps enter this list; never recycle originals.
        val temporary = ArrayList<Bitmap>(7)
        var phase = "SNAPSHOT"
        try {
            for (bitmap in original) {
                check(bitmap.width == 96 && bitmap.height == 96 && bitmap.config == Bitmap.Config.ARGB_8888)
                check(bitmap.byteCount <= 73728)
                snapshots.add(Sample(bitmap))
            }
            phase = "GEOMETRY"
            check(mark.scaleType == ImageView.ScaleType.MATRIX)
            val bounds = Rect(requireNotNull(mark.drawable).bounds) // read-only public snapshot
            val matrix = Matrix(mark.imageMatrix)
            val values = FloatArray(9).also(matrix::getValues)
            val width = mark.width
            val height = mark.height
            val padding = intArrayOf(mark.paddingLeft, mark.paddingTop, mark.paddingRight, mark.paddingBottom)
            val crop = mark.cropToPadding
            check(width in 1..512 && height in 1..512 && mark.scrollX == 0 && mark.scrollY == 0)
            check(padding.all { it == 0 }) // This bounded experiment declares the observed zero-padding case.
            check(bounds.width() in 1..1024 && bounds.height() in 1..1024)
            check(abs(bounds.left) <= 1024 && abs(bounds.top) <= 1024)
            check(values.all { it.isFinite() && abs(it) <= 2048f })
            check(values[Matrix.MSKEW_X] == 0f && values[Matrix.MSKEW_Y] == 0f &&
                values[Matrix.MPERSP_0] == 0f && values[Matrix.MPERSP_1] == 0f && values[Matrix.MPERSP_2] == 1f)
            val productX = bounds.width() * abs(values[Matrix.MSCALE_X])
            val productY = bounds.height() * abs(values[Matrix.MSCALE_Y])
            check(productX >= 1f && productX <= 512f && productY >= 1f && productY <= 512f)
            check(mark.imageAlpha == 255 && mark.alpha == 1f && mark.imageTintList == null && mark.colorFilter == null)
            fun floats(v: FloatArray) = JSONArray().also { a -> v.forEach { a.put(it.toDouble()) } }
            result.put("declared_first_draw", JSONObject()
                .put("bitmap_width", width).put("bitmap_height", height)
                .put("drawable_bounds", JSONArray(listOf(bounds.left, bounds.top, bounds.right, bounds.bottom)))
                .put("image_matrix", floats(values))
                .put("matrix_float_bits", JSONArray().also { a -> values.forEach { a.put(it.toRawBits()) } })
                .put("padding", JSONArray(padding.toList())).put("crop_to_padding", crop)
                .put("clip", "software_bitmap_extent; optional ImageView crop at the same zero-padding extent")
                .put("float32_scaled_width", productX.toDouble()).put("float32_scaled_height", productY.toDouble())
                .put("positive_truncation_prediction_width", productX.toInt())
                .put("positive_truncation_prediction_height", productY.toInt())
                .put("prediction_role", "declared Canvas only; not observed native allocation or historical maximum"))
                .put("original_view_hardware_accelerated", mark.isHardwareAccelerated)
                .put("probe_canvas_hardware_accelerated", false)
                .put("resource", mark.resources.getResourceName(R.drawable.ic_rc_foreground))
                .put("resource_id", R.drawable.ic_rc_foreground)
                .put("density_dpi", mark.resources.configuration.densityDpi)
                .put("ui_mode", mark.resources.configuration.uiMode)
                .put("resource_theme", "current mark context; fresh96 reference must match this invocation")

            fun artwork(): Drawable {
                phase = "FRESH_XML"
                val parser = mark.resources.getXml(R.drawable.ic_rc_foreground)
                return try {
                    Drawable.createFromXml(mark.resources, parser, mark.context.theme).also { check(it is VectorDrawable) }
                } finally { parser.close() }
            }
            fun bitmap(w: Int, h: Int) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also(temporary::add)
            fun small(drawable: Drawable): Sample {
                phase = "SOFTWARE_DRAW"
                val output = bitmap(96, 96)
                drawable.setBounds(0, 0, 96, 96)
                val canvas = Canvas(output)
                check(!canvas.isHardwareAccelerated)
                drawable.draw(canvas)
                return Sample(output)
            }
            @Suppress("DEPRECATION")
            fun first(drawable: Drawable): Pair<Sample, JSONObject> {
                phase = "SOFTWARE_DRAW"
                val output = bitmap(width, height)
                drawable.bounds = Rect(bounds) // Fresh XML drawable ONLY.
                val canvas = Canvas(output)
                check(!canvas.isHardwareAccelerated)
                val saved = canvas.save()
                val total = FloatArray(9)
                try {
                    if (crop) canvas.clipRect(0, 0, width, height)
                    canvas.translate(padding[0].toFloat(), padding[1].toFloat())
                    canvas.concat(matrix) // No rounded or integer warm-size substitution.
                    val current = Matrix()
                    canvas.getMatrix(current)
                    current.getValues(total)
                    drawable.draw(canvas)
                } finally { canvas.restoreToCount(saved) }
                val sample = Sample(output)
                return sample to sample.metadata().put("canvas_matrix", floats(total))
            }
            val rows = JSONArray()
            result.put("samples", rows)
            fun row(name: String, sample: Sample, history: JSONObject? = null): JSONObject {
                val value = sample.metadata().put("name", name)
                    .put("second_canvas", "fresh identity software Canvas; bounds 0,0,96,96")
                    .put("compared_to_original_actual", sample.compare(snapshots[0]))
                if (history != null) value.put("first_draw", history)
                rows.put(value)
                return value
            }
            val fresh = small(artwork())
            row("fresh96", fresh)
                .put("compared_to_original_expected", fresh.compare(snapshots[1]))
                .put("compared_to_original_canonical", fresh.compare(snapshots[2]))
            phase = "BASELINE_MATCH"
            check(fresh.sameRepresentation(snapshots[1]) && fresh.sameRepresentation(snapshots[2]))
            check(fresh.native.contentEquals(snapshots[1].native) && fresh.argb.contentEquals(snapshots[1].argb) &&
                fresh.native.contentEquals(snapshots[2].native) && fresh.argb.contentEquals(snapshots[2].argb))
            val normal = artwork()
            val firstNormal = first(normal)
            val conditioned = small(normal)
            row("current_geometry_then96", conditioned, firstNormal.second).put("compared_to_fresh96", conditioned.compare(fresh))

            phase = "NEGATIVE_CONTROLS"
            val pixels = IntArray(96 * 96)
            conditioned.bitmap.getPixels(pixels, 0, 96, 0, 0, 96, 96)
            val opaque = requireNotNull(pixels.firstOrNull { it ushr 24 == 255 })
            val colored = artwork()
            val firstColored = first(colored)
            colored.colorFilter = PorterDuffColorFilter(opaque xor 0x00ffffff, PorterDuff.Mode.SRC_IN)
            val recolored = small(colored)
            row("same_geometry_then_recolor96", recolored, firstColored.second)
                .put("first_draw_compared_to_unmodified", firstColored.first.compare(firstNormal.first))
                .put("compared_to_unmodified_same_history", recolored.compare(conditioned))
                .put("control_change", "inverse RGB SRC_IN after first draw, before second")
            val faded = artwork()
            val firstFaded = first(faded)
            faded.alpha = 128
            val translucent = small(faded)
            row("same_geometry_then_alpha128_96", translucent, firstFaded.second)
                .put("first_draw_compared_to_unmodified", firstFaded.first.compare(firstNormal.first))
                .put("compared_to_unmodified_same_history", translucent.compare(conditioned))
                .put("control_change", "drawable alpha128 after first draw, before second")
            phase = "NEGATIVE_CONTROLS"
            check(firstColored.first.native.contentEquals(firstNormal.first.native) &&
                firstColored.first.argb.contentEquals(firstNormal.first.argb) &&
                firstFaded.first.native.contentEquals(firstNormal.first.native) &&
                firstFaded.first.argb.contentEquals(firstNormal.first.argb))
            check(!recolored.native.contentEquals(conditioned.native) && !recolored.argb.contentEquals(conditioned.argb) &&
                !translucent.native.contentEquals(conditioned.native) && !translucent.argb.contentEquals(conditioned.argb))
            result.put("status", "OBSERVATION_COMPLETE")
        } catch (_: Throwable) {
            result.put("status", "UNAVAILABLE").put("failure_phase", phase)
        } finally {
            try {
                val observed = JSONArray()
                var unchanged = snapshots.size == 3
                for (index in snapshots.indices) {
                    val before = snapshots[index]
                    val same = before.unchanged()
                    unchanged = unchanged && same
                    val after = Sample(original[index])
                    observed.put(JSONObject().put("name", names[index]).put("before", before.metadata())
                        .put("after", after.metadata()).put("unchanged", same))
                }
                result.put("original_samples", observed).put("original_samples_unchanged", unchanged)
                if (!unchanged) result.put("status", "UNAVAILABLE").put("failure_phase", "VERIFY_ORIGINALS")
            } catch (_: Throwable) {
                result.put("status", "UNAVAILABLE").put("failure_phase", "VERIFY_ORIGINALS")
            }
            for (owned in temporary) try { owned.recycle() } catch (_: Throwable) {
                result.put("status", "UNAVAILABLE").put("failure_phase", "CLEANUP")
            }
        }
        check(result.toString().length <= 16384)
        return result // Observations only; caller's unchanged strict assertion remains failed.
    }

    private fun nativeBytes(bitmap: Bitmap) = ByteArray(bitmap.byteCount).also {
        bitmap.copyPixelsToBuffer(ByteBuffer.wrap(it))
    }
    private fun argbBytes(bitmap: Bitmap): ByteArray {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return ByteArray(pixels.size * 4).also { bytes ->
            for (i in pixels.indices) for (c in 0..3) bytes[i * 4 + c] = (pixels[i] ushr (24 - 8 * c)).toByte()
        }
    }
    private fun digest(bytes: ByteArray): String {
        val hex = "0123456789abcdef"
        return buildString(64) {
            for (b in MessageDigest.getInstance("SHA-256").digest(bytes)) {
                val value = b.toInt() and 255
                append(hex[value ushr 4]); append(hex[value and 15])
            }
        }
    }
}
