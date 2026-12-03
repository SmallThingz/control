package dev.aicore.app.phone.browser;

import android.app.Application;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.UserManager;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import app.smallthingz.injector.PluginEntryActivity;
import app.smallthingz.injector.PluginHost;
import dev.aicore.app.phone.ControlApplication;
import dev.aicore.app.phone.LocalApps;
import dev.aicore.app.phone.PhoneTheme;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowLooper;
import smallthingz.ui.components.NativeThemeMode;
import smallthingz.ui.text.view.ParagraphView;
import static org.junit.Assert.*;

/** One consumer-entry case in the existing SDK36 native-graphics host.
 * Uses the production ControlApplication, merged manifest and native entry. Android process,
 * user/keyguard state and window delivery are simulated. No ZIP import, plugin execution,
 * permission grant, provider request, installed-device or public acceptance is exercised.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = ControlApplication.class,
    qualifiers = "en-rUS-w380dp-h640dp-port-mdpi",
    shadows = ControlNativePluginsEntryHostTest.MainProcess.class,
    instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class ControlNativePluginsEntryHostTest {
    private static final int WIDTH = 380, HEIGHT = 640;

    @Implements(Application.class)
    public static class MainProcess extends ShadowApplication {
        @Implementation protected static String getProcessName() {
            return System.getProperty("control.apps.package");
        }
    }

    @Test public void controlOwnsMainProcessEntryThemeAndLiveAppsAdmission() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        assertEquals(ControlApplication.class, app.getClass());
        assertEquals(app.getPackageName(), Application.getProcessName());
        assertTrue(app.getDataDir().toPath().toRealPath().startsWith(
            Path.of(System.getProperty("control.apps.sandbox")).toRealPath()));
        String controlClass = ControlApplication.class.getName().replace('.', '/') + ".class";
        assertEquals(Path.of(System.getProperty("control.apps.expectedClasses"), controlClass).toRealPath(),
            Path.of(ControlApplication.class.getResource("/" + controlClass).toURI()).toRealPath());

        PackageManager packages = app.getPackageManager();
        ActivityInfo nativeEntry = packages.getActivityInfo(new ComponentName(app, PluginEntryActivity.class), 0);
        assertFalse(nativeEntry.exported);
        assertFalse(nativeEntry.directBootAware);
        assertEquals(ActivityInfo.LAUNCH_MULTIPLE, nativeEntry.launchMode);
        assertEquals(app.getPackageName(), nativeEntry.processName);
        assertEquals(app.getPackageName() + ":browser_apps", packages.getActivityInfo(
            new ComponentName(app, BrowserAppsActivity.class), 0).processName);
        var providers = packages.getPackageInfo(app.getPackageName(), PackageManager.GET_PROVIDERS).providers;
        assertNotNull(providers);
        assertEquals(1L, Arrays.stream(providers).filter(provider ->
            (app.getPackageName() + ".shizuku").equals(provider.authority)).count());
        assertEquals(ControlApplication.class.getName(), app.getApplicationInfo().className);

        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        keyguard.setIsDeviceLocked(false);
        keyguard.setKeyguardLocked(false);
        PhoneTheme.INSTANCE.select(app, NativeThemeMode.DARK);
        assertTrue(LocalApps.INSTANCE.isEnabled(app));
        Intent entry = PluginHost.INSTANCE.entryIntent(app);
        assertEquals(new ComponentName(app, PluginEntryActivity.class), entry.getComponent());
        assertEquals(0, entry.getFlags());
        try (var owner = Robolectric.buildActivity(PluginEntryActivity.class, entry)) {
            PluginEntryActivity activity = owner.get();
            assertFalse(activity.hasWindowFocus());
            owner.create();
            assertFalse("onCreate admission must not require a focused candidate", activity.isFinishing());
            assertFalse(activity.hasWindowFocus());
            assertEquals(Configuration.UI_MODE_NIGHT_YES,
                activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK);
            owner.start().resume().visible().windowFocusChanged(true);
            View window = activity.getWindow().getDecorView();
            long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
            while (!containsText(window, "No plugins installed.") && System.nanoTime() < deadline) {
                settle(window);
                Thread.sleep(15);
            }
            capture(window, "01-control-native-entry");
            assertTrue("Actual native manager rendered its empty installed list", containsText(window, "No plugins installed."));
            assertNull("Hosted entry does not launch standalone onboarding", Shadows.shadowOf(activity).getNextStartedActivity());
            LocalApps.INSTANCE.setEnabled(app, false);
            owner.pause().resume();
            assertTrue("The existing entry rechecks live Apps authority", activity.isFinishing());
        }
        try (var denied = Robolectric.buildActivity(PluginEntryActivity.class, entry).create()) {
            assertTrue("A newly created entry also rejects disabled Apps", denied.get().isFinishing());
        }
        LocalApps.INSTANCE.setEnabled(app, true);
        keyguard.setIsDeviceLocked(true);
        try (var locked = Robolectric.buildActivity(PluginEntryActivity.class, entry).create()) {
            assertTrue("The Control unlock policy applies before visibility", locked.get().isFinishing());
        }
        System.out.println("ControlApplication=real; entryBeforeFocus=admitted; theme=ControlDark; "
            + "AppsDisabled=denied; deviceLocked=denied; mainEntry=private; ShizukuAuthorities=1; ZIP=not-exercised");
    }

    private static boolean containsText(View view, String text) {
        if (view instanceof TextView label && text.contentEquals(label.getText()) ||
            view instanceof ParagraphView paragraph && text.equals(paragraph.getText())) return true;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) if (containsText(group.getChildAt(i), text)) return true;
        }
        return false;
    }

    private static void settle(View view) {
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(48));
        view.measure(View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, WIDTH, HEIGHT);
    }

    private static void capture(View view, String name) throws Exception {
        settle(view);
        Bitmap bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        try {
            view.draw(new Canvas(bitmap));
            Path path = Files.createDirectories(Path.of(System.getProperty("control.apps.images"))).resolve(name + ".png");
            try (var output = Files.newOutputStream(path)) { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)); }
            System.out.println("image=" + path);
        } finally { bitmap.recycle(); }
    }
}
