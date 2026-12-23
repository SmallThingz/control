package dev.aicore.app.phone.qa

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.VectorDrawable
import dev.aicore.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue

/**
 * Synthetic raster-history contract, separate from the real header assertion.
 * All drawables are independently inflated from XML, never taken from the live ImageView or
 * cloned from a cached ConstantState. The two sizes define this fixture's complete history;
 * neither is an estimate of the live header's prior raster size.
 */
internal object ControlLauncherRasterHistoryFixture {
    fun verify(activity: Activity) {
        verifyFailureRetention()
        val small = 96
        val large = small * 2
        val bitmaps = ArrayList<Bitmap>()
        fun artwork(): Drawable {
            val resources = activity.resources
            val parser = resources.getXml(R.drawable.ic_rc_foreground)
            try {
                return Drawable.createFromXml(resources, parser, activity.theme).also {
                    assertTrue("Raster-history fixture uses the actual vector XML", it is VectorDrawable)
                }
            } finally { parser.close() }
        }
        fun render(drawable: Drawable, size: Int): Bitmap {
            val savedBounds = Rect(drawable.bounds)
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            try {
                drawable.setBounds(0, 0, size, size)
                drawable.draw(Canvas(bitmap))
                bitmaps.add(bitmap)
                return bitmap
            } catch (failure: Throwable) {
                bitmap.recycle()
                throw failure
            } finally { drawable.bounds = savedBounds }
        }
        try {
            val warmed = artwork()
            val fresh = artwork()
            render(warmed, large)
            val warmedSmall = render(warmed, small)
            val freshSmall = render(fresh, small)
            // Different histories need not differ on every Android renderer. This observation
            // diagnoses a fixture failure; it is never a product acceptance predicate.
            val unequalBefore = !warmedSmall.sameAs(freshSmall)
            val history = "synthetic 192->96 vs 96 unequal=$unequalBefore"

            val warmedLarge = render(warmed, large)
            val freshLarge = render(fresh, large)
            assertTrue("Equal artwork at the known common history maximum; $history",
                warmedLarge.sameAs(freshLarge))
            val matchedSmall = render(warmed, small)
            val referenceSmall = render(fresh, small)
            assertTrue("Equal artwork after both known histories reached 192; $history",
                matchedSmall.sameAs(referenceSmall))

            // Choose an opaque canonical pixel so the inverse-RGB control cannot accidentally
            // equal that pixel, even if the user's resolved palette changes.
            val pixels = IntArray(small * small)
            referenceSmall.getPixels(pixels, 0, small, 0, 0, small, small)
            val opaque = pixels.firstOrNull { (it ushr 24) == 255 }
            assertTrue("Canonical artwork must contain an opaque pixel; $history", opaque != null)
            val changedColor = artwork()
            render(changedColor, large)
            changedColor.colorFilter = PorterDuffColorFilter(requireNotNull(opaque) xor 0x00ffffff,
                PorterDuff.Mode.SRC_IN)
            val recolored = render(changedColor, small)
            assertFalse("Exact comparison rejects changed color with the same known raster maximum; $history",
                recolored.sameAs(referenceSmall))

            val changedAlpha = artwork()
            render(changedAlpha, large)
            changedAlpha.alpha = 128
            val translucent = render(changedAlpha, small)
            assertFalse("Exact comparison rejects changed alpha with the same known raster maximum; $history",
                translucent.sameAs(referenceSmall))
        } finally {
            for (bitmap in bitmaps) bitmap.recycle()
        }
    }

    private fun verifyFailureRetention() {
        fun thrown(block: () -> Unit): AssertionError {
            try { block() } catch (failure: AssertionError) { return failure }
            throw AssertionError("Deferred artwork must still fail")
        }
        ControlArtworkFailureDeferral().finish() // An empty ledger adds no failure.
        val original = AssertionError("original artwork assertion")
        val diagnosed = AssertionError("bounded artwork diagnostic", original)
        val restored = AssertionError("restored-generation artwork assertion")
        val two = ControlArtworkFailureDeferral()
        two.retain(diagnosed)
        two.retain(restored)
        assertSame(diagnosed, thrown { two.finish() })
        assertSame(original, diagnosed.cause)
        assertEquals(1, diagnosed.suppressed.size)
        assertSame(restored, diagnosed.suppressed[0])
        two.attachTo(diagnosed)
        assertEquals("Final aggregation must not duplicate or self-suppress", 1, diagnosed.suppressed.size)

        val laterFatal = AssertionError("later immediate geometry/owner failure")
        val stopped = thrown {
            try { throw laterFatal } catch (failure: AssertionError) {
                two.attachTo(failure)
                throw failure
            }
        }
        assertSame(laterFatal, stopped)
        assertEquals(2, stopped.suppressed.size)
        assertSame(diagnosed, stopped.suppressed[0])
        assertSame(restored, stopped.suppressed[1])

        // The formatter fallback supplies the original assertion directly; retain it unchanged.
        val fallback = ControlArtworkFailureDeferral()
        fallback.retain(original)
        assertSame(original, thrown { fallback.finish() })
        assertEquals(0, original.suppressed.size)
    }
}
