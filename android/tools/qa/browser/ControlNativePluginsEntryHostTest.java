package dev.aicore.app.phone.browser;

import android.animation.ValueAnimator;
import android.app.Application;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.os.UserManager;
import android.text.InputType;
import android.view.Choreographer;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.activity.BackEventCompat;
import app.smallthingz.injector.InstalledPlugin;
import app.smallthingz.injector.PluginDetailActivity;
import app.smallthingz.injector.PluginDetailModel;
import app.smallthingz.injector.PluginEntryActivity;
import app.smallthingz.injector.PluginHost;
import app.smallthingz.injector.PluginInputs;
import app.smallthingz.injector.PluginReceipt;
import app.smallthingz.injector.PluginRuntime;
import app.smallthingz.injector.PluginStore;
import dev.aicore.app.phone.ControlApplication;
import dev.aicore.app.phone.LocalApps;
import dev.aicore.app.phone.PhoneTheme;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.json.JSONObject;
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
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowWindowManagerGlobal;
import org.robolectric.util.ReflectionHelpers;
import org.w3c.dom.Element;
import smallthingz.ui.components.NativeSettingsRow;
import smallthingz.ui.components.NativeMaterialButtonView;
import smallthingz.ui.components.NativePageTransition;
import smallthingz.ui.components.NativeThemeMode;
import smallthingz.ui.text.view.ParagraphView;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static org.junit.Assert.*;

