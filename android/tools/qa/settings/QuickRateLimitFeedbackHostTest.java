package dev.aicore.app.phone;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import dev.aicore.app.R;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import kotlin.Unit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import smallthingz.ui.components.NativeThemeMode;
import smallthingz.ui.reverb.ReverbControlScreenFrame;
import smallthingz.ui.reverb.ReverbDesign;
import smallthingz.ui.text.view.ParagraphView;

/** Compact Home's actual transient feedback, including the space reserved for Start and system bars. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class QuickRateLimitFeedbackHostTest {
    public static class Host extends Activity {
        @Override protected void onCreate(Bundle state) {
            setTheme(android.R.style.Theme_Material_Light_NoActionBar);
            super.onCreate(state);
            getWindow().setDecorFitsSystemWindows(false);
        }
    }

    @Test public void shippedRateLimitMessagesFitCompactHome() throws Exception {
        for (String locale : new String[]{"en", "ar", "de", "es", "fa", "fr", "hi", "in", "it", "ja", "ko",
                "pa-rIN", "pl", "pt", "pt-rBR", "ru", "tr", "vi", "zh-rCN", "zh-rTW"}) {
            RuntimeEnvironment.setQualifiers(locale + "-w380dp-h297dp-mdpi");
            RuntimeEnvironment.setFontScale(2f);
            configureSystemBars();
            try (var owner = Robolectric.buildActivity(Host.class).setup().visible()) {
                var activity = owner.get();
                var style = new PhoneStyle(activity, NativeThemeMode.LIGHT);
                var theme = ReverbDesign.INSTANCE.theme(activity, false);
                var start = style.button(activity.getString(R.string.rc_home_start), true, () -> Unit.INSTANCE);
                var header = new PhoneHomeHeader(activity, style, () -> Unit.INSTANCE, () -> Unit.INSTANCE,
                        () -> Unit.INSTANCE, ignored -> Unit.INSTANCE, () -> Unit.INSTANCE);
                View settings = new View(activity);
                settings.setVisibility(View.GONE);
                var frame = new ReverbControlScreenFrame(activity, theme, header, settings, new ScrollView(activity),
                        new View(activity), new View(activity), start);
                frame.bindWindow(activity.getWindow(), false);
                frame.showPrimaryAction(true);
                activity.setContentView(frame);
                owner.windowFocusChanged(true);
                FrameLayout host = activity.findViewById(android.R.id.content);
                var bars = host.getRootWindowInsets().getInsets(WindowInsets.Type.systemBars());
                assertEquals(android.graphics.Insets.of(0, 24, 0, 24), bars);
                frame.applySafeInsets(androidx.core.graphics.Insets.toCompatInsets(bars));
                settle();
                assertEquals(380, host.getWidth());
                assertEquals(297, host.getHeight());
                assertEquals(2f, activity.getResources().getConfiguration().fontScale, 0f);
                assertTrue(host.isAttachedToWindow() && host.hasWindowFocus());
                assertTrue(start.requestFocusFromTouch());

                String message = QuickLinkPhase.RATE_LIMITED.feedback(activity);
                try (var feedback = new PhoneFeedbackController(host, theme)) {
                    feedback.bind(theme, true, "HOME", 104);
                    feedback.show(message);
                    settle();
                    ParagraphView text = findParagraph(host, message);
                    assertNotNull(locale, text);
                    var node = text.createAccessibilityNodeInfo();
                    assertTrue(locale, node.isVisibleToUser());
                    assertEquals(locale, message, node.getText().toString());
                    assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, node.getLiveRegion());
                    Rect visible = new Rect(), button = new Rect();
                    assertTrue(locale, text.getGlobalVisibleRect(visible));
                    assertEquals(locale, text.getWidth(), visible.width());
                    int needed = text.intrinsicTextHeight(text.getWidth());
                    assertTrue(locale + " needs " + needed + "px, visible " + visible.height() + "px",
                            needed <= visible.height());
                    assertTrue(locale, start.isFocused() && start.getGlobalVisibleRect(button));
                    assertTrue(locale, visible.bottom <= button.top);

                    if ("de".equals(locale)) {
                        captureIfRequested(host);
                        long shownAt = android.os.SystemClock.uptimeMillis();
                        // The controller starts its accessible timeout after two visible frames.
                        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
                        while (text.isAttachedToWindow() && System.nanoTime() < deadline) {
                            Thread.sleep(16);
                            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
                        }
                        assertFalse("German feedback still attached after timeout", text.isAttachedToWindow());
                        System.out.println("German 2x: " + needed + "px needed, " + visible.height() +
                                "px visible, polite text node, Start focused, expired after " +
                                (android.os.SystemClock.uptimeMillis() - shownAt) + "ms of observation");
                    } else {
                        feedback.dismiss(message);
                    }
                    assertFalse(locale + " feedback still attached", text.isAttachedToWindow());
                    assertTrue(locale, start.isFocused());
                }
            }
        }
    }

    private static ParagraphView findParagraph(View view, String text) {
        if (view instanceof ParagraphView paragraph && text.equals(paragraph.getText())) return paragraph;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                ParagraphView found = findParagraph(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(120));
    }

    // Robolectric 4.18.1's default display has no bars. Its system-bar configuration is package-private.
    private static void configureSystemBars() throws ReflectiveOperationException {
        var type = Class.forName("org.robolectric.shadows.SystemUi");
        var display = type.getDeclaredMethod("systemUiForDefaultDisplay");
        var status = type.getDeclaredField("STANDARD_STATUS_BAR");
        var nav = type.getDeclaredField("GESTURAL_NAVIGATION");
        var set = type.getDeclaredMethod("setBehavior", status.getType(), nav.getType());
        display.setAccessible(true);
        status.setAccessible(true);
        nav.setAccessible(true);
        set.setAccessible(true);
        set.invoke(display.invoke(null), status.get(null), nav.get(null));
    }

    private static void captureIfRequested(View host) throws Exception {
        String path = System.getProperty("control.quick429.germanPng");
        if (path == null) return;
        var bitmap = Bitmap.createBitmap(host.getWidth(), host.getHeight(), Bitmap.Config.ARGB_8888);
        try (var out = Files.newOutputStream(Path.of(path))) {
            host.draw(new Canvas(bitmap));
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
        } finally { bitmap.recycle(); }
    }
}
