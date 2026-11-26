import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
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
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import smallthingz.ui.common.CredentialActionState;
import smallthingz.ui.common.CredentialActionTarget;
import smallthingz.ui.common.CredentialFieldAction;
import smallthingz.ui.common.CredentialFieldGroup;
import smallthingz.ui.common.CredentialFieldSpec;
import smallthingz.ui.common.CredentialFieldState;
import smallthingz.ui.common.CredentialKeyboard;
import smallthingz.ui.components.NativeLabeledTextField;
import smallthingz.ui.reverb.ReverbEnvironment;
import smallthingz.ui.reverb.ReverbStandardIconButtonView;
import smallthingz.ui.reverb.ReverbTheme;
import smallthingz.ui.text.NativeTypographyRole;

/** Public component fixture only. Root owns compilation, bootstrap and serialized execution.
 * All values are inert/public fixtures. COPY records a callback; no clipboard is accessed.
 * Native software Bitmap/Canvas is not hardware-window, PhoneActivity or device coverage.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class,
        instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class CredentialRenderTest {
    private enum Field { CONNECTOR, ORIGIN, OWNER }
    private static final String CONNECTOR = "fixture-connector";
    private static final String ORIGIN = "https://fixture.invalid";
    private static final String OWNER = "fixture-public-owner";
    private static final String COPY_LABEL = "Copy public fixture owner";
    private static final long OUTPUT_LIMIT = 7L * 1024 * 1024;
    private static final int PNG_LIMIT = 768 * 1024;
    private static final CredentialActionTarget<Field> COPY =
            new CredentialActionTarget<>(Field.OWNER, CredentialFieldAction.COPY);

    @Test public void lightStandard() throws Exception { render(false, false); }
    @Test public void darkStandard() throws Exception { render(true, false); }
    @Test public void lightCompactFont2() throws Exception { render(false, true); }
    @Test public void darkCompactFont2() throws Exception { render(true, true); }

    private void render(boolean dark, boolean compact) throws Exception {
        String configured = System.getProperty("control.credential.outputDir");
        assertNotNull("Root must provide a dedicated fresh output directory", configured);
        Path output = Paths.get(configured).toAbsolutePath().normalize();
        for (Path p = output; p != null; p = p.getParent()) assertFalse(Files.isSymbolicLink(p));
        Files.createDirectories(output);
        String id = (dark ? "dark" : "light") + (compact ? "-compact-font2" : "-standard-font1");
        assertFalse("Never overwrite a prior case", Files.exists(output.resolve(id + ".json")));
        int width = compact ? 320 : 380, height = compact ? 240 : 640;
        float font = compact ? 2f : 1f;
        String oldQualifiers = RuntimeEnvironment.getQualifiers();
        float oldFont = RuntimeEnvironment.getApplication().getResources().getConfiguration().fontScale;
        boolean previousChoreographerPaused = ShadowChoreographer.isPaused();
        Duration previousFrameDelay = ShadowChoreographer.getFrameDelay();
        ActivityController<Activity> controller = null;
        CredentialFieldGroup<Field> group = null;
        JSONObject report = new JSONObject().put("id", id).put("status", "started")
                .put("api", 36).put("densityDpi", 160).put("fontScale", font)
                .put("viewportPx", new JSONArray(new int[] {width, height}))
                .put("night", dark).put("syntheticPublicValuesOnly", true)
                .put("nativeSoftwareBitmap", true).put("wholePhoneActivity", false)
                .put("clipboardAccess", false).put("artifacts", new JSONArray())
                .put("manualFrameDelayMs", 16).put("framesPerSettle", 12);
        try {
            // Supported sandbox clock controls; the real animation/renderer remains active.
            ShadowChoreographer.setPaused(true);
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
            RuntimeEnvironment.setQualifiers("en-rUS-w" + width + "dp-h" + height
                    + "dp-" + (width > height ? "land-" : "port-")
                    + (dark ? "night" : "notnight") + "-160dpi");
            RuntimeEnvironment.setFontScale(font);
            controller = Robolectric.buildActivity(Activity.class);
            Activity activity = controller.get();
            activity.setTheme(dark ? android.R.style.Theme_Material_NoActionBar
                    : android.R.style.Theme_Material_Light_NoActionBar);
            controller.create().start().resume().visible();
            assertEquals(160, activity.getResources().getConfiguration().densityDpi);
            assertEquals(font, activity.getResources().getConfiguration().fontScale, .001f);
            assertEquals(width, activity.getResources().getConfiguration().screenWidthDp);
            assertEquals(height, activity.getResources().getConfiguration().screenHeightDp);
            assertEquals(width > height ? android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    : android.content.res.Configuration.ORIENTATION_PORTRAIT,
                    activity.getResources().getConfiguration().orientation);
            ReverbTheme theme = new ReverbEnvironment(activity, dark).getTheme();
            AtomicInteger copyCalls = new AtomicInteger();
            AtomicInteger editCalls = new AtomicInteger();
            List<CredentialFieldSpec<Field>> specs = Arrays.asList(
                    new CredentialFieldSpec<>(Field.CONNECTOR, "Fixture connector", CredentialKeyboard.TEXT, true, 128),
                    new CredentialFieldSpec<>(Field.ORIGIN, "Fixture origin", CredentialKeyboard.URI, true, 128),
                    new CredentialFieldSpec<>(Field.OWNER, "Public fixture owner", CredentialKeyboard.TEXT, false, null));
            group = new CredentialFieldGroup<>(activity, theme.getControls(), specs,
                    Collections.singleton(COPY), target -> {
                        assertEquals(COPY, target);
                        copyCalls.incrementAndGet();
                        return Unit.INSTANCE;
                    }, (field, value) -> {
                        assertNotEquals("Read-only owner never dispatches edits", Field.OWNER, field);
                        editCalls.incrementAndGet();
                        return Unit.INSTANCE;
                    });
            group.bind(states(), Collections.singletonList(new CredentialActionState<>(COPY, COPY_LABEL, true)));
            assertEquals("Authoritative initial binding is silent", 0, editCalls.get());
            ScrollView scroll = new ScrollView(activity);
            scroll.setFillViewport(false);
            LinearLayout body = new LinearLayout(activity);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(12, 12, 12, 12); // 160dpi fixture host spacing, not component paint.
            body.setBackgroundColor(theme.getPalette().getBackground());
            body.addView(theme.paragraph(activity, "Public credential component fixture",
                    NativeTypographyRole.TITLE_MEDIUM), new LinearLayout.LayoutParams(-1, -2));
            body.addView(group.getView(), new LinearLayout.LayoutParams(-1, -2));
            scroll.setBackgroundColor(theme.getPalette().getBackground());
            scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
            activity.setContentView(scroll);
            // visible() queues initial ViewRoot attachment while vsync is manual.
            // Complete that bounded frame work before asking ActivityController for window focus.
            advanceCredentialFrames();
            assertTrue("Decor attached before initial window focus", activity.getWindow().getDecorView().isAttachedToWindow());
            assertTrue("Scroll host attached before initial window focus", scroll.isAttachedToWindow());
            assertTrue("Credential group attached before initial window focus", group.getView().isAttachedToWindow());
            View captureRoot = activity.getWindow().getDecorView();
            assertSame("Capture the actual attached ancestor of ScrollView", captureRoot, scroll.getRootView());
            layout(activity.getWindow().getDecorView(), width, height);
            layout(scroll, width, height);
            assertEquals(width, activity.getWindow().getDecorView().getWidth());
            assertEquals(height, activity.getWindow().getDecorView().getHeight());
            assertEquals(width, scroll.getWidth());
            assertEquals(height, scroll.getHeight());
            report.put("configurationWidthDp", activity.getResources().getConfiguration().screenWidthDp)
                    .put("configurationHeightDp", activity.getResources().getConfiguration().screenHeightDp)
                    .put("decorWidthPx", activity.getWindow().getDecorView().getWidth())
                    .put("decorHeightPx", activity.getWindow().getDecorView().getHeight());
            controller.windowFocusChanged(true);
            advanceCredentialFrames();
            assertTrue(group.getView().isAttachedToWindow());
            assertTrue(group.getView().hasWindowFocus());
            List<NativeLabeledTextField> fields = collect(group.getView(), NativeLabeledTextField.class);
            assertEquals(3, fields.size());
            EditText connector = editorWithText(fields, CONNECTOR);
            EditText origin = editorWithText(fields, ORIGIN);
            EditText owner = editorWithText(fields, OWNER);
            assertTrue(origin.requestFocus());
            assertTrue(origin.hasFocus());
            assertSemantics(connector, origin, owner);
            rejectReadOnlySetText(owner);
            assertEquals(0, editCalls.get());
            Bundle edit = new Bundle();
            edit.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    "https://edited.fixture.invalid");
            assertTrue("Public editable semantic action", origin.performAccessibilityAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT, edit));
            assertEquals("https://edited.fixture.invalid", origin.getText().toString());
            assertEquals("One synthetic edit callback", 1, editCalls.get());
            group.bind(states(), Collections.singletonList(new CredentialActionState<>(COPY, COPY_LABEL, true)));
            assertEquals("Public rebind does not masquerade as a user edit", 1, editCalls.get());
            layout(scroll, width, height);
            scroll.scrollTo(0, 0);
            assertLayout(group.getView(), fields, width - 24);
            advanceCredentialFrames(); // Settle the focused rebind before color/alpha snapshots.
            List<View> allViews = collect(group.getView(), View.class);
            float[] alpha = new float[allViews.size()];
            boolean[] enabled = new boolean[allViews.size()];
            for (int i = 0; i < allViews.size(); i++) {
                alpha[i] = allViews.get(i).getAlpha();
                enabled[i] = allViews.get(i).isEnabled();
            }
            int[] colors = {connector.getCurrentTextColor(), origin.getCurrentTextColor(), owner.getCurrentTextColor()};
            capture(output, id + "-focused.png", captureRoot, scroll, report);
            controller.windowFocusChanged(false);
            advanceCredentialFrames();
            assertFalse(group.getView().hasWindowFocus());
            assertSemantics(connector, origin, owner);
            for (int i = 0; i < allViews.size(); i++) {
                assertEquals("Window focus loss must not dim the component subtree", alpha[i], allViews.get(i).getAlpha(), 0f);
                assertEquals("Durable enabled semantics survive focus loss", enabled[i], allViews.get(i).isEnabled());
            }
            assertArrayEquals("No text palette dimming on focus loss", colors,
                    new int[] {connector.getCurrentTextColor(), origin.getCurrentTextColor(), owner.getCurrentTextColor()});
            capture(output, id + "-window-unfocused.png", captureRoot, scroll, report);
            List<ReverbStandardIconButtonView> actions = collect(group.getView(), ReverbStandardIconButtonView.class);
            assertEquals("Only the public nonsensitive copy action", 1, actions.size());
            // Standalone COPY semantics live on ActionVisual. roleView is a role-only leaf,
            // suppressed in standalone mode and never an ACTION_CLICK owner.
            View copyAction = actions.get(0).getVisual();
            assertSame("Use the installed production accessibility delegate",
                    actions.get(0).getVisual().getMergedRowAccessibility(),
                    copyAction.getAccessibilityDelegate());
            // A semantic call may be acknowledged by Android even if owner admission rejects it.
            copyAction.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null);
            assertEquals("Focusless action must not invoke the owner", 0, copyCalls.get());
            controller.windowFocusChanged(true);
            advanceCredentialFrames();
            scroll.scrollTo(0, body.getHeight());
            if (compact) {
                assertTrue("Font2 compact content must overflow the viewport", body.getHeight() > scroll.getHeight());
                assertTrue("Ordinary host scrolling reaches the lower fields", scroll.getScrollY() > 0);
            }
            Rect visible = new Rect();
            assertTrue("Copy action reachable after scrolling", copyAction.getGlobalVisibleRect(visible));
            assertTrue(visible.width() > 0 && visible.height() > 0);
            assertTrue("Standalone copy semantic node is present",
                    actions.get(0).getVisual().getMergedRowAccessibility().isNodePresent());
            // Initialize a real framework node through the installed production delegate.
            // This avoids Robolectric's raw View factory path without bypassing node presence,
            // manufacturing semantics, replacing a delegate, or exposing the hidden role leaf.
            AccessibilityNodeInfo copyNode = AccessibilityNodeInfo.obtain(copyAction);
            assertNotNull(copyNode);
            try {
                copyAction.getAccessibilityDelegate().onInitializeAccessibilityNodeInfo(copyAction, copyNode);
                assertTrue(copyNode.isVisibleToUser());
                assertTrue(copyNode.isImportantForAccessibility());
                assertTrue(copyNode.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK));
                assertTrue(copyNode.isEnabled());
                assertTrue(copyNode.isClickable());
                assertEquals(COPY_LABEL, String.valueOf(copyNode.getContentDescription()));
            } finally { copyNode.recycle(); }
            assertTrue(copyAction.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
            assertEquals("Exactly one callback, no actual clipboard", 1, copyCalls.get());
            assertEquals(OWNER, owner.getText().toString());
            if (compact) capture(output, id + "-scrolled-bottom.png", captureRoot, scroll, report);
            report.put("status", "assertions_passed").put("copyCallbackCount", copyCalls.get())
                    .put("editCallbackCount", editCalls.get()).put("scrollY", scroll.getScrollY())
                    .put("contentHeight", body.getHeight()).put("focusLossAlphaAndTextPaletteUnchanged", true)
                    .put("readOnlySetTextRejected", true).put("copyWhileWindowUnfocusedRejected", true)
                    .put("limits", "Component-only native software drawing. No whole PhoneActivity, actual credentials, "
                            + "clipboard, IME, physical keyboard, TalkBack or GPU/window validation. "
                            + "No whole-bitmap equality assertion: focus/cursor decoration may change legitimately.");
        } catch (Exception | AssertionError failure) {
            report.put("status", "failed").put("failureType", failure.getClass().getName());
            throw failure;
        } finally {
            try {
                if (group != null) group.close();
            } finally {
                try {
                    if (controller != null) controller.pause().stop().destroy();
                } finally {
                    try {
                        RuntimeEnvironment.setQualifiers(oldQualifiers);
                        RuntimeEnvironment.setFontScale(oldFont);
                        writeBounded(output, id + ".json", (report.toString(2) + "\n").getBytes(StandardCharsets.UTF_8));
                    } finally {
                        // Keep vsync manual until both component and Activity teardown have run.
                        try { ShadowChoreographer.setFrameDelay(previousFrameDelay); }
                        finally { ShadowChoreographer.setPaused(previousChoreographerPaused); }
                    }
                }
            }
        }
    }

    private static void advanceCredentialFrames() {
        long before = android.os.SystemClock.uptimeMillis();
        for (int frame = 0; frame < 12; frame++) {
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
        }
        assertEquals("Bounded manual frame progression", before + 192L, android.os.SystemClock.uptimeMillis());
    }

    private static List<CredentialFieldState<Field>> states() {
        return Arrays.asList(
                new CredentialFieldState<>(Field.CONNECTOR, CONNECTOR, true, true, null, "Synthetic connector only", null),
                new CredentialFieldState<>(Field.ORIGIN, ORIGIN, true, true, null, "Reserved .invalid origin", null),
                new CredentialFieldState<>(Field.OWNER, OWNER, true, true, null, "Read-only public fixture", null));
    }

    private static void assertSemantics(EditText connector, EditText origin, EditText owner) {
        for (EditText editor : Arrays.asList(connector, origin, owner)) {
            boolean editable = editor != owner;
            assertTrue(editor.isEnabled());
            AccessibilityNodeInfo node = editor.createAccessibilityNodeInfo();
            assertNotNull(node);
            try {
                assertEquals(editable, node.isEditable());
                assertEquals(editable, node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT));
                assertFalse("No fixture value uses password semantics", node.isPassword());
            } finally { node.recycle(); }
        }
        assertNull(owner.getKeyListener());
        assertFalse(owner.isFocusable());
    }

    private static void rejectReadOnlySetText(EditText owner) {
        Bundle arguments = new Bundle();
        arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "fixture-rejected-edit");
        assertFalse(owner.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments));
        assertEquals(OWNER, owner.getText().toString());
    }

    private static EditText editorWithText(List<NativeLabeledTextField> fields, String text) {
        List<EditText> found = new ArrayList<>();
        for (NativeLabeledTextField field : fields)
            if (text.contentEquals(field.getEditor().getText())) found.add(field.getEditor());
        assertEquals("One field for each unique synthetic value", 1, found.size());
        return found.get(0);
    }

    private static void assertLayout(View group, List<NativeLabeledTextField> fields, int maxWidth) {
        assertTrue(group.getWidth() > 0 && group.getWidth() <= maxWidth);
        assertTrue(group.getHeight() > 0);
        for (NativeLabeledTextField field : fields) {
            assertTrue(field.getWidth() > 0 && field.getWidth() <= group.getWidth());
            assertTrue(field.getHeight() > 0 && field.getEditor().getWidth() > 0 && field.getEditor().getHeight() > 0);
        }
    }

    private static <T extends View> List<T> collect(View root, Class<T> type) {
        List<T> found = new ArrayList<>();
        if (type.isInstance(root)) found.add(type.cast(root));
        if (root instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) root;
            for (int i = 0; i < parent.getChildCount(); i++) found.addAll(collect(parent.getChildAt(i), type));
        }
        return found;
    }

    private static void layout(View view, int width, int height) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, width, height);
    }

    private static void capture(Path output, String name, View view, ScrollView scroll, JSONObject report) throws Exception {
        assertTrue("Capture root is attached", view.isAttachedToWindow());
        assertSame("Capture traverses the real ScrollView parent chain", view, scroll.getRootView());
        assertNotSame("Do not draw ScrollView directly", scroll, view);
        assertEquals("Capture root is not horizontally scrolled", 0, view.getScrollX());
        assertEquals("Capture root is not vertically scrolled", 0, view.getScrollY());
        assertTrue(view.getWidth() > 0 && view.getWidth() <= 380);
        assertTrue(view.getHeight() > 0 && view.getHeight() <= 640);
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(bitmap);
            assertFalse(canvas.isHardwareAccelerated());
            // The attached decor traverses its real children, letting Android's parent draw
            // apply ScrollView's scroll offset. No manual crop, translation or rasterizer.
            view.draw(canvas);
            boolean varied = false;
            int first = bitmap.getPixel(0, 0);
            for (int y = 0; y < bitmap.getHeight() && !varied; y += 4)
                for (int x = 0; x < bitmap.getWidth(); x += 4)
                    if (bitmap.getPixel(x, y) != first) { varied = true; break; }
            assertTrue("Actual view paint must not be a blank uniform frame", varied);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            OutputStream bounded = new OutputStream() {
                @Override public void write(int value) throws IOException {
                    if (bytes.size() == PNG_LIMIT) throw new IOException("PNG bound exceeded");
                    bytes.write(value);
                }
                @Override public void write(byte[] data, int offset, int length) throws IOException {
                    if ((long) bytes.size() + length > PNG_LIMIT) throw new IOException("PNG bound exceeded");
                    bytes.write(data, offset, length);
                }
            };
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bounded));
            byte[] png = bytes.toByteArray();
            writeBounded(output, name, png);
            report.getJSONArray("artifacts").put(new JSONObject().put("file", name).put("bytes", png.length)
                    .put("sha256", sha256(png)).put("width", bitmap.getWidth()).put("height", bitmap.getHeight())
                    .put("captureRootClass", view.getClass().getName()).put("captureRootAttached", view.isAttachedToWindow())
                    .put("captureRootScrollY", view.getScrollY()).put("scrollYAtCapture", scroll.getScrollY()));
        } finally { bitmap.recycle(); }
    }

    private static void writeBounded(Path output, String name, byte[] bytes) throws Exception {
        assertTrue(name.endsWith(".png") || name.endsWith(".json"));
        if (name.endsWith(".json")) assertTrue(bytes.length <= 24 * 1024);
        long used = 0;
        try (Stream<Path> files = Files.list(output)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                assertTrue("Dedicated output must contain only regular fixture artifacts", Files.isRegularFile(file));
                used += Files.size(file);
            }
        }
        assertTrue("All fixture output stays below 8 MiB", used + bytes.length <= OUTPUT_LIMIT);
        Files.write(output.resolve(name), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private static String sha256(byte[] bytes) throws Exception {
        StringBuilder result = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) result.append(String.format("%02x", b & 255));
        return result.toString();
    }
}