/** Production ControlApplication and native entry in the SDK36 host, with simulated process,
 * user/keyguard and window delivery. The installed Configure case seeds an offline archive through
 * PluginStore and exercises settings persistence with execution disabled.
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
    private static final int COMPACT_HEIGHT = 297;
    private static final String CONFIGURE_ID = "configure.back.fixture";
    private static final String CONFIGURE_NAME = "Configure fixture";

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

    @Test
    @Config(qualifiers = "en-rUS-w380dp-h297dp-land-mdpi")
    public void disabledInstalledConfigureKeepsBothDebouncedEditsOnFinalBack() throws Exception {
        RuntimeEnvironment.setFontScale(2f);
        Application app = RuntimeEnvironment.getApplication();
        assertEquals(ControlApplication.class, app.getClass());
        assertEquals(app.getPackageName(), Application.getProcessName());
        Path sandbox = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
        assertTrue(app.getDataDir().toPath().toRealPath().startsWith(sandbox));
        assertClassOrigin(ControlApplication.class, "control.apps.expectedClasses");
        assertClassOrigin(PluginDetailModel.class, "control.apps.expectedPluginClasses");
        assertClassOrigin(PluginInputs.class, "control.apps.expectedPluginClasses");
        assertClassOrigin(PluginDetailActivity.class, "control.apps.expectedDetailClasses");
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        keyguard.setIsDeviceLocked(false);
        keyguard.setKeyguardLocked(false);
        PhoneTheme.INSTANCE.select(app, NativeThemeMode.DARK);
        assertTrue(LocalApps.INSTANCE.isEnabled(app));

        var store = new PluginStore(app);
        var runtime = new PluginRuntime(app);
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        boolean wasInTouchMode = ShadowWindowManagerGlobal.getInTouchMode();
        float oldAnimatorScale = ValueAnimator.getDurationScale();
        var setAnimatorScale = ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
        setAnimatorScale.setAccessible(true);
        var installed = store.install(new ByteArrayInputStream(configureArchive()), false);
        try (AutoCloseable fixtureDirectories = () -> releaseFixtureDirectories(app, sandbox, installed);
                AutoCloseable restoreInput = () -> {
                    try { setAnimatorScale.invoke(null, oldAnimatorScale); }
                    finally { instrumentation.setInTouchMode(wasInTouchMode); }
                }) {
            assertFalse(installed.getEnabled());
            var defaults = Map.of("delay", 2d, "rate", 3d);
            assertEquals(defaults, PluginInputs.Companion.loadValues(installed));
            assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
            instrumentation.setInTouchMode(false);
            // Settle Back in its own key delivery so normal teardown beats queued receipt delivery.
            setAnimatorScale.invoke(null, 0f);
            try (var home = Robolectric.buildActivity(PluginEntryActivity.class, PluginHost.INSTANCE.entryIntent(app))
                    .setup().visible().windowFocusChanged(true)) {
                try (var detail = openInstalledConfigure(app, home)) {
                    var activity = detail.get();
                    var window = activity.getWindow().getDecorView();
                    EditText delay = awaitCompact(window, () -> numberField(window, "Delay"), "Delay editor");
                    EditText rate = awaitCompact(window, () -> numberField(window, "Rate"), "Rate editor");
                    assertEquals(WIDTH, window.getWidth());
                    assertEquals(COMPACT_HEIGHT, window.getHeight());
                    var resources = activity.getResources();
                    assertEquals(WIDTH, resources.getConfiguration().screenWidthDp);
                    assertEquals(COMPACT_HEIGHT, resources.getConfiguration().screenHeightDp);
                    assertEquals(2f, resources.getConfiguration().fontScale, 0f);
                    assertEquals("2", delay.getText().toString());
                    assertEquals("3", rate.getText().toString());
                    var toggle = find(window, view -> "Plugin enabled".equals(String.valueOf(view.getContentDescription())));
                    assertNotNull("Installed detail exposes its enable switch", toggle);
                    var switchNode = toggle.createAccessibilityNodeInfo();
                    try {
                        assertTrue(switchNode.isCheckable());
                        assertFalse(switchNode.isChecked());
                    } finally { switchNode.recycle(); }

                    tabToNumber(window, delay);
                    replaceThroughInputConnection(delay, "9");
                    settleCompact(window);
                    var invalid = delay.createAccessibilityNodeInfo();
                    try {
                        assertTrue(invalid.isContentInvalid());
                        assertEquals("Enter a number of at most 8.0.", String.valueOf(invalid.getError()));
                    } finally { invalid.recycle(); }
                    assertEquals(defaults, PluginInputs.Companion.loadValues(store.get(CONFIGURE_ID)));
                    captureFrame(window, "02-configure-compact-invalid-delay");

                    long firstEdit = SystemClock.uptimeMillis();
                    replaceThroughInputConnection(delay, "4");
                    var corrected = delay.createAccessibilityNodeInfo();
                    try { assertFalse(corrected.isContentInvalid()); } finally { corrected.recycle(); }
                    tabToNumber(window, rate);
                    replaceThroughInputConnection(rate, "6");
                    assertEquals("4", delay.getText().toString());
                    assertEquals("6", rate.getText().toString());
                    var insets = window.getRootWindowInsets();
                    assertNotNull(insets);
                    assertFalse("Hardware-keyboard path leaves final Back to the Activity",
                        insets.isVisible(WindowInsets.Type.ime()));
                    assertTrue("Both edits are still debounced", SystemClock.uptimeMillis() - firstEdit < 600);
                    assertTrue("No edit was saved before Back", runtime.listReceipts(CONFIGURE_ID).isEmpty());

                    enqueueWindowKey(window, KeyEvent.KEYCODE_BACK);
                    var main = ShadowLooper.getShadowMainLooper();
                    for (int i = 0; i < 32 && !activity.isFinishing(); i++) main.runOneTask();
                    assertTrue("A full window Back finishes the detail", activity.isFinishing());
                    assertTrue("Back reached the Activity within the debounce window",
                        SystemClock.uptimeMillis() - firstEdit < 600);
                    // Deliver the actual Activity lifecycle as soon as Back finishes the window.
                    detail.pause().stop().destroy();
                    assertTrue(activity.isDestroyed());
                }

                var receipts = awaitConfigureReceipts(runtime);
                for (PluginReceipt receipt : receipts) {
                    assertEquals("configure", receipt.getEvent());
                    assertEquals(receipt.toString(), "success", receipt.getStatus());
                    assertEquals(installed.getInstallationId(), receipt.getGeneration());
                }
                var persisted = store.get(CONFIGURE_ID);
                assertNotNull(persisted);
                assertEquals(installed.getInstallationId(), persisted.getInstallationId());
                assertFalse(persisted.getEnabled());
                assertEquals("Both debounced fields must be on disk before reopening",
                    Map.of("delay", 4d, "rate", 6d), PluginInputs.Companion.loadValues(persisted));

                home.restart().resume().windowFocusChanged(true);
                try (var reopened = openInstalledConfigure(app, home)) {
                    var window = reopened.get().getWindow().getDecorView();
                    EditText delay = awaitCompact(window, () -> numberField(window, "Delay"), "reopened Delay editor");
                    EditText rate = awaitCompact(window, () -> numberField(window, "Rate"), "reopened Rate editor");
                    assertEquals("4", delay.getText().toString());
                    assertEquals("6", rate.getText().toString());
                    tabToNumber(window, rate);
                    captureFrame(window, "03-configure-compact-reopened-rate");
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w380dp-h297dp-land-mdpi")
    public void disabledInstalledConfigureCompletesQueuedEditBeforeBackFinishes() throws Exception {
        RuntimeEnvironment.setFontScale(2f);
        Application app = RuntimeEnvironment.getApplication();
        assertEquals(ControlApplication.class, app.getClass());
        assertEquals(app.getPackageName(), Application.getProcessName());
        Path sandbox = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
        assertTrue(app.getDataDir().toPath().toRealPath().startsWith(sandbox));
        assertClassOrigin(ControlApplication.class, "control.apps.expectedClasses");
        assertClassOrigin(PluginInputs.class, "control.apps.expectedPluginClasses");
        assertClassOrigin(PluginDetailModel.class, "control.apps.expectedModelClasses");
        assertClassOrigin(PluginDetailActivity.class, "control.apps.expectedDetailClasses");
        for (String name : List.of("app.smallthingz.injector.InlinePluginEditor", "app.smallthingz.injector.PluginInputPanelKt")) {
            assertClassOrigin(Class.forName(name), "control.apps.expectedPanelClasses");
        }
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        keyguard.setIsDeviceLocked(false);
        keyguard.setKeyguardLocked(false);
        PhoneTheme.INSTANCE.select(app, NativeThemeMode.DARK);
        assertTrue(LocalApps.INSTANCE.isEnabled(app));

        var store = new PluginStore(app);
        var runtime = new PluginRuntime(app);
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        boolean wasInTouchMode = ShadowWindowManagerGlobal.getInTouchMode();
        boolean wasFramePaused = ShadowChoreographer.isPaused();
        Duration oldFrameDelay = ShadowChoreographer.getFrameDelay();
        float oldAnimatorScale = ValueAnimator.getDurationScale();
        var setAnimatorScale = ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
        setAnimatorScale.setAccessible(true);
        var ownedWorkers = new ArrayList<ExecutorService>();
        var installed = store.install(new ByteArrayInputStream(configureArchive()), false);
        try (AutoCloseable fixtureDirectories = () -> releaseFixtureDirectories(app, sandbox, installed);
                AutoCloseable drainOwnedWork = () -> {
                    for (var worker : ownedWorkers) assertTrue("Closed detail worker terminates",
                        worker.awaitTermination(8, TimeUnit.SECONDS));
                    if (!runtime.listReceipts(CONFIGURE_ID).isEmpty()) awaitConfigureReceipts(runtime);
                };
                AutoCloseable restoreInput = () -> {
                    try { setAnimatorScale.invoke(null, oldAnimatorScale); }
                    finally {
                        ShadowChoreographer.setFrameDelay(oldFrameDelay);
                        ShadowChoreographer.setPaused(wasFramePaused);
                        instrumentation.setInTouchMode(wasInTouchMode);
                    }
                }) {
            assertFalse(installed.getEnabled());
            assertEquals(Map.of("delay", 2d, "rate", 3d), PluginInputs.Companion.loadValues(installed));
            assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
            instrumentation.setInTouchMode(false);
            setAnimatorScale.invoke(null, 0f);
            try (var home = Robolectric.buildActivity(PluginEntryActivity.class, PluginHost.INSTANCE.entryIntent(app))
                    .setup().visible().windowFocusChanged(true)) {
                boolean deferred;
                PluginReceipt first;
                try (var detail = openInstalledConfigure(app, home)) {
                    var activity = detail.get();
                    var window = activity.getWindow().getDecorView();
                    EditText delay = awaitCompact(window, () -> numberField(window, "Delay"), "Delay editor");
                    EditText rate = awaitCompact(window, () -> numberField(window, "Rate"), "Rate editor");
                    assertEquals(WIDTH, window.getWidth());
                    assertEquals(COMPACT_HEIGHT, window.getHeight());
                    assertEquals(2f, activity.getResources().getConfiguration().fontScale, 0f);
                    View back = find(window, view -> {
                        if (!view.isAttachedToWindow() || !view.isShown() || !view.isEnabled()) return false;
                        var node = view.createAccessibilityNodeInfo();
                        try { return node.isClickable() && "Back".equals(String.valueOf(node.getContentDescription())); }
                        finally { node.recycle(); }
                    });
                    assertNotNull("Actual detail toolbar Back is present", back);
                    var backBounds = new Rect();
                    assertTrue(back.getGlobalVisibleRect(backBounds));
                    assertEquals(back.getWidth(), backBounds.width());
                    assertEquals(back.getHeight(), backBounds.height());
                    tabToNumber(window, delay);

                    var model = new androidx.lifecycle.ViewModelProvider(activity).get(PluginDetailModel.class);
                    ExecutorService worker = ReflectionHelpers.getField(model, "worker");
                    ownedWorkers.add(worker);
                    var entered = new CountDownLatch(1);
                    var release = new CountDownLatch(1);
                    var gate = worker.submit(() -> {
                        entered.countDown();
                        if (!release.await(20, TimeUnit.SECONDS)) throw new AssertionError("Configure worker gate timed out");
                        return null;
                    });
                    try (AutoCloseable releaseGate = () -> {
                        release.countDown();
                        gate.get(5, TimeUnit.SECONDS);
                    }) {
                        assertTrue(entered.await(5, TimeUnit.SECONDS));
                        ShadowChoreographer.setPaused(true);
                        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
                        replaceThroughInputConnection(delay, "4");
                        tabToNumber(window, rate);
                        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(600));
                        assertFalse("A is accepted behind the owned worker gate", gate.isDone());
                        assertSame(rate, window.findFocus());
                        assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());

                        release.countDown();
                        gate.get(5, TimeUnit.SECONDS);
                        // All following A evidence is observed with main receipt delivery paused.
                        first = awaitConfigureReceipts(runtime).get(0);
                        assertEquals("configure", first.getEvent());
                        assertEquals("success", first.getStatus());
                        assertEquals(installed.getInstallationId(), first.getGeneration());
                        worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                        assertEquals(Map.of("delay", 4d, "rate", 3d),
                            PluginInputs.Companion.loadValues(store.get(CONFIGURE_ID)));

                        replaceThroughInputConnection(rate, "6");
                        assertSame(rate, window.findFocus());
                        var insets = window.getRootWindowInsets();
                        assertNotNull(insets);
                        assertFalse(insets.isVisible(WindowInsets.Type.ime()));
                        assertTrue(back.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                        deferred = !activity.isFinishing();
                        if (deferred) {
                            awaitCompact(window, () -> activity.isFinishing() ? Boolean.TRUE : null,
                                "queued Configure Back completion");
                        }
                        // A baseline that exits now must lose B before any A main completion can drain it.
                        detail.pause().stop().destroy();
                        assertTrue(activity.isDestroyed());
                    }
                }

                var receipts = awaitConfigureReceipts(runtime);
                var persisted = store.get(CONFIGURE_ID);
                assertNotNull(persisted);
                assertEquals(installed.getInstallationId(), persisted.getInstallationId());
                assertFalse(persisted.getEnabled());
                assertEquals("Queued B must be durable before reopening or checking deferred navigation",
                    Map.of("delay", 4d, "rate", 6d), PluginInputs.Companion.loadValues(persisted));
                assertTrue("The first Back waited for its queued edit", deferred);
                assertTrue("The normal drain submitted a distinct B Configure request",
                    receipts.stream().anyMatch(receipt -> !first.getKey().equals(receipt.getKey())));
                for (PluginReceipt receipt : receipts) {
                    assertEquals("configure", receipt.getEvent());
                    assertEquals(receipt.toString(), "success", receipt.getStatus());
                    assertEquals(installed.getInstallationId(), receipt.getGeneration());
                }

                // Restore normal window attachment after the durable queued-edit proof.
                ShadowChoreographer.setFrameDelay(oldFrameDelay);
                ShadowChoreographer.setPaused(wasFramePaused);
                home.restart().resume().windowFocusChanged(true);
                try (var reopened = openInstalledConfigure(app, home)) {
                    var window = reopened.get().getWindow().getDecorView();
                    EditText delay = awaitCompact(window, () -> numberField(window, "Delay"), "reopened Delay editor");
                    EditText rate = awaitCompact(window, () -> numberField(window, "Rate"), "reopened Rate editor");
                    assertEquals("4", delay.getText().toString());
                    assertEquals("6", rate.getText().toString());
                    tabToNumber(window, rate);
                    captureFrame(window, "04-configure-queued-back-reopened-rate");
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w380dp-h297dp-land-mdpi")
    public void disabledInstalledConfigureSecondBackExitsBeforeQueuedEditDelivery() throws Exception {
        exerciseConfigureBackCancellation(ConfigureBackCancellation.SECOND_BACK);
    }

    @Test
    @Config(qualifiers = "en-rUS-w380dp-h297dp-land-mdpi")
    public void disabledInstalledConfigureInvalidDraftCancelsQueuedBackReturn() throws Exception {
        exerciseConfigureBackCancellation(ConfigureBackCancellation.INVALID_DRAFT);
    }

    @Test
    @Config(qualifiers = "en-rUS-w380dp-h297dp-land-mdpi")
    public void disabledInstalledConfigureMenuCancelsDeferredBackBeforeLogsCompletes() throws Exception {
        RuntimeEnvironment.setFontScale(2f);
        Application app = RuntimeEnvironment.getApplication();
        assertEquals(ControlApplication.class, app.getClass());
        assertEquals(app.getPackageName(), Application.getProcessName());
        Path sandbox = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
        assertTrue(app.getDataDir().toPath().toRealPath().startsWith(sandbox));
        assertClassOrigin(ControlApplication.class, "control.apps.expectedClasses");
        assertClassOrigin(PluginInputs.class, "control.apps.expectedPluginClasses");
        assertClassOrigin(PluginDetailModel.class, "control.apps.expectedModelClasses");
        assertClassOrigin(PluginDetailActivity.class, "control.apps.expectedDetailClasses");
        for (String name : List.of("app.smallthingz.injector.InlinePluginEditor", "app.smallthingz.injector.PluginInputPanelKt")) {
            assertClassOrigin(Class.forName(name), "control.apps.expectedPanelClasses");
        }
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        keyguard.setIsDeviceLocked(false);
        keyguard.setKeyguardLocked(false);
        PhoneTheme.INSTANCE.select(app, NativeThemeMode.DARK);
        assertTrue(LocalApps.INSTANCE.isEnabled(app));

        var store = new PluginStore(app);
        var runtime = new PluginRuntime(app);
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        boolean wasInTouchMode = ShadowWindowManagerGlobal.getInTouchMode();
        boolean wasFramePaused = ShadowChoreographer.isPaused();
        Duration oldFrameDelay = ShadowChoreographer.getFrameDelay();
        float oldAnimatorScale = ValueAnimator.getDurationScale();
        var setAnimatorScale = ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
        setAnimatorScale.setAccessible(true);
        var ownedWorkers = new ArrayList<ExecutorService>();
        var installed = store.install(new ByteArrayInputStream(configureArchive()), false);
        try (AutoCloseable fixtureDirectories = () -> releaseFixtureDirectories(app, sandbox, installed);
                AutoCloseable drainOwnedWork = () -> {
                    for (var worker : ownedWorkers) assertTrue("Closed detail worker terminates",
                        worker.awaitTermination(8, TimeUnit.SECONDS));
                    if (!runtime.listReceipts(CONFIGURE_ID).isEmpty()) awaitConfigureReceipts(runtime);
                };
                AutoCloseable restoreInput = () -> {
                    try { setAnimatorScale.invoke(null, oldAnimatorScale); }
                    finally {
                        ShadowChoreographer.setFrameDelay(oldFrameDelay);
                        ShadowChoreographer.setPaused(wasFramePaused);
                        instrumentation.setInTouchMode(wasInTouchMode);
                    }
                }) {
            assertDisabledValues(store, installed, Map.of("delay", 2d, "rate", 3d));
            assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
            instrumentation.setInTouchMode(false);
            setAnimatorScale.invoke(null, 0f);
            List<PluginReceipt> terminalReceipts;
            try (var home = Robolectric.buildActivity(PluginEntryActivity.class, PluginHost.INSTANCE.entryIntent(app))
                    .setup().visible().windowFocusChanged(true);
                    var detail = openInstalledConfigure(app, home)) {
                var activity = detail.get();
                var window = activity.getWindow().getDecorView();
                EditText delay = awaitCompact(window, () -> numberField(window, "Delay"), "Delay editor");
                EditText rate = awaitCompact(window, () -> numberField(window, "Rate"), "Rate editor");
                assertEquals(WIDTH, window.getWidth());
                assertEquals(COMPACT_HEIGHT, window.getHeight());
                assertEquals(2f, activity.getResources().getConfiguration().fontScale, 0f);
                assertEquals("2", delay.getText().toString());
                assertEquals("3", rate.getText().toString());
                Predicate<View> toolbarBack = view -> {
                    if (!view.isAttachedToWindow() || !view.isShown() || !view.isEnabled()) return false;
                    var node = view.createAccessibilityNodeInfo();
                    if (node == null) return false;
                    try { return node.isClickable() && "Back".equals(String.valueOf(node.getContentDescription())); }
                    finally { node.recycle(); }
                };
                Predicate<View> fixtureMenu = view -> {
                    if (!view.isAttachedToWindow() || !view.isShown() || !view.isEnabled()) return false;
                    var node = view.createAccessibilityNodeInfo();
                    if (node == null) return false;
                    try { return node.isClickable() &&
                        (CONFIGURE_NAME + " menu").equals(String.valueOf(node.getContentDescription())); }
                    finally { node.recycle(); }
                };
                Predicate<View> logsTitle = view -> view.isAttachedToWindow() && view.isShown() &&
                    (view instanceof TextView label && "Plugin logs".contentEquals(label.getText()) ||
                        view instanceof ParagraphView paragraph && "Plugin logs".equals(paragraph.getText()));
                View back = find(window, toolbarBack);
                assertNotNull("Actual detail toolbar Back is present", back);
                var backBounds = new Rect();
                assertTrue(back.getGlobalVisibleRect(backBounds));
                assertEquals(back.getWidth(), backBounds.width());
                assertEquals(back.getHeight(), backBounds.height());
                tabToNumber(window, delay);

                var model = new androidx.lifecycle.ViewModelProvider(activity).get(PluginDetailModel.class);
                ExecutorService worker = ReflectionHelpers.getField(model, "worker");
                ownedWorkers.add(worker);
                var entered = new CountDownLatch(1);
                var release = new CountDownLatch(1);
                var gate = worker.submit(() -> {
                    entered.countDown();
                    if (!release.await(20, TimeUnit.SECONDS)) throw new AssertionError("Configure worker gate timed out");
                    return null;
                });
                try (AutoCloseable releaseGate = () -> {
                    release.countDown();
                    gate.get(5, TimeUnit.SECONDS);
                }) {
                    assertTrue(entered.await(5, TimeUnit.SECONDS));
                    ShadowChoreographer.setPaused(true);
                    ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
                    replaceThroughInputConnection(delay, "4");
                    tabToNumber(window, rate);
                    ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(600));
                    Object active = modelInputObservation(model, "inputBackCandidate");
                    assertNotNull("A starts on its ordinary debounce behind the worker gate", active);
                    String firstKey = ReflectionHelpers.getField(active, "requestKey");
                    String firstGeneration = ReflectionHelpers.getField(active, "installationId");
                    assertNotNull(firstKey);
                    assertEquals(installed.getInstallationId(), firstGeneration);
                    assertFalse(gate.isDone());
                    assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());

                    long secondDeadline = SystemClock.uptimeMillis() + 600;
                    replaceThroughInputConnection(rate, "6");
                    assertPendingValidatedInput(activity);
                    assertTrue(back.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                    assertTrue("The first Back precedes B's debounce", SystemClock.uptimeMillis() < secondDeadline);
                    assertEquals("WAITING", String.valueOf(modelInputObservation(model, "getInputBackStatus")));
                    assertFalse("Back defers for active A and queued B", activity.isFinishing());
                    assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());

                    View menu = find(window, fixtureMenu);
                    assertNotNull("Exact installed fixture menu is attached, shown and enabled", menu);
                    assertInputAdmitted(menu);
                    assertTrue(menu.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                    // This witness precedes focus delivery and any Logs selection or main pumping.
                    assertNull("Opening the menu itself cancels deferred Back",
                        modelInputObservation(model, "getInputBackStatus"));
                    assertFalse(activity.isFinishing());
                    assertFalse("The menu opens while A remains held", gate.isDone());
                    assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
                    ShadowChoreographer.setPaused(false);

                    var menuDialog = ShadowDialog.getLatestDialog();
                    assertNotNull(menuDialog);
                    assertTrue(menuDialog.isShowing());
                    assertNotNull(menuDialog.getWindow());
                    detail.windowFocusChanged(false);
                    View menuWindow = menuDialog.getWindow().getDecorView();
                    View logsAction;
                    try {
                        View rawLogsAction = awaitCompact(menuWindow, () -> find(menuWindow, view -> view instanceof NativeSettingsRow row &&
                            "Logs".contentEquals(row.getTitleView().getText()) && view.isAttachedToWindow() &&
                            view.isShown() && view.isEnabled() && view.isClickable()), "raw Logs menu row");
                        rawLogsAction.requestRectangleOnScreen(
                            new Rect(0, 0, rawLogsAction.getWidth(), rawLogsAction.getHeight()), true);
                        logsAction = awaitCompact(menuWindow, () -> find(menuWindow, view -> {
                            if (!(view instanceof NativeSettingsRow row) || !"Logs".contentEquals(row.getTitleView().getText()) ||
                                    !view.isAttachedToWindow() || !view.isShown() || !view.isEnabled() || !view.isClickable()) return false;
                            var bounds = new Rect();
                            var viewport = new Rect();
                            return view.getGlobalVisibleRect(bounds) && bounds.width() == view.getWidth() &&
                                bounds.height() == view.getHeight() && menuWindow.getGlobalVisibleRect(viewport) &&
                                viewport.contains(bounds);
                        }), "actual Logs menu row");
                    } catch (AssertionError failure) {
                        diagnoseLogsMenuAwaitFailure(menuDialog, menuWindow, failure);
                        throw failure;
                    }
                    var actionBounds = new Rect();
                    var menuBounds = new Rect();
                    assertTrue(logsAction.getGlobalVisibleRect(actionBounds));
                    assertEquals(logsAction.getWidth(), actionBounds.width());
                    assertEquals(logsAction.getHeight(), actionBounds.height());
                    assertTrue(menuWindow.getGlobalVisibleRect(menuBounds));
                    assertTrue(menuBounds.contains(actionBounds));
                    assertTrue(logsAction.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                    awaitCompact(window, () -> !menuDialog.isShowing() ? Boolean.TRUE : null, "plugin menu dismissal");
                    detail.windowFocusChanged(true);
                    ScrollView logs = awaitCompact(window, () -> (ScrollView) find(window, view -> view instanceof ScrollView &&
                        view.isAttachedToWindow() && view.isShown() && containsText(view, "Saving…")),
                        "live Logs viewport while A is held");
                    awaitCompact(window, () -> {
                        var bounds = new Rect();
                        return logs.isAttachedToWindow() && logs.isShown() && logs.getGlobalVisibleRect(bounds) &&
                            bounds.width() == logs.getWidth() && bounds.height() == logs.getHeight() &&
                            logs.getTranslationX() == 0f && logs.getTranslationY() == 0f && logs.getAlpha() == 1f &&
                            nearestInputRoot(logs).admitsSurfaceInput(logs) && find(window, logsTitle) != null
                            ? Boolean.TRUE : null;
                    }, "fully visible settled admitted Logs before A release");
                    assertInputAdmitted(logs);
                    assertTrue(activity.hasWindowFocus() && window.hasWindowFocus());
                    assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());
                    assertFalse(activity.isFinishing());
                    assertNull(modelInputObservation(model, "getInputBackStatus"));
                    assertFalse("Logs settled before releasing A", gate.isDone());
                    assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
                    var logsParent = logs.getParent();

                    release.countDown();
                    gate.get(5, TimeUnit.SECONDS);
                    var firstReceipts = awaitConfigureReceipts(runtime);
                    assertEquals(1, firstReceipts.size());
                    PluginReceipt first = firstReceipts.get(0);
                    assertEquals(firstKey, first.getKey());
                    assertEquals(firstGeneration, first.getGeneration());
                    assertEquals("configure", first.getEvent());
                    assertEquals("success", first.getStatus());
                    assertEquals(first, runtime.snapshot(CONFIGURE_ID).getReceipt());
                    worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                    assertDisabledValues(store, installed, Map.of("delay", 4d, "rate", 3d));

                    PluginReceipt second = awaitCompact(window, () -> runtime.listReceipts(CONFIGURE_ID).stream()
                        .filter(receipt -> !firstKey.equals(receipt.getKey()) && receipt.getRevision() > first.getRevision() &&
                            "configure".equals(receipt.getEvent()) && "success".equals(receipt.getStatus()) &&
                            firstGeneration.equals(receipt.getGeneration())).findFirst().orElse(null),
                        "distinct B success on the retained Logs page");
                    awaitCompact(window, () -> inputReadBack(model, second) ? Boolean.TRUE : null,
                        "ordinary B settings revision and Rate readback");
                    terminalReceipts = List.of(second, first);
                    assertEquals("Exactly A and B reached terminal success", terminalReceipts, runtime.listReceipts(CONFIGURE_ID));
                    assertDisabledValues(store, installed, Map.of("delay", 4d, "rate", 6d));
                    assertNull(modelInputObservation(model, "getInputBackStatus"));
                    assertFalse("Queued completion cannot revive the cancelled return", activity.isFinishing());
                    assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());
                    assertSame("Logs keeps its original viewport owner", logsParent, logs.getParent());
                    assertTrue(logs.isAttachedToWindow() && logs.isShown());
                    assertEquals(View.VISIBLE, logs.getVisibility());
                    assertBaselinePose(logs);
                    var logsBounds = new Rect();
                    assertTrue(logs.getGlobalVisibleRect(logsBounds));
                    assertEquals(logs.getWidth(), logsBounds.width());
                    assertEquals(logs.getHeight(), logsBounds.height());
                    assertInputAdmitted(logs);
                    assertNotNull("The retained visible route is still Plugin logs", find(window, logsTitle));
                    assertTrue(containsText(logs, second.getMessage()));
                    assertTrue(activity.hasWindowFocus() && window.hasWindowFocus());
                    var latestDialog = ShadowDialog.getLatestDialog();
                    assertTrue("The completed work shows no dialog", latestDialog == null || !latestDialog.isShowing());
                    captureFrame(window, "configure-menu-logs-after-b-success");

                    View logsBack = find(window, toolbarBack);
                    assertNotNull("Fresh public Logs toolbar Back is available", logsBack);
                    assertInputAdmitted(logsBack);
                    assertTrue(logsBack.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                    EditText returnedRate = awaitCompact(window, () -> {
                        View identity = find(window, fixtureMenu);
                        EditText field = numberField(window, "Rate");
                        if (identity == null || field == null || !field.isAttachedToWindow() ||
                                !field.isShown() || !field.isEnabled() || !"6".contentEquals(field.getText())) return null;
                        var bounds = new Rect();
                        return (!logs.isAttachedToWindow() || logs.getVisibility() == View.GONE) &&
                            field.getGlobalVisibleRect(bounds) && bounds.width() == field.getWidth() &&
                            bounds.height() == field.getHeight() && nearestInputRoot(field).admitsSurfaceInput(field)
                            ? field : null;
                    }, "one fresh Back settles on fixture Detail with Rate 6");
                    assertInputAdmitted(returnedRate);
                    assertFalse(activity.isFinishing());
                    assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());
                    tabToNumber(window, returnedRate);
                    assertInputAdmitted(returnedRate);
                    assertEquals("6", returnedRate.getText().toString());
                    captureFrame(window, "configure-menu-detail-rate-after-tab");
                    detail.pause().stop().destroy();
                    assertTrue(activity.isDestroyed());
                    assertTrue(worker.awaitTermination(8, TimeUnit.SECONDS));
                }
            }
            assertEquals("Cleanup creates no additional Configure request", terminalReceipts, awaitConfigureReceipts(runtime));
            assertDisabledValues(store, installed, Map.of("delay", 4d, "rate", 6d));
        }
    }

    private static void diagnoseLogsMenuAwaitFailure(android.app.Dialog dialog, View decor, AssertionError failure) {
        try {
            var diagnostic = new StringBuilder("Passive Logs menu await diagnostics; diagnostic raster records decor drawing.");
            diagnostic.append("\ndialogShowing=").append(dialog.isShowing());
            var window = dialog.getWindow();
            if (window != null) {
                var attributes = window.getAttributes();
                diagnostic.append("\nwindowActive=").append(window.isActive())
                    .append(" currentFocus=").append(window.getCurrentFocus())
                    .append(" sameDecor=").append(window.peekDecorView() == decor)
                    .append(" size=").append(attributes.width).append('x').append(attributes.height)
                    .append(" position=").append(attributes.x).append(',').append(attributes.y)
                    .append(" gravity=").append(attributes.gravity).append(" type=").append(attributes.type)
                    .append(" flags=").append(attributes.flags).append(" softInputMode=").append(attributes.softInputMode)
                    .append(" alpha=").append(attributes.alpha).append(" dimAmount=").append(attributes.dimAmount);
            }
            appendLogsMenuViewGeometry(diagnostic, "decor", decor);
            View rawLogs = find(decor, view -> view instanceof NativeSettingsRow row &&
                "Logs".contentEquals(row.getTitleView().getText()));
            diagnostic.append("\nrawLogsFound=").append(rawLogs != null);
            int depth = 0;
            for (View view = rawLogs; view != null; depth++) {
                appendLogsMenuViewGeometry(diagnostic, "Logs ancestry " + depth, view);
                var parent = view.getParent();
                view = parent instanceof View ancestor ? ancestor : null;
            }
            System.out.println(diagnostic);
        } catch (Throwable diagnosticFailure) {
            failure.addSuppressed(diagnosticFailure);
        }
        try {
            captureFrame(decor, "configure-menu-logs-await-failure-diagnostic-raster");
        } catch (Throwable captureFailure) {
            failure.addSuppressed(captureFailure);
        }
    }

    private static void appendLogsMenuViewGeometry(StringBuilder diagnostic, String label, View view) {
        var bounds = new Rect();
        boolean globallyVisible = view.getGlobalVisibleRect(bounds);
        diagnostic.append('\n').append(label).append(' ').append(view.getClass().getName())
            .append('@').append(Integer.toHexString(System.identityHashCode(view)))
            .append(" measured=").append(view.getMeasuredWidth()).append('x').append(view.getMeasuredHeight())
            .append(" layout=").append(view.getLeft()).append(',').append(view.getTop()).append(',')
            .append(view.getRight()).append(',').append(view.getBottom())
            .append(" size=").append(view.getWidth()).append('x').append(view.getHeight())
            .append(" globalVisible=").append(globallyVisible).append(" bounds=").append(bounds)
            .append(" attached=").append(view.isAttachedToWindow()).append(" shown=").append(view.isShown())
            .append(" enabled=").append(view.isEnabled()).append(" clickable=").append(view.isClickable())
            .append(" visibility=").append(view.getVisibility()).append(" windowVisibility=").append(view.getWindowVisibility())
            .append(" alpha=").append(view.getAlpha()).append(" translation=").append(view.getTranslationX())
            .append(',').append(view.getTranslationY()).append(" focused=").append(view.isFocused())
            .append(" hasFocus=").append(view.hasFocus()).append(" windowFocus=").append(view.hasWindowFocus())
            .append(" focusable=").append(view.isFocusable()).append(" focus=").append(view.findFocus())
            .append(" scroll=").append(view.getScrollX()).append(',').append(view.getScrollY())
            .append(" padding=").append(view.getPaddingLeft()).append(',').append(view.getPaddingTop()).append(',')
            .append(view.getPaddingRight()).append(',').append(view.getPaddingBottom())
            .append(" clipBounds=").append(view.getClipBounds());
        if (view instanceof ViewGroup group) {
            diagnostic.append(" clipChildren=").append(group.getClipChildren())
                .append(" clipToPadding=").append(group.getClipToPadding()).append(" children=").append(group.getChildCount());
        }
        if (view instanceof ScrollView scroll) diagnostic.append(" fillViewport=").append(scroll.isFillViewport());
    }

    @Test
    @Config(qualifiers = "en-rUS-w380dp-h297dp-land-mdpi")
    public void disabledInstalledConfigureFailureCancelsQueuedBackReturn() throws Exception {
        RuntimeEnvironment.setFontScale(2f);
        Application app = RuntimeEnvironment.getApplication();
        assertEquals(ControlApplication.class, app.getClass());
        assertEquals(app.getPackageName(), Application.getProcessName());
        Path sandbox = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
        assertTrue(app.getDataDir().toPath().toRealPath().startsWith(sandbox));
        assertClassOrigin(ControlApplication.class, "control.apps.expectedClasses");
        assertClassOrigin(PluginInputs.class, "control.apps.expectedPluginClasses");
        assertClassOrigin(PluginDetailModel.class, "control.apps.expectedModelClasses");
        assertClassOrigin(PluginDetailActivity.class, "control.apps.expectedDetailClasses");
        for (String name : List.of("app.smallthingz.injector.InlinePluginEditor", "app.smallthingz.injector.PluginInputPanelKt")) {
            assertClassOrigin(Class.forName(name), "control.apps.expectedPanelClasses");
        }
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        keyguard.setIsDeviceLocked(false);
        keyguard.setKeyguardLocked(false);
        PhoneTheme.INSTANCE.select(app, NativeThemeMode.DARK);
        assertTrue(LocalApps.INSTANCE.isEnabled(app));

        String defaultNote = "";
        // The text alone uses 32,768 UTF-8 bytes. The JSON object exceeds the storage limit.
        String oversizedNote = "\u00e9".repeat(16384);
        String shortNote = "ok";
        var store = new PluginStore(app);
        var runtime = new PluginRuntime(app);
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        boolean wasInTouchMode = ShadowWindowManagerGlobal.getInTouchMode();
        boolean wasFramePaused = ShadowChoreographer.isPaused();
        Duration oldFrameDelay = ShadowChoreographer.getFrameDelay();
        float oldAnimatorScale = ValueAnimator.getDurationScale();
        var setAnimatorScale = ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
        setAnimatorScale.setAccessible(true);
        var ownedWorkers = new ArrayList<ExecutorService>();
        var installed = store.install(new ByteArrayInputStream(configureFailureArchive(defaultNote)), false);
        try (AutoCloseable fixtureDirectories = () -> releaseFixtureDirectories(app, sandbox, installed);
                AutoCloseable drainOwnedWork = () -> {
                    for (var worker : ownedWorkers) assertTrue("Closed detail worker terminates",
                        worker.awaitTermination(8, TimeUnit.SECONDS));
                    if (!runtime.listReceipts(CONFIGURE_ID).isEmpty()) awaitConfigureReceipts(runtime);
                };
                AutoCloseable restoreInput = () -> {
                    try { setAnimatorScale.invoke(null, oldAnimatorScale); }
                    finally {
                        ShadowChoreographer.setFrameDelay(oldFrameDelay);
                        ShadowChoreographer.setPaused(wasFramePaused);
                        instrumentation.setInTouchMode(wasInTouchMode);
                    }
                }) {
            assertDisabledNote(store, installed, defaultNote);
            assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
            instrumentation.setInTouchMode(false);
            setAnimatorScale.invoke(null, 0f);
            try (var home = Robolectric.buildActivity(PluginEntryActivity.class, PluginHost.INSTANCE.entryIntent(app))
                    .setup().visible().windowFocusChanged(true);
                    var detail = openInstalledConfigure(app, home)) {
                var activity = detail.get();
                var window = activity.getWindow().getDecorView();
                EditText note = awaitCompact(window, () -> noteField(window), "Note editor");
                assertEquals(WIDTH, window.getWidth());
                assertEquals(COMPACT_HEIGHT, window.getHeight());
                assertEquals(2f, activity.getResources().getConfiguration().fontScale, 0f);
                assertEquals(defaultNote, note.getText().toString());
                assertEquals(InputType.TYPE_CLASS_TEXT, note.getInputType() & InputType.TYPE_MASK_CLASS);
                tabToAction(window, note);
                assertInputAdmitted(note);
                View back = find(window, view -> {
                    if (!view.isAttachedToWindow() || !view.isShown() || !view.isEnabled()) return false;
                    var node = view.createAccessibilityNodeInfo();
                    if (node == null) return false;
                    try { return node.isClickable() && "Back".equals(String.valueOf(node.getContentDescription())); }
                    finally { node.recycle(); }
                });
                assertNotNull("Actual detail toolbar Back is present", back);

                var model = new androidx.lifecycle.ViewModelProvider(activity).get(PluginDetailModel.class);
                ExecutorService worker = ReflectionHelpers.getField(model, "worker");
                ownedWorkers.add(worker);
                var entered = new CountDownLatch(1);
                var release = new CountDownLatch(1);
                var gate = worker.submit(() -> {
                    entered.countDown();
                    if (!release.await(20, TimeUnit.SECONDS)) throw new AssertionError("Configure worker gate timed out");
                    return null;
                });
                try (AutoCloseable releaseGate = () -> {
                    release.countDown();
                    gate.get(5, TimeUnit.SECONDS);
                }) {
                    assertTrue(entered.await(5, TimeUnit.SECONDS));
                    ShadowChoreographer.setPaused(true);
                    ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));

                    assertSame(note, window.findFocus());
                    var connection = note.onCreateInputConnection(new EditorInfo());
                    assertNotNull(connection);
                    String firstKey;
                    long secondDeadline;
                    try {
                        assertTrue(note.isFocused() && note.hasWindowFocus());
                        assertTrue(connection.setSelection(0, note.length()));
                        assertTrue(connection.commitText(oversizedNote, 1));
                        assertTrue("The editor accepts the whole A draft", oversizedNote.contentEquals(note.getText()));
                        assertPendingValidatedInput(activity);
                        advanceToDebounce(SystemClock.uptimeMillis() + 600);
                        Object active = modelInputObservation(model, "inputBackCandidate");
                        assertNotNull("A became active on its own debounce", active);
                        assertEquals(installed.getInstallationId(), ReflectionHelpers.getField(active, "installationId"));
                        firstKey = ReflectionHelpers.getField(active, "requestKey");
                        assertNotNull("Active A has a request key", firstKey);

                        assertSame(note, window.findFocus());
                        assertTrue(note.isFocused() && note.hasWindowFocus());
                        secondDeadline = SystemClock.uptimeMillis() + 600;
                        assertTrue(connection.setSelection(0, note.length()));
                        assertTrue(connection.commitText(shortNote, 1));
                        assertEquals(shortNote, note.getText().toString());
                        assertPendingValidatedInput(activity);
                    } finally { connection.closeConnection(); }

                    assertFalse("A is held on the detail worker", gate.isDone());
                    assertTrue(back.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                    assertTrue("The first Back occurs before B's debounce", SystemClock.uptimeMillis() < secondDeadline);
                    assertFalse("The first Back defers for A and queued B", activity.isFinishing());
                    assertEquals("WAITING", String.valueOf(modelInputObservation(model, "getInputBackStatus")));
                    assertTrue("Back queues B without creating a receipt behind the held worker",
                        runtime.listReceipts(CONFIGURE_ID).isEmpty());

                    class FailureWitness {
                        PluginReceipt expected;
                        PluginReceipt observed;
                        AssertionError failure;
                    }
                    var witness = new FailureWitness();
                    PluginReceipt first;
                    // Detail already observes this installation. FIFO delivery reaches its model first.
                    try (java.io.Closeable failureObserver = runtime.observe(CONFIGURE_ID, snapshot -> {
                        PluginReceipt expected = witness.expected;
                        PluginReceipt receipt = snapshot.getReceipt();
                        if (witness.observed != null || expected == null || receipt == null ||
                                !expected.getKey().equals(receipt.getKey()) ||
                                !expected.getGeneration().equals(receipt.getGeneration()) ||
                                !"configure".equals(receipt.getEvent()) || !"fail".equals(receipt.getStatus()) ||
                                receipt.getRevision() != expected.getRevision()) return kotlin.Unit.INSTANCE;

                        witness.observed = receipt;
                        try {
                            Object state = ReflectionHelpers.getField(model, "state");
                            PluginReceipt presented = ReflectionHelpers.getField(state, "receipt");
                            assertEquals("Detail already presents A's exact failure", expected, presented);
                            assertNull("A's delivered failure cancels deferred Back",
                                modelInputObservation(model, "getInputBackStatus"));
                            assertFalse("Detail stays open at A's failure", activity.isFinishing());
                            assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());
                            assertSame("The live Note is unchanged", note, noteField(window));
                            assertSame("The live Note retains focus", note, window.findFocus());
                            assertTrue("The focused Note stays attached, shown and enabled",
                                note.isAttachedToWindow() && note.hasWindowFocus() && note.isShown() && note.isEnabled());
                            assertInputAdmitted(note);
                            assertEquals(shortNote, note.getText().toString());
                        } catch (AssertionError failure) {
                            witness.failure = failure;
                        } catch (Exception failure) {
                            witness.failure = new AssertionError("Could not observe Detail at A's failure", failure);
                        }
                        return kotlin.Unit.INSTANCE;
                    })) {
                        release.countDown();
                        gate.get(5, TimeUnit.SECONDS);
                        var firstReceipts = awaitConfigureReceipts(runtime);
                        assertEquals(1, firstReceipts.size());
                        first = firstReceipts.get(0);
                        assertEquals("The journal failure belongs to active A", firstKey, first.getKey());
                        assertEquals("configure", first.getEvent());
                        assertEquals("fail", first.getStatus());
                        assertEquals(installed.getInstallationId(), first.getGeneration());
                        assertEquals("Plugin inputs exceed 32768 bytes as JSON. Shorten input values or use shorter defaults.",
                            first.getMessage());
                        // Synchronize with terminal emission and claim release before delivering main work.
                        PluginReceipt terminalSnapshot = runtime.snapshot(CONFIGURE_ID).getReceipt();
                        assertEquals(first, terminalSnapshot);
                        worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                        assertDisabledNote(store, installed, defaultNote);
                        assertEquals("Disk settlement alone leaves the Back ticket armed", "WAITING",
                            String.valueOf(modelInputObservation(model, "getInputBackStatus")));

                        witness.expected = terminalSnapshot;
                        assertEquals(first, awaitCompact(window, () -> witness.observed, "FIFO observation of A's failure"));
                    }
                    if (witness.failure != null) throw witness.failure;

                    PluginReceipt deliveredSuccess = awaitCompact(window, () -> {
                        Object state = ReflectionHelpers.getField(model, "state");
                        PluginReceipt receipt = ReflectionHelpers.getField(state, "receipt");
                        Long revision = ReflectionHelpers.getField(state, "settingsReceiptRevision");
                        Map<?, ?> inputs = ReflectionHelpers.getField(state, "inputs");
                        return receipt != null && !firstKey.equals(receipt.getKey()) && "success".equals(receipt.getStatus()) &&
                            revision != null && revision >= receipt.getRevision() && inputs != null &&
                            shortNote.equals(inputs.get("note")) && ReflectionHelpers.getField(state, "loading") == null
                            ? receipt : null;
                    }, "ordinary B success and Note readback");
                    var terminalReceipts = runtime.listReceipts(CONFIGURE_ID);
                    assertEquals(2, terminalReceipts.size());
                    assertEquals(first, terminalReceipts.get(1));
                    PluginReceipt second = terminalReceipts.get(0);
                    assertEquals(deliveredSuccess.getKey(), second.getKey());
                    assertEquals(deliveredSuccess.getRevision(), second.getRevision());
                    assertTrue(second.getRevision() > first.getRevision());
                    assertEquals("configure", second.getEvent());
                    assertEquals("success", second.getStatus());
                    assertEquals(installed.getInstallationId(), second.getGeneration());
                    assertDisabledNote(store, installed, shortNote);

                    assertFalse("B success cannot revive the cancelled return", activity.isFinishing());
                    assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());
                    assertNull(modelInputObservation(model, "getInputBackStatus"));
                    assertSame(note, noteField(window));
                    assertSame(note, window.findFocus());
                    assertTrue(note.isAttachedToWindow() && note.hasWindowFocus() && note.isShown() && note.isEnabled());
                    assertInputAdmitted(note);
                    assertEquals(shortNote, note.getText().toString());
                    assertTrue(back.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                    assertTrue("A later deliberate Back exits normally", activity.isFinishing());
                    detail.pause().stop().destroy();
                    assertTrue(activity.isDestroyed());
                    assertTrue(worker.awaitTermination(8, TimeUnit.SECONDS));
                    assertEquals("Final Back creates no additional Configure request",
                        terminalReceipts, runtime.listReceipts(CONFIGURE_ID));
                    assertDisabledNote(store, installed, shortNote);
                }
            }
        }
    }

    private static EditText noteField(View window) {
        return (EditText) find(window, view -> {
            if (!(view instanceof EditText)) return false;
            var node = view.createAccessibilityNodeInfo();
            if (node == null) return false;
            try { return "Note".equals(String.valueOf(node.getHintText())); }
            finally { node.recycle(); }
        });
    }

    private static byte[] configureFailureArchive(String defaultNote) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("plugin.json"));
            zip.write("""
                {"id":"configure.back.fixture","name":"Configure fixture","version":"1",
                 "description":"Offline settings fixture","backend":"app","runtime":"binary",
                 "hooks":{"run":"bin/inert"},"ui":{"layout":"detail","inputs":[
                   {"id":"note","type":"text","label":"Note","default":%s}
                 ]}}
                """.formatted(JSONObject.quote(defaultNote)).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("bin/inert"));
            zip.write("Inert archive member".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private static void assertDisabledNote(PluginStore store, InstalledPlugin installed, String note) {
        var current = store.get(CONFIGURE_ID);
        assertNotNull(current);
        assertEquals(installed.getInstallationId(), current.getInstallationId());
        assertFalse(current.getEnabled());
        assertEquals(Map.of("note", note), PluginInputs.Companion.loadValues(current));
    }

    private enum ConfigureBackCancellation { SECOND_BACK, INVALID_DRAFT }

    private static void exerciseConfigureBackCancellation(ConfigureBackCancellation cancellation) throws Exception {
        RuntimeEnvironment.setFontScale(2f);
        Application app = RuntimeEnvironment.getApplication();
        assertEquals(ControlApplication.class, app.getClass());
        assertEquals(app.getPackageName(), Application.getProcessName());
        Path sandbox = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
        assertTrue(app.getDataDir().toPath().toRealPath().startsWith(sandbox));
        assertClassOrigin(ControlApplication.class, "control.apps.expectedClasses");
        assertClassOrigin(PluginInputs.class, "control.apps.expectedPluginClasses");
        assertClassOrigin(PluginDetailModel.class, "control.apps.expectedModelClasses");
        assertClassOrigin(PluginDetailActivity.class, "control.apps.expectedDetailClasses");
        for (String name : List.of("app.smallthingz.injector.InlinePluginEditor", "app.smallthingz.injector.PluginInputPanelKt")) {
            assertClassOrigin(Class.forName(name), "control.apps.expectedPanelClasses");
        }
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        keyguard.setIsDeviceLocked(false);
        keyguard.setKeyguardLocked(false);
        PhoneTheme.INSTANCE.select(app, NativeThemeMode.DARK);
        assertTrue(LocalApps.INSTANCE.isEnabled(app));

        var store = new PluginStore(app);
        var runtime = new PluginRuntime(app);
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        boolean wasInTouchMode = ShadowWindowManagerGlobal.getInTouchMode();
        boolean wasFramePaused = ShadowChoreographer.isPaused();
        Duration oldFrameDelay = ShadowChoreographer.getFrameDelay();
        float oldAnimatorScale = ValueAnimator.getDurationScale();
        var setAnimatorScale = ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
        setAnimatorScale.setAccessible(true);
        var ownedWorkers = new ArrayList<ExecutorService>();
        var installed = store.install(new ByteArrayInputStream(configureArchive()), false);
        try (AutoCloseable fixtureDirectories = () -> releaseFixtureDirectories(app, sandbox, installed);
                AutoCloseable drainOwnedWork = () -> {
                    for (var worker : ownedWorkers) assertTrue("Closed detail worker terminates",
                        worker.awaitTermination(8, TimeUnit.SECONDS));
                    if (!runtime.listReceipts(CONFIGURE_ID).isEmpty()) awaitConfigureReceipts(runtime);
                };
                AutoCloseable restoreInput = () -> {
                    try { setAnimatorScale.invoke(null, oldAnimatorScale); }
                    finally {
                        ShadowChoreographer.setFrameDelay(oldFrameDelay);
                        ShadowChoreographer.setPaused(wasFramePaused);
                        instrumentation.setInTouchMode(wasInTouchMode);
                    }
                }) {
            assertDisabledValues(store, installed, Map.of("delay", 2d, "rate", 3d));
            assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
            instrumentation.setInTouchMode(false);
            setAnimatorScale.invoke(null, 0f);
            try (var home = Robolectric.buildActivity(PluginEntryActivity.class, PluginHost.INSTANCE.entryIntent(app))
                    .setup().visible().windowFocusChanged(true)) {
                Set<String> acceptedKeys;
                try (var detail = openInstalledConfigure(app, home)) {
                    var activity = detail.get();
                    var window = activity.getWindow().getDecorView();
                    EditText delay = awaitCompact(window, () -> numberField(window, "Delay"), "Delay editor");
                    EditText rate = awaitCompact(window, () -> numberField(window, "Rate"), "Rate editor");
                    assertEquals(WIDTH, window.getWidth());
                    assertEquals(COMPACT_HEIGHT, window.getHeight());
                    assertEquals(2f, activity.getResources().getConfiguration().fontScale, 0f);
                    View back = find(window, view -> {
                        if (!view.isAttachedToWindow() || !view.isShown() || !view.isEnabled()) return false;
                        var node = view.createAccessibilityNodeInfo();
                        try { return node.isClickable() && "Back".equals(String.valueOf(node.getContentDescription())); }
                        finally { node.recycle(); }
                    });
                    assertNotNull("Actual detail toolbar Back is present", back);
                    var backBounds = new Rect();
                    assertTrue(back.getGlobalVisibleRect(backBounds));
                    assertEquals(back.getWidth(), backBounds.width());
                    assertEquals(back.getHeight(), backBounds.height());
                    tabToNumber(window, delay);

                    var model = new androidx.lifecycle.ViewModelProvider(activity).get(PluginDetailModel.class);
                    ExecutorService worker = ReflectionHelpers.getField(model, "worker");
                    ownedWorkers.add(worker);
                    var entered = new CountDownLatch(1);
                    var release = new CountDownLatch(1);
                    var gate = worker.submit(() -> {
                        entered.countDown();
                        if (!release.await(20, TimeUnit.SECONDS)) throw new AssertionError("Configure worker gate timed out");
                        return null;
                    });
                    try (AutoCloseable releaseGate = () -> {
                        release.countDown();
                        gate.get(5, TimeUnit.SECONDS);
                    }) {
                        assertTrue(entered.await(5, TimeUnit.SECONDS));
                        ShadowChoreographer.setPaused(true);
                        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
                        replaceThroughInputConnection(delay, "4");
                        tabToNumber(window, rate);
                        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(600));
                        assertFalse("A remains behind the owned worker gate", gate.isDone());
                        assertSame(rate, window.findFocus());
                        assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());

                        release.countDown();
                        gate.get(5, TimeUnit.SECONDS);
                        PluginReceipt first = awaitConfigureReceipts(runtime).get(0);
                        assertEquals("configure", first.getEvent());
                        assertEquals("success", first.getStatus());
                        assertEquals(installed.getInstallationId(), first.getGeneration());
                        worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                        assertDisabledValues(store, installed, Map.of("delay", 4d, "rate", 3d));

                        replaceThroughInputConnection(rate, "6");
                        assertTrue(back.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                        assertFalse("The first Back defers while its accepted B is queued", activity.isFinishing());
                        if (cancellation == ConfigureBackCancellation.SECOND_BACK) {
                            // The second deliberate click and teardown precede all main receipt delivery.
                            assertTrue(back.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                            assertTrue("The second Back exits in the same main turn", activity.isFinishing());
                            detail.pause().stop().destroy();
                            assertTrue(activity.isDestroyed());
                            assertEquals(Set.of(first.getKey()), configureKeys(runtime));
                            assertDisabledValues(store, installed, Map.of("delay", 4d, "rate", 3d));
                        } else {
                            assertSame(rate, window.findFocus());
                            replaceThroughInputConnection(rate, "9");
                            assertInvalidRate(rate);
                            assertFalse(activity.isFinishing());
                            PluginReceipt second = awaitCompact(window, () -> runtime.listReceipts(CONFIGURE_ID).stream()
                                .filter(receipt -> !first.getKey().equals(receipt.getKey()) &&
                                    receipt.getRevision() > first.getRevision() && "configure".equals(receipt.getEvent()) &&
                                    "success".equals(receipt.getStatus()) &&
                                    installed.getInstallationId().equals(receipt.getGeneration()))
                                .findFirst().orElse(null), "distinct B success after draft cancellation");
                            awaitCompact(window, () -> inputReadBack(model, second) ? Boolean.TRUE : null,
                                "ordinary B readback after draft cancellation");
                            assertFalse("B completing cannot revive the cancelled return", activity.isFinishing());
                            assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());
                            assertSame(rate, window.findFocus());
                            assertTrue(rate.hasWindowFocus() && rate.isAttachedToWindow() && rate.isShown() && rate.isEnabled());
                            assertInputAdmitted(rate);
                            assertEquals("9", rate.getText().toString());
                            assertInvalidRate(rate);
                            assertDisabledValues(store, installed, Map.of("delay", 4d, "rate", 6d));
                            acceptedKeys = Set.of(first.getKey(), second.getKey());
                            assertEquals("Only the two accepted Configure requests exist", acceptedKeys, configureKeys(runtime));
                            assertTrue(back.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                            assertTrue("Final deliberate Back exits with the invalid draft", activity.isFinishing());
                            detail.pause().stop().destroy();
                            assertTrue(activity.isDestroyed());
                            assertTrue("Final accepted work terminates before checking the journal",
                                worker.awaitTermination(8, TimeUnit.SECONDS));
                            assertEquals("Invalid 9 must not create another Configure request", acceptedKeys, configureKeys(runtime));
                            assertDisabledValues(store, installed, Map.of("delay", 4d, "rate", 6d));
                        }
                    }
                }

                if (cancellation == ConfigureBackCancellation.SECOND_BACK) {
                    acceptedKeys = configureKeys(runtime);
                    // A reopened Rate may retain an in-session draft. Durable Rate remains 3.
                    ShadowChoreographer.setFrameDelay(oldFrameDelay);
                    ShadowChoreographer.setPaused(wasFramePaused);
                    home.restart().resume().windowFocusChanged(true);
                    try (var reopened = openInstalledConfigure(app, home)) {
                        var window = reopened.get().getWindow().getDecorView();
                        EditText delay = awaitCompact(window, () -> numberField(window, "Delay"), "reopened Delay editor");
                        EditText rate = awaitCompact(window, () -> numberField(window, "Rate"), "reopened Rate editor");
                        assertEquals("4", delay.getText().toString());
                        tabToNumber(window, rate);
                        assertDisabledValues(store, installed, Map.of("delay", 4d, "rate", 3d));
                        assertEquals(acceptedKeys, configureKeys(runtime));
                    }
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w380dp-h297dp-land-mdpi")
    public void installedConfigureRootGestureRechecksQueuedSaveBeforeCommit() throws Exception {
        exerciseConfigureBackGesture(ConfigureBackGesture.ROOT_RECHECK);
    }

    @Test
    @Config(qualifiers = "en-rUS-w380dp-h297dp-land-mdpi")
    public void installedConfigureDeferredGestureCancellationKeepsDraftPending() throws Exception {
        exerciseConfigureBackGesture(ConfigureBackGesture.CANCEL_DEFERRED);
    }

    private enum ConfigureBackGesture { ROOT_RECHECK, CANCEL_DEFERRED }

    /** Public AndroidX test dispatch drives the real Activity callback, with explicit host clock ticks. */
    private static void exerciseConfigureBackGesture(ConfigureBackGesture gesture) throws Exception {
        RuntimeEnvironment.setFontScale(2f);
        Application app = RuntimeEnvironment.getApplication();
        assertEquals(ControlApplication.class, app.getClass());
        assertEquals(app.getPackageName(), Application.getProcessName());
        Path sandbox = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
        assertTrue(app.getDataDir().toPath().toRealPath().startsWith(sandbox));
        assertClassOrigin(ControlApplication.class, "control.apps.expectedClasses");
        assertClassOrigin(PluginInputs.class, "control.apps.expectedPluginClasses");
        assertClassOrigin(PluginDetailModel.class, "control.apps.expectedModelClasses");
        assertClassOrigin(PluginDetailActivity.class, "control.apps.expectedDetailClasses");
        for (String name : List.of("InlinePluginEditor", "PluginInputPanelKt")) {
            assertClassOrigin(Class.forName("app.smallthingz.injector." + name), "control.apps.expectedPanelClasses");
        }
        for (String name : List.of("InjectorActivity", "ScreenBackCallback", "ActivityScreenTransition", "PageBackPreview")) {
            assertClassOrigin(Class.forName("app.smallthingz.injector." + name), "control.apps.expectedBackClasses");
        }
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        keyguard.setIsDeviceLocked(false);
        keyguard.setKeyguardLocked(false);
        PhoneTheme.INSTANCE.select(app, NativeThemeMode.DARK);
        assertTrue(LocalApps.INSTANCE.isEnabled(app));

        var store = new PluginStore(app);
        var runtime = new PluginRuntime(app);
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        boolean wasInTouchMode = ShadowWindowManagerGlobal.getInTouchMode();
        boolean wasFramePaused = ShadowChoreographer.isPaused();
        Duration oldFrameDelay = ShadowChoreographer.getFrameDelay();
        float oldAnimatorScale = ValueAnimator.getDurationScale();
        var setAnimatorScale = ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
        setAnimatorScale.setAccessible(true);
        var ownedWorkers = new ArrayList<ExecutorService>();
        var installed = store.install(new ByteArrayInputStream(configureArchive()), false);
        try (AutoCloseable fixtureDirectories = () -> releaseFixtureDirectories(app, sandbox, installed);
                AutoCloseable drainOwnedWork = () -> {
                    for (var worker : ownedWorkers) assertTrue("Closed detail worker terminates",
                        worker.awaitTermination(8, TimeUnit.SECONDS));
                    if (!runtime.listReceipts(CONFIGURE_ID).isEmpty()) awaitConfigureReceipts(runtime);
                };
                AutoCloseable restoreInput = () -> {
                    try { setAnimatorScale.invoke(null, oldAnimatorScale); }
                    finally {
                        ShadowChoreographer.setFrameDelay(oldFrameDelay);
                        ShadowChoreographer.setPaused(wasFramePaused);
                        instrumentation.setInTouchMode(wasInTouchMode);
                    }
                }) {
            instrumentation.setInTouchMode(false);
            setAnimatorScale.invoke(null, 1f);
            assertTrue(ValueAnimator.areAnimatorsEnabled());
            assertDisabledValues(store, installed, Map.of("delay", 2d, "rate", 3d));
            assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
            try (var home = Robolectric.buildActivity(PluginEntryActivity.class, PluginHost.INSTANCE.entryIntent(app))
                    .setup().visible().windowFocusChanged(true);
                    var detail = openInstalledConfigure(app, home)) {
                var activity = detail.get();
                var window = activity.getWindow().getDecorView();
                EditText delay = awaitCompact(window, () -> numberField(window, "Delay"), "Delay editor");
                EditText rate = awaitCompact(window, () -> numberField(window, "Rate"), "Rate editor");
                assertEquals(WIDTH, window.getWidth());
                assertEquals(COMPACT_HEIGHT, window.getHeight());
                assertEquals(2f, activity.getResources().getConfiguration().fontScale, 0f);
                tabToNumber(window, delay);
                NativePageTransition.InputRoot input = nearestInputRoot(rate);
                View content = input.getChildAt(0);
                assertNotNull(content);
                assertBaselinePose(content);
                assertTrue(input.admitsSurfaceInput(rate));
                var model = new androidx.lifecycle.ViewModelProvider(activity).get(PluginDetailModel.class);
                ExecutorService worker = ReflectionHelpers.getField(model, "worker");
                ownedWorkers.add(worker);
                var entered = new CountDownLatch(1);
                var release = new CountDownLatch(1);
                var gate = worker.submit(() -> {
                    entered.countDown();
                    if (!release.await(20, TimeUnit.SECONDS)) throw new AssertionError("Gesture worker gate timed out");
                    return null;
                });
                try (AutoCloseable releaseGate = () -> {
                    release.countDown();
                    gate.get(5, TimeUnit.SECONDS);
                }) {
                    assertTrue(entered.await(5, TimeUnit.SECONDS));
                    ShadowChoreographer.setPaused(true);
                    ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
                    replaceThroughInputConnection(delay, "4");
                    long firstDeadline = SystemClock.uptimeMillis() + 600;
                    tabToNumber(window, rate);
                    replaceThroughInputConnection(rate, "6");
                    long secondDeadline = SystemClock.uptimeMillis() + 600;
                    assertTrue("Real Tab delivery staggered the two debounce deadlines", secondDeadline > firstDeadline);
                    assertTrue("Both raw edits precede A's deadline", SystemClock.uptimeMillis() < firstDeadline);
                    assertNull(modelInputObservation(model, "inputBackCandidate"));
                    assertNull(modelInputObservation(model, "getInputBackStatus"));
                    assertPendingValidatedInput(activity);

                    var dispatcher = activity.getOnBackPressedDispatcher();
                    if (gesture == ConfigureBackGesture.CANCEL_DEFERRED) advanceToDebounce(firstDeadline);
                    dispatcher.dispatchOnBackStarted(new BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT));
                    dispatcher.dispatchOnBackProgressed(new BackEventCompat(0f, 0f, .6f, BackEventCompat.EDGE_LEFT));
                    if (gesture == ConfigureBackGesture.ROOT_RECHECK) {
                        assertTrue("The root gesture presents the original Activity content", content.getTranslationY() > 0f);
                        assertTrue(content.getTranslationY() < input.getHeight());
                        assertFalse("The root preview fences the actual editor", input.admitsSurfaceInput(rate));
                        advanceToDebounce(firstDeadline);
                    }
                    assertNotNull("Only A has become an active Configure request", modelInputObservation(model, "inputBackCandidate"));
                    assertTrue("Commit/cancel is still ahead of B's deadline", SystemClock.uptimeMillis() < secondDeadline);
                    assertPendingValidatedInput(activity);
                    assertTrue("The held worker has created no journal entry", runtime.listReceipts(CONFIGURE_ID).isEmpty());

                    if (gesture == ConfigureBackGesture.CANCEL_DEFERRED) {
                        dispatcher.dispatchOnBackCancelled();
                        assertNull("A cancelled gesture never arms a return ticket", modelInputObservation(model, "getInputBackStatus"));
                        assertPendingValidatedInput(activity);
                        assertBaselinePose(content);
                        assertTrue(input.admitsSurfaceInput(rate));
                        assertSame(rate, window.findFocus());
                        assertFalse(activity.isFinishing());
                        assertTrue(SystemClock.uptimeMillis() < secondDeadline);
                        assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
                        assertDisabledValues(store, installed, Map.of("delay", 2d, "rate", 3d));
                        // All cancellation assertions precede lifecycle cleanup's ordinary flush.
                        detail.pause().stop().destroy();
                    } else {
                        dispatcher.onBackPressed();
                        assertTrue(SystemClock.uptimeMillis() < secondDeadline);
                        assertFalse("Committing the root gesture now waits for queued B", activity.isFinishing());
                        assertEquals("WAITING", String.valueOf(modelInputObservation(model, "getInputBackStatus")));
                        assertBaselinePose(content);
                        assertTrue("Commit released the original root fence", input.admitsSurfaceInput(rate));
                        assertSame(rate, window.findFocus());
                        release.countDown();
                        gate.get(5, TimeUnit.SECONDS);
                        PluginReceipt first = awaitConfigureReceipts(runtime).get(0);
                        assertEquals("success", first.getStatus());
                        assertEquals(installed.getInstallationId(), first.getGeneration());
                        worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                        awaitCompact(window, () -> activity.isFinishing() ? Boolean.TRUE : null,
                            "root gesture queued Configure completion");
                        PluginReceipt second = runtime.listReceipts(CONFIGURE_ID).stream().filter(receipt ->
                            !first.getKey().equals(receipt.getKey()) && receipt.getRevision() > first.getRevision() &&
                            "configure".equals(receipt.getEvent()) && "success".equals(receipt.getStatus()) &&
                            installed.getInstallationId().equals(receipt.getGeneration())).findFirst().orElse(null);
                        assertNotNull("The normal drain completed a distinct B", second);
                        assertTrue(inputReadBack(model, second));
                        detail.pause().stop().destroy();
                        assertTrue(worker.awaitTermination(8, TimeUnit.SECONDS));
                        assertDisabledValues(store, installed, Map.of("delay", 4d, "rate", 6d));
                    }
                    assertTrue(activity.isDestroyed());
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w380dp-h297dp-land-mdpi")
    public void installedReplacementDuringLogsGestureRetiresCapturedOwner() throws Exception {
        RuntimeEnvironment.setFontScale(2f);
        Application app = RuntimeEnvironment.getApplication();
        assertEquals(ControlApplication.class, app.getClass());
        assertEquals(app.getPackageName(), Application.getProcessName());
        Path sandbox = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
        assertTrue(app.getDataDir().toPath().toRealPath().startsWith(sandbox));
        assertClassOrigin(ControlApplication.class, "control.apps.expectedClasses");
        assertClassOrigin(PluginInputs.class, "control.apps.expectedPluginClasses");
        assertClassOrigin(PluginDetailModel.class, "control.apps.expectedModelClasses");
        assertClassOrigin(PluginDetailActivity.class, "control.apps.expectedDetailClasses");
        for (String name : List.of("InlinePluginEditor", "PluginInputPanelKt")) {
            assertClassOrigin(Class.forName("app.smallthingz.injector." + name), "control.apps.expectedPanelClasses");
        }
        for (String name : List.of("InjectorActivity", "ScreenBackCallback", "ActivityScreenTransition", "PageBackPreview")) {
            assertClassOrigin(Class.forName("app.smallthingz.injector." + name), "control.apps.expectedBackClasses");
        }
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        keyguard.setIsDeviceLocked(false);
        keyguard.setKeyguardLocked(false);
        PhoneTheme.INSTANCE.select(app, NativeThemeMode.DARK);
        assertTrue(LocalApps.INSTANCE.isEnabled(app));

        var store = new PluginStore(app);
        var runtime = new PluginRuntime(app);
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        boolean wasInTouchMode = ShadowWindowManagerGlobal.getInTouchMode();
        boolean wasFramePaused = ShadowChoreographer.isPaused();
        Duration oldFrameDelay = ShadowChoreographer.getFrameDelay();
        float oldAnimatorScale = ValueAnimator.getDurationScale();
        var setAnimatorScale = ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
        setAnimatorScale.setAccessible(true);
        var ownedWorkers = new ArrayList<ExecutorService>();
        var retainedReviews = new ArrayList<Path>();
        Set<Path> originalReviews = zipReviewFiles(app);
        var installed = store.install(new ByteArrayInputStream(configureArchive()), false);
        try (AutoCloseable fixtureDirectories = () -> {
            // Inner owners drain before resolving the active object, including before UI adoption.
            var active = store.get(CONFIGURE_ID);
            if (active != null) releaseFixtureDirectories(app, sandbox, active);
        }) {
            Path sourceZip = Files.createTempFile(app.getCacheDir().toPath(), "configure-replacement-source-", ".zip");
            try (AutoCloseable sourceZipCleanup = () -> {
                        Files.deleteIfExists(sourceZip);
                        assertFalse("The owned source ZIP was removed separately", Files.exists(sourceZip));
                    };
                    AutoCloseable checkReviewRelease = () -> {
                        for (Path archive : retainedReviews) assertFalse("The exact retained review was released", Files.exists(archive));
                        assertEquals(originalReviews, zipReviewFiles(app));
                    };
                    AutoCloseable drainOwnedWork = () -> {
                        for (var worker : ownedWorkers) assertTrue("Closed replacement worker terminates",
                            worker.awaitTermination(8, TimeUnit.SECONDS));
                    };
                    AutoCloseable restoreInput = () -> {
                        try { setAnimatorScale.invoke(null, oldAnimatorScale); }
                        finally {
                            ShadowChoreographer.setFrameDelay(oldFrameDelay);
                            ShadowChoreographer.setPaused(wasFramePaused);
                            instrumentation.setInTouchMode(wasInTouchMode);
                        }
                    }) {
                String replacementName = "Configure v2";
                var manifest = new JSONObject(Files.readString(installed.getDirectory().toPath().resolve("plugin.json")));
                manifest.put("name", replacementName).put("version", "2");
                try (var zip = new ZipOutputStream(Files.newOutputStream(sourceZip))) {
                    zip.putNextEntry(new ZipEntry("plugin.json"));
                    zip.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                    zip.putNextEntry(new ZipEntry("bin/inert"));
                    zip.write("Inert archive member".getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
                instrumentation.setInTouchMode(false);
                setAnimatorScale.invoke(null, 1f);
                assertTrue(ValueAnimator.areAnimatorsEnabled());
                assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
                Intent review = PluginDetailActivity.Companion.zipIntent(app, Uri.fromFile(sourceZip.toFile()));
                try (var detail = Robolectric.buildActivity(PluginDetailActivity.class, review)
                        .setup().visible().windowFocusChanged(true)) {
                    var activity = detail.get();
                    var window = activity.getWindow().getDecorView();
                    View replace = awaitCompact(window, () -> materialAction(window, "Replace"), "actual Replace review action");
                    var newReviews = new HashSet<>(zipReviewFiles(app));
                    newReviews.removeAll(originalReviews);
                    assertEquals("Review retained exactly one private archive", 1, newReviews.size());
                    Path retainedArchive = newReviews.iterator().next();
                    retainedReviews.add(retainedArchive);
                    assertNotEquals(sourceZip, retainedArchive);
                    tabToAction(window, replace);
                    assertTrue(replace.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                    var confirmation = ShadowDialog.getLatestDialog();
                    assertNotNull(confirmation);
                    assertTrue(confirmation.isShowing());
                    assertNotNull(confirmation.getWindow());
                    detail.windowFocusChanged(false);
                    View confirmationWindow = confirmation.getWindow().getDecorView();
                    View confirm = awaitCompact(confirmationWindow, () -> {
                        View action = materialAction(confirmationWindow, "Replace");
                        if (action == null || !action.isAttachedToWindow()) return null;
                        var bounds = new Rect();
                        var viewport = new Rect();
                        boolean fullyVisible = action.getGlobalVisibleRect(bounds) && bounds.width() == action.getWidth() &&
                            bounds.height() == action.getHeight() && confirmationWindow.getGlobalVisibleRect(viewport) &&
                            viewport.contains(bounds);
                        if (!fullyVisible) {
                            action.performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId(), null);
                            action.requestRectangleOnScreen(new Rect(0, 0, action.getWidth(), action.getHeight()), true);
                            return null;
                        }
                        var node = action.createAccessibilityNodeInfo();
                        if (node == null) return null;
                        try { return node.isClickable() && node.isEnabled() ? action : null; }
                        finally { node.recycle(); }
                    }, "fully visible accessible Replace confirmation");

                    var model = new androidx.lifecycle.ViewModelProvider(activity).get(PluginDetailModel.class);
                    ExecutorService worker = ReflectionHelpers.getField(model, "worker");
                    ownedWorkers.add(worker);
                    var entered = new CountDownLatch(1);
                    var release = new CountDownLatch(1);
                    var gate = worker.submit(() -> {
                        entered.countDown();
                        if (!release.await(20, TimeUnit.SECONDS)) throw new AssertionError("Replacement worker gate timed out");
                        return null;
                    });
                    try (AutoCloseable releaseGate = () -> {
                        release.countDown();
                        gate.get(5, TimeUnit.SECONDS);
                    }) {
                        assertTrue(entered.await(5, TimeUnit.SECONDS));
                        ShadowChoreographer.setPaused(true);
                        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
                        assertTrue(confirm.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                        awaitCompact(window, () -> !confirmation.isShowing() ? Boolean.TRUE : null, "Replace sheet dismissal");
                        detail.windowFocusChanged(true);
                        assertFalse(gate.isDone());
                        assertEquals(installed.getInstallationId(), store.get(CONFIGURE_ID).getInstallationId());
                        View menu = awaitCompact(window, () -> find(window, view -> {
                            var node = view.createAccessibilityNodeInfo();
                            if (node == null) return false;
                            try { return view.isShown() && node.isClickable() &&
                                (CONFIGURE_NAME + " menu").equals(String.valueOf(node.getContentDescription())); }
                            finally { node.recycle(); }
                        }), "actual installed plugin toolbar menu");
                        assertInputAdmitted(menu);
                        assertTrue(menu.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                        var menuDialog = ShadowDialog.getLatestDialog();
                        assertNotNull(menuDialog);
                        assertTrue(menuDialog.isShowing());
                        detail.windowFocusChanged(false);
                        View menuWindow = menuDialog.getWindow().getDecorView();
                        View logsAction = awaitCompact(menuWindow, () -> find(menuWindow, view -> view instanceof NativeSettingsRow row &&
                            "Logs".contentEquals(row.getTitleView().getText()) && view.isShown() && view.isEnabled()), "actual Logs menu row");
                        assertTrue(logsAction.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                        awaitCompact(window, () -> !menuDialog.isShowing() ? Boolean.TRUE : null, "plugin menu dismissal");
                        detail.windowFocusChanged(true);
                        ScrollView logs = awaitCompact(window, () -> (ScrollView) find(window, view -> view instanceof ScrollView &&
                            view.isShown() && containsText(view, "Replacing…")), "live Logs viewport during own replacement");
                        awaitCompact(window, () -> {
                            var bounds = new Rect();
                            return logs.getGlobalVisibleRect(bounds) && logs.getWidth() == bounds.width() &&
                                logs.getHeight() == bounds.height() && logs.getTranslationY() == 0f ? Boolean.TRUE : null;
                        }, "settled Logs viewport before preview");
                        assertTrue(containsText(window, "Plugin logs"));
                        assertTrue(activity.hasWindowFocus() && window.hasWindowFocus());
                        assertInputAdmitted(logs);
                        Object before = ReflectionHelpers.getField(model, "state");
                        assertEquals(Boolean.TRUE, ReflectionHelpers.getField(before, "replacing"));
                        var beforePlugin = (InstalledPlugin) ReflectionHelpers.getField(before, "installed");
                        assertEquals(installed.getInstallationId(), beforePlugin.getInstallationId());
                        var logsParent = logs.getParent();
                        NativePageTransition.InputRoot input = nearestInputRoot(logs);
                        var dispatcher = activity.getOnBackPressedDispatcher();
                        dispatcher.dispatchOnBackStarted(new BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT));
                        dispatcher.dispatchOnBackProgressed(new BackEventCompat(0f, 0f, .6f, BackEventCompat.EDGE_LEFT));
                        assertTrue("The old Logs page is the actual moving preview", logs.getTranslationY() > 0f);
                        assertFalse(input.admitsSurfaceInput(logs));

                        release.countDown();
                        gate.get(5, TimeUnit.SECONDS);
                        worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                        var replacement = store.get(CONFIGURE_ID);
                        assertNotNull(replacement);
                        assertNotEquals(installed.getInstallationId(), replacement.getInstallationId());
                        assertEquals("2", replacement.getManifest().getVersion());
                        awaitCompact(window, () -> {
                            Object state = ReflectionHelpers.getField(model, "state");
                            InstalledPlugin adopted = ReflectionHelpers.getField(state, "installed");
                            return adopted != null && replacement.getInstallationId().equals(adopted.getInstallationId()) &&
                                !Boolean.TRUE.equals(ReflectionHelpers.getField(state, "replacing")) &&
                                ReflectionHelpers.getField(state, "loading") == null ? adopted : null;
                        }, "positive v2 adoption on the retained Logs page");
                        assertSame(logsParent, logs.getParent());
                        assertTrue(logs.isAttachedToWindow() && logs.isShown());
                        assertTrue(containsText(window, "Plugin logs"));
                        assertTrue(activity.hasWindowFocus() && window.hasWindowFocus());
                        assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());
                        assertFalse(activity.isFinishing());
                        assertFalse("The captured old-generation preview still owns its fence", input.admitsSurfaceInput(logs));
                        assertFalse("Adoption closes the exact retained review archive", Files.exists(retainedArchive));
                        assertTrue("The owned source ZIP is a separate file", Files.isRegularFile(sourceZip));

                        dispatcher.onBackPressed();
                        assertTrue("The stale invocation is consumed on Logs", containsText(window, "Plugin logs"));
                        assertSame(logsParent, logs.getParent());
                        assertEquals(View.VISIBLE, logs.getVisibility());
                        assertBaselinePose(logs);
                        assertTrue(input.admitsSurfaceInput(logs));
                        assertFalse(activity.isFinishing());
                        dispatcher.onBackPressed();
                        EditText currentRate = awaitCompact(window, () -> {
                            View identity = find(window, view -> {
                                if (!view.isAttachedToWindow() || !view.isShown() || !view.isEnabled()) return false;
                                var node = view.createAccessibilityNodeInfo();
                                if (node == null) return false;
                                try { return node.isClickable() &&
                                    (replacementName + " menu").equals(String.valueOf(node.getContentDescription())); }
                                finally { node.recycle(); }
                            });
                            EditText rate = numberField(window, "Rate");
                            return logs.getVisibility() == View.GONE && identity != null && rate != null &&
                                rate.isAttachedToWindow() && rate.isShown() && rate.isEnabled() &&
                                nearestInputRoot(rate).admitsSurfaceInput(rate) ? rate : null;
                        }, "one fresh Back to visible v2 Detail");
                        assertInputAdmitted(currentRate);
                        assertFalse(activity.isFinishing());
                        assertFalse(store.get(CONFIGURE_ID).getEnabled());
                        assertEquals(replacement.getInstallationId(), store.get(CONFIGURE_ID).getInstallationId());
                        assertTrue("Disabled replacement never executed a plugin hook", runtime.listReceipts(CONFIGURE_ID).isEmpty());
                    }
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w380dp-h297dp-land-mdpi")
    public void installedPluginMenuCancelledBackRecoversAfterHostRestart() throws Exception {
        RuntimeEnvironment.setFontScale(2f);
        Application app = RuntimeEnvironment.getApplication();
        assertEquals(ControlApplication.class, app.getClass());
        assertEquals(app.getPackageName(), Application.getProcessName());
        Path sandbox = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
        assertTrue(app.getDataDir().toPath().toRealPath().startsWith(sandbox));
        assertClassOrigin(ControlApplication.class, "control.apps.expectedClasses");
        assertClassOrigin(PluginInputs.class, "control.apps.expectedPluginClasses");
        assertClassOrigin(PluginDetailModel.class, "control.apps.expectedModelClasses");
        assertClassOrigin(PluginDetailActivity.class, "control.apps.expectedDetailClasses");
        for (String name : List.of("app.smallthingz.injector.InlinePluginEditor", "app.smallthingz.injector.PluginInputPanelKt")) {
            assertClassOrigin(Class.forName(name), "control.apps.expectedPanelClasses");
        }
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        keyguard.setIsDeviceLocked(false);
        keyguard.setKeyguardLocked(false);
        PhoneTheme.INSTANCE.select(app, NativeThemeMode.DARK);
        assertTrue(LocalApps.INSTANCE.isEnabled(app));

        var store = new PluginStore(app);
        var runtime = new PluginRuntime(app);
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        boolean wasInTouchMode = ShadowWindowManagerGlobal.getInTouchMode();
        boolean wasFramePaused = ShadowChoreographer.isPaused();
        Duration oldFrameDelay = ShadowChoreographer.getFrameDelay();
        float oldAnimatorScale = ValueAnimator.getDurationScale();
        var setAnimatorScale = ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
        setAnimatorScale.setAccessible(true);
        var ownedWorkers = new ArrayList<ExecutorService>();
        var installed = store.install(new ByteArrayInputStream(configureArchive()), false);
        try (AutoCloseable fixtureDirectories = () -> releaseFixtureDirectories(app, sandbox, installed);
                AutoCloseable drainOwnedWork = () -> {
                    for (var worker : ownedWorkers) assertTrue("Closed detail worker terminates",
                        worker.awaitTermination(8, TimeUnit.SECONDS));
                    assertTrue("Menu interaction creates no runtime receipt", runtime.listReceipts(CONFIGURE_ID).isEmpty());
                };
                AutoCloseable restoreInput = () -> {
                    try { setAnimatorScale.invoke(null, oldAnimatorScale); }
                    finally {
                        ShadowChoreographer.setFrameDelay(oldFrameDelay);
                        ShadowChoreographer.setPaused(wasFramePaused);
                        instrumentation.setInTouchMode(wasInTouchMode);
                    }
                }) {
            assertFalse(installed.getEnabled());
            assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
            instrumentation.setInTouchMode(false);
            ShadowChoreographer.setPaused(false);
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
            setAnimatorScale.invoke(null, 0f);
            try (var restoreBackMetadata = representInstalledPluginMenuBackMetadata(app);
                    var home = Robolectric.buildActivity(PluginEntryActivity.class, PluginHost.INSTANCE.entryIntent(app));
                    var detail = buildInstalledConfigure(app, home.setup().visible().windowFocusChanged(true))) {
                detail.setup().visible().windowFocusChanged(true);
                var activity = detail.get();
                var window = activity.getWindow().getDecorView();
                var model = new androidx.lifecycle.ViewModelProvider(activity).get(PluginDetailModel.class);
                ExecutorService worker = ReflectionHelpers.getField(model, "worker");
                ownedWorkers.add(worker);
                Predicate<View> fixtureMenu = view -> {
                    if (!view.isAttachedToWindow() || !view.isShown() || !view.isEnabled() ||
                            !view.isClickable() || !view.isFocusable()) return false;
                    var node = view.createAccessibilityNodeInfo();
                    if (node == null) return false;
                    try { return node.isClickable() &&
                        (CONFIGURE_NAME + " menu").equals(String.valueOf(node.getContentDescription())); }
                    finally { node.recycle(); }
                };
                View menu = awaitCompact(window, () -> {
                    Object state = ReflectionHelpers.getField(model, "state");
                    InstalledPlugin current = ReflectionHelpers.getField(state, "installed");
                    return current != null && installed.getInstallationId().equals(current.getInstallationId()) &&
                        ReflectionHelpers.getField(state, "loading") == null ? find(window, fixtureMenu) : null;
                }, "idle installed fixture menu leaf");
                assertEquals(WIDTH, window.getWidth());
                assertEquals(COMPACT_HEIGHT, window.getHeight());
                assertEquals(2f, activity.getResources().getConfiguration().fontScale, 0f);
                enqueueWindowKey(window, KeyEvent.KEYCODE_TAB);
                settleCompact(window);
                tabToAction(window, menu);
                assertSame(menu, window.findFocus());
                assertTrue(menu.hasWindowFocus());
                assertFalse(menu.isInTouchMode());
                assertInputAdmitted(menu);
                Object activityRoot = ReflectionHelpers.callInstanceMethod(window, "getViewRootImpl");
                assertNotNull(activityRoot);
                assertNotNull(window.getWindowToken());

                View opener = window.findFocus();
                assertSame(menu, opener);
                setAnimatorScale.invoke(null, 1f);
                assertEquals(1f, ValueAnimator.getDurationScale(), 0f);
                assertTrue(opener.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                var backDialog = ShadowDialog.getLatestDialog();
                assertNotNull(backDialog);
                assertTrue(backDialog.isShowing());
                assertNotNull(backDialog.getWindow());
                View backDecor = backDialog.getWindow().getDecorView();
                awaitCompact(backDecor, () -> {
                    Object parent = backDecor.getParent();
                    return backDecor.isAttachedToWindow() && backDecor.isShown() && parent != null &&
                        parent == ReflectionHelpers.callInstanceMethod(backDecor, "getViewRootImpl") ? Boolean.TRUE : null;
                }, "Back menu attached to its actual ViewRoot");
                Object backRoot = backDecor.getParent();
                assertNotNull(backRoot);
                assertSame(backRoot, ReflectionHelpers.callInstanceMethod(backDecor, "getViewRootImpl"));
                assertNotSame(activityRoot, backRoot);
                assertNotNull(window.getWindowToken());
                assertNotNull(backDecor.getWindowToken());
                assertNotSame(window.getWindowToken(), backDecor.getWindowToken());
                detail.windowFocusChanged(false);
                org.robolectric.shadows.ShadowViewRootImpl backShadow = org.robolectric.shadow.api.Shadow.extract(backRoot);
                backShadow.callDispatchResized();
                backShadow.callWindowFocusChanged(true);
                settleCompact(backDecor);
                assertTrue(backDecor.hasWindowFocus());
                assertFalse(activity.hasWindowFocus());
                assertFalse(window.hasWindowFocus());
                NativeSettingsRow backLogs = (NativeSettingsRow) awaitCompact(backDecor, () -> find(backDecor, view ->
                    view instanceof NativeSettingsRow row && "Logs".contentEquals(row.getTitleView().getText()) &&
                        view.isAttachedToWindow() && view.isShown() && view.isEnabled() && view.isClickable()),
                    "enabled Logs row in the predictive Back menu");
                var surface = (smallthingz.ui.components.NativeFloatingPanelSurface) awaitCompact(backDecor, () ->
                    find(backDecor, view -> view instanceof smallthingz.ui.components.NativeFloatingPanelSurface &&
                        view.isAttachedToWindow() && view.isShown()), "actual forPanel surface in the menu dialog");
                assertSame("The actual moving surface owns this menu row", backLogs, find(surface, view -> view == backLogs));
                awaitCompact(backDecor, () -> {
                    var bounds = new Rect();
                    var viewport = new Rect();
                    return surface.getWidth() > 0 && surface.getHeight() > 0 && surface.getTranslationX() == 0f &&
                        surface.getTranslationY() == 0f && surface.getAlpha() == 1f && surface.getGlobalVisibleRect(bounds) &&
                        bounds.width() == surface.getWidth() && bounds.height() == surface.getHeight() &&
                        backDecor.getGlobalVisibleRect(viewport) && viewport.contains(bounds) ? Boolean.TRUE : null;
                }, "fully settled scale-one menu entry");
                for (int step = 0; step < 24 && backDecor.findFocus() != backLogs; step++) {
                    dispatchPluginMenuDialogKey(backDecor, backRoot, window, KeyEvent.KEYCODE_TAB, 0);
                }
                assertFocusedPluginMenuRow(backDecor, backLogs, window);
                assertBaselinePose(surface);
                assertEquals(1f, ValueAnimator.getDurationScale(), 0f);

                var gesture = registeredPluginMenuBack(backDialog, backDecor, backRoot, activity, window);
                gesture.onBackStarted(new android.window.BackEvent(0f, 40f, 0f, android.window.BackEvent.EDGE_LEFT));
                gesture.onBackProgressed(new android.window.BackEvent(0f, 40f, .7f, android.window.BackEvent.EDGE_LEFT));
                assertPluginMenuBackPose(surface, .7f);
                assertPluginMenuBackOwnership(backDialog, backDecor, backRoot, activity, backLogs);
                assertSame(opener, find(window, fixtureMenu));

                detail.pause().stop();
                assertEquals(androidx.lifecycle.Lifecycle.State.CREATED, activity.getLifecycle().getCurrentState());
                assertFalse(activity.isFinishing());
                assertFalse(activity.isDestroyed());
                assertSame(backDialog, ShadowDialog.getLatestDialog());
                assertSame(backDecor, backDialog.getWindow().getDecorView());
                assertTrue(backDialog.isShowing() && backDecor.isAttachedToWindow() && backDecor.isShown());
                assertSame(backRoot, backDecor.getParent());
                assertSame(backRoot, ReflectionHelpers.callInstanceMethod(backDecor, "getViewRootImpl"));
                assertSame(activityRoot, ReflectionHelpers.callInstanceMethod(window, "getViewRootImpl"));
                assertSame(backDecor, surface.getRootView());
                assertSame(backDecor, backLogs.getRootView());
                backShadow.callWindowFocusChanged(false);
                awaitCompact(backDecor, () -> activity.getLifecycle().getCurrentState() ==
                    androidx.lifecycle.Lifecycle.State.CREATED && !activity.isFinishing() && !activity.isDestroyed() &&
                    ShadowDialog.getLatestDialog() == backDialog && backDialog.isShowing() &&
                    backDialog.getWindow().getDecorView() == backDecor && backDecor.isAttachedToWindow() &&
                    backDecor.isShown() && backDecor.getParent() == backRoot &&
                    ReflectionHelpers.callInstanceMethod(backDecor, "getViewRootImpl") == backRoot &&
                    ReflectionHelpers.callInstanceMethod(window, "getViewRootImpl") == activityRoot &&
                    surface.getRootView() == backDecor && backLogs.getRootView() == backDecor &&
                    !backDecor.hasWindowFocus() && !backLogs.hasWindowFocus() &&
                    !activity.hasWindowFocus() && !window.hasWindowFocus() ? Boolean.TRUE : null,
                    "stopped retained menu receives window focus loss on its actual root");
                assertFalse(backDecor.hasWindowFocus());
                assertFalse(backLogs.hasWindowFocus());
                assertFalse(activity.hasWindowFocus());
                assertFalse(window.hasWindowFocus());
                assertPluginMenuBackPose(surface, .7f);

                // Deliver the controlled terminal through the registration captured before host stop.
                gesture.onBackCancelled();
                assertPluginMenuBackPose(surface, .7f);
                for (int frame = 0; frame < 16; frame++) {
                    ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(16));
                    assertEquals(androidx.lifecycle.Lifecycle.State.CREATED, activity.getLifecycle().getCurrentState());
                    assertFalse(activity.isFinishing());
                    assertFalse(activity.isDestroyed());
                    assertSame(backDialog, ShadowDialog.getLatestDialog());
                    assertSame(backDecor, backDialog.getWindow().getDecorView());
                    assertTrue(backDialog.isShowing() && backDecor.isAttachedToWindow() && backDecor.isShown());
                    assertSame(backRoot, backDecor.getParent());
                    assertSame(backRoot, ReflectionHelpers.callInstanceMethod(backDecor, "getViewRootImpl"));
                    assertSame(backDecor, surface.getRootView());
                    assertSame(backLogs, find(surface, view -> view == backLogs));
                    assertTrue(backLogs.isAttachedToWindow() && backLogs.isShown());
                    assertFalse(backDecor.hasWindowFocus());
                    assertFalse(activity.hasWindowFocus());
                    assertFalse(window.hasWindowFocus());
                    assertPluginMenuBackPose(surface, .7f);
                    assertNotNull("Stopped Detail retains its menu route", find(window, fixtureMenu));
                    EditText stoppedRate = numberField(window, "Rate");
                    assertNotNull("Stopped Detail retains its actual editor", stoppedRate);
                    assertTrue(stoppedRate.isAttachedToWindow() && stoppedRate.isShown());
                }

                detail.restart();
                assertEquals(androidx.lifecycle.Lifecycle.State.STARTED, activity.getLifecycle().getCurrentState());
                detail.resume().windowFocusChanged(false);
                assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());
                assertSame(window, activity.getWindow().getDecorView());
                assertSame(activityRoot, ReflectionHelpers.callInstanceMethod(window, "getViewRootImpl"));
                assertSame(backDialog, ShadowDialog.getLatestDialog());
                assertSame(backDecor, backDialog.getWindow().getDecorView());
                assertTrue(backDialog.isShowing() && backDecor.isAttachedToWindow() && backDecor.isShown());
                assertSame(backRoot, backDecor.getParent());
                assertSame(backRoot, ReflectionHelpers.callInstanceMethod(backDecor, "getViewRootImpl"));
                backShadow.callDispatchResized();
                backShadow.callWindowFocusChanged(true);
                awaitCompact(backDecor, () -> Math.abs(surface.getTranslationY()) < .001f &&
                    Math.abs(surface.getAlpha() - 1f) < .001f ? Boolean.TRUE : null,
                    "retained menu cancellation returns to baseline after host restart");
                assertBaselinePose(surface);
                assertSame(backDecor, surface.getRootView());
                assertSame(backLogs, find(surface, view -> view == backLogs));
                // Window focus delivery does not promise restoration of the previously selected row.
                for (int step = 0; step < 24; step++) {
                    dispatchPluginMenuDialogKey(backDecor, backRoot, window, KeyEvent.KEYCODE_TAB, 0);
                    if (backDecor.findFocus() == backLogs) break;
                }
                assertFocusedPluginMenuRow(backDecor, backLogs, window);
                assertPluginMenuBackOwnership(backDialog, backDecor, backRoot, activity, backLogs);
                captureFrame(backDecor, "plugin-menu-after-host-restart");
                View currentMenu = awaitCompact(window, () -> find(window, fixtureMenu),
                    "current installed Detail menu after host restart");
                boolean originalOpenerAvailable = opener.isAttachedToWindow() && opener.isShown();
                if (originalOpenerAvailable) {
                    assertSame("The retained original opener is still the current menu", opener, currentMenu);
                } else {
                    assertNotSame("Activity rendering replaced the original opener", opener, currentMenu);
                }

                var commit = registeredPluginMenuBack(backDialog, backDecor, backRoot, activity, window);
                commit.onBackStarted(new android.window.BackEvent(0f, 40f, 0f, android.window.BackEvent.EDGE_LEFT));
                commit.onBackProgressed(new android.window.BackEvent(0f, 40f, .6f, android.window.BackEvent.EDGE_LEFT));
                assertPluginMenuBackPose(surface, .6f);
                assertPluginMenuBackOwnership(backDialog, backDecor, backRoot, activity, backLogs);
                commit.onBackInvoked();
                assertTrue("A fresh partial-progress commit retains the dialog until its normal continuation", backDialog.isShowing());
                awaitCompact(window, () -> !backDialog.isShowing() && !backDecor.isAttachedToWindow()
                    ? Boolean.TRUE : null, "fresh registered Back detaches the retained menu after host restart");
                detail.windowFocusChanged(true);
                settleCompact(window);
                View restoredFocus = window.findFocus();
                assertNotNull("Dismissal leaves a current Activity focus owner", restoredFocus);
                assertSame(window, restoredFocus.getRootView());
                assertTrue(restoredFocus.isAttachedToWindow() && restoredFocus.isShown() && restoredFocus.isEnabled());
                assertFalse(restoredFocus.isInTouchMode());
                assertTrue(restoredFocus.isFocused() && restoredFocus.hasWindowFocus());
                assertTrue(activity.hasWindowFocus() && window.hasWindowFocus());
                View restoredMenu = find(window, fixtureMenu);
                assertNotNull("The installed Detail route remains current after dismissal", restoredMenu);
                assertInputAdmitted(restoredMenu);
                if (originalOpenerAvailable) {
                    assertTrue(opener.isAttachedToWindow() && opener.isShown());
                    assertSame("Dialog Back restores its available original opener", opener, restoredFocus);
                    assertSame(opener, restoredMenu);
                    assertInputAdmitted(opener);
                }
                assertFalse(activity.isFinishing());
                assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());
                assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
                var current = store.get(CONFIGURE_ID);
                assertNotNull(current);
                assertEquals(installed.getInstallationId(), current.getInstallationId());
                assertFalse(current.getEnabled());
                detail.pause().stop().destroy();
                assertTrue(activity.isDestroyed());
                assertTrue(worker.awaitTermination(8, TimeUnit.SECONDS));
            }
            assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
            var current = store.get(CONFIGURE_ID);
            assertNotNull(current);
            assertEquals(installed.getInstallationId(), current.getInstallationId());
            assertFalse(current.getEnabled());
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w380dp-h297dp-land-mdpi")
    public void installedPluginMenuSpaceAndRegisteredDialogBackKeepOwnership() throws Exception {
        RuntimeEnvironment.setFontScale(2f);
        Application app = RuntimeEnvironment.getApplication();
        assertEquals(ControlApplication.class, app.getClass());
        assertEquals(app.getPackageName(), Application.getProcessName());
        Path sandbox = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
        assertTrue(app.getDataDir().toPath().toRealPath().startsWith(sandbox));
        assertClassOrigin(ControlApplication.class, "control.apps.expectedClasses");
        assertClassOrigin(PluginInputs.class, "control.apps.expectedPluginClasses");
        assertClassOrigin(PluginDetailModel.class, "control.apps.expectedModelClasses");
        assertClassOrigin(PluginDetailActivity.class, "control.apps.expectedDetailClasses");
        for (String name : List.of("app.smallthingz.injector.InlinePluginEditor", "app.smallthingz.injector.PluginInputPanelKt")) {
            assertClassOrigin(Class.forName(name), "control.apps.expectedPanelClasses");
        }
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        keyguard.setIsDeviceLocked(false);
        keyguard.setKeyguardLocked(false);
        PhoneTheme.INSTANCE.select(app, NativeThemeMode.DARK);
        assertTrue(LocalApps.INSTANCE.isEnabled(app));

        var store = new PluginStore(app);
        var runtime = new PluginRuntime(app);
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        boolean wasInTouchMode = ShadowWindowManagerGlobal.getInTouchMode();
        boolean wasFramePaused = ShadowChoreographer.isPaused();
        Duration oldFrameDelay = ShadowChoreographer.getFrameDelay();
        float oldAnimatorScale = ValueAnimator.getDurationScale();
        var setAnimatorScale = ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
        setAnimatorScale.setAccessible(true);
        var ownedWorkers = new ArrayList<ExecutorService>();
        var installed = store.install(new ByteArrayInputStream(configureArchive()), false);
        try (AutoCloseable fixtureDirectories = () -> releaseFixtureDirectories(app, sandbox, installed);
                AutoCloseable drainOwnedWork = () -> {
                    for (var worker : ownedWorkers) assertTrue("Closed detail worker terminates",
                        worker.awaitTermination(8, TimeUnit.SECONDS));
                    assertTrue("Menu interaction creates no runtime receipt", runtime.listReceipts(CONFIGURE_ID).isEmpty());
                };
                AutoCloseable restoreInput = () -> {
                    try { setAnimatorScale.invoke(null, oldAnimatorScale); }
                    finally {
                        ShadowChoreographer.setFrameDelay(oldFrameDelay);
                        ShadowChoreographer.setPaused(wasFramePaused);
                        instrumentation.setInTouchMode(wasInTouchMode);
                    }
                }) {
            assertFalse(installed.getEnabled());
            assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
            instrumentation.setInTouchMode(false);
            ShadowChoreographer.setPaused(false);
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
            setAnimatorScale.invoke(null, 0f);
            try (var restoreBackMetadata = representInstalledPluginMenuBackMetadata(app);
                    var home = Robolectric.buildActivity(PluginEntryActivity.class, PluginHost.INSTANCE.entryIntent(app));
                    var detail = buildInstalledConfigure(app, home.setup().visible().windowFocusChanged(true))) {
                detail.setup().visible().windowFocusChanged(true);
                var activity = detail.get();
                var window = activity.getWindow().getDecorView();
                var model = new androidx.lifecycle.ViewModelProvider(activity).get(PluginDetailModel.class);
                ExecutorService worker = ReflectionHelpers.getField(model, "worker");
                ownedWorkers.add(worker);
                Predicate<View> fixtureMenu = view -> {
                    if (!view.isAttachedToWindow() || !view.isShown() || !view.isEnabled() ||
                            !view.isClickable() || !view.isFocusable()) return false;
                    var node = view.createAccessibilityNodeInfo();
                    if (node == null) return false;
                    try { return node.isClickable() &&
                        (CONFIGURE_NAME + " menu").equals(String.valueOf(node.getContentDescription())); }
                    finally { node.recycle(); }
                };
                View menu = awaitCompact(window, () -> {
                    Object state = ReflectionHelpers.getField(model, "state");
                    InstalledPlugin current = ReflectionHelpers.getField(state, "installed");
                    return current != null && installed.getInstallationId().equals(current.getInstallationId()) &&
                        ReflectionHelpers.getField(state, "loading") == null ? find(window, fixtureMenu) : null;
                }, "idle installed fixture menu leaf");
                assertEquals(WIDTH, window.getWidth());
                assertEquals(COMPACT_HEIGHT, window.getHeight());
                assertEquals(2f, activity.getResources().getConfiguration().fontScale, 0f);
                enqueueWindowKey(window, KeyEvent.KEYCODE_TAB);
                settleCompact(window);
                tabToAction(window, menu);
                assertSame(menu, window.findFocus());
                assertTrue(menu.hasWindowFocus());
                assertFalse(menu.isInTouchMode());
                assertInputAdmitted(menu);
                Object activityRoot = ReflectionHelpers.callInstanceMethod(window, "getViewRootImpl");
                assertNotNull(activityRoot);
                assertNotNull(window.getWindowToken());

                assertTrue(menu.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                var spaceDialog = ShadowDialog.getLatestDialog();
                assertNotNull(spaceDialog);
                assertTrue(spaceDialog.isShowing());
                assertNotNull(spaceDialog.getWindow());
                View spaceDecor = spaceDialog.getWindow().getDecorView();
                awaitCompact(spaceDecor, () -> {
                    Object parent = spaceDecor.getParent();
                    return spaceDecor.isAttachedToWindow() && spaceDecor.isShown() && parent != null &&
                        parent == ReflectionHelpers.callInstanceMethod(spaceDecor, "getViewRootImpl") ? Boolean.TRUE : null;
                }, "Space menu attached to its actual ViewRoot");
                Object spaceRoot = spaceDecor.getParent();
                assertNotNull(spaceRoot);
                assertSame(spaceRoot, ReflectionHelpers.callInstanceMethod(spaceDecor, "getViewRootImpl"));
                assertNotSame(activityRoot, spaceRoot);
                assertNotNull(spaceDecor.getWindowToken());
                assertNotSame(window.getWindowToken(), spaceDecor.getWindowToken());
                detail.windowFocusChanged(false);
                org.robolectric.shadows.ShadowViewRootImpl spaceShadow = org.robolectric.shadow.api.Shadow.extract(spaceRoot);
                spaceShadow.callDispatchResized();
                spaceShadow.callWindowFocusChanged(true);
                settleCompact(spaceDecor);
                assertTrue(spaceDecor.hasWindowFocus());
                assertFalse(activity.hasWindowFocus());
                assertFalse(window.hasWindowFocus());
                NativeSettingsRow spaceLogs = (NativeSettingsRow) awaitCompact(spaceDecor, () -> find(spaceDecor, view ->
                    view instanceof NativeSettingsRow row && "Logs".contentEquals(row.getTitleView().getText()) &&
                        view.isAttachedToWindow() && view.isShown() && view.isEnabled() && view.isClickable()),
                    "enabled Logs row for Space");
                for (int step = 0; step < 24 && spaceDecor.findFocus() != spaceLogs; step++) {
                    dispatchPluginMenuDialogKey(spaceDecor, spaceRoot, window, KeyEvent.KEYCODE_TAB, 0);
                }
                assertFocusedPluginMenuRow(spaceDecor, spaceLogs, window);
                dispatchPluginMenuDialogKey(spaceDecor, spaceRoot, window, KeyEvent.KEYCODE_SPACE, 0);
                awaitCompact(window, () -> !spaceDialog.isShowing() && !spaceDecor.isAttachedToWindow()
                    ? Boolean.TRUE : null, "unmodified Space closes the selected Logs menu");
                detail.windowFocusChanged(true);
                Predicate<View> logsTitle = view -> view.isAttachedToWindow() && view.isShown() &&
                    (view instanceof TextView label && "Plugin logs".contentEquals(label.getText()) ||
                        view instanceof ParagraphView paragraph && "Plugin logs".equals(paragraph.getText()));
                ScrollView logs = awaitCompact(window, () -> (ScrollView) find(window, view -> view instanceof ScrollView &&
                    view.isAttachedToWindow() && view.isShown() && containsText(view, "No logs yet.")),
                    "actual Logs route selected by Space");
                awaitCompact(window, () -> {
                    var bounds = new Rect();
                    return logs.getGlobalVisibleRect(bounds) && bounds.width() == logs.getWidth() &&
                        bounds.height() == logs.getHeight() && logs.getTranslationX() == 0f && logs.getTranslationY() == 0f &&
                        logs.getAlpha() == 1f && nearestInputRoot(logs).admitsSurfaceInput(logs) && find(window, logsTitle) != null
                        ? Boolean.TRUE : null;
                }, "settled Logs after Space");
                assertInputAdmitted(logs);
                assertTrue(activity.hasWindowFocus() && window.hasWindowFocus());
                assertFalse(activity.isFinishing());
                assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());
                View back = find(window, view -> {
                    if (!view.isAttachedToWindow() || !view.isShown() || !view.isEnabled()) return false;
                    var node = view.createAccessibilityNodeInfo();
                    if (node == null) return false;
                    try { return node.isClickable() && "Back".equals(String.valueOf(node.getContentDescription())); }
                    finally { node.recycle(); }
                });
                assertNotNull("Actual Logs toolbar Back is available", back);
                assertInputAdmitted(back);
                assertTrue(back.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                View returnedMenu = awaitCompact(window, () -> {
                    View identity = find(window, fixtureMenu);
                    EditText rate = numberField(window, "Rate");
                    return (!logs.isAttachedToWindow() || logs.getVisibility() == View.GONE) && identity != null &&
                        rate != null && rate.isAttachedToWindow() && rate.isShown() && rate.isEnabled() &&
                        nearestInputRoot(rate).admitsSurfaceInput(rate) ? identity : null;
                }, "toolbar Back settles on installed Detail after Space");
                assertInputAdmitted(returnedMenu);
                assertFalse(activity.isFinishing());
                assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());

                enqueueWindowKey(window, KeyEvent.KEYCODE_TAB);
                settleCompact(window);
                tabToAction(window, returnedMenu);
                View opener = window.findFocus();
                assertSame(returnedMenu, opener);
                assertTrue(opener.isAttachedToWindow() && opener.isShown() && opener.isEnabled() && opener.hasWindowFocus());
                assertFalse(opener.isInTouchMode());
                assertInputAdmitted(opener);
                setAnimatorScale.invoke(null, 1f);
                assertEquals(1f, ValueAnimator.getDurationScale(), 0f);
                assertTrue(opener.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                var backDialog = ShadowDialog.getLatestDialog();
                assertNotNull(backDialog);
                assertNotSame(spaceDialog, backDialog);
                assertTrue(backDialog.isShowing());
                assertNotNull(backDialog.getWindow());
                View backDecor = backDialog.getWindow().getDecorView();
                awaitCompact(backDecor, () -> {
                    Object parent = backDecor.getParent();
                    return backDecor.isAttachedToWindow() && backDecor.isShown() && parent != null &&
                        parent == ReflectionHelpers.callInstanceMethod(backDecor, "getViewRootImpl") ? Boolean.TRUE : null;
                }, "Back menu attached to its actual ViewRoot");
                Object backRoot = backDecor.getParent();
                assertNotNull(backRoot);
                assertSame(backRoot, ReflectionHelpers.callInstanceMethod(backDecor, "getViewRootImpl"));
                assertNotSame(activityRoot, backRoot);
                assertNotNull(window.getWindowToken());
                assertNotNull(backDecor.getWindowToken());
                assertNotSame(window.getWindowToken(), backDecor.getWindowToken());
                detail.windowFocusChanged(false);
                org.robolectric.shadows.ShadowViewRootImpl backShadow = org.robolectric.shadow.api.Shadow.extract(backRoot);
                backShadow.callDispatchResized();
                backShadow.callWindowFocusChanged(true);
                settleCompact(backDecor);
                assertTrue(backDecor.hasWindowFocus());
                assertFalse(activity.hasWindowFocus());
                assertFalse(window.hasWindowFocus());
                NativeSettingsRow backLogs = (NativeSettingsRow) awaitCompact(backDecor, () -> find(backDecor, view ->
                    view instanceof NativeSettingsRow row && "Logs".contentEquals(row.getTitleView().getText()) &&
                        view.isAttachedToWindow() && view.isShown() && view.isEnabled() && view.isClickable()),
                    "enabled Logs row in the predictive Back menu");
                var surface = (smallthingz.ui.components.NativeFloatingPanelSurface) awaitCompact(backDecor, () ->
                    find(backDecor, view -> view instanceof smallthingz.ui.components.NativeFloatingPanelSurface &&
                        view.isAttachedToWindow() && view.isShown()), "actual forPanel surface in the menu dialog");
                assertSame("The actual moving surface owns this menu row", backLogs, find(surface, view -> view == backLogs));
                awaitCompact(backDecor, () -> {
                    var bounds = new Rect();
                    var viewport = new Rect();
                    return surface.getWidth() > 0 && surface.getHeight() > 0 && surface.getTranslationX() == 0f &&
                        surface.getTranslationY() == 0f && surface.getAlpha() == 1f && surface.getGlobalVisibleRect(bounds) &&
                        bounds.width() == surface.getWidth() && bounds.height() == surface.getHeight() &&
                        backDecor.getGlobalVisibleRect(viewport) && viewport.contains(bounds) ? Boolean.TRUE : null;
                }, "fully settled scale-one menu entry");
                for (int step = 0; step < 24 && backDecor.findFocus() != backLogs; step++) {
                    dispatchPluginMenuDialogKey(backDecor, backRoot, window, KeyEvent.KEYCODE_TAB, 0);
                }
                assertFocusedPluginMenuRow(backDecor, backLogs, window);
                assertBaselinePose(surface);
                assertEquals(1f, ValueAnimator.getDurationScale(), 0f);

                var gesture = registeredPluginMenuBack(backDialog, backDecor, backRoot, activity, window);
                gesture.onBackStarted(new android.window.BackEvent(0f, 40f, 0f, android.window.BackEvent.EDGE_LEFT));
                gesture.onBackProgressed(new android.window.BackEvent(0f, 40f, .7f, android.window.BackEvent.EDGE_LEFT));
                assertPluginMenuBackPose(surface, .7f);
                assertPluginMenuBackOwnership(backDialog, backDecor, backRoot, activity, backLogs);
                assertSame(opener, find(window, fixtureMenu));
                float forwardY = surface.getTranslationY();
                float forwardAlpha = surface.getAlpha();
                gesture.onBackProgressed(new android.window.BackEvent(0f, 40f, .3f, android.window.BackEvent.EDGE_LEFT));
                assertPluginMenuBackPose(surface, .3f);
                assertTrue("Reversing progress moves the same surface toward rest", surface.getTranslationY() > forwardY);
                assertTrue(surface.getAlpha() > forwardAlpha);
                assertPluginMenuBackOwnership(backDialog, backDecor, backRoot, activity, backLogs);
                assertSame(opener, find(window, fixtureMenu));

                float releaseY = surface.getTranslationY();
                float releaseAlpha = surface.getAlpha();
                PluginMenuCancelTrace cancelTrace = null;
                Throwable cancelTraceSetupFailure = null;
                try {
                    cancelTrace = new PluginMenuCancelTrace(releaseY, releaseAlpha);
                } catch (Throwable diagnosticFailure) {
                    cancelTraceSetupFailure = diagnosticFailure;
                }
                var choreographer = Choreographer.getInstance();
                class CancelObserver implements Choreographer.FrameCallback {
                    boolean active = true;
                    int observations;
                    long frameNanos;
                    float y;
                    float alpha;
                    boolean owned;
                    boolean captured;
                    Throwable failure;

                    @Override public void doFrame(long frameTimeNanos) {
                        if (!active || captured || failure != null || observations >= 16) return;
                        try {
                            observations++;
                            frameNanos = frameTimeNanos;
                            y = surface.getTranslationY();
                            alpha = surface.getAlpha();
                            if (releaseY < y && y < 0f && releaseAlpha < alpha && alpha < 1f) {
                                owned = backDialog.isShowing() && backDialog.getWindow().getDecorView() == backDecor &&
                                    backDecor.isAttachedToWindow() && backDecor.isShown() && backDecor.getParent() == backRoot &&
                                    surface.getRootView() == backDecor && backDecor.findFocus() == backLogs &&
                                    backLogs.getRootView() == backDecor && backLogs.isAttachedToWindow() &&
                                    backLogs.isShown() && backLogs.isFocused() && backLogs.hasWindowFocus() &&
                                    backDecor.hasWindowFocus() && !activity.hasWindowFocus() && !window.hasWindowFocus() &&
                                    !activity.isFinishing() && activity.getLifecycle().getCurrentState() ==
                                        androidx.lifecycle.Lifecycle.State.RESUMED;
                                captureFrame(backDecor, "plugin-menu-back-cancel-interior");
                                captured = true;
                            } else if (observations < 16) {
                                choreographer.postFrameCallback(this);
                            }
                        } catch (Throwable callbackFailure) {
                            failure = callbackFailure;
                        }
                    }
                }
                var observer = new CancelObserver();
                try {
                    gesture.onBackCancelled();
                    choreographer.postFrameCallback(observer);
                    if (cancelTrace != null) cancelTrace.sample("postCancel", 0, surface, 0f, 0f);
                    assertPluginMenuBackPose(surface, .3f);
                    assertPluginMenuBackOwnership(backDialog, backDecor, backRoot, activity, backLogs);
                    if (cancelTrace != null) cancelTrace.sample("preIdle", 1, surface, 0f, 0f);
                    // The first normal callback may establish the clock at the unchanged release pose.
                    for (int frame = 0; frame < 16; frame++) {
                        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(16));
                        if (frame == 0 && cancelTrace != null) cancelTrace.sample("postIdleBeforeOwnership", 1, surface, 0f, 0f);
                        assertPluginMenuBackOwnership(backDialog, backDecor, backRoot, activity, backLogs);
                        if (frame == 0 && cancelTrace != null) cancelTrace.sample("postOwnershipBeforeFind", 1, surface, 0f, 0f);
                        assertSame(opener, find(window, fixtureMenu));
                        float returningY = surface.getTranslationY();
                        float returningAlpha = surface.getAlpha();
                        if (cancelTrace != null) cancelTrace.sample("postIdle", frame + 1, null, returningY, returningAlpha);
                        if (observer.captured || observer.failure != null || observer.observations == 16) break;
                    }
                    try {
                        if (observer.failure != null) throw new AssertionError("Reading or capturing a cancellation frame", observer.failure);
                        assertTrue("Expected an owned interior cancellation frame after " + observer.observations +
                            " observations, last frameNanos=" + observer.frameNanos + " y=" + observer.y +
                            " alpha=" + observer.alpha + " owned=" + observer.owned, observer.captured && observer.owned);
                    } catch (AssertionError failure) {
                        if (cancelTraceSetupFailure != null) suppressPluginMenuCancelDiagnostic(failure, cancelTraceSetupFailure);
                        if (cancelTrace != null) cancelTrace.attachTo(failure);
                        throw failure;
                    }
                } finally {
                    observer.active = false;
                    choreographer.removeFrameCallback(observer);
                }
                awaitCompact(backDecor, () -> Math.abs(surface.getTranslationY()) < .001f &&
                    Math.abs(surface.getAlpha() - 1f) < .001f ? Boolean.TRUE : null,
                    "cancelled menu returns to its baseline without dismissal");
                assertBaselinePose(surface);
                assertPluginMenuBackOwnership(backDialog, backDecor, backRoot, activity, backLogs);
                assertFocusedPluginMenuRow(backDecor, backLogs, window);
                assertSame(opener, find(window, fixtureMenu));

                var commit = registeredPluginMenuBack(backDialog, backDecor, backRoot, activity, window);
                commit.onBackStarted(new android.window.BackEvent(0f, 40f, 0f, android.window.BackEvent.EDGE_LEFT));
                commit.onBackProgressed(new android.window.BackEvent(0f, 40f, .6f, android.window.BackEvent.EDGE_LEFT));
                assertPluginMenuBackPose(surface, .6f);
                assertPluginMenuBackOwnership(backDialog, backDecor, backRoot, activity, backLogs);
                commit.onBackInvoked();
                assertTrue("A partial-progress commit retains the dialog until its normal continuation", backDialog.isShowing());
                awaitCompact(window, () -> !backDialog.isShowing() && !backDecor.isAttachedToWindow()
                    ? Boolean.TRUE : null, "registered dialog Back commits and detaches its window");
                detail.windowFocusChanged(true);
                settleCompact(window);
                assertTrue(opener.isAttachedToWindow() && opener.isShown() && opener.isEnabled());
                assertFalse(opener.isInTouchMode());
                assertSame("Dialog Back restores the exact captured opener", opener, window.findFocus());
                assertTrue(opener.isFocused() && opener.hasWindowFocus() && activity.hasWindowFocus());
                assertSame(opener, find(window, fixtureMenu));
                assertInputAdmitted(opener);
                assertFalse(activity.isFinishing());
                assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());
                assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
                var current = store.get(CONFIGURE_ID);
                assertNotNull(current);
                assertEquals(installed.getInstallationId(), current.getInstallationId());
                assertFalse(current.getEnabled());
                detail.pause().stop().destroy();
                assertTrue(activity.isDestroyed());
                assertTrue(worker.awaitTermination(8, TimeUnit.SECONDS));
            }
            assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
            var current = store.get(CONFIGURE_ID);
            assertNotNull(current);
            assertEquals(installed.getInstallationId(), current.getInstallationId());
            assertFalse(current.getEnabled());
        }
    }

    private static final class PluginMenuCancelTrace {
        private final StringBuilder values = new StringBuilder("Dialog predictive Back cancellation");
        private final List<Throwable> readFailures = new ArrayList<>();

        PluginMenuCancelTrace(float releaseY, float releaseAlpha) {
            values.append("\nrelease y=").append(releaseY).append(" alpha=").append(releaseAlpha);
        }

        void sample(String stage, int frame, View surface, float returningY, float returningAlpha) {
            try {
                Long uptime = read(SystemClock::uptimeMillis);
                Float y = surface == null ? Float.valueOf(returningY) : read(surface::getTranslationY);
                Float alpha = surface == null ? Float.valueOf(returningAlpha) : read(surface::getAlpha);
                Float scale = read(ValueAnimator::getDurationScale);
                Boolean enabled = read(ValueAnimator::areAnimatorsEnabled);
                Float effectiveScale = null;
                if (Boolean.FALSE.equals(enabled)) {
                    effectiveScale = 0f;
                } else if (enabled != null && scale != null) {
                    effectiveScale = Float.isFinite(scale) && scale >= 0f ? scale : 1f;
                }
                values.append('\n').append(stage).append(" frame=").append(frame)
                    .append(" uptimeMillis=").append(uptime)
                    .append(" y=").append(y).append(" alpha=").append(alpha)
                    .append(" durationScale=").append(scale).append(" animatorsEnabled=").append(enabled)
                    .append(" impliedEffectiveScale=").append(effectiveScale);
            } catch (Throwable diagnosticFailure) {
                rememberFailure(diagnosticFailure);
            }
        }

        private <T> T read(Supplier<T> read) {
            try {
                return read.get();
            } catch (Throwable diagnosticFailure) {
                rememberFailure(diagnosticFailure);
                return null;
            }
        }

        private void rememberFailure(Throwable diagnosticFailure) {
            try {
                readFailures.add(diagnosticFailure);
            } catch (Throwable ignored) {
                // A diagnostic buffer failure must not interrupt the gesture.
            }
        }

        void attachTo(AssertionError failure) {
            try {
                for (Throwable readFailure : readFailures) {
                    suppressPluginMenuCancelDiagnostic(failure, readFailure);
                }
                suppressPluginMenuCancelDiagnostic(failure, new AssertionError(values.toString()));
            } catch (Throwable diagnosticFailure) {
                suppressPluginMenuCancelDiagnostic(failure, diagnosticFailure);
            }
        }
    }

    private static void suppressPluginMenuCancelDiagnostic(AssertionError failure, Throwable diagnosticFailure) {
        try {
            if (diagnosticFailure != failure) failure.addSuppressed(diagnosticFailure);
        } catch (Throwable ignored) {
            // Preserve the original assertion even if attaching diagnostics fails.
        }
    }

    private static AutoCloseable representInstalledPluginMenuBackMetadata(Application app) throws Exception {
        ApplicationInfo info = app.getApplicationInfo();
        assertEquals(36, Build.VERSION.SDK_INT);
        assertEquals(37, info.targetSdkVersion);

        var config = new Properties();
        try (var stream = ControlNativePluginsEntryHostTest.class
                .getResourceAsStream("/com/android/tools/test_config.properties")) {
            assertNotNull("The host classpath supplies test_config.properties", stream);
            config.load(stream);
        }
        String manifestPath = config.getProperty("android_merged_manifest");
        assertNotNull("The selected host config supplies the merged manifest", manifestPath);
        var factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var manifest = factory.newDocumentBuilder().parse(Path.of(manifestPath).toFile()).getDocumentElement();
        assertEquals(app.getPackageName(), manifest.getAttribute("package"));
        var applications = manifest.getElementsByTagName("application");
        assertEquals(1, applications.getLength());
        var application = (Element) applications.item(0);
        String android = "http://schemas.android.com/apk/res/android";
        String callbackAttribute = "enableOnBackInvokedCallback";
        assertEquals("The merged application explicitly enables predictive Back", "true",
            application.getAttributeNS(android, callbackAttribute));
        var activities = application.getElementsByTagName("activity");
        for (var activityClass : List.of(PluginEntryActivity.class, PluginDetailActivity.class)) {
            String name = activityClass.getName();
            int declarations = 0;
            for (int index = 0; index < activities.getLength(); index++) {
                var activity = (Element) activities.item(index);
                if (!name.equals(activity.getAttributeNS(android, "name"))) continue;
                declarations++;
                if (activity.hasAttributeNS(android, callbackAttribute)) {
                    assertEquals(name + " enables predictive Back when it overrides the application", "true",
                        activity.getAttributeNS(android, callbackAttribute));
                }
            }
            assertEquals("The merged manifest declares " + name, 1, declarations);
        }

        // Represent the installed application metadata when Robolectric's legacy parser omits it.
        boolean original = (Boolean) ApplicationInfo.class.getMethod("isOnBackInvokedCallbackEnabled").invoke(info);
        if (original) return () -> {};
        var setter = ApplicationInfo.class.getMethod("setEnableOnBackInvokedCallback", boolean.class);
        AutoCloseable restore = () -> setter.invoke(info, original);
        try {
            setter.invoke(info, true);
        } catch (ReflectiveOperationException | RuntimeException | Error failure) {
            try (restore) {
                throw failure;
            }
        }
        return restore;
    }

    private static android.window.OnBackAnimationCallback registeredPluginMenuBack(android.app.Dialog dialog,
            View decor, Object expectedRoot, PluginDetailActivity activity, View activityWindow) {
        assertSame("The registered Back belongs to the actual dialog root", expectedRoot, decor.getParent());
        assertSame(expectedRoot, ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl"));
        assertNotSame(ReflectionHelpers.callInstanceMethod(activityWindow, "getViewRootImpl"), expectedRoot);
        assertTrue(decor.hasWindowFocus());
        assertFalse(activityWindow.hasWindowFocus());
        Object dispatcher = ReflectionHelpers.callInstanceMethod(expectedRoot, "getOnBackInvokedDispatcher");
        assertNotNull(dispatcher);
        Object top = ReflectionHelpers.callInstanceMethod(dispatcher, "getTopCallback");
        try {
            assertTrue("The current dialog registration supports predictive Back", top instanceof android.window.OnBackAnimationCallback);
        } catch (AssertionError failure) {
            try {
                diagnosePluginMenuBackRegistration(failure, dialog, activity, activityWindow, dispatcher, top);
            } catch (Throwable diagnosticFailure) {
                if (diagnosticFailure != failure) failure.addSuppressed(diagnosticFailure);
            }
            throw failure;
        }
        assertSame("The captured registration is still the actual top callback", top,
            ReflectionHelpers.callInstanceMethod(dispatcher, "getTopCallback"));
        return (android.window.OnBackAnimationCallback) top;
    }

    private static void diagnosePluginMenuBackRegistration(AssertionError failure, android.app.Dialog dialog,
            PluginDetailActivity activity, View activityWindow, Object rootDispatcher, Object top) {
        var values = new StringBuilder("Dialog predictive Back registration");
        appendPluginMenuBackRead(values, failure, "ViewRoot.topCallback", () -> top);
        appendPluginMenuBackRead(values, failure, "dialog.ViewRoot.dispatcher", () -> rootDispatcher);
        Object dialogDispatcher = appendPluginMenuBackRead(values, failure, "dialog.dispatcher",
            () -> publicBackDispatcher(dialog));
        Object dialogWindowDispatcher = appendPluginMenuBackRead(values, failure, "dialog.window.dispatcher",
            () -> publicBackDispatcher(dialog.getWindow()));
        Object activityDispatcher = appendPluginMenuBackRead(values, failure, "activity.dispatcher",
            () -> publicBackDispatcher(activity));
        Object activityWindowDispatcher = appendPluginMenuBackRead(values, failure, "activity.window.dispatcher",
            () -> publicBackDispatcher(activity.getWindow()));
        Object activityRootDispatcher = appendPluginMenuBackRead(values, failure, "activity.ViewRoot.dispatcher",
            () -> publicBackDispatcher(activityWindow.getParent()));
        values.append("\ndialog.dispatcher == activity.dispatcher: ")
            .append(samePluginMenuBackDispatcher(dialogDispatcher, activityDispatcher));
        values.append("\ndialog.window.dispatcher == activity.window.dispatcher: ")
            .append(samePluginMenuBackDispatcher(dialogWindowDispatcher, activityWindowDispatcher));
        values.append("\ndialog.ViewRoot.dispatcher == activity.ViewRoot.dispatcher: ")
            .append(samePluginMenuBackDispatcher(rootDispatcher, activityRootDispatcher));

        values.append("\ndialog.dispatcher == dialog.window.dispatcher: ")
            .append(samePluginMenuBackDispatcher(dialogDispatcher, dialogWindowDispatcher));
        values.append("\ndialog.window.dispatcher == dialog.ViewRoot.dispatcher: ")
            .append(samePluginMenuBackDispatcher(dialogWindowDispatcher, rootDispatcher));
        values.append("\ndialog.dispatcher == dialog.ViewRoot.dispatcher: ")
            .append(samePluginMenuBackDispatcher(dialogDispatcher, rootDispatcher));

        values.append("\ndialog.class=").append(dialog.getClass().getName());
        if (dialog instanceof androidx.activity.ComponentDialog componentDialog) {
            appendPluginMenuBackRead(values, failure, "ComponentDialog.lifecycle.state",
                () -> componentDialog.getLifecycle().getCurrentState());
            appendPluginMenuBackRead(values, failure, "ComponentDialog.onBackPressedDispatcher.hasEnabledCallbacks",
                () -> componentDialog.getOnBackPressedDispatcher().hasEnabledCallbacks());
        }

        var context = appendPluginMenuBackRead(values, failure, "dialog.context", dialog::getContext);
        var baseContext = appendPluginMenuBackRead(values, failure, "dialog.baseContext",
            () -> context instanceof android.content.ContextWrapper wrapper ? wrapper.getBaseContext() : null);
        appendPluginMenuBackContext(values, failure, "dialog.context", context);
        appendPluginMenuBackContext(values, failure, "dialog.baseContext", baseContext);
        appendPluginMenuBackRead(values, failure, "dialog.ViewRoot.dispatcher.isOnBackInvokedCallbackEnabled()",
            () -> rootDispatcher.getClass().getMethod("isOnBackInvokedCallbackEnabled").invoke(rootDispatcher));
        appendPluginMenuBackRead(values, failure, "dialog.ViewRoot.dispatcher.isOnBackInvokedCallbackEnabled(dialog.context)",
            () -> rootDispatcher.getClass().getMethod("isOnBackInvokedCallbackEnabled", android.content.Context.class)
                .invoke(null, java.util.Objects.requireNonNull(context, "dialog.context")));
        failure.addSuppressed(new AssertionError(values.toString()));
    }

    private static Object publicBackDispatcher(Object owner) throws ReflectiveOperationException {
        return owner.getClass().getMethod("getOnBackInvokedDispatcher").invoke(owner);
    }

    private static String samePluginMenuBackDispatcher(Object first, Object second) {
        return first == null || second == null ? "unavailable" : Boolean.toString(first == second);
    }

    private static void appendPluginMenuBackContext(StringBuilder values, AssertionError failure, String label,
            android.content.Context context) {
        if (context == null) return;
        appendPluginMenuBackRead(values, failure, label + ".package", context::getPackageName);
        var appInfo = appendPluginMenuBackRead(values, failure, label + ".applicationInfo", context::getApplicationInfo);
        if (appInfo == null) return;
        appendPluginMenuBackRead(values, failure, label + ".targetSdkVersion", () -> appInfo.targetSdkVersion);
        appendPluginMenuBackRead(values, failure, label + ".applicationInfo.isOnBackInvokedCallbackEnabled",
            () -> appInfo.getClass().getMethod("isOnBackInvokedCallbackEnabled").invoke(appInfo));
    }

    @FunctionalInterface
    private interface PluginMenuBackRead<T> {
        T get() throws ReflectiveOperationException;
    }

    private static <T> T appendPluginMenuBackRead(StringBuilder values, AssertionError failure, String label,
            PluginMenuBackRead<T> read) {
        values.append('\n').append(label).append('=');
        try {
            T value = read.get();
            if (value == null || value instanceof String || value instanceof Boolean ||
                    value instanceof Integer || value instanceof Enum<?>) {
                values.append(value);
            } else {
                values.append(value.getClass().getName()).append('@')
                    .append(Integer.toHexString(System.identityHashCode(value)));
            }
            return value;
        } catch (Throwable readFailure) {
            values.append("read failed (").append(readFailure.getClass().getName()).append(')');
            failure.addSuppressed(new IllegalStateException(label, readFailure));
            return null;
        }
    }

    private static void assertPluginMenuBackPose(View surface, float progress) {
        assertTrue(surface.isAttachedToWindow() && surface.isShown() && surface.getHeight() > 0);
        assertEquals(0f, surface.getTranslationX(), .001f);
        assertEquals(-surface.getHeight() * progress, surface.getTranslationY(), .01f);
        assertEquals(1f - .22f * progress, surface.getAlpha(), .001f);
    }

    private static void assertPluginMenuBackOwnership(android.app.Dialog dialog, View decor, Object expectedRoot,
            PluginDetailActivity activity, View target) {
        assertTrue(dialog.isShowing() && decor.isAttachedToWindow() && decor.isShown());
        assertSame(expectedRoot, decor.getParent());
        assertSame(expectedRoot, ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl"));
        assertSame(target, decor.findFocus());
        assertSame(decor, target.getRootView());
        assertTrue(target.isAttachedToWindow() && target.isShown() && target.isFocused() && target.hasWindowFocus());
        assertTrue(decor.hasWindowFocus());
        assertFalse(activity.hasWindowFocus());
        assertFalse(activity.getWindow().getDecorView().hasWindowFocus());
        assertFalse(activity.isFinishing());
        assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());
    }

    @Test
    @Config(qualifiers = "en-rUS-w380dp-h297dp-land-mdpi")
    public void installedPluginMenuOwnsDialogKeyboardTraversalAndActivation() throws Exception {
        RuntimeEnvironment.setFontScale(2f);
        Application app = RuntimeEnvironment.getApplication();
        assertEquals(ControlApplication.class, app.getClass());
        assertEquals(app.getPackageName(), Application.getProcessName());
        Path sandbox = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
        assertTrue(app.getDataDir().toPath().toRealPath().startsWith(sandbox));
        assertClassOrigin(ControlApplication.class, "control.apps.expectedClasses");
        assertClassOrigin(PluginInputs.class, "control.apps.expectedPluginClasses");
        assertClassOrigin(PluginDetailModel.class, "control.apps.expectedModelClasses");
        assertClassOrigin(PluginDetailActivity.class, "control.apps.expectedDetailClasses");
        for (String name : List.of("app.smallthingz.injector.InlinePluginEditor", "app.smallthingz.injector.PluginInputPanelKt")) {
            assertClassOrigin(Class.forName(name), "control.apps.expectedPanelClasses");
        }
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        keyguard.setIsDeviceLocked(false);
        keyguard.setKeyguardLocked(false);
        PhoneTheme.INSTANCE.select(app, NativeThemeMode.DARK);
        assertTrue(LocalApps.INSTANCE.isEnabled(app));

        var store = new PluginStore(app);
        var runtime = new PluginRuntime(app);
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        boolean wasInTouchMode = ShadowWindowManagerGlobal.getInTouchMode();
        boolean wasFramePaused = ShadowChoreographer.isPaused();
        Duration oldFrameDelay = ShadowChoreographer.getFrameDelay();
        float oldAnimatorScale = ValueAnimator.getDurationScale();
        var setAnimatorScale = ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
        setAnimatorScale.setAccessible(true);
        var ownedWorkers = new ArrayList<ExecutorService>();
        var installed = store.install(new ByteArrayInputStream(configureArchive()), false);
        try (AutoCloseable fixtureDirectories = () -> releaseFixtureDirectories(app, sandbox, installed);
                AutoCloseable drainOwnedWork = () -> {
                    for (var worker : ownedWorkers) assertTrue("Closed detail worker terminates",
                        worker.awaitTermination(8, TimeUnit.SECONDS));
                    assertTrue("Keyboard-only navigation creates no runtime receipt", runtime.listReceipts(CONFIGURE_ID).isEmpty());
                };
                AutoCloseable restoreInput = () -> {
                    try { setAnimatorScale.invoke(null, oldAnimatorScale); }
                    finally {
                        ShadowChoreographer.setFrameDelay(oldFrameDelay);
                        ShadowChoreographer.setPaused(wasFramePaused);
                        instrumentation.setInTouchMode(wasInTouchMode);
                    }
                }) {
            assertFalse(installed.getEnabled());
            assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
            instrumentation.setInTouchMode(false);
            ShadowChoreographer.setPaused(false);
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
            setAnimatorScale.invoke(null, 0f);
            try (var home = Robolectric.buildActivity(PluginEntryActivity.class, PluginHost.INSTANCE.entryIntent(app))
                    .setup().visible().windowFocusChanged(true);
                    var detail = openInstalledConfigure(app, home)) {
                var activity = detail.get();
                var window = activity.getWindow().getDecorView();
                var model = new androidx.lifecycle.ViewModelProvider(activity).get(PluginDetailModel.class);
                ExecutorService worker = ReflectionHelpers.getField(model, "worker");
                ownedWorkers.add(worker);
                Predicate<View> fixtureMenu = view -> {
                    if (!view.isAttachedToWindow() || !view.isShown() || !view.isEnabled() ||
                            !view.isClickable() || !view.isFocusable()) return false;
                    var node = view.createAccessibilityNodeInfo();
                    if (node == null) return false;
                    try { return node.isClickable() &&
                        (CONFIGURE_NAME + " menu").equals(String.valueOf(node.getContentDescription())); }
                    finally { node.recycle(); }
                };
                View menu = awaitCompact(window, () -> {
                    Object state = ReflectionHelpers.getField(model, "state");
                    InstalledPlugin current = ReflectionHelpers.getField(state, "installed");
                    return current != null && installed.getInstallationId().equals(current.getInstallationId()) &&
                        ReflectionHelpers.getField(state, "loading") == null ? find(window, fixtureMenu) : null;
                }, "idle installed fixture menu leaf");
                assertEquals(WIDTH, window.getWidth());
                assertEquals(COMPACT_HEIGHT, window.getHeight());
                assertEquals(2f, activity.getResources().getConfiguration().fontScale, 0f);
                tabToAction(window, menu);
                View opener = window.findFocus();
                assertSame("The actual menu leaf owns keyboard focus before opening", menu, opener);
                assertTrue(opener.isAttachedToWindow() && opener.isShown() && opener.isEnabled() && opener.hasWindowFocus());
                assertFalse(opener.isInTouchMode());
                assertInputAdmitted(opener);
                Object activityRoot = ReflectionHelpers.callInstanceMethod(window, "getViewRootImpl");
                assertNotNull(activityRoot);
                assertNotNull(window.getWindowToken());

                assertTrue(opener.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                var firstDialog = ShadowDialog.getLatestDialog();
                assertNotNull(firstDialog);
                assertTrue(firstDialog.isShowing());
                assertNotNull(firstDialog.getWindow());
                View firstDecor = firstDialog.getWindow().getDecorView();
                awaitCompact(firstDecor, () -> {
                    Object parent = firstDecor.getParent();
                    return firstDecor.isAttachedToWindow() && firstDecor.isShown() && parent != null &&
                        parent == ReflectionHelpers.callInstanceMethod(firstDecor, "getViewRootImpl") ? Boolean.TRUE : null;
                }, "first menu dialog attached to its actual ViewRoot");
                Object firstRoot = firstDecor.getParent();
                assertNotNull(firstRoot);
                assertSame(firstRoot, ReflectionHelpers.callInstanceMethod(firstDecor, "getViewRootImpl"));
                assertNotSame(activityRoot, firstRoot);
                assertNotNull(firstDecor.getWindowToken());
                assertNotSame(window.getWindowToken(), firstDecor.getWindowToken());
                detail.windowFocusChanged(false);
                org.robolectric.shadows.ShadowViewRootImpl firstShadow = org.robolectric.shadow.api.Shadow.extract(firstRoot);
                firstShadow.callDispatchResized();
                firstShadow.callWindowFocusChanged(true);
                settleCompact(firstDecor);
                assertTrue(firstDecor.hasWindowFocus());
                assertFalse(activity.hasWindowFocus());
                assertFalse(window.hasWindowFocus());
                NativeSettingsRow firstFiles = (NativeSettingsRow) awaitCompact(firstDecor, () -> find(firstDecor, view ->
                    view instanceof NativeSettingsRow row && "Files".contentEquals(row.getTitleView().getText()) &&
                        view.isAttachedToWindow() && view.isShown() && view.isEnabled() && view.isClickable()),
                    "first enabled Files menu row");
                NativeSettingsRow firstLogs = (NativeSettingsRow) awaitCompact(firstDecor, () -> find(firstDecor, view ->
                    view instanceof NativeSettingsRow row && "Logs".contentEquals(row.getTitleView().getText()) &&
                        view.isAttachedToWindow() && view.isShown() && view.isEnabled() && view.isClickable()),
                    "first enabled Logs menu row");
                for (int step = 0; step < 24 && firstDecor.findFocus() != firstLogs; step++) {
                    dispatchPluginMenuDialogKey(firstDecor, firstRoot, window, KeyEvent.KEYCODE_TAB, 0);
                }
                assertFocusedPluginMenuRow(firstDecor, firstLogs, window);
                dispatchPluginMenuDialogKey(firstDecor, firstRoot, window, KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON);
                assertFocusedPluginMenuRow(firstDecor, firstFiles, window);
                dispatchPluginMenuDialogKey(firstDecor, firstRoot, window, KeyEvent.KEYCODE_TAB, 0);
                assertFocusedPluginMenuRow(firstDecor, firstLogs, window);
                captureFrame(firstDecor, "plugin-menu-keyboard-focused-logs");

                dispatchPluginMenuDialogKey(firstDecor, firstRoot, window, KeyEvent.KEYCODE_ESCAPE, 0);
                awaitCompact(window, () -> !firstDialog.isShowing() && !firstDecor.isAttachedToWindow()
                    ? Boolean.TRUE : null, "Escape closes and detaches the actual menu dialog");
                detail.windowFocusChanged(true);
                settleCompact(window);
                assertTrue(opener.isAttachedToWindow() && opener.isShown() && opener.isEnabled());
                assertFalse(opener.isInTouchMode());
                assertSame("Escape restores the exact captured menu opener", opener, window.findFocus());
                assertTrue(opener.isFocused() && opener.hasWindowFocus() && activity.hasWindowFocus());
                assertInputAdmitted(opener);
                assertSame(opener, find(window, fixtureMenu));
                assertFalse(activity.isFinishing());
                assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());

                assertTrue(opener.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                var secondDialog = ShadowDialog.getLatestDialog();
                assertNotNull(secondDialog);
                assertNotSame(firstDialog, secondDialog);
                assertTrue(secondDialog.isShowing());
                assertNotNull(secondDialog.getWindow());
                View secondDecor = secondDialog.getWindow().getDecorView();
                awaitCompact(secondDecor, () -> {
                    Object parent = secondDecor.getParent();
                    return secondDecor.isAttachedToWindow() && secondDecor.isShown() && parent != null &&
                        parent == ReflectionHelpers.callInstanceMethod(secondDecor, "getViewRootImpl") ? Boolean.TRUE : null;
                }, "second menu dialog attached to its actual ViewRoot");
                Object secondRoot = secondDecor.getParent();
                assertNotNull(secondRoot);
                assertSame(secondRoot, ReflectionHelpers.callInstanceMethod(secondDecor, "getViewRootImpl"));
                assertNotSame(activityRoot, secondRoot);
                assertNotNull(secondDecor.getWindowToken());
                assertNotNull(window.getWindowToken());
                assertNotSame(window.getWindowToken(), secondDecor.getWindowToken());
                detail.windowFocusChanged(false);
                org.robolectric.shadows.ShadowViewRootImpl secondShadow = org.robolectric.shadow.api.Shadow.extract(secondRoot);
                secondShadow.callDispatchResized();
                secondShadow.callWindowFocusChanged(true);
                settleCompact(secondDecor);
                assertTrue(secondDecor.hasWindowFocus());
                assertFalse(activity.hasWindowFocus());
                assertFalse(window.hasWindowFocus());
                NativeSettingsRow secondLogs = (NativeSettingsRow) awaitCompact(secondDecor, () -> find(secondDecor, view ->
                    view instanceof NativeSettingsRow row && "Logs".contentEquals(row.getTitleView().getText()) &&
                        view.isAttachedToWindow() && view.isShown() && view.isEnabled() && view.isClickable()),
                    "second enabled Logs menu row");
                for (int step = 0; step < 24 && secondDecor.findFocus() != secondLogs; step++) {
                    dispatchPluginMenuDialogKey(secondDecor, secondRoot, window, KeyEvent.KEYCODE_TAB, 0);
                }
                assertFocusedPluginMenuRow(secondDecor, secondLogs, window);
                dispatchPluginMenuDialogKey(secondDecor, secondRoot, window, KeyEvent.KEYCODE_ENTER, 0);
                awaitCompact(window, () -> !secondDialog.isShowing() && !secondDecor.isAttachedToWindow()
                    ? Boolean.TRUE : null, "Enter closes and detaches the selected Logs menu");
                detail.windowFocusChanged(true);
                Predicate<View> logsTitle = view -> view.isAttachedToWindow() && view.isShown() &&
                    (view instanceof TextView label && "Plugin logs".contentEquals(label.getText()) ||
                        view instanceof ParagraphView paragraph && "Plugin logs".equals(paragraph.getText()));
                ScrollView logs = awaitCompact(window, () -> (ScrollView) find(window, view -> view instanceof ScrollView &&
                    view.isAttachedToWindow() && view.isShown() && containsText(view, "No logs yet.")),
                    "actual Logs route after dialog Enter");
                awaitCompact(window, () -> {
                    var bounds = new Rect();
                    return logs.getGlobalVisibleRect(bounds) && bounds.width() == logs.getWidth() &&
                        bounds.height() == logs.getHeight() && logs.getTranslationX() == 0f && logs.getTranslationY() == 0f &&
                        logs.getAlpha() == 1f && nearestInputRoot(logs).admitsSurfaceInput(logs) && find(window, logsTitle) != null
                        ? Boolean.TRUE : null;
                }, "settled visible admitted Logs route");
                assertInputAdmitted(logs);
                assertTrue(activity.hasWindowFocus() && window.hasWindowFocus());
                assertFalse(activity.isFinishing());
                assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());
                View back = find(window, view -> {
                    if (!view.isAttachedToWindow() || !view.isShown() || !view.isEnabled()) return false;
                    var node = view.createAccessibilityNodeInfo();
                    if (node == null) return false;
                    try { return node.isClickable() && "Back".equals(String.valueOf(node.getContentDescription())); }
                    finally { node.recycle(); }
                });
                assertNotNull("Actual Logs toolbar Back is available", back);
                assertInputAdmitted(back);
                assertTrue(back.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                View returnedMenu = awaitCompact(window, () -> {
                    View identity = find(window, fixtureMenu);
                    EditText rate = numberField(window, "Rate");
                    return (!logs.isAttachedToWindow() || logs.getVisibility() == View.GONE) && identity != null &&
                        rate != null && rate.isAttachedToWindow() && rate.isShown() && rate.isEnabled() &&
                        nearestInputRoot(rate).admitsSurfaceInput(rate) ? identity : null;
                }, "one ordinary toolbar Back returns to installed Detail");
                assertInputAdmitted(returnedMenu);
                assertFalse(activity.isFinishing());
                assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());
                assertTrue(activity.hasWindowFocus() && window.hasWindowFocus());
                assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
                assertFalse(store.get(CONFIGURE_ID).getEnabled());
                detail.pause().stop().destroy();
                assertTrue(activity.isDestroyed());
                assertTrue(worker.awaitTermination(8, TimeUnit.SECONDS));
            }
            assertTrue(runtime.listReceipts(CONFIGURE_ID).isEmpty());
            var current = store.get(CONFIGURE_ID);
            assertNotNull(current);
            assertEquals(installed.getInstallationId(), current.getInstallationId());
            assertFalse(current.getEnabled());
        }
    }

    private static void dispatchPluginMenuDialogKey(View decor, Object expectedRoot, View activityWindow,
            int code, int metaState) throws Exception {
        assertSame("The key targets the captured dialog root", expectedRoot, decor.getParent());
        assertSame(expectedRoot, ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl"));
        assertNotSame(ReflectionHelpers.callInstanceMethod(activityWindow, "getViewRootImpl"), expectedRoot);
        assertTrue("The dialog owns window focus before the key pair", decor.hasWindowFocus());
        assertFalse("The Activity does not own dialog keyboard input", activityWindow.hasWindowFocus());
        if (code != KeyEvent.KEYCODE_TAB) {
            View before = decor.findFocus();
            assertNotNull("The dialog has a focused target before terminal activation or dismissal", before);
            assertSame(decor, before.getRootView());
        }
        var dispatch = expectedRoot.getClass().getMethod("dispatchInputEvent", InputEvent.class,
            Class.forName("android.view.InputEventReceiver"));
        long down = SystemClock.uptimeMillis();
        for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            dispatch.invoke(expectedRoot, new KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD), null);
        }
        if (code == KeyEvent.KEYCODE_TAB) {
            settleCompact(decor);
            assertSame(expectedRoot, decor.getParent());
            assertSame(expectedRoot, ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl"));
            View focused = decor.findFocus();
            assertNotNull("Traversal retains focus inside the dialog", focused);
            assertSame(decor, focused.getRootView());
            assertTrue(focused.hasWindowFocus() && decor.hasWindowFocus());
            assertFalse(activityWindow.hasWindowFocus());
        }
    }

    private static void assertFocusedPluginMenuRow(View decor, NativeSettingsRow row, View activityWindow) throws Exception {
        assertSame("Keyboard traversal reaches the exact menu row", row, decor.findFocus());
        assertTrue(row.isFocused() && row.hasWindowFocus() && row.isEnabled() && row.isClickable());
        assertFalse(row.isInTouchMode());
        awaitCompact(decor, () -> {
            var bounds = new Rect();
            var viewport = new Rect();
            return row.isAttachedToWindow() && row.isShown() && row.getGlobalVisibleRect(bounds) &&
                bounds.width() == row.getWidth() && bounds.height() == row.getHeight() &&
                decor.getGlobalVisibleRect(viewport) && viewport.contains(bounds) ? row : null;
        }, "fully visible focused plugin menu row");
        assertSame(row, decor.findFocus());
        assertTrue(row.isFocused() && row.hasWindowFocus() && decor.hasWindowFocus());
        assertSame(decor, row.getRootView());
        assertFalse(activityWindow.hasWindowFocus());
    }

    private static View materialAction(View window, String label) {
        return find(window, view -> view instanceof NativeMaterialButtonView button && view.isShown() && view.isEnabled() &&
            label.contentEquals(button.getLabel().getText()));
    }

    private static void tabToAction(View window, View action) throws Exception {
        for (int i = 0; i < 32 && window.findFocus() != action; i++) {
            enqueueWindowKey(window, KeyEvent.KEYCODE_TAB);
            settleCompact(window);
        }
        assertSame(action, window.findFocus());
        var bounds = new Rect();
        assertTrue(action.getGlobalVisibleRect(bounds));
        assertEquals(action.getWidth(), bounds.width());
        assertEquals(action.getHeight(), bounds.height());
    }

    private static Set<Path> zipReviewFiles(Application app) throws IOException {
        try (var files = Files.list(app.getCacheDir().toPath())) {
            return new HashSet<>(files.filter(path -> path.getFileName().toString().startsWith("zip-review-") &&
                path.getFileName().toString().endsWith(".zip") && Files.isRegularFile(path, NOFOLLOW_LINKS)).toList());
        }
    }

    private static NativePageTransition.InputRoot nearestInputRoot(View target) {
        var parent = target.getParent();
        while (parent instanceof View ancestor) {
            if (ancestor instanceof NativePageTransition.InputRoot root) return root;
            parent = ancestor.getParent();
        }
        throw new AssertionError("The actual editor must have an InputRoot ancestor");
    }

    private static void assertBaselinePose(View content) {
        assertEquals(0f, content.getTranslationX(), .001f);
        assertEquals(0f, content.getTranslationY(), .001f);
        assertEquals(1f, content.getAlpha(), .001f);
    }

    private static void advanceToDebounce(long deadline) {
        long remaining = deadline - SystemClock.uptimeMillis();
        assertTrue("The deadline has not already been crossed", remaining >= 0);
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(remaining));
        assertEquals(deadline, SystemClock.uptimeMillis());
    }

    private static void assertPendingValidatedInput(PluginDetailActivity activity) {
        Object editor = ReflectionHelpers.getField(activity, "editor");
        assertNotNull(editor);
        assertEquals(Boolean.TRUE, ReflectionHelpers.callInstanceMethod(editor, "getHasPendingValidatedEdits"));
    }

    /** Invoke only an existing zero-argument observational API, allowing the compiler's module suffix. */
    private static Object modelInputObservation(PluginDetailModel model, String method) throws Exception {
        var matches = Arrays.stream(model.getClass().getMethods()).filter(candidate ->
            candidate.getParameterCount() == 0 && (candidate.getName().equals(method) ||
                candidate.getName().startsWith(method + "$"))).toList();
        assertEquals("The exact observational API is present", 1, matches.size());
        return matches.get(0).invoke(model);
    }

    private static boolean inputReadBack(PluginDetailModel model, PluginReceipt receipt) {
        Object state = ReflectionHelpers.getField(model, "state");
        Long revision = ReflectionHelpers.getField(state, "settingsReceiptRevision");
        Map<?, ?> inputs = ReflectionHelpers.getField(state, "inputs");
        return revision != null && revision >= receipt.getRevision() && inputs != null &&
            Double.valueOf(6).equals(inputs.get("rate")) && ReflectionHelpers.getField(state, "loading") == null;
    }

    private static void assertInputAdmitted(View target) {
        boolean foundOwner = false;
        var parent = target.getParent();
        while (parent instanceof View ancestor) {
            if (ancestor instanceof NativePageTransition.InputRoot root) {
                foundOwner = true;
                assertTrue("The actual InputRoot admits the retained editor", root.admitsSurfaceInput(target));
            }
            parent = ancestor.getParent();
        }
        assertTrue("The editor has an actual InputRoot owner", foundOwner);
    }

    private static void assertInvalidRate(EditText rate) {
        var node = rate.createAccessibilityNodeInfo();
        try {
            assertTrue(node.isEditable() && node.isEnabled() && node.isContentInvalid());
            assertEquals("Enter a number of at most 8.0.", String.valueOf(node.getError()));
        } finally { node.recycle(); }
    }

    private static void assertDisabledValues(PluginStore store, InstalledPlugin installed, Map<String, Double> values) {
        var current = store.get(CONFIGURE_ID);
        assertNotNull(current);
        assertEquals(installed.getInstallationId(), current.getInstallationId());
        assertFalse(current.getEnabled());
        assertEquals(values, PluginInputs.Companion.loadValues(current));
    }

    private static Set<String> configureKeys(PluginRuntime runtime) {
        var keys = new HashSet<String>();
        for (PluginReceipt receipt : runtime.listReceipts(CONFIGURE_ID)) keys.add(receipt.getKey());
        return keys;
    }

    private static void releaseFixtureDirectories(Application app, Path sandbox, InstalledPlugin plugin) throws IOException {
        Path files = app.getFilesDir().toPath().toAbsolutePath().normalize();
        Path objects = files.resolve("plugins/objects");
        Path root = plugin.getDirectory().toPath().toAbsolutePath().normalize();
        assertEquals(CONFIGURE_ID, plugin.getManifest().getId());
        assertTrue(files.startsWith(sandbox));
        assertEquals(objects.resolve(plugin.getInstallationId()), root);
        assertEquals(root, root.toRealPath());
        for (Path ancestor : List.of(files, objects.getParent(), objects, root)) {
            assertTrue(Files.isDirectory(ancestor, NOFOLLOW_LINKS));
        }
        // PluginStore seals the installation. Let Robolectric remove only this fixture's sealed tree.
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attrs) throws IOException {
                assertTrue(attrs.isDirectory() && !attrs.isSymbolicLink());
                var permissions = new HashSet<>(Files.getPosixFilePermissions(directory, NOFOLLOW_LINKS));
                permissions.add(PosixFilePermission.OWNER_WRITE);
                Files.setPosixFilePermissions(directory, permissions);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static byte[] configureArchive() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("plugin.json"));
            zip.write("""
                {"id":"configure.back.fixture","name":"Configure fixture","version":"1",
                 "description":"Offline settings fixture","backend":"app","runtime":"binary",
                 "hooks":{"run":"bin/inert"},"ui":{"layout":"detail","inputs":[
                   {"id":"delay","type":"number","label":"Delay","default":2,"min":1,"max":8},
                   {"id":"rate","type":"number","label":"Rate","default":3,"min":1,"max":8}
                 ]}}
                """.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("bin/inert"));
            zip.write("Inert archive member".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private static ActivityController<PluginDetailActivity> openInstalledConfigure(Application app,
            ActivityController<PluginEntryActivity> home) throws Exception {
        return buildInstalledConfigure(app, home).setup().visible().windowFocusChanged(true);
    }

    private static ActivityController<PluginDetailActivity> buildInstalledConfigure(Application app,
            ActivityController<PluginEntryActivity> home) throws Exception {
        var activity = home.get();
        var window = activity.getWindow().getDecorView();
        View row = awaitCompact(window, () -> find(window, view -> view instanceof NativeSettingsRow item
            && CONFIGURE_NAME.contentEquals(item.getTitleView().getText()) && item.isShown() && item.isClickable()),
            "live installed Configure row");
        assertTrue(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        var launch = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(launch);
        assertEquals(new ComponentName(app, PluginDetailActivity.class), launch.getComponent());
        assertEquals(CONFIGURE_ID, launch.getStringExtra("pluginId"));
        assertNull(launch.getData());
        home.windowFocusChanged(false).pause().stop();
        return Robolectric.buildActivity(PluginDetailActivity.class, launch);
    }

    private static EditText numberField(View window, String label) {
        return (EditText) find(window, view -> {
            if (!(view instanceof EditText)) return false;
            var node = view.createAccessibilityNodeInfo();
            if (node == null) return false;
            try { return label.equals(String.valueOf(node.getHintText())); } finally { node.recycle(); }
        });
    }

    private static void tabToNumber(View window, EditText field) throws Exception {
        for (int i = 0; i < 12; i++) {
            enqueueWindowKey(window, KeyEvent.KEYCODE_TAB);
            settleCompact(window);
            if (window.findFocus() == field) break;
        }
        assertSame("Window Tab traversal reaches the live number field", field, window.findFocus());
        assertTrue(field.isAttachedToWindow() && field.hasWindowFocus() && field.isShown() && field.isEnabled());
        assertFalse(field.isInTouchMode());
        assertEquals(InputType.TYPE_CLASS_NUMBER, field.getInputType() & InputType.TYPE_MASK_CLASS);
        var node = field.createAccessibilityNodeInfo();
        try { assertTrue(node.isEditable() && node.isEnabled()); } finally { node.recycle(); }
        var bounds = new Rect();
        assertTrue(field.getGlobalVisibleRect(bounds));
        assertEquals(field.getWidth(), bounds.width());
        assertEquals(field.getHeight(), bounds.height());
    }

    private static void replaceThroughInputConnection(EditText field, String text) {
        assertTrue(field.isFocused());
        var connection = field.onCreateInputConnection(new EditorInfo());
        assertNotNull(connection);
        try {
            assertTrue(connection.setSelection(0, field.length()));
            assertTrue(connection.commitText(text, 1));
            assertEquals(text, field.getText().toString());
        } finally { connection.closeConnection(); }
    }

    private static void enqueueWindowKey(View window, int code) throws Exception {
        Object root = ReflectionHelpers.callInstanceMethod(window, "getViewRootImpl");
        assertNotNull(root);
        var dispatch = root.getClass().getMethod("dispatchInputEvent", InputEvent.class,
            Class.forName("android.view.InputEventReceiver"));
        long down = SystemClock.uptimeMillis();
        for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            dispatch.invoke(root, new KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD), null);
        }
    }

    private static List<PluginReceipt> awaitConfigureReceipts(PluginRuntime runtime) throws InterruptedException {
        // Disk and runtime are used as observers after teardown. Keep the main queue paused.
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        do {
            var receipts = runtime.listReceipts(CONFIGURE_ID);
            if (!receipts.isEmpty() && receipts.stream().noneMatch(receipt ->
                "running".equals(receipt.getStatus()) || "waiting".equals(receipt.getStatus()))) return receipts;
            Thread.sleep(15);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Missing terminal Configure receipt: " + runtime.listReceipts(CONFIGURE_ID));
    }

    private static void assertClassOrigin(Class<?> type, String property) throws Exception {
        String resource = type.getName().replace('.', '/') + ".class";
        assertEquals(type.getName(), Path.of(System.getProperty(property), resource).toRealPath(),
            Path.of(type.getResource("/" + resource).toURI()).toRealPath());
    }

    private static View find(View view, Predicate<View> match) {
        if (match.test(view)) return view;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            var found = find(group.getChildAt(i), match);
            if (found != null) return found;
        }
        return null;
    }

    private static <T> T awaitCompact(View window, Supplier<T> read, String label) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        do {
            settleCompact(window);
            T value = read.get();
            if (value != null) return value;
            Thread.sleep(15);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Missing " + label);
    }

    private static void settleCompact(View window) {
        settle(window, COMPACT_HEIGHT);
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
        settle(view, HEIGHT);
    }

    private static void settle(View view, int height) {
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(48));
        view.measure(View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, WIDTH, height);
    }

    private static void capture(View view, String name) throws Exception {
        settle(view);
        captureFrame(view, name);
    }

    private static void captureFrame(View view, String name) throws Exception {
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            view.draw(new Canvas(bitmap));
            Path path = Files.createDirectories(Path.of(System.getProperty("control.apps.images"))).resolve(name + ".png");
            try (var output = Files.newOutputStream(path)) { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)); }
            System.out.println("image=" + path);
        } finally { bitmap.recycle(); }
    }
}
