import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Application;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;
import android.widget.ScrollView;
import androidx.core.graphics.Insets;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import kotlin.Unit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import smallthingz.ui.components.NativeMaterialButtonView;
import smallthingz.ui.components.NativeTopBarInsets;
import smallthingz.ui.reverb.ReverbControlScreenFrame;
import smallthingz.ui.reverb.ReverbControlScreenSections;
import smallthingz.ui.reverb.ReverbEnvironment;
import smallthingz.ui.reverb.ReverbHeaderAction;
import smallthingz.ui.reverb.ReverbHeaderCount;
import smallthingz.ui.reverb.ReverbProductIdentity;
import smallthingz.ui.reverb.ReverbProductTopBar;
import smallthingz.ui.reverb.ReverbTheme;
import smallthingz.ui.text.NativeTypographyRole;

/**
 * Source-only integration harness. Root supplies Robolectric's minimal manifest/resource bootstrap.
 * Uses the actual public Control frame/header and actual packaged launcher resource. Body text,
 * counts and callbacks are controlled fixtures, NOT PhoneActivity or application flow coverage.
 * NATIVE graphics here means Android native software Bitmap/Canvas, not a hardware window.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class HomeKeyboardRenderTest {
    private static final String PACKAGE = "app.smallthingz.control";
    private static final String APK_SHA256 =
            "1ebe16ee1eb935122b8e37055998ab3d0aafb0c53fb0cb49e85596b8464feb50";
    private static final String UI_COMMIT = "cb8aac89a46c5ae3fe2e76e3e7c376c34f768fb3";

    // Four independently selectable JUnit cases, four fresh fixtures each: 16 configurations.
    public void home160dpiFont1() throws Exception { matrix(160, 1f); }
    public void home160dpiFont2() throws Exception { matrix(160, 2f); }
    public void home421dpiFont1() throws Exception { matrix(421, 1f); }
    public void home421dpiFont2() throws Exception { matrix(421, 2f); }

    @Test public void keyboardCompact() throws Exception { matrix(160, 1f); }

    private void matrix(int dpi, float fontScale) throws Exception {
        File output = new File(requiredProperty("control.home.outputDir"));
        assertTrue(output.isDirectory() || output.mkdirs());
        // This verifies the supplied resource artifact, not that bootstrap mounted it.
        // Root must independently retain the test_config.properties/resource mount provenance.
        File apk = new File(requiredProperty("control.home.resourceApk"));
        assertEquals(35760467L, apk.length());
        assertEquals(APK_SHA256, sha256(Files.readAllBytes(apk.toPath())));
        String originalQualifiers = RuntimeEnvironment.getQualifiers();
        float originalFont = RuntimeEnvironment.getApplication().getResources().getConfiguration().fontScale;
        try {
            for (boolean dark : new boolean[] {false}) {
                for (boolean compact : new boolean[] {true}) {
                    renderCase(output, dpi, fontScale, dark, compact);
                }
            }
        } finally {
            RuntimeEnvironment.setQualifiers(originalQualifiers);
            RuntimeEnvironment.setFontScale(originalFont);
        }
    }

    private void renderCase(File output, int dpi, float fontScale, boolean dark,
                            boolean compact) throws Exception {
        int widthDp = 380, heightDp = compact ? 297 : 800;
        String id = (dark ? "night" : "day") + "-" + (compact ? "compact" : "standard")
                + "-" + dpi + "dpi-font" + (int) fontScale;
        // Replace qualifiers; do not accumulate a previous case's night/density/window state.
        RuntimeEnvironment.setQualifiers("en-rUS-w" + widthDp + "dp-h" + heightDp
                + "dp-" + (compact ? "land-" : "port-") + (dark ? "night" : "notnight") + "-" + dpi + "dpi");
        RuntimeEnvironment.setFontScale(fontScale);
        JSONObject record = new JSONObject();
        record.put("id", id).put("status", "started").put("api", 36)
                .put("densityDpi", dpi).put("fontScale", fontScale)
                .put("viewportDp", new JSONArray(new int[] {widthDp, heightDp}))
                .put("night", dark).put("resourceApkExpectedSha256", APK_SHA256)
                .put("sharedUiExpectedCommit", UI_COMMIT)
                .put("renderer", "public shared views; Android native software Bitmap/Canvas")
                .put("wholePhoneActivity", false).put("hardwareWindow", false)
                .put("launcherOrThemedIconCoverage", false);
        File reportFile = new File(output, id + ".json");
        writeJson(reportFile, record);
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false);
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class);
        NativeMaterialButtonView primary = null;
        ReverbControlScreenFrame frame = null;
        ReverbProductTopBar header = null;
        try {
            Activity activity = controller.get();
            activity.setTheme(dark ? android.R.style.Theme_Material_NoActionBar
                    : android.R.style.Theme_Material_Light_NoActionBar);
            controller.create().start().resume().visible();
            Resources resources = activity.getApplicationContext().getResources();
            assertEquals(dpi, resources.getConfiguration().densityDpi);
            assertEquals(fontScale, resources.getConfiguration().fontScale, .001f);
            int iconId = requiredResource(resources, "mipmap", "ic_launcher");
            int labelId = requiredResource(resources, "string", "app_name");
            String label = resources.getString(labelId);
            assertEquals("Actual candidate product label", "control", label);
            // Use the actual packaged accessibility label.
            String aboutLabel = resources.getString(requiredResource(resources, "string", "rc_about_control"));
            record.put("iconResource", resources.getResourceName(iconId))
                    .put("appLabelResource", resources.getResourceName(labelId)).put("appLabel", label);

            ReverbEnvironment environment = new ReverbEnvironment(activity, dark);
            ReverbTheme theme = environment.getTheme();
            header = new ReverbProductTopBar(activity, theme, null);
            ReverbControlScreenSections sections = new ReverbControlScreenSections(activity, environment);
            AtomicInteger aboutCalls = new AtomicInteger();
            bindHeader(header, theme, iconId, aboutLabel, false, aboutCalls);
            primary = sections.action("Fixture action", true, () -> Unit.INSTANCE);
            ScrollView controls = new ScrollView(activity);
            frame = new ReverbControlScreenFrame(activity, theme, header,
                    hidden(activity), controls, hidden(activity), hidden(activity), primary);
            frame.getBrowserHost().setVisibility(View.GONE);
            frame.showPrimaryAction(true);
            frame.applySafeInsets(Insets.NONE);
            // Public typography factory. No app artwork, colors, geometry or rasterizer is copied.
            frame.getControlsContent().addView(theme.paragraph(activity, label,
                    NativeTypographyRole.TITLE_MEDIUM));
            frame.getControlsContent().addView(theme.paragraph(activity,
                    "Controlled content fixture for shared Home header and frame rendering.",
                    NativeTypographyRole.BODY_MEDIUM));
            activity.setContentView(frame);
            int width = Math.round(widthDp * resources.getDisplayMetrics().density);
            int height = Math.round(heightDp * resources.getDisplayMetrics().density);
            layout(activity.getWindow().getDecorView(), width, height);
            layout(frame, width, height);
            assertTrue("Fixture must be attached for meaningful semantic admission", frame.isAttachedToWindow());

            ImageView image = onlyArtworkImage(header);
            View mark = (View) image.getParent();
            assertTrue("Complete packaged adaptive icon", image.getDrawable() instanceof AdaptiveIconDrawable);
            assertNotNull(((AdaptiveIconDrawable) image.getDrawable()).getBackground());
            assertNotNull(((AdaptiveIconDrawable) image.getDrawable()).getForeground());
            assertNull(image.getImageTintList());
            assertNull(image.getColorFilter());
            assertEquals(ImageView.ScaleType.FIT_CENTER, image.getScaleType());
            Object originalDrawable = image.getDrawable();
            Bitmap plain = draw(mark);
            try {
                bindHeader(header, theme, iconId, aboutLabel, true, aboutCalls);
                layout(frame, width, height);
                assertSame(image, onlyArtworkImage(header));
                assertSame("Outline retains actual loaded complete icon", originalDrawable, image.getDrawable());
                assertTrue(mark.getClipToOutline());
                Bitmap outlined = draw(mark);
                try {
                    assertOutlineChangesOnlyRim(plain, outlined);
                    saveBitmap(output, id + "-identity-plain.png", plain, record);
                    saveBitmap(output, id + "-identity-outlined.png", outlined, record);
                } finally { outlined.recycle(); }
            } finally { plain.recycle(); }

            capture(output, id + "-precheck-home.png", frame, record);
            JSONArray tree = new JSONArray();
            for (View v : visibleViews(header)) {
                AccessibilityNodeInfo n = v.createAccessibilityNodeInfo();
                Rect gr = new Rect(); boolean global = v.getGlobalVisibleRect(gr);
                JSONObject row = new JSONObject().put("class", v.getClass().getName()).put("width", v.getWidth()).put("height",v.getHeight())
                    .put("alpha",v.getAlpha()).put("clickable",v.isClickable()).put("shown",v.isShown()).put("attached",v.isAttachedToWindow())
                    .put("globalVisible",global).put("globalRect",gr.toString()).put("rawDescription",String.valueOf(v.getContentDescription()));
                if(n!=null){row.put("node",n.toString());n.recycle();}else row.put("node","NULL"); tree.put(row);
            }
            writeJson(new File(output,id+"-tree.json"), new JSONObject().put("views",tree));
            View about = onlyLabeledAction(header, aboutLabel);
            View settings = onlyLabeledAction(header, "Settings");
            View browser = onlyLabeledAction(header, "Browser");
            int target = Math.round(48f * resources.getDisplayMetrics().density);
            assertEquals(target, about.getWidth());
            assertEquals(target, about.getHeight());
            Rect aboutBounds = bounds(frame, about);
            Rect headerBounds = bounds(frame, header);
            assertTrue(headerBounds.contains(aboutBounds));
            assertEquals(width / 2f, aboutBounds.exactCenterX(), 1f);
            assertFalse(Rect.intersects(aboutBounds, bounds(frame, settings)));
            assertFalse(Rect.intersects(aboutBounds, bounds(frame, browser)));
            Rect contentBounds = bounds(frame, frame.getContent());
            Rect dockBounds = bounds(frame, frame.getPrimaryActionDock());
            assertTrue("Compact content viewport remains usable", contentBounds.height() > 0);
            assertEquals(headerBounds.bottom, contentBounds.top);
            assertEquals(contentBounds.bottom, dockBounds.top);
            assertEquals(height, dockBounds.bottom);
            assertTrue(controls.getHeight() > 0);
            assertFalse(image.isFocusable());
            assertFalse(image.isClickable());
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, image.getImportantForAccessibility());
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, mark.getImportantForAccessibility());
            assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, ((ViewGroup) mark).getDescendantFocusability());
            AccessibilityNodeInfo node = about.createAccessibilityNodeInfo();
            assertNotNull(node);
            try {
                assertEquals(aboutLabel, String.valueOf(node.getContentDescription()));
                assertTrue(node.isClickable());
                assertTrue(node.isFocusable());
                assertTrue(node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK));
                record.put("aboutNodeClass", String.valueOf(node.getClassName()))
                        .put("aboutNodeLabel", String.valueOf(node.getContentDescription()));
            } finally { node.recycle(); }
            assertTrue(about.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
            assertEquals("Fixture callback only; no About/app flow", 1, aboutCalls.get());
            capture(output, id + "-home.png", frame, record);
            // Observe keyboard focus under this sandbox's policy without changing production focus flags.
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false);
            controller.windowFocusChanged(true);
            record.put("windowFocus", about.hasWindowFocus()).put("inTouchMode",about.isInTouchMode());
            boolean aboutFocused = about.requestFocus();
            assertTrue("Keyboard fixture About focus", aboutFocused);
            record.put("aboutRequestFocus", aboutFocused);
            if (aboutFocused) {
                assertTrue(about.hasFocus());
                boolean keyDown = about.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_CENTER));
                boolean keyUp = about.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_CENTER));
                record.put("keyDownConsumed",keyDown).put("keyUpConsumed",keyUp).put("aboutCallbackAfterKey",aboutCalls.get());
                assertTrue(keyDown); assertTrue(keyUp);
                assertEquals("Exactly one keyboard invocation in addition to accessibility invocation",2,aboutCalls.get());
                capture(output, id + "-about-focused.png", frame, record);
            }
            boolean settingsFocused = header.requestSettingsFocus();
            record.put("settingsRequestFocus", settingsFocused);
            if (settingsFocused) assertTrue(settings.hasFocus());
            record.put("headerBoundsPx", headerBounds.toShortString())
                    .put("identityBoundsPx", aboutBounds.toShortString())
                    .put("contentBoundsPx", contentBounds.toShortString())
                    .put("dockBoundsPx", dockBounds.toShortString())
                    .put("canvasHardwareAccelerated", false)
                    .put("status", "assertions_passed")
                    .put("limits", "No launcher/themed pipeline, GPU/PixelCopy, TalkBack, keyboard traversal, "
                            + "About dialog/focus return, app services or whole signed-app execution. "
                            + "Focus request result is observational; no focus-ring pixel assertion.");
        } catch (Exception | AssertionError failure) {
            record.put("status", "failed").put("failure", failure.toString());
            throw failure;
        } finally {
            writeJson(reportFile, record);
            if (header != null) header.closeAbout();
            if (frame != null) frame.cancelTransition();
            if (primary != null) primary.close();
            controller.pause().stop().destroy();
        }
    }

    private static void bindHeader(ReverbProductTopBar header, ReverbTheme theme, int icon,
                                   String label, boolean outline, AtomicInteger calls) {
        header.bind(theme, new ReverbProductIdentity.Launcher(icon, null, outline), label,
                () -> { calls.incrementAndGet(); return Unit.INSTANCE; },
                new ReverbHeaderAction("Browser", () -> Unit.INSTANCE, true, null),
                new ReverbHeaderAction("Settings", () -> Unit.INSTANCE, true, null),
                new NativeTopBarInsets(0, 0, 0),
                Collections.singletonList(new ReverbHeaderCount("Fixture completed", "12", "Fixture completed: 12")));
    }

    private static View hidden(Activity context) {
        View view = new View(context); view.setVisibility(View.GONE); return view;
    }
    private static int requiredResource(Resources resources, String type, String name) {
        int id = resources.getIdentifier(name, type, PACKAGE);
        assertTrue("Missing actual packaged resource " + PACKAGE + ":" + type + "/" + name, id != 0);
        return id;
    }
    private static void layout(View view, int width, int height) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, width, height);
    }
    private static List<View> visibleViews(View root) {
        List<View> result = new ArrayList<>();
        if (root.getVisibility() != View.VISIBLE) return result;
        result.add(root);
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) result.addAll(visibleViews(group.getChildAt(i)));
        }
        return result;
    }
    private static ImageView onlyArtworkImage(View root) {
        List<ImageView> found = new ArrayList<>();
        for (View view : visibleViews(root)) if (view instanceof ImageView
                && ((ImageView) view).getDrawable() != null) found.add((ImageView) view);
        assertEquals("One complete visible product artwork ImageView", 1, found.size());
        return found.get(0);
    }
    private static View onlyLabeledAction(View root, String label) {
        List<View> found = new ArrayList<>();
        for (View view : visibleViews(root)) {
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node == null) continue;
            try {
                if (node.isClickable() && label.contentEquals(node.getContentDescription() == null
                        ? "" : node.getContentDescription())) found.add(view);
            } finally { node.recycle(); }
        }
        assertEquals("One actionable node for " + label, 1, found.size());
        return found.get(0);
    }
    private static Rect bounds(ViewGroup root, View child) {
        Rect rect = new Rect(0, 0, child.getWidth(), child.getHeight());
        root.offsetDescendantRectToMyCoords(child, rect); return rect;
    }
    private static Bitmap draw(View view) {
        assertTrue(view.getWidth() > 0 && view.getHeight() > 0);
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        assertFalse("This harness intentionally records native software Canvas only", canvas.isHardwareAccelerated());
        view.draw(canvas); return bitmap;
    }
    private static void assertOutlineChangesOnlyRim(Bitmap plain, Bitmap outlined) {
        assertEquals(plain.getWidth(), outlined.getWidth());
        assertEquals(plain.getHeight(), outlined.getHeight());
        int w = outlined.getWidth(), h = outlined.getHeight(), changed = 0, interiorOpaque = 0;
        assertEquals(0, Color.alpha(outlined.getPixel(0, 0)));
        assertEquals(0, Color.alpha(outlined.getPixel(w - 1, 0)));
        assertEquals(0, Color.alpha(outlined.getPixel(0, h - 1)));
        assertEquals(0, Color.alpha(outlined.getPixel(w - 1, h - 1)));
        // Compare actual Android-rendered outputs, never a copied stroke or clipping rasterizer.
        double safeRadius = Math.min(w, h) * .35;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int a = plain.getPixel(x, y), b = outlined.getPixel(x, y);
            if (a != b) changed++;
            if (Math.hypot(x + .5 - w / 2.0, y + .5 - h / 2.0) < safeRadius) {
                assertEquals("Outline must preserve inner original artwork", a, b);
                if (Color.alpha(b) == 255) interiorOpaque++;
            }
        }
        assertTrue("Outline must visibly change real rendered rim pixels", changed > 0);
        assertTrue("Complete artwork has an opaque interior", interiorOpaque > 0);
    }
    private static void capture(File output, String name, View view, JSONObject record) throws Exception {
        Bitmap bitmap = draw(view);
        try { saveBitmap(output, name, bitmap, record); } finally { bitmap.recycle(); }
    }
    private static void saveBitmap(File output, String name, Bitmap bitmap, JSONObject record) throws Exception {
        File file = new File(output, name);
        try (FileOutputStream stream = new FileOutputStream(file)) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream));
        }
        JSONArray artifacts = record.optJSONArray("artifacts");
        if (artifacts == null) { artifacts = new JSONArray(); record.put("artifacts", artifacts); }
        artifacts.put(new JSONObject().put("name", name).put("width", bitmap.getWidth())
                .put("height", bitmap.getHeight()).put("sha256", sha256(Files.readAllBytes(file.toPath()))));
    }
    private static void writeJson(File file, JSONObject json) throws Exception {
        Files.write(file.toPath(), (json.toString(2) + "\n").getBytes(StandardCharsets.UTF_8));
    }
    private static String requiredProperty(String name) {
        String value = System.getProperty(name);
        assertTrue("Root must supply -D" + name, value != null && !value.trim().isEmpty());
        return value;
    }
    private static String sha256(byte[] bytes) throws Exception {
        StringBuilder value = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) value.append(String.format("%02x", b & 255));
        return value.toString();
    }
}
