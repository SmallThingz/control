import static org.junit.Assert.*;

import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.os.Looper;
import android.view.View;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import kotlin.Unit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import smallthingz.ui.components.CachedPathIconDrawable;
import smallthingz.ui.components.NativeLayeredMarkArt;
import smallthingz.ui.components.NativeLayeredMarkPalette;
import smallthingz.ui.components.NativeLayeredMarkStroke;
import smallthingz.ui.components.NativeLayeredMarkView;
import smallthingz.ui.graphics.NoiseDrawable;
import smallthingz.ui.graphics.NoiseTexture;

/** Actual compiled shared code, SDK 36 LEGACY; no replacement cache/generator, private writes,
 * native renderer assets, Activity, services or device access. Reflection only reads ownership.
 * Pixel equality covers every generated bitmap pixel, not LEGACY Canvas rasterization fidelity.
 * Cache in-flight retirement races are covered separately by the actual ProceduralNoiseTest suite.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class,
        instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
public class NoiseTextureTrimTest {
    private static final int TILE_SIZE = 1024;
    private static final int BACKGROUND_SEED = 0;
    private static final int TOP_BAR_SEED = 0x5A17;

    @Before public void startWithRetiredUiResources() {
        assertSame("public trim is main-thread only", Looper.getMainLooper(), Looper.myLooper());
        NoiseTexture.INSTANCE.releaseUiResources();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    @After public void retireFixtureResources() {
        NoiseTexture.INSTANCE.releaseUiResources();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void clearsEveryShaderOwnerAndDrawRegeneratesEveryDeterministicPixel() throws Exception {
        NoiseTexture.INSTANCE.prepare();
        Bitmap oldBitmap = awaitPublishedTile();
        Object oldGeneration = read(NoiseTexture.class, NoiseTexture.INSTANCE, "tile");
        assertEquals(TILE_SIZE, oldBitmap.getWidth());
        assertEquals(TILE_SIZE, oldBitmap.getHeight());
        assertEquals(Bitmap.Config.ARGB_8888, oldBitmap.getConfig());
        assertEquals(Bitmap.DENSITY_NONE, oldBitmap.getDensity());
        int[] originalPixels = pixels(oldBitmap);
        assertTrue("real generator must populate the tile", hasNonzeroPixel(originalPixels));
        assertEquals("released fixed seed's first pixel", 0x0f000000, originalPixels[0]);

        NoiseDrawable background = new NoiseDrawable(Color.BLACK, BACKGROUND_SEED);
        NoiseDrawable topBar = new NoiseDrawable(Color.DKGRAY, TOP_BAR_SEED);
        // Registration must include drawables created seedless, even when their later shader
        // is already ready and setGrainSeed does not need to register a pending observer.
        NoiseDrawable initiallySeedless = new NoiseDrawable(Color.BLACK, null);
        initiallySeedless.setGrainSeed(73);
        NoiseDrawable[] owners = {background, topBar, initiallySeedless};
        Canvas canvas = new Canvas(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888));
        Shader[] oldShaders = new Shader[owners.length];
        for (int i = 0; i < owners.length; i++) {
            owners[i].setBounds(0, 0, 16, 16);
            owners[i].draw(canvas); // actual production draw path binds the retained Paint
            oldShaders[i] = noisePaint(owners[i]).getShader();
            assertNotNull(oldShaders[i]);
        }
        assertSame(oldShaders[0], read(NoiseTexture.class, NoiseTexture.INSTANCE, "backgroundShader"));
        assertSame(oldShaders[1], read(NoiseTexture.class, NoiseTexture.INSTANCE, "topBarShader"));
        assertNotSame("phase shaders differ, pixels are shared", oldShaders[0], oldShaders[1]);

        NoiseTexture.INSTANCE.releaseUiResources();

        assertNotSame(oldGeneration, read(NoiseTexture.class, NoiseTexture.INSTANCE, "tile"));
        assertNull("retired generation drops published bitmap", cachedValue(oldGeneration));
        assertNull("replacement stays cold until demand", cachedValue(currentGeneration()));
        assertNull(read(NoiseTexture.class, NoiseTexture.INSTANCE, "backgroundShader"));
        assertNull(read(NoiseTexture.class, NoiseTexture.INSTANCE, "topBarShader"));
        for (NoiseDrawable owner : owners) {
            assertNull("each retained Paint releases its shader", noisePaint(owner).getShader());
        }
        assertFalse("published bitmap may still belong to a display list", oldBitmap.isRecycled());
        assertArrayEquals("retirement leaves borrowed pixels valid", originalPixels, pixels(oldBitmap));

        // Deliberately no prepare(): the first actual draw must request and observe recovery.
        background.draw(canvas);
        Bitmap recovered = awaitPublishedTile();
        assertNotSame(oldBitmap, recovered);
        assertEquals(oldBitmap.getConfig(), recovered.getConfig());
        assertEquals(oldBitmap.getDensity(), recovered.getDensity());
        assertArrayEquals("all 1,048,576 pixels survive trim/recovery exactly",
                originalPixels, pixels(recovered));
        for (int i = 0; i < owners.length; i++) {
            owners[i].draw(canvas);
            assertNotNull(noisePaint(owners[i]).getShader());
            assertNotSame(oldShaders[i], noisePaint(owners[i]).getShader());
        }
        assertSame(noisePaint(background).getShader(),
                read(NoiseTexture.class, NoiseTexture.INSTANCE, "backgroundShader"));
        assertSame(noisePaint(topBar).getShader(),
                read(NoiseTexture.class, NoiseTexture.INSTANCE, "topBarShader"));
        assertFalse(oldBitmap.isRecycled());

        // An additional hidden trim is safe and does not regenerate anything by itself.
        NoiseTexture.INSTANCE.releaseUiResources();
        NoiseTexture.INSTANCE.releaseUiResources();
        assertNull(cachedValue(currentGeneration()));
        for (NoiseDrawable owner : owners) assertNull(noisePaint(owner).getShader());
        assertFalse(recovered.isRecycled());
    }

    @Test public void hiddenMarkWindowDropsRasterOwnersAndVisibleDrawRebuildsSameGeometry() throws Exception {
        Path stroke = new Path();
        stroke.moveTo(4f, 4f);
        stroke.lineTo(20f, 20f);
        NativeLayeredMarkArt art = new NativeLayeredMarkArt(24f, 24f, 2f, 0f,
                Arrays.asList(stroke), Arrays.asList(new NativeLayeredMarkStroke(0f, 1f, false)));
        NativeLayeredMarkView mark = new NativeLayeredMarkView(RuntimeEnvironment.getApplication(),
                "trim fixture", art,
                ignored -> new NativeLayeredMarkPalette(Color.BLACK, Color.CYAN, Color.WHITE));
        // Pure supplied artwork/palette: no Reverb resource lookup, attachment or theme animation.
        mark.layout(0, 0, 96, 80);
        mark.dispatchWindowVisibilityChanged(View.VISIBLE);
        Canvas canvas = new Canvas(Bitmap.createBitmap(96, 80, Bitmap.Config.ARGB_8888));
        mark.draw(canvas);
        Bitmap original = (Bitmap) read(NativeLayeredMarkView.class, mark, "bitmap");
        Object geometry = read(NativeLayeredMarkView.class, mark, "geometry");
        assertNotNull(original);
        assertNotNull(read(NativeLayeredMarkView.class, mark, "cacheCanvas"));
        assertEquals(Bitmap.Config.ARGB_8888, original.getConfig());

        mark.dispatchWindowVisibilityChanged(View.GONE);
        assertNull(read(NativeLayeredMarkView.class, mark, "bitmap"));
        assertNull(read(NativeLayeredMarkView.class, mark, "cacheCanvas"));
        assertEquals(Boolean.TRUE, read(NativeLayeredMarkView.class, mark, "cacheDirty"));
        assertSame("trim retains fitted geometry", geometry,
                read(NativeLayeredMarkView.class, mark, "geometry"));
        assertEquals(96, mark.getWidth());
        assertEquals(80, mark.getHeight());
        assertFalse(original.isRecycled());
        mark.dispatchWindowVisibilityChanged(View.INVISIBLE); // idempotent hidden notification
        assertNull(read(NativeLayeredMarkView.class, mark, "bitmap"));

        mark.dispatchWindowVisibilityChanged(View.VISIBLE);
        assertNull("visible notification itself does not allocate", read(NativeLayeredMarkView.class, mark, "bitmap"));
        mark.draw(canvas);
        Bitmap recovered = (Bitmap) read(NativeLayeredMarkView.class, mark, "bitmap");
        assertNotNull(recovered);
        assertNotSame(original, recovered);
        assertNotNull(read(NativeLayeredMarkView.class, mark, "cacheCanvas"));
        assertEquals(original.getWidth(), recovered.getWidth());
        assertEquals(original.getHeight(), recovered.getHeight());
        assertEquals(original.getConfig(), recovered.getConfig());
        assertSame(geometry, read(NativeLayeredMarkView.class, mark, "geometry"));
        assertEquals(Boolean.FALSE, read(NativeLayeredMarkView.class, mark, "cacheDirty"));
        assertFalse(original.isRecycled());
        mark.dispatchWindowVisibilityChanged(View.GONE);
    }

    @Test public void hiddenIconDropsMaskOwnersAndRedrawPreservesFitTintAlphaAndRtl() throws Exception {
        Path artwork = new Path();
        artwork.moveTo(3f, 4f);
        artwork.lineTo(19f, 12f);
        artwork.lineTo(3f, 20f);
        artwork.close();
        int[] rasterizations = {0};
        int tint = 0xff37abcd;
        CachedPathIconDrawable icon = new CachedPathIconDrawable(1.5f, Color.CYAN, true,
                (target, paint) -> {
                    rasterizations[0]++;
                    paint.setStyle(Paint.Style.FILL);
                    target.drawPath(artwork, paint);
                    return Unit.INSTANCE;
                });
        icon.setBounds(7, 9, 55, 45); // Non-square host fits/centers a square mask.
        icon.setTint(tint);
        icon.setAlpha(173);
        icon.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        Canvas canvas = new Canvas(Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888));
        icon.draw(canvas);
        assertEquals(1, rasterizations[0]);
        Bitmap original = (Bitmap) read(CachedPathIconDrawable.class, icon, "maskBitmap");
        Object fit = read(CachedPathIconDrawable.class, icon, "fit");
        Object filter = read(CachedPathIconDrawable.class, icon, "tintFilter");
        Paint composite = (Paint) read(CachedPathIconDrawable.class, icon, "compositePaint");
        assertNotNull(original);
        assertEquals(Bitmap.Config.ALPHA_8, original.getConfig());
        assertNotNull(read(CachedPathIconDrawable.class, icon, "maskCanvas"));
        assertNotNull(filter);
        assertSame(filter, composite.getColorFilter());
        assertEquals(173, composite.getAlpha());
        assertTrue(icon.isAutoMirrored());
        assertEquals(View.LAYOUT_DIRECTION_RTL, icon.getLayoutDirection());

        assertTrue(icon.setVisible(false, false));
        assertNull(read(CachedPathIconDrawable.class, icon, "maskBitmap"));
        assertNull(read(CachedPathIconDrawable.class, icon, "maskCanvas"));
        assertSame(fit, read(CachedPathIconDrawable.class, icon, "fit"));
        assertSame(filter, read(CachedPathIconDrawable.class, icon, "tintFilter"));
        assertEquals(Integer.valueOf(tint), read(CachedPathIconDrawable.class, icon, "currentTint"));
        assertEquals(173, icon.getAlpha());
        assertTrue(icon.isAutoMirrored());
        assertEquals(View.LAYOUT_DIRECTION_RTL, icon.getLayoutDirection());
        assertFalse("borrowed display-list bitmap must survive", original.isRecycled());
        assertFalse("repeated hidden callback is idempotent", icon.setVisible(false, false));
        assertEquals(1, rasterizations[0]);

        assertTrue(icon.setVisible(true, false));
        assertNull("show defers allocation until draw", read(CachedPathIconDrawable.class, icon, "maskBitmap"));
        icon.draw(canvas);
        Bitmap recovered = (Bitmap) read(CachedPathIconDrawable.class, icon, "maskBitmap");
        assertNotNull(recovered);
        assertNotSame(original, recovered);
        assertNotNull(read(CachedPathIconDrawable.class, icon, "maskCanvas"));
        assertEquals(2, rasterizations[0]);
        assertEquals(original.getWidth(), recovered.getWidth());
        assertEquals(original.getHeight(), recovered.getHeight());
        assertEquals(original.getConfig(), recovered.getConfig());
        assertSame(fit, read(CachedPathIconDrawable.class, icon, "fit"));
        assertSame(filter, composite.getColorFilter());
        assertEquals(173, composite.getAlpha());
        assertEquals(Integer.valueOf(tint), read(CachedPathIconDrawable.class, icon, "currentTint"));
        assertTrue(icon.isAutoMirrored());
        assertEquals(View.LAYOUT_DIRECTION_RTL, icon.getLayoutDirection());
        assertFalse(original.isRecycled());
        icon.draw(canvas);
        assertEquals("steady draw reuses the recovered raster", 2, rasterizations[0]);
        assertSame(recovered, read(CachedPathIconDrawable.class, icon, "maskBitmap"));
        icon.setVisible(false, false);
        assertFalse(recovered.isRecycled());
    }

    /** Bounded wait for the actual background worker; no injected generation or private writes. */
    private static Bitmap awaitPublishedTile() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            Shader shader = NoiseTexture.INSTANCE.shader(BACKGROUND_SEED);
            if (shader != null) {
                Bitmap bitmap = (Bitmap) cachedValue(currentGeneration());
                assertNotNull(bitmap);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                return bitmap;
            }
            Throwable failure = (Throwable) invoke(currentGeneration(), "failureOrNull");
            if (failure != null) throw new AssertionError("actual grain generation failed", failure);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(5);
        }
        throw new AssertionError("actual NoiseTexture shader was not ready within 5 seconds");
    }

    private static Object currentGeneration() throws Exception {
        return read(NoiseTexture.class, NoiseTexture.INSTANCE, "tile");
    }
    private static Object cachedValue(Object generation) throws Exception {
        return invoke(generation, "valueOrNull");
    }
    private static Object invoke(Object instance, String name) throws Exception {
        Method method = instance.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(instance);
    }
    private static Object read(Class<?> owner, Object instance, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }
    private static Paint noisePaint(NoiseDrawable drawable) throws Exception {
        return (Paint) read(NoiseDrawable.class, drawable, "noisePaint");
    }
    private static int[] pixels(Bitmap bitmap) {
        int[] result = new int[bitmap.getWidth() * bitmap.getHeight()];
        bitmap.getPixels(result, 0, bitmap.getWidth(), 0, 0, bitmap.getWidth(), bitmap.getHeight());
        return result;
    }
    private static boolean hasNonzeroPixel(int[] pixels) {
        for (int pixel : pixels) if (pixel != 0) return true;
        return false;
    }
}
