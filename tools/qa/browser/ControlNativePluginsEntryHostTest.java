package dev.aicore.app.phone.browser;

import android.animation.ValueAnimator;
import android.app.Application;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.SystemClock;
import android.os.UserManager;
import android.text.InputType;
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
import android.widget.TextView;
import androidx.test.platform.app.InstrumentationRegistry;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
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
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowWindowManagerGlobal;
import org.robolectric.util.ReflectionHelpers;
import smallthingz.ui.components.NativeSettingsRow;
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
        return Robolectric.buildActivity(PluginDetailActivity.class, launch)
            .setup().visible().windowFocusChanged(true);
    }

    private static EditText numberField(View window, String label) {
        return (EditText) find(window, view -> {
            if (!(view instanceof EditText)) return false;
            var node = view.createAccessibilityNodeInfo();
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
