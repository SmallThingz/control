package dev.aicore.app.phone;

import static org.junit.Assert.*;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import kotlin.Unit;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import smallthingz.ui.components.NativeChip;
import smallthingz.ui.components.NativeThemeMode;
import smallthingz.ui.components.NativeColorScheme;
import smallthingz.ui.reverb.ReverbDesign;

/** Actual Control question component and native paint, not request-owner/overlay/physical-IME proof.
 * No AgentRequests singleton, private capabilities/flags, OS grants, or provider calls.
 * Input cases use the standard ActivityController focus lifecycle simulation, not physical focus.
 * The real store supplies a display snapshot; this fixture never obtains its response token.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, qualifiers = "w360dp-h640dp-mdpi",
    instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class AgentQuestionComponentHostTest {
    public static final class Host extends Activity {
        @Override public void onCreate(Bundle state) {
            setTheme(android.R.style.Theme_Material_Light_NoActionBar);
            super.onCreate(state);
        }
    }
    private ActivityController<Host> controller;
    private Host activity;
    private FrameLayout holder;
    private AgentQuestionPanel panel;
    private AgentRequestAnswer draft = new AgentRequestAnswer(null, null);
    private int draftWrites;
    private final List<String> responses = new ArrayList<>();
    private final List<AgentRequestAnswer> answers = new ArrayList<>();
    private boolean inputEnabled = true;
    private int viewportWidth = 360;
    private float fontScale = 1f;
    private boolean rtl;

    public static void main(String[] args) {
        org.junit.runner.JUnitCore core = new org.junit.runner.JUnitCore();
        final int[] assumptions = {0};
        core.addListener(new org.junit.runner.notification.RunListener() {
            @Override public void testAssumptionFailure(org.junit.runner.notification.Failure f) { assumptions[0]++; }
        });
        boolean compact = args.length == 1 && args[0].equals("compact");
        String[] methods = compact ? new String[] {"maximumQuestionScrollsWithReachableActionsInShortViewport"}
            : new String[] {"zeroOptionsAlwaysEditsAndInvalidSubmissionCanRetry", "choiceAndTextSurviveReconstructionWithoutHiddenEdits",
                "maximumQuestionScrollsWithReachableActionsInShortViewport"};
        int runs = 0, failures = 0, ignored = 0;
        for (String method : methods) {
            org.junit.runner.Result result = core.run(org.junit.runner.Request.method(AgentQuestionComponentHostTest.class, method));
            for (org.junit.runner.notification.Failure f : result.getFailures()) System.err.println(f.getTrace());
            runs += result.getRunCount(); failures += result.getFailureCount(); ignored += result.getIgnoreCount();
        }
        System.out.println("RESULT scope=HOST_COMPONENT_INPUT run=" + runs + " failures=" + failures
            + " ignored=" + ignored + " assumptions=" + assumptions[0]);
        System.exit(runs == methods.length && failures == 0 && ignored == 0 && assumptions[0] == 0 ? 0 : 1);
    }

    @After public void close() {
        if (panel != null) panel.close();
        if (controller != null) controller.pause().stop().destroy();
    }

    private AgentRequestSnapshot snapshot(String message, List<AgentRequestOption> options) {
        AgentRequestStore store = new AgentRequestStore(() -> 1000L,
            () -> UUID.randomUUID().toString().replace("-", ""), id -> Unit.INSTANCE);
        return store.show("component-fixture", "display", new AgentRequestSpec("Your answer", message,
            "question", "overlay", 300, options), "overlay");
    }

    private void open(AgentRequestSnapshot item, NativeThemeMode mode, int height) {
        QuestionSelection selection = panel == null ? null : panel.selection();
        if (controller == null) {
            if (rtl) RuntimeEnvironment.setQualifiers("ar-rEG-w" + viewportWidth + "dp-h640dp-mdpi");
            RuntimeEnvironment.setFontScale(fontScale);
            controller = Robolectric.buildActivity(Host.class).setup().visible();
            activity = controller.get();
            holder = new FrameLayout(activity);
            activity.setContentView(holder);
        } else {
            panel.close();
            holder.removeAllViews();
        }
        Configuration configuration = new Configuration(activity.getResources().getConfiguration());
        configuration.fontScale = fontScale;
        if (rtl) configuration.setLocale(Locale.forLanguageTag("ar"));
        Context themed = PhoneTheme.INSTANCE.wrap(activity.createConfigurationContext(configuration), mode);
        panel = new AgentQuestionPanel(themed, item, () -> draft, selection,
            () -> inputEnabled && activity.hasWindowFocus() && holder.isShown(),
            this::saveDraft,
            (response, answer) -> { responses.add(response); answers.add(answer); return Unit.INSTANCE; });
        holder.addView(panel.getSurface(), new FrameLayout.LayoutParams(viewportWidth, height));
        controller.windowFocusChanged(true);
        settle();
        assertTrue("Framework-simulated Activity focus is admitted", activity.hasWindowFocus());
        assertTrue(panel.getSurface().isAttachedToWindow());
        assertTrue(panel.getSurface().getHeight() > 0);
    }

    private Unit saveDraft(AgentRequestAnswer answer) {
        draftWrites++;
        draft = answer;
        return Unit.INSTANCE;
    }

    @Test public void zeroOptionsAlwaysEditsAndInvalidSubmissionCanRetry() throws Exception {
        open(snapshot("Tell the agent what you need.", List.of()), NativeThemeMode.LIGHT, 600);
        assertEquals(0, descendants(panel.getSurface(), NativeChip.class).size());
        EditText editor = editor();
        assertTrue(editor.onCheckIsTextEditor());
        click("Send");
        assertTrue("Blank submit does not invoke terminal callback", responses.isEmpty());
        capture("01-text-only-invalid");
        type(editor, "  Exact text\nwith a tab\tand 🙂  ");
        assertEquals("  Exact text\nwith a tab\tand 🙂  ", draft.getText());
        click("Send");
        assertEquals(List.of("answered"), responses);
        assertEquals(draft, answers.get(0));
        assertNull(answers.get(0).getOptionId());
    }

    @Test public void choiceAndTextSurviveReconstructionWithoutHiddenEdits() throws Exception {
        AgentRequestSnapshot item = snapshot("Choose an option, add text, or do both.",
            List.of(new AgentRequestOption("one", "First option"), new AgentRequestOption("two", "Second option")));
        open(item, NativeThemeMode.LIGHT, 600);
        NativeChip second = descendants(panel.getSurface(), NativeChip.class).get(1);
        assertTrue(second.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        assertEquals("two", draft.getOptionId());
        type(editor(), "  Keep this draft\nexactly  ");
        AgentRequestAnswer retained = draft;
        EditText retired = editor();
        retired.setSelection(2, 6);
        int writes = draftWrites;
        open(item, NativeThemeMode.DARK, 600);
        assertEquals(writes, draftWrites);
        assertEquals(2, editor().getSelectionStart());
        assertEquals(6, editor().getSelectionEnd());
        assertTrue(descendants(panel.getSurface(), NativeChip.class).get(1).isChecked());
        assertEquals("  Keep this draft\nexactly  ", editor().getText().toString());
        retired.setText("retired input");
        assertEquals(retained, draft);
        assertTrue(editor().requestFocus());
        InputConnection pendingInput = editor().onCreateInputConnection(new EditorInfo());
        assertNotNull(pendingInput);
        inputEnabled = false;
        assertTrue(pendingInput.commitText("hidden input", 1));
        assertEquals(retained, draft);
        assertEquals(retained.getText(), editor().getText().toString());
        assertEquals(writes, draftWrites);
        inputEnabled = true;
        capture("02-choice-and-text-dark");
        checkReturningWindows(item);
        assertEquals(List.of("answered"), responses);
        checkStaleAppearanceRebuild(item);
    }

    private void checkReturningWindows(AgentRequestSnapshot item) {
        EditText first = editor();
        assertTrue(first.requestFocus());
        InputConnection stale = first.onCreateInputConnection(new EditorInfo());
        assertNotNull(stale);
        controller.windowFocusChanged(false);
        ActivityController<Host> other = Robolectric.buildActivity(Host.class).setup().visible();
        // The notification dialog supplies a visibility check independent of window focus.
        AgentQuestionContent content = new AgentQuestionContent(other.get(), item, () -> draft,
            null, () -> true, this::saveDraft);
        try {
            other.get().setContentView(content.getView());
            other.windowFocusChanged(true);
            settle();
            EditText second = descendants(content.getView(), EditText.class).get(0);
            List<NativeChip> options = descendants(content.getView(), NativeChip.class);
            assertTrue(options.get(0).performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
            assertTrue(second.requestFocus());
            second.selectAll();
            type(second, "11 am");
            AgentRequestAnswer newer = new AgentRequestAnswer("one", "11 am");
            assertEquals(newer, draft);
            int writes = draftWrites;
            stale.commitText("late", 1);
            assertEquals(writes, draftWrites);
            other.windowFocusChanged(false);
            controller.windowFocusChanged(true);
            settle();
            assertEquals(newer.getText(), first.getText().toString());
            assertTrue(descendants(panel.getSurface(), NativeChip.class).get(0).isChecked());
            assertEquals(writes, draftWrites);
            first.selectAll();
            type(first, "noon");
            assertEquals(new AgentRequestAnswer("one", "noon"), draft);
            writes = draftWrites;
            second.getText().replace(0, second.length(), "late dialog edit");
            assertEquals(writes, draftWrites);
            assertEquals("11 am", second.getText().toString());
            first.setSelection(1, 3);
            controller.windowFocusChanged(false);
            other.windowFocusChanged(true);
            settle();
            assertEquals("noon", second.getText().toString());
            assertTrue(options.get(1).performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
            assertEquals(new AgentRequestAnswer("two", "noon"), draft);
            other.windowFocusChanged(false);
            writes = draftWrites;
            controller.windowFocusChanged(true);
            settle();
            assertEquals(writes, draftWrites);
            assertEquals(1, first.getSelectionStart());
            assertEquals(3, first.getSelectionEnd());
            // Retire a stale panel with a noncollapsed range after the other window changes its text.
            controller.windowFocusChanged(false);
            other.windowFocusChanged(true);
            assertTrue(second.requestFocus());
            second.selectAll();
            type(second, "Thursday");
            other.windowFocusChanged(false);
            writes = draftWrites;
            open(item, NativeThemeMode.LIGHT, 600);
            assertEquals(writes, draftWrites);
            assertEquals("Thursday", editor().getText().toString());
            assertEquals(editor().length(), editor().getSelectionStart());
            assertEquals(editor().length(), editor().getSelectionEnd());
            click("Send");
            assertEquals(draft, answers.get(answers.size() - 1));
        } finally {
            content.close();
            other.pause().stop().destroy();
        }
    }

    private void checkStaleAppearanceRebuild(AgentRequestSnapshot item) {
        List<AgentRequestAnswer> reads = new ArrayList<>();
        String qualifiers = RuntimeEnvironment.getQualifiers();
        AgentRequestOverlay overlay = new AgentRequestOverlay(activity, item, "fixture",
            (id, token, response, answer) -> { throw new AssertionError("Unexpected response"); },
            () -> { reads.add(draft); return draft; }, this::saveDraft);
        try {
            overlay.show();
            settle();
            // Model the other presentation's already-admitted edit before the panel rebuilds.
            AgentRequestAnswer newer = new AgentRequestAnswer("one", "tomorrow");
            saveDraft(newer);
            int writes = draftWrites;
            reads.clear();
            RuntimeEnvironment.setQualifiers("w640dp-h360dp-land-mdpi");
            overlay.reconcileAppearance();
            assertTrue("Replacement installed", overlay.isActive());
            assertFalse("Replacement read the draft", reads.isEmpty());
            assertTrue(reads.stream().allMatch(newer::equals));
            assertEquals(writes, draftWrites);
            assertEquals(newer, draft);
        } finally {
            overlay.close();
            RuntimeEnvironment.setQualifiers(qualifiers);
        }
    }

    @Test @Config(qualifiers = "w380dp-h640dp-mdpi")
    public void maximumQuestionScrollsWithReachableActionsInShortViewport() throws Exception {
        viewportWidth = 380; fontScale = 2f; rtl = true;
        List<AgentRequestOption> options = new ArrayList<>();
        String label = "A long choice that must wrap without losing its meaning. ".repeat(4).substring(0, 200);
        for (int i = 0; i < 8; i++) options.add(new AgentRequestOption("option" + i, label));
        open(snapshot("Long message. ".repeat(300).substring(0, 4000), options), NativeThemeMode.LIGHT, 297);
        assertCompactConfiguration();
        assertEquals(8, descendants(panel.getSurface(), NativeChip.class).size());
        for (NativeChip chip : descendants(panel.getSurface(), NativeChip.class)) {
            assertEquals(label, chip.getText().toString());
            assertTrue("Long option wraps", chip.getLineCount() > 1);
            for (int line = 0; line < chip.getLineCount(); line++) assertEquals(0, chip.getLayout().getEllipsisCount(line));
        }
        View send = action("Send"), cancel = action("Cancel");
        assertReachable(send);
        assertReachable(cancel);
        EditText editor = editor();
        for (ScrollView scroll : descendants(panel.getSurface(), ScrollView.class)) scroll.fullScroll(View.FOCUS_DOWN);
        settle();
        editor.requestRectangleOnScreen(new Rect(0, 0, editor.getWidth(), editor.getHeight()), true);
        settle();
        assertTrue("Editor remains reachable in the body viewport", editor.getGlobalVisibleRect(new Rect()));
        type(editor, "Optional text even with eight choices");
        capture("03-long-question-short-viewport");
        assertReachable(send);
        click("Cancel");
        assertEquals(List.of("dismissed"), responses);
        assertNull("Cancel never leaks the draft as an answer", answers.get(0));
    }

    private EditText editor() {
        List<EditText> fields = descendants(panel.getSurface(), EditText.class);
        assertEquals("Always exactly one free-text field", 1, fields.size());
        return fields.get(0);
    }
    private void type(EditText editor, String text) {
        assertTrue(editor.requestFocus());
        settle();
        assertTrue(editor.hasWindowFocus());
        InputConnection connection = editor.onCreateInputConnection(new EditorInfo());
        assertNotNull("Actual editor input connection", connection);
        assertTrue(connection.commitText(text, 1));
        settle();
        assertEquals(text, editor.getText().toString());
    }
    private View action(String label) {
        if (label.equals("Send")) label = panel.getSurface().getContext().getString(dev.aicore.app.R.string.agent_requests_send);
        if (label.equals("Cancel")) label = panel.getSurface().getContext().getString(dev.aicore.app.R.string.rc_main_cancel);
        for (View view : descendants(panel.getSurface(), View.class)) {
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node != null && view.isClickable() && (label.contentEquals(node.getText() == null ? "" : node.getText())
                || label.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription()))) return view;
        }
        throw new AssertionError("Missing accessible action " + label);
    }
    private void assertCompactConfiguration() {
        assertEquals(380, panel.getSurface().getWidth());
        assertEquals(297, panel.getSurface().getHeight());
        assertEquals(2f, editor().getResources().getConfiguration().fontScale, 0f);
        assertEquals(View.LAYOUT_DIRECTION_RTL, panel.getSurface().getResources().getConfiguration().getLayoutDirection());
        assertTrue("Actual editor text is scaled", editor().getTextSize() > 20f);
        Context base = panel.getSurface().getContext();
        for (NativeThemeMode mode : new NativeThemeMode[] {NativeThemeMode.LIGHT, NativeThemeMode.DARK}) {
            Context context = PhoneTheme.INSTANCE.wrap(base, mode);
            boolean dark = mode == NativeThemeMode.DARK;
            PhoneStyle style = new PhoneStyle(context, mode);
            NativeColorScheme expected = ReverbDesign.INSTANCE.theme(context, dark).getPalette();
            assertEquals("Exact shared Reverb palette in the same resource context", expected, style.getColors());
            assertEquals(expected.getSettingsControls(), style.getSettingsSelectionPalette());
            int resource = dark ? android.R.color.system_primary_dark : android.R.color.system_primary_light;
            assertEquals("API36 selection follows the actual framework dynamic palette", context.getColor(resource), expected.getPrimary());
            assertEquals("native_default_light_background", context.getResources().getResourceEntryName(smallthingz.ui.R.color.native_default_light_background));
            assertEquals("native_default_light_foreground", context.getResources().getResourceEntryName(smallthingz.ui.R.color.native_default_light_foreground));
            assertEquals("native_default_light_popup", context.getResources().getResourceEntryName(smallthingz.ui.R.color.native_default_light_popup));
            assertEquals(0xfffcfcfc, context.getColor(smallthingz.ui.R.color.native_default_light_foreground));
            assertEquals(0xffffffff, context.getColor(smallthingz.ui.R.color.native_default_light_popup));
            System.out.printf("REVERB_PARITY mode=%s system_primary=%08x selection=%08x on_selection=%08x background=%08x field=%08x ink=%08x native_light_background=%08x native_light_foreground=%08x native_light_popup=%08x%n",
                mode, context.getColor(resource), expected.getSettingsSelection(), expected.getSettingsOnSelection(),
                expected.getBackground(), expected.getField(), expected.getInk(), context.getColor(smallthingz.ui.R.color.native_default_light_background),
                context.getColor(smallthingz.ui.R.color.native_default_light_foreground), context.getColor(smallthingz.ui.R.color.native_default_light_popup));
        }
    }
    private void click(String label) {
        View view = action(label);
        assertReachable(view);
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        settle();
    }
    private void assertReachable(View view) {
        Rect bounds = new Rect();
        assertTrue(view.isEnabled() && view.isShown() && view.getGlobalVisibleRect(bounds));
        assertEquals("Action is not clipped", view.getHeight(), bounds.height());
        assertTrue("At least 48dp touch target", view.getHeight() >= 48);
    }
    private static <T> List<T> descendants(View root, Class<T> type) {
        List<T> found = new ArrayList<>();
        if (type.isInstance(root)) found.add(type.cast(root));
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) found.addAll(descendants(group.getChildAt(i), type));
        return found;
    }
    private void settle() { Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(500)); }
    private void capture(String name) throws Exception {
        Path directory = Path.of(System.getProperty("control.question.output")).toRealPath();
        View view = panel.getSurface();
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        try (java.io.OutputStream output = Files.newOutputStream(directory.resolve(name + ".png"))) {
            view.draw(new Canvas(bitmap));
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output));
        } finally { bitmap.recycle(); }
    }
}
