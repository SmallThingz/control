package dev.aicore.app.phone;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import dev.aicore.app.phone.browser.InstalledBrowser;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import kotlin.Unit;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import smallthingz.ui.components.NativeThemeMode;
import smallthingz.ui.reverb.ReverbControlScreenSections;
import smallthingz.ui.reverb.ReverbEnvironment;
import smallthingz.ui.reverb.ReverbIcon;
import smallthingz.ui.reverb.ReverbIconDrawable;

/** Exercises the Settings field and its actual native dropdown on a compact Android window. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, qualifiers = "en-rUS-w320dp-h568dp-port-mdpi",
    instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class PhoneChromiumDropdownHostTest {
    private final InstalledBrowser chrome = new InstalledBrowser("com.android.chrome", "Chrome");
    private final InstalledBrowser brave = new InstalledBrowser("com.brave.browser", "Brave");
    private final List<String> submitted = new ArrayList<>();
    private ActivityController<Activity> controller;
    private Activity activity;
    private FrameLayout screen;
    private View section;
    private PhoneChromiumChoice choice;
    private List<InstalledBrowser> available = List.of(chrome, brave);
    private String selected = chrome.getPackageName();
    private int inventoryChecks;
    private boolean allowed = true;
    private final List<PhoneChromiumFeedback> feedback = new ArrayList<>();

    private void start(NativeThemeMode mode) {
        controller = Robolectric.buildActivity(Activity.class).setup().visible();
        activity = controller.get();
        screen = new FrameLayout(activity);
        activity.setContentView(screen);
        PhoneStyle style = new PhoneStyle(activity, mode);
        assertEquals(320, activity.getResources().getConfiguration().screenWidthDp);
        assertEquals(mode == NativeThemeMode.DARK, style.getDark());
        screen.setBackgroundColor(style.getColors().getBackground());
        choice = new PhoneChromiumChoice(activity, style, () -> allowed, () -> {
            inventoryChecks++;
            return PhoneChromiumPickerKt.phoneChromiumCandidatesForOpen(allowed, available != null,
                false, () -> available, reason -> { feedback.add(reason); return Unit.INSTANCE; });
        }, id -> {
            submitted.add(id);
            selected = id;
            choice.bind(available, selected, true, true);
            return Unit.INSTANCE;
        });
        FrameLayout.LayoutParams layout = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        layout.setMargins(16, 0, 16, 0);
        ReverbControlScreenSections sections = new ReverbControlScreenSections(activity,
            new ReverbEnvironment(activity, style.getDark()));
        section = sections.browser(hiddenSlot(), choice, hiddenSlot(), hiddenSlot()).getView();
        screen.addView(section, layout);
        choice.bind(available, selected, true, true);
        controller.windowFocusChanged(true);
        settle();
    }

    private View hiddenSlot() {
        View slot = new View(activity);
        slot.setVisibility(View.GONE);
        return slot;
    }

    @After public void tearDown() {
        if (choice != null) choice.close();
        if (controller != null) controller.pause().stop().destroy();
    }

    @Test public void compactLightKeyboardSelectsAndCancelKeepsTheDraft() throws Exception {
        start(NativeThemeMode.LIGHT);
        View field = visibleTag("installed-browser-dropdown");
        assertTrue(field.isFocusable());
        field.requestFocusFromTouch();
        assertTrue(field.hasFocus());
        capture(content(), "light-closed");
        key(KeyEvent.KEYCODE_ENTER);
        View open = openPane();
        assertTrue(option(open, chrome).createAccessibilityNodeInfo().isSelected());
        assertFalse(option(open, brave).createAccessibilityNodeInfo().isSelected());
        capture(content(), "light-open");
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        assertTrue(submitted.isEmpty());
        key(KeyEvent.KEYCODE_BACK);
        assertNull(pane());
        assertTrue("keyboard focus returns to the dropdown", field.hasFocus());
        assertEquals(chrome.getPackageName(), selected);
        assertTrue(submitted.isEmpty());

        activate(field);
        open = openPane();
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_ENTER);
        assertNull(pane());
        assertEquals(List.of(brave.getPackageName()), submitted);
        activate(field);
        open = openPane();
        assertTrue(option(open, brave).createAccessibilityNodeInfo().isSelected());
        assertFalse(option(open, chrome).createAccessibilityNodeInfo().isSelected());
        capture(content(), "light-selected-brave");
        key(KeyEvent.KEYCODE_ESCAPE);
        assertNull(pane());
        assertEquals(List.of(brave.getPackageName()), submitted);
    }

    @Config(qualifiers = "en-rUS-w320dp-h568dp-port-night-mdpi")
    @Test public void compactDarkAccessibilitySelectsByPackageAndDismisses() throws Exception {
        start(NativeThemeMode.DARK);
        View field = visibleTag("installed-browser-dropdown");
        capture(content(), "dark-closed");
        activate(field);
        View open = openPane();
        capture(content(), "dark-open");
        View alternative = option(open, brave);
        assertFalse(alternative.createAccessibilityNodeInfo().isSelected());
        activate(alternative);
        assertEquals(List.of(brave.getPackageName()), submitted);
        assertNull(pane());
        activate(field);
        open = openPane();
        assertTrue(option(open, brave).createAccessibilityNodeInfo().isSelected());
        View dismiss = descendants(open).stream().filter(v -> v.createAccessibilityNodeInfo().getActionList()
            .contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS)).findFirst().orElseThrow();
        assertTrue(dismiss.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null));
        settle();
        assertNull(pane());
        assertEquals(List.of(brave.getPackageName()), submitted);
    }

    @Test public void firstOpenUsesRefreshedGeometryAndInventory() {
        start(NativeThemeMode.LIGHT);
        View field = visibleTag("installed-browser-dropdown");
        int initialHeight = field.getHeight();
        InstalledBrowser renamed = new InstalledBrowser(chrome.getPackageName(),
            "Work profile browser with a longer enterprise display name that wraps on this compact screen");
        available = List.of(renamed, brave);
        activate(field);
        assertEquals("one inventory refresh per activation", 1, inventoryChecks);
        assertTrue("The refreshed label should change anchor height", field.getHeight() > initialHeight);
        View open = openPane();
        assertTrue(option(open, renamed).createAccessibilityNodeInfo().isSelected());
        activate(option(open, brave));
        assertEquals(List.of(brave.getPackageName()), submitted);
        assertNull(pane());
    }

    @Test public void fingerOpensUnselectedFieldAndSelectsInstalledPackage() throws Exception {
        selected = null;
        start(NativeThemeMode.LIGHT);
        ImageView identity = (ImageView) visibleTag("installed-browser-icon");
        assertEquals(ReverbIcon.Browser, ((ReverbIconDrawable) identity.getDrawable()).getIcon());
        capture(content(), "unselected-fallback");
        ColorDrawable appIcon = new ColorDrawable(Color.MAGENTA);
        Shadows.shadowOf(activity.getPackageManager()).setApplicationIcon(chrome.getPackageName(), appIcon);
        tap(identity);
        View first = option(openPane(), chrome);
        assertFalse(first.createAccessibilityNodeInfo().isSelected());
        tap(first);
        assertEquals(List.of(chrome.getPackageName()), submitted);
        assertNull(pane());
        assertSame(appIcon, identity.getDrawable());
        assertNull(identity.getImageTintList());
        assertEquals(1, inventoryChecks);
        capture(content(), "selected-installed-icon");
    }

    @Test public void fingerCanRecoverFromMissingAccessAndEmptyInventory() {
        selected = null;
        start(NativeThemeMode.DARK);
        choice.bind(available, null, true, false, "Enable root or Shizuku access");
        available = null;
        View summary = visibleTag("installed-browser-summary");
        assertTrue(summary.getContentDescription().toString().contains("Enable root or Shizuku access"));
        tap(summary);
        assertEquals(1, inventoryChecks);
        assertEquals(List.of(PhoneChromiumFeedback.ACCESS_REQUIRED), feedback);
        assertNull(pane());
        available = List.of();
        tap(visibleTag("installed-browser-icon"));
        assertEquals(2, inventoryChecks);
        assertEquals(List.of(PhoneChromiumFeedback.ACCESS_REQUIRED, PhoneChromiumFeedback.NO_BROWSER), feedback);
        assertNull(pane());
        assertTrue(submitted.isEmpty());
        available = List.of(brave);
        tap(visibleTag("installed-browser-summary"));
        tap(option(openPane(), brave));
        assertEquals(List.of(brave.getPackageName()), submitted);
        assertFalse(visibleTag("installed-browser-summary").isClickable());
        assertNull(pane());
    }

    @Test public void fingerOpensPartiallyVisibleFieldInScrolledSettings() {
        selected = null;
        start(NativeThemeMode.LIGHT);
        screen.removeView(section);
        ScrollView scroller = new ScrollView(activity);
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        screen.addView(scroller, new FrameLayout.LayoutParams(-1, -1));
        scroller.addView(column);
        View space = new View(activity);
        column.addView(space, -1, screen.getHeight() - 44);
        column.addView(section, -1, -2);
        column.addView(new View(activity), -1, screen.getHeight());
        View field = visibleTag("installed-browser-dropdown");
        Rect clipped = new Rect();
        assertTrue(field.getGlobalVisibleRect(clipped));
        assertTrue(clipped.height() < field.getHeight());
        tap(field);
        tap(option(openPane(), chrome));
        assertEquals(List.of(chrome.getPackageName()), submitted);
    }

    @Test public void deniedOrEmptyInventoryCannotSubmitAndSingleCandidateUsesPackageIdentity() {
        start(NativeThemeMode.LIGHT);
        View field = visibleTag("installed-browser-dropdown");
        allowed = false;
        field.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null);
        settle();
        assertNull(pane());
        assertEquals(0, inventoryChecks);

        allowed = true;
        available = null;
        field.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null);
        settle();
        assertEquals("one access check for the denied open", 1, inventoryChecks);
        assertNull(pane());
        assertTrue(submitted.isEmpty());

        choice.bind(List.of(chrome), selected, true, false);
        int checksBeforeTap = inventoryChecks;
        activate(visibleTag("installed-browser-summary"));
        assertEquals(checksBeforeTap + 1, inventoryChecks);
        assertNull(pane());
        assertTrue(submitted.isEmpty());
        available = List.of(chrome);
        choice.bind(available, selected, true, true);
        assertFalse(visibleTag("installed-browser-summary").isClickable());
        available = List.of(chrome, brave);
        choice.bind(available, selected, true, true);
        field = visibleTag("installed-browser-dropdown");
        activate(field);
        openPane();
        key(KeyEvent.KEYCODE_ESCAPE);
        assertNull(pane());

        available = List.of();
        field.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null);
        settle();
        activate(visibleTag("installed-browser-summary"));
        assertNull(pane());
        assertTrue(submitted.isEmpty());
        available = List.of(brave);
        choice.bind(available, selected, true, true);
        field = visibleTag("installed-browser-dropdown");
        field.requestFocusFromTouch();
        key(KeyEvent.KEYCODE_ENTER);
        View only = option(openPane(), brave);
        assertFalse(only.createAccessibilityNodeInfo().isSelected());
        key(KeyEvent.KEYCODE_ENTER);
        assertNull(pane());
        assertEquals(List.of(brave.getPackageName()), submitted);
        View summary = visibleTag("installed-browser-summary");
        assertFalse("selected sole browser has no redundant action", summary.createAccessibilityNodeInfo()
            .getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK));
        assertTrue("keyboard focus stays visible on the singleton", summary.hasFocus());
    }

    private View visibleTag(String tag) {
        settle();
        View view = choice.findViewWithTag(tag);
        assertNotNull(tag, view);
        assertTrue(tag, view.isShown() && view.isAttachedToWindow());
        return view;
    }

    private FrameLayout content() {
        return activity.findViewById(android.R.id.content);
    }

    private View pane() {
        return descendants(content()).stream().filter(v -> v.getAccessibilityPaneTitle() != null &&
            v.isShown()).findFirst().orElse(null);
    }

    private View openPane() {
        View view = pane();
        assertNotNull("Expected an attached dropdown accessibility pane", view);
        return view;
    }

    private static View option(View pane, InstalledBrowser browser) {
        for (View v : descendants(pane)) {
            AccessibilityNodeInfo node = v.createAccessibilityNodeInfo();
            String description = String.valueOf(node.getContentDescription());
            if (v.isShown() && description.contains(browser.getLabel()) && description.contains(browser.getPackageName()) &&
                node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)) return v;
        }
        throw new AssertionError("Missing accessible option for " + browser.getPackageName());
    }

    private static void settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700));
    }

    private static List<View> descendants(View view) {
        List<View> result = new ArrayList<>();
        result.add(view);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) result.addAll(descendants(group.getChildAt(i)));
        }
        return result;
    }

    private void key(int keyCode) {
        assertTrue("key down " + keyCode, activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode)));
        assertTrue("key up " + keyCode, activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode)));
        settle();
    }

    private void tap(View target) {
        Rect bounds = new Rect();
        assertTrue(target.getGlobalVisibleRect(bounds));
        MotionEvent.PointerProperties finger = new MotionEvent.PointerProperties();
        finger.id = 0;
        finger.toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords point = new MotionEvent.PointerCoords();
        point.x = bounds.exactCenterX();
        point.y = bounds.exactCenterY();
        point.pressure = point.size = 1f;
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1,
                new MotionEvent.PointerProperties[]{finger}, new MotionEvent.PointerCoords[]{point},
                0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
            try {
                assertTrue("window handled finger event " + action, activity.dispatchTouchEvent(event));
            } finally {
                event.recycle();
            }
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(24));
        }
        settle();
        // A pointer commit paints its pressed indication before posting the collapse animation.
        if (pane() != null) {
            Bitmap frame = Bitmap.createBitmap(content().getWidth(), content().getHeight(), Bitmap.Config.ARGB_8888);
            try { content().draw(new Canvas(frame)); } finally { frame.recycle(); }
            settle();
        }
    }

    private static void activate(View view) {
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        assertTrue(node.isEnabled());
        assertTrue(node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK));
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        settle();
    }

    private static void capture(View view, String name) throws Exception {
        Rect bounds = new Rect();
        assertTrue("visible viewport", view.getGlobalVisibleRect(bounds));
        assertTrue("measured viewport", bounds.width() > 0 && bounds.height() > 0);
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            view.draw(new Canvas(bitmap));
            String output = System.getProperty("control.dropdown.output");
            if (output != null) {
                Path target = Files.createDirectories(Path.of(output)).resolve(name + ".png");
                try (OutputStream stream = Files.newOutputStream(target)) {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream));
                }
            }
        } finally {
            bitmap.recycle();
        }
    }
}
