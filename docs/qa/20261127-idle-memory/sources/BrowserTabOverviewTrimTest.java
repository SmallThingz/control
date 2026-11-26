import static org.junit.Assert.*;

import android.app.Application;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import dev.aicore.app.phone.PhoneStyle;
import dev.aicore.app.phone.browser.BrowserTabOverview;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import kotlin.Unit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import smallthingz.ui.components.NativeThemeMode;
import smallthingz.ui.reverb.ReverbBrowserPanelTab;
import smallthingz.ui.reverb.ReverbBrowserPanelTabAction;
import smallthingz.ui.reverb.ReverbBrowserPanelTabs;

/** Actual compiled app + library, no substitute clearPreviews implementation.
 * LEGACY graphics; no Activity, WebView, view draw/measure, PNG, network or native asset restore.
 * Reflection is read-only and limited to the two private model holders and key/card identity.
 * Drawable assertions walk the real public ViewGroup/ImageView hierarchy.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class,
        instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
public class BrowserTabOverviewTrimTest {
    @Test public void releasesEveryPreviewOwnerWithoutReplacingTabsViewsOrCallbacks() throws Exception {
        Fixture f = new Fixture();
        Bitmap first = bitmap(), second = bitmap();
        try {
            Object a = new Object(), b = new Object(), empty = new Object();
            List<BrowserTabOverview.Entry> original = Arrays.asList(
                    f.entry(a, "first", first, true), f.entry(b, "second", second, false),
                    f.entry(empty, "empty", null, false));
            f.overview.bind(original);
            Map<Long, BrowserTabOverview.Entry> before = entries(f.overview);
            Map<Long, Object> cardsBefore = cards(f.overview);
            List<View> viewsBefore = views(f.overview);
            ImageView firstImage = previewImages(f.overview, first).get(0);
            ImageView secondImage = previewImages(f.overview, second).get(0);
            assertEquals(1, previewImages(f.overview, first).size());
            assertEquals(1, previewImages(f.overview, second).size());
            assertSame(first, snapshot(cardsBefore.get(keyFor(before, a))).getPreview());
            assertSame(second, snapshot(cardsBefore.get(keyFor(before, b))).getPreview());
            Object actionOwner = f.overview.getOnTabAction();
            Object moveOwner = f.overview.getOnTabMove();

            f.overview.clearPreviews();

            Map<Long, BrowserTabOverview.Entry> after = entries(f.overview);
            assertEquals(new ArrayList<>(before.keySet()), new ArrayList<>(after.keySet()));
            assertSameViews(viewsBefore, views(f.overview));
            Map<Long, Object> cardsAfter = cards(f.overview);
            for (Long id : before.keySet()) {
                BrowserTabOverview.Entry old = before.get(id), now = after.get(id);
                assertSame(old.getKey(), now.getKey());
                assertEquals(old.getTitle(), now.getTitle());
                assertEquals(old.getOrigin(), now.getOrigin());
                assertEquals(old.getHasPage(), now.getHasPage());
                assertEquals(old.getCurrent(), now.getCurrent());
                assertSame(old.getSelect(), now.getSelect());
                assertSame(old.getClose(), now.getClose());
                assertNull("app entry releases bitmap", now.getPreview());
                assertSame(cardsBefore.get(id), cardsAfter.get(id));
                assertNull("library card snapshot releases bitmap", snapshot(cardsAfter.get(id)).getPreview());
            }
            assertSame("already empty entry is not rewritten", before.get(keyFor(before, empty)),
                    after.get(keyFor(after, empty)));
            assertNotNull("existing first card binds fallback", firstImage.getDrawable());
            assertNotNull("existing second card binds fallback", secondImage.getDrawable());
            assertTrue(previewImages(f.overview, first).isEmpty());
            assertTrue(previewImages(f.overview, second).isEmpty());
            assertFalse(first.isRecycled());
            assertFalse(second.isRecycled());
            assertEquals(Color.MAGENTA, first.getPixel(0, 0));
            assertSame(actionOwner, f.overview.getOnTabAction());
            assertSame(moveOwner, f.overview.getOnTabMove());
            assertTrue("trimming never invokes navigation/close/move", f.events.isEmpty());

            // Exercise the actual published callback adapter after trimming (not synthetic clicks).
            f.overview.getOnTabAction().invoke(keyFor(after, a), ReverbBrowserPanelTabAction.SELECT);
            f.overview.getOnTabAction().invoke(keyFor(after, b), ReverbBrowserPanelTabAction.CLOSE);
            f.overview.getOnTabAction().invoke(null, ReverbBrowserPanelTabAction.BACK);
            f.overview.getOnTabAction().invoke(null, ReverbBrowserPanelTabAction.NEW);
            f.overview.getOnTabMove().invoke(keyFor(after, a), keyFor(after, b));
            assertEquals(Arrays.asList("select:first", "close:second", "back", "new", "move"), f.events);
            assertSame(a, f.movedSource);
            assertSame(b, f.movedTarget);
        } finally {
            f.overview.close();
        }
    }

    @Test public void repeatedTrimIsInertAndNeverRecyclesASharedBitmap() throws Exception {
        Fixture f = new Fixture();
        Bitmap shared = bitmap();
        ImageView otherOwner = new ImageView(f.context);
        otherOwner.setImageBitmap(shared);
        try {
            Object a = new Object(), b = new Object();
            f.overview.bind(Arrays.asList(f.entry(a, "first", shared, true),
                    f.entry(b, "second", shared, false)));
            assertEquals("two cards share the same capture", 2, previewImages(f.overview, shared).size());
            List<View> before = views(f.overview);
            f.overview.clearPreviews();
            Map<Long, BrowserTabOverview.Entry> once = entries(f.overview);
            Map<Long, Object> cardOwners = cards(f.overview);
            Map<Long, ReverbBrowserPanelTab<?>> onceSnapshots = new LinkedHashMap<>();
            for (Long id : once.keySet()) onceSnapshots.put(id, snapshot(cardOwners.get(id)));
            List<Drawable> onceDrawables = drawables(f.overview);
            for (int i = 0; i < 3; i++) f.overview.clearPreviews();
            assertSameViews(before, views(f.overview));
            assertEquals(onceDrawables, drawables(f.overview));
            Map<Long, BrowserTabOverview.Entry> again = entries(f.overview);
            for (Long id : once.keySet()) {
                assertSame(once.get(id), again.get(id));
                assertNull(again.get(id).getPreview());
                assertSame(onceSnapshots.get(id), snapshot(cards(f.overview).get(id)));
                assertNull(snapshot(cards(f.overview).get(id)).getPreview());
            }
            assertTrue(previewImages(f.overview, shared).isEmpty());
            assertSame(shared, ((BitmapDrawable) otherOwner.getDrawable()).getBitmap());
            assertFalse("another drawable still owns this bitmap", shared.isRecycled());
            assertEquals(Color.MAGENTA, shared.getPixel(0, 0));
            assertTrue(f.events.isEmpty());
        } finally {
            f.overview.close();
            otherOwner.setImageDrawable(null);
        }
    }

    @Test public void normalUpdateCanPublishAnotherPreviewAndItCanBeTrimmedAgain() throws Exception {
        Fixture f = new Fixture();
        Bitmap initial = bitmap(), replacement = bitmap();
        try {
            Object key = new Object();
            f.overview.clearPreviews(); // Empty overview is valid.
            f.overview.bind(Arrays.asList(f.entry(key, "first", initial, true)));
            Long id = keyFor(entries(f.overview), key);
            Object card = cards(f.overview).get(id);
            List<View> before = views(f.overview);
            f.overview.clearPreviews();
            f.overview.update(f.entry(key, "first", replacement, true));
            assertSame(card, cards(f.overview).get(id));
            assertSame(replacement, entries(f.overview).get(id).getPreview());
            assertSame(replacement, snapshot(card).getPreview());
            assertEquals(1, previewImages(f.overview, replacement).size());
            f.overview.clearPreviews();
            assertSameViews(before, views(f.overview));
            assertNull(entries(f.overview).get(id).getPreview());
            assertNull(snapshot(card).getPreview());
            assertTrue(previewImages(f.overview, replacement).isEmpty());
            assertEquals("first", entries(f.overview).get(id).getTitle());
            assertFalse(initial.isRecycled());
            assertFalse(replacement.isRecycled());
            assertTrue(f.events.isEmpty());
        } finally {
            f.overview.close();
        }
        f.overview.clearPreviews(); // Closed overview is also safe; no callbacks or resurrection.
        assertTrue(entries(f.overview).isEmpty());
        assertTrue(cards(f.overview).isEmpty());
        assertTrue(f.events.isEmpty());
    }

    private static final class Fixture {
        final Context context = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
                android.R.style.Theme_Material_Light_NoActionBar);
        final List<String> events = new ArrayList<>();
        Object movedSource, movedTarget;
        final BrowserTabOverview overview = new BrowserTabOverview(context,
                new PhoneStyle(context, NativeThemeMode.LIGHT),
                () -> { events.add("back"); return Unit.INSTANCE; },
                () -> { events.add("new"); return Unit.INSTANCE; },
                (key, target) -> { movedSource = key; movedTarget = target; events.add("move"); return Unit.INSTANCE; });
        BrowserTabOverview.Entry entry(Object key, String title, Bitmap preview, boolean current) {
            return new BrowserTabOverview.Entry(key, title, "https://example.invalid", true, preview, current,
                    () -> { events.add("select:" + title); return Unit.INSTANCE; },
                    () -> { events.add("close:" + title); return Unit.INSTANCE; });
        }
    }
    private static Bitmap bitmap() {
        Bitmap result = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        result.eraseColor(Color.MAGENTA);
        return result;
    }
    private static Object read(Class<?> owner, Object instance, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }
    @SuppressWarnings("unchecked")
    private static Map<Long, BrowserTabOverview.Entry> entries(BrowserTabOverview view) throws Exception {
        return new LinkedHashMap<>((Map<Long, BrowserTabOverview.Entry>) read(BrowserTabOverview.class, view, "entries"));
    }
    @SuppressWarnings("unchecked")
    private static Map<Long, Object> cards(BrowserTabOverview view) throws Exception {
        return new LinkedHashMap<>((Map<Long, Object>) read(ReverbBrowserPanelTabs.class, view, "cards"));
    }
    private static ReverbBrowserPanelTab<?> snapshot(Object card) throws Exception {
        return (ReverbBrowserPanelTab<?>) read(card.getClass(), card, "snapshot");
    }
    private static Long keyFor(Map<Long, BrowserTabOverview.Entry> entries, Object key) {
        for (Map.Entry<Long, BrowserTabOverview.Entry> entry : entries.entrySet())
            if (entry.getValue().getKey() == key) return entry.getKey();
        throw new AssertionError("tab identity was lost");
    }
    private static List<View> views(View root) {
        List<View> result = new ArrayList<>();
        result.add(root);
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) result.addAll(views(group.getChildAt(i)));
        }
        return result;
    }
    private static void assertSameViews(List<View> before, List<View> after) {
        assertEquals(before.size(), after.size());
        for (int i = 0; i < before.size(); i++) assertSame("view at index " + i, before.get(i), after.get(i));
    }
    private static List<ImageView> previewImages(View root, Bitmap bitmap) {
        List<ImageView> result = new ArrayList<>();
        for (View view : views(root)) if (view instanceof ImageView) {
            Drawable drawable = ((ImageView) view).getDrawable();
            if (drawable instanceof BitmapDrawable && ((BitmapDrawable) drawable).getBitmap() == bitmap)
                result.add((ImageView) view);
        }
        return result;
    }
    private static List<Drawable> drawables(View root) {
        List<Drawable> result = new ArrayList<>();
        for (View view : views(root)) if (view instanceof ImageView) result.add(((ImageView) view).getDrawable());
        return result;
    }
}
