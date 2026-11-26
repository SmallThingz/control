import static org.junit.Assert.*;

import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Looper;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import smallthingz.ui.graphics.NoiseDrawable;
import smallthingz.ui.graphics.NoiseTexture;

/** Read-only ownership trace of the failed recovery path. No shadows, private writes,
 * recovery prepare(), intensity override, retry draw, production edits or bitmap recycling.
 * Root runs this single diagnostic method against the same qualified classpath.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class,
        instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
public class NoiseTextureTrimDiagnostic {
    @Test public void traceActualDrawRecoveryAdmission() throws Exception {
        assertSame(Looper.getMainLooper(), Looper.myLooper());
        Paint control = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG | Paint.FILTER_BITMAP_FLAG);
        System.err.println("NOISE_DIAG paint-control before-black alpha=" + control.getAlpha()
                + " color=" + Integer.toHexString(control.getColor()));
        control.setColor(Color.BLACK);
        System.err.println("NOISE_DIAG paint-control after-black alpha=" + control.getAlpha()
                + " color=" + Integer.toHexString(control.getColor()));
        NoiseTexture.INSTANCE.releaseUiResources();
        NoiseTexture.INSTANCE.prepare(); // Initial generation only, as in the failing fixture.
        awaitReady(null, "initial");
        NoiseDrawable drawable = new NoiseDrawable(Color.BLACK, 0);
        drawable.setBounds(0, 0, 16, 16);
        Canvas canvas = new Canvas(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888));
        trace(drawable, "before-initial-draw");
        drawable.draw(canvas);
        trace(drawable, "after-initial-draw");
        NoiseTexture.INSTANCE.releaseUiResources();
        trace(drawable, "after-release-before-recovery-draw");
        try {
            assertFalse("recovery bounds", drawable.getBounds().isEmpty());
            assertEquals("drawable opacity", 255, drawable.getAlpha());
            assertEquals("grain seed", Integer.valueOf(0), read(NoiseDrawable.class, drawable, "seed"));
            assertNull("retirement cleared Paint shader", paint(drawable).getShader());
            assertTrue("grain Paint alpha must admit prepareGrain; see paint-control trace",
                    paint(drawable).getAlpha() > 0);
            drawable.draw(canvas); // Sole recovery admission; no manual prepare or retry.
            trace(drawable, "immediately-after-recovery-draw");
            Object tile = read(NoiseTexture.class, NoiseTexture.INSTANCE, "tile");
            assertEquals("actual draw must start the replacement generation",
                    Boolean.TRUE, read(tile.getClass(), tile, "started"));
            awaitReady(drawable, "recovery");
            trace(drawable, "recovery-ready");
        } finally {
            trace(drawable, "diagnostic-final-before-cleanup");
            NoiseTexture.INSTANCE.releaseUiResources();
        }
    }

    private static void awaitReady(NoiseDrawable drawable, String phase) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (NoiseTexture.INSTANCE.shader(0) != null) {
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                return;
            }
            Object tile = read(NoiseTexture.class, NoiseTexture.INSTANCE, "tile");
            Throwable failure = (Throwable) invoke(tile, "failureOrNull");
            if (failure != null) throw new AssertionError(phase + " generation failed", failure);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(5);
        }
        trace(drawable, phase + "-timeout");
        throw new AssertionError(phase + " not ready in 5 seconds");
    }
    private static void trace(NoiseDrawable drawable, String stage) throws Exception {
        Object tile = read(NoiseTexture.class, NoiseTexture.INSTANCE, "tile");
        StringBuilder text = new StringBuilder("NOISE_DIAG ").append(stage)
                .append(" tile=").append(identity(tile))
                .append(" started=").append(read(tile.getClass(), tile, "started"))
                .append(" retired=").append(read(tile.getClass(), tile, "retired"))
                .append(" terminal=").append(identity(read(tile.getClass(), tile, "terminal")))
                .append(" value=").append(identity(invoke(tile, "valueOrNull")))
                .append(" failure=").append(invoke(tile, "failureOrNull"))
                .append(" backgroundShader=").append(identity(read(NoiseTexture.class, NoiseTexture.INSTANCE, "backgroundShader")))
                .append(" topBarShader=").append(identity(read(NoiseTexture.class, NoiseTexture.INSTANCE, "topBarShader")))
                .append(" pending=").append(((Collection<?>) read(NoiseTexture.class, NoiseTexture.INSTANCE, "pending")).size());
        if (drawable != null) {
            Paint paint = paint(drawable);
            text.append(" bounds=").append(drawable.getBounds())
                    .append(" empty=").append(drawable.getBounds().isEmpty())
                    .append(" drawableAlpha=").append(drawable.getAlpha())
                    .append(" seed=").append(read(NoiseDrawable.class, drawable, "seed"))
                    .append(" paintAlpha=").append(paint.getAlpha())
                    .append(" paintColor=").append(Integer.toHexString(paint.getColor()))
                    .append(" paintShader=").append(identity(paint.getShader()));
        }
        System.err.println(text);
    }
    private static Paint paint(NoiseDrawable drawable) throws Exception {
        return (Paint) read(NoiseDrawable.class, drawable, "noisePaint");
    }
    private static Object read(Class<?> owner, Object instance, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }
    private static Object invoke(Object instance, String name) throws Exception {
        Method method = instance.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(instance);
    }
    private static String identity(Object object) {
        return object == null ? "null" : object.getClass().getSimpleName() + "@"
                + Integer.toHexString(System.identityHashCode(object));
    }
}
