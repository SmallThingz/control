package dev.aicore.app.phone;

import static org.junit.Assert.*;

import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Looper;
import android.os.PowerManager;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import dev.aicore.app.R;
import dev.aicore.app.phone.browser.PhoneBrowserView;
import dev.aicore.app.BuildConfig;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import kotlin.jvm.functions.Function0;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.Resetter;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowContextImpl;
import smallthingz.ui.reverb.ReverbPermissionOnboardingScreen;

/**
 * Source-only adaptation of eb842 CurrentPhoneActivityViewportHost. Not yet compiled/run.
 * Whole app 346e9fd8 + shared160 binding; both arms keep the exact current PhoneActivity.
 * Only external boundaries are shadowed. The exact PhoneActivity owns routing,
 * public onboarding/Browser routing and picker lifecycle.
 * No private product-state access and no calls to PhoneAppearanceViewport.
 *
 * Each arm needs its own fresh JVM/sandbox. Dispatch properties (no generated JSON):
 * control.actualActivity.rootAdmitted=true; control.actualActivity.sandboxRoot;
 * control.picker.arm=baseline|candidate; control.picker.classpathSha256;
 * candidate only: control.picker.browserOverlay, control.picker.browserOverlaySha256,
 * control.picker.browserSha256. The overlay must contain the complete PhoneBrowserView
 * class family, compiled from the isolated candidate with the original module/friend ABI.
 * No onboarding/shared overlays; the current whole app/shared/R/resources stay identical.
 * SHA values are frozen at dispatch, never computed from loaded inputs as expectations.
 *
 * Uses Carver's immutable resources/native-assets paths below. Dispatch must link
 * java.io.tmpdir/robolectric-nativeruntime-assets to NATIVE_ASSETS before launching.
 * Runtime only after Dirac source review, Darwin normal-release assembly, resource admission,
 * and acquisition of BOTH existing final-984337/native-fixture-serial locks. No auto-dispatch.
 */
public final class CurrentPhoneActivityPickerHost implements AutoCloseable {
    private static final Path OUTPUT = Path.of("/dev/shm/control-final-cf160-346e9fd8-ql7a9ms4/outputs");
    private static final Path APP_JAR = OUTPUT.resolve("app/intermediates/compile_app_classes_jar/release/bundleReleaseClassesToCompileJar/classes.jar");
    private static final Path SHARED_JAR = OUTPUT.resolve("native-ui/intermediates/runtime_library_classes_jar/release/bundleLibRuntimeToJarRelease/classes.jar");
    private static final Path APP_R = OUTPUT.resolve("app/intermediates/compile_and_runtime_r_class_jar/release/processReleaseResources/R.jar");
    private static final Path SHARED_R = OUTPUT.resolve("native-ui/intermediates/compile_r_class_jar/release/generateReleaseRFile/R.jar");
    private static final Path MANIFEST = OUTPUT.resolve("app/intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml");
    private static final Path RESOURCES = Path.of("/dev/shm/control-browser-final-346e9-160/resources-binary.ap_");
    private static final Path NATIVE_ASSETS = Path.of("/dev/shm/control-browser-host-20261129-fE0Zus/native-assets");
    private static final String BASE_ACTIVITY_SHA = "c9287400ad028251a42ea3a9321647efc1c78a57f8dd5c3d7ec690e227e7922e";
    private static final String SERVICE_PROBE = "control.viewport.PROVE_SERVICE_FENCE";
    private static final List<String> forbidden = new CopyOnWriteArrayList<>();
    private static final AtomicInteger serviceProbes = new AtomicInteger();
    private static final AtomicInteger rootObservations = new AtomicInteger();
    private static final AtomicInteger nativeInitializations = new AtomicInteger();
    private static final AtomicInteger nativeObservations = new AtomicInteger();
    private static final AtomicInteger notificationRequests = new AtomicInteger();

    private ActivityController<PhoneActivity> controller;
    private PhoneActivity activity;
    private boolean frameClockOwned;
    private boolean oldPaused;
    private Duration oldFrameDelay;
    private int width = 360, height = 640;
    private int deliveredDenials;
    private boolean completedOnboarding;
    private boolean paused;
    private final java.util.Set<Integer> chooserCodes = new java.util.HashSet<>();
    private final java.util.Set<ShadowActivity.IntentForResult> chooserLaunches =
        Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private final java.util.Set<ShadowActivity.IntentForResult> deliveredLaunches =
        Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    private static AssertionError forbidden(String call) {
        forbidden.add(call);
        return new AssertionError("Unexpected external operation: " + call);
    }

    @Implements(value = Activity.class)
    public static class NotificationBoundary extends ShadowActivity {
        private PermissionsRequest notification;
        // Record only this platform request; do not render/launch a permission Activity.
        // The test later delivers the recorded request to the REAL product callback.
        @Implementation protected void requestPermissions(String[] permissions, int code) {
            record(permissions, code);
        }
        @Implementation protected void requestPermissions(String[] permissions, int code, int deviceId) {
            record(permissions, code);
        }
        private void record(String[] permissions, int code) {
            if (permissions.length != 1 || !Manifest.permission.POST_NOTIFICATIONS.equals(permissions[0]) ||
                    notificationRequests.incrementAndGet() != 1) throw forbidden("unexpected permission request");
            notification = new PermissionsRequest(permissions.clone(), code);
        }
        public PermissionsRequest recordedNotification() { return notification; }
    }

    @Implements(value = TunnelConfigStore.class, isInAndroidSdk = false)
    public static class NoBootstrap {
        @Implementation protected void seedPrivateChatGpt() { throw forbidden("private bootstrap asset access"); }
    }

    @Implements(value = RootShell.class, isInAndroidSdk = false)
    public static class NoHostRoot {
        @Implementation protected String executable() { rootObservations.incrementAndGet(); return null; }
        @Implementation protected RootShell.Verification identify(long deadline, Function0<Boolean> active) {
            throw forbidden("root identify");
        }
        @Implementation protected ShellResult run(ShellCommand command, long deadline, Function0<Boolean> active) {
            throw forbidden("root run");
        }
    }

    @Implements(className = "dev.aicore.app.phone.PhoneBridgeNative", isInAndroidSdk = false,
        callNativeMethodsByDefault = false)
    public static class NoNativeBridge {
        @Implementation protected static void __staticInitializer__() { nativeInitializations.incrementAndGet(); }
        @Implementation protected static boolean isRunning() { nativeObservations.incrementAndGet(); return false; }
        @Implementation protected static boolean start(String a, String b, String c, Class<?> d, int e, int f) {
            throw forbidden("native start");
        }
        @Implementation protected static boolean startWithAuth(String a, String b, String c, Class<?> d, int e, int f, String g) {
            throw forbidden("native startWithAuth");
        }
        @Implementation protected static String beginPendingOAuth(String a, String b, String c, Class<?> d, int e, int f, String g) {
            throw forbidden("native beginPendingOAuth");
        }
        @Implementation protected static int activatePendingOAuth(String lease, long generation, String origin) {
            throw forbidden("native activatePendingOAuth");
        }
        @Implementation protected static boolean closeOAuthGate(String lease, long generation) {
            throw forbidden("native closeOAuthGate");
        }
        @Implementation protected static boolean stopOwnedListener(String lease, long generation) {
            throw forbidden("native stopOwnedListener");
        }
        @Implementation protected static String pendingOAuthConsents(String lease, long generation, String session) {
            throw forbidden("native pendingOAuthConsents");
        }
        @Implementation protected static boolean decideOAuthConsent(String lease, long generation, String session,
                String transaction, String capability, boolean allow) {
            throw forbidden("native decideOAuthConsent");
        }
        @Implementation protected static boolean withToolDataLock(Runnable action) { throw forbidden("native tool-data lock"); }
        @Implementation protected static void prepareAppStorage() { throw forbidden("native prepareAppStorage"); }
        @Implementation protected static void stop() { throw forbidden("native stop"); }
    }

    @Implements(className = "android.app.ContextImpl", isInAndroidSdk = false)
    public static class NoServices extends ShadowContextImpl {
        @Resetter public static void reset() {
            forbidden.clear(); serviceProbes.set(0); rootObservations.set(0);
            nativeInitializations.set(0); nativeObservations.set(0); notificationRequests.set(0);
        }
        private static ComponentName start(Intent intent) {
            if (SERVICE_PROBE.equals(intent.getAction())) {
                serviceProbes.incrementAndGet();
                throw new SecurityException("Synthetic service fence probe");
            }
            throw forbidden("service start");
        }
        @Implementation protected ComponentName startService(Intent intent) { return start(intent); }
        @Implementation protected ComponentName startForegroundService(Intent intent) { return start(intent); }
        @Implementation protected ComponentName startServiceAsUser(Intent intent, UserHandle user) { return start(intent); }
        @Implementation protected ComponentName startForegroundServiceAsUser(Intent intent, UserHandle user) { return start(intent); }
        @Implementation protected boolean stopService(Intent intent) { throw forbidden("service stop"); }
        @Implementation protected boolean stopServiceAsUser(Intent intent, UserHandle user) { throw forbidden("user service stop"); }
        @Implementation protected boolean bindService(Intent intent, ServiceConnection connection, int flags) {
            throw forbidden("service/provider bind");
        }
        @Implementation protected boolean bindService(Intent intent, int flags, Executor executor, ServiceConnection connection) {
            throw forbidden("executor service/provider bind");
        }
        @Implementation protected boolean bindServiceAsUser(Intent intent, ServiceConnection connection, int flags, UserHandle user) {
            throw forbidden("user service/provider bind");
        }
        @Implementation protected boolean bindIsolatedService(Intent intent, int flags, String instance, Executor executor,
                ServiceConnection connection) { throw forbidden("isolated service/provider bind"); }
        @Implementation protected void unbindService(ServiceConnection connection) { throw forbidden("service unbind"); }
    }

    public PhoneActivity openFreshOnboarding() throws Exception {
        assertNull("One Activity per fresh host", controller);
        verifyBindings();
        Application app = RuntimeEnvironment.getApplication();
        Path sandbox = Path.of(required("control.actualActivity.sandboxRoot")).toRealPath();
        for (Context context : new Context[]{app, app.createDeviceProtectedStorageContext()}) {
            assertTrue(context.getDataDir().toPath().toAbsolutePath().normalize().startsWith(sandbox));
            Path records = context.getNoBackupFilesDir().toPath();
            assertTrue(context.getDataDir().toPath().toRealPath().startsWith(sandbox));
            try (var entries = Files.list(records)) { assertEquals("Fresh record store", 0L, entries.count()); }
        }
        for (String preferences : List.of("rc.onboarding", "rc.appearance", "rc.target-selection", "control.background")) {
            assertTrue("Fresh synthetic preferences: " + preferences, app.getSharedPreferences(preferences, 0).getAll().isEmpty());
        }
        assertFalse("Fresh compile must not contain private bootstrap", BuildConfig.PRIVATE_CHATGPT_BOOTSTRAP);
        assertTrue(Shadow.extract(new TunnelConfigStore(app)) instanceof NoBootstrap);
        assertTrue(Shadow.extract(RootShell.INSTANCE) instanceof NoHostRoot);
        assertNull(RootShell.INSTANCE.executable());
        assertFalse(PhoneBridgeNative.isRunning());
        assertEquals(1, nativeInitializations.get());
        assertEquals(1, nativeObservations.get());
        try {
            app.startService(new Intent(SERVICE_PROBE).setPackage(app.getPackageName()));
            fail("Service fence did not intercept");
        } catch (SecurityException expected) { assertEquals(1, serviceProbes.get()); }

        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        Shadows.shadowOf(app.getSystemService(NotificationManager.class)).setNotificationsEnabled(false);
        Shadows.shadowOf(app.getSystemService(PowerManager.class)).setIgnoringBatteryOptimizations(app.getPackageName(), false);
        assertEquals(0, Settings.Secure.getInt(app.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0));
        assertNull(Settings.Secure.getString(app.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES));
        assertNull(rikka.shizuku.Shizuku.getBinder());
        assertTrue(app.getSharedPreferences("rc.appearance", 0).edit().putString("theme", "LIGHT").commit());
        assertTrue(app.getSharedPreferences("rc.target-selection", 0).edit()
            .putStringSet("rc.setup.selectedTargets", Collections.emptySet()).putBoolean("rc.rootSelected", false)
            .putBoolean("browser_disable_builtin", true).commit());
        RuntimeEnvironment.setFontScale(2f);
        oldPaused = ShadowChoreographer.isPaused();
        oldFrameDelay = ShadowChoreographer.getFrameDelay();
        frameClockOwned = true;
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowChoreographer.setPaused(false);
        controller = Robolectric.buildActivity(PhoneActivity.class);
        activity = controller.get();
        controller.create().start().postCreate(null).resume().visible().topActivityResumed(true).windowFocusChanged(true);
        ShadowChoreographer.setPaused(true);
        settle();
        assertEquals(PhoneActivity.class, activity.getClass());
        assertTrue(activity.getWindow().getDecorView().isAttachedToWindow());
        assertEquals(View.VISIBLE, activity.getWindow().getDecorView().getWindowVisibility());
        assertTrue(activity.hasWindowFocus());
        ActivityInfo info = app.getPackageManager().getActivityInfo(activity.getComponentName(), 0);
        int handled = ActivityInfo.CONFIG_ORIENTATION | ActivityInfo.CONFIG_SCREEN_SIZE;
        assertEquals("Current merged manifest must handle this rotation in place", handled, info.configChanges & handled);
        denyRecordedNotification();
        settle();
        verifyIsolation();
        return activity;
    }

    private void denyRecordedNotification() {
        NotificationBoundary boundary = Shadow.extract(activity);
        ShadowActivity.PermissionsRequest request = boundary.recordedNotification();
        assertNotNull("Actual first-run code must request notification access", request);
        assertEquals(1, notificationRequests.get());
        assertArrayEquals(new String[]{Manifest.permission.POST_NOTIFICATIONS}, request.requestedPermissions);
        activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions.clone(),
            new int[]{PackageManager.PERMISSION_DENIED});
        deliveredDenials++;
    }

    public PhoneActivity openBrowserThroughPublicActions() throws Exception {
        PhoneActivity owner = openFreshOnboarding();
        click(R.string.rc_onboarding_continue);
        settle();
        // This flag changes only the fixture's expected invariant; the public action below
        // must cause production to persist completion and reach Home.
        completedOnboarding = true;
        click(R.string.rc_onboarding_connection_later);
        settle();
        assertTrue(owner.getSharedPreferences("rc.onboarding", 0).getBoolean("complete", false));
        assertDisabledHomeStart();
        click(R.string.rc_open_browser);
        settle();
        return owner;
    }

    /** Consume only a chooser actually launched by production, before any subsequent settle. */
    public ShadowActivity.IntentForResult captureChooserLaunch() {
        ShadowActivity.IntentForResult launch = Shadows.shadowOf(activity).getNextStartedActivityForResult();
        assertNotNull("Registered ChromeClient must cause an actual Activity launch record", launch);
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, launch.intent.getAction());
        assertTrue(launch.intent.hasCategory(Intent.CATEGORY_OPENABLE));
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, launch.intent.getFlags());
        assertEquals(0x2000, launch.requestCode & ~0x1fff);
        assertTrue("A new production request code", chooserCodes.add(launch.requestCode));
        Intent recorded = Shadows.shadowOf(activity.getApplication()).getNextStartedActivity();
        assertNotNull("The same launch must be the only application Activity record", recorded);
        assertTrue(launch.intent.filterEquals(recorded));
        assertEquals(launch.intent.getFlags(), recorded.getFlags());
        assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());
        chooserLaunches.add(launch);
        verifyIsolation();
        return launch;
    }

    public void deliverCancellation(ShadowActivity.IntentForResult launch) {
        assertTrue("Only an actual previously captured launch may receive a result", chooserLaunches.remove(launch));
        deliveredLaunches.add(launch);
        // Robolectric keys receiveResult(Intent) by FilterComparison; equal chooser intents
        // can overwrite A's request-code lookup when B launches. Use the captured code itself.
        activity.onActivityResult(launch.requestCode, Activity.RESULT_CANCELED, null);
        verifyIsolation();
    }

    /** A supplied duplicate callback uses the ORIGINAL captured production request code. */
    public void deliverLateCancellation(ShadowActivity.IntentForResult launch) {
        assertTrue("Never invent a stale request code", deliveredLaunches.contains(launch));
        activity.onActivityResult(launch.requestCode, Activity.RESULT_CANCELED, null);
        verifyIsolation();
    }

    public void pauseForChooser() throws Exception {
        assertFalse(paused);
        controller.windowFocusChanged(false).pause();
        paused = true;
        settle();
        assertFalse(activity.hasWindowFocus());
    }

    public void resumeOwner() throws Exception {
        assertTrue(paused);
        controller.resume().windowFocusChanged(true);
        paused = false;
        settle();
        assertTrue(activity.hasWindowFocus());
    }

    public PhoneBrowserView browser() {
        PhoneBrowserView result = null;
        for (View view : views(activity.getWindow().getDecorView())) {
            if (view instanceof PhoneBrowserView && view.isAttachedToWindow() && view.isShown()) {
                assertNull("One visible browser owned by the real Activity", result);
                result = (PhoneBrowserView) view;
            }
        }
        assertNotNull(result);
        return result;
    }

    private void assertDisabledHomeStart() {
        String wanted = activity.getString(R.string.rc_home_start);
        View result = null;
        for (View view : views(activity.getWindow().getDecorView())) {
            if (!(view instanceof smallthingz.ui.components.NativeMaterialButtonView) ||
                    !view.isAttachedToWindow() || !view.isShown()) continue;
            smallthingz.ui.components.NativeMaterialButtonView button =
                (smallthingz.ui.components.NativeMaterialButtonView) view;
            if (!wanted.contentEquals(button.getLabel().getText())) continue;
            assertNull("Unique public Home Start button", result);
            assertTrue(button.getLabel().isAttachedToWindow());
            assertTrue(button.getLabel().isShown());
            assertFalse("Empty target selection must leave Home Start disabled", button.isEnabled());
            result = button;
        }
        assertNotNull("Missing disabled public Home Start button", result);
    }

    private void click(int label) {
        View target = action(label);
        assertTrue(target.isEnabled());
        assertTrue(target.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
    }

    private View action(int label) {
        String wanted = activity.getString(label);
        View result = null;
        for (View view : views(activity.getWindow().getDecorView())) {
            if (!view.isAttachedToWindow() || !view.isShown()) continue;
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node == null) continue;
            try {
                boolean named = wanted.contentEquals(node.getText() == null ? "" : node.getText()) ||
                    wanted.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription());
                if (named && node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)) {
                    assertNull("Unique public action " + wanted, result);
                    result = view;
                }
            } finally { node.recycle(); }
        }
        assertNotNull("Missing public action " + wanted, result);
        return result;
    }

    private static List<View> views(View root) {
        List<View> result = new java.util.ArrayList<>();
        result.add(root);
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) result.addAll(views(group.getChildAt(i)));
        }
        return result;
    }

    public void rotateToLandscape() throws Exception {
        assertEquals(Configuration.ORIENTATION_PORTRAIT, activity.getResources().getConfiguration().orientation);
        width = 640; height = 360;
        // Public framework configuration delivery; do not invoke the product rebuild directly.
        // Qualifiers update the ResourcesManager too, including PhoneAppearance's base context.
        RuntimeEnvironment.setQualifiers("+w640dp-h360dp-land");
        Configuration next = new Configuration(activity.getApplicationContext().getResources().getConfiguration());
        assertEquals(Configuration.ORIENTATION_LANDSCAPE, next.orientation);
        assertEquals(2f, next.fontScale, 0f);
        controller.configurationChange(next);
        assertSame("Manifest-handled rotation must retain the exact Activity", activity, controller.get());
        settle();
        assertEquals(Configuration.ORIENTATION_LANDSCAPE, activity.getResources().getConfiguration().orientation);
        assertTrue(activity.hasWindowFocus());
    }

    public void settle() throws Exception {
        for (int pass = 0; pass < 8; pass++) {
            PhoneActivity.Companion.getWorker().submit(() -> {}).get(3, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
            View decor = activity.getWindow().getDecorView();
            decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            decor.layout(0, 0, width, height);
        }
        verifyIsolation();
    }

    public void verifyIsolation() {
        assertTrue("Forbidden call count=" + forbidden.size() + ": " + forbidden, forbidden.isEmpty());
        if (activity == null) return;
        Application app = activity.getApplication();
        assertNull("No session", PhoneSession.Companion.getCurrent());
        assertNull("No Shizuku connection", rikka.shizuku.Shizuku.getBinder());
        assertTrue(Shadows.shadowOf(app).getAllStartedServices().isEmpty());
        assertNull("No external Activity launch", Shadows.shadowOf(app).getNextStartedActivity());
        assertEquals("Only public onboarding completion changes this invariant", completedOnboarding,
            app.getSharedPreferences("rc.onboarding", 0).getBoolean("complete", false));
        assertFalse(app.getSystemService(NotificationManager.class).areNotificationsEnabled());
        assertEquals(PackageManager.PERMISSION_DENIED, app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS));
        assertEquals("LIGHT", app.getSharedPreferences("rc.appearance", 0).getString("theme", null));
    }

    public void assertCompletedSetup() {
        assertEquals(1, notificationRequests.get());
        assertEquals(1, deliveredDenials);
        assertEquals(1, serviceProbes.get());
        assertTrue(rootObservations.get() > 0);
        verifyIsolation();
    }

    private static void verifyBindings() throws Exception {
        assertEquals("true", required("control.actualActivity.rootAdmitted"));
        assertEquals("true", System.getProperty("robolectric.configurationChangeFix", "true"));
        String arm = required("control.picker.arm");
        assertTrue(Set.of("baseline", "candidate").contains(arm));
        assertEquals(required("control.picker.classpathSha256"), digest(System.getProperty("java.class.path").getBytes(StandardCharsets.UTF_8)));
        verifyFile(APP_JAR, "d0f75bca515d7007c64445f18caeef667835dc8df849755e4e08a4f51f7c4719");
        verifyFile(SHARED_JAR, "2caf338824acdad0d5b53f2b5265c576514ed6dd45878297b20d1ff2d5b32138");
        verifyFile(APP_R, "79d28742297411aaa8407b2da9147b2196c55c56308217e837fd1bb9300d2d91");
        verifyFile(SHARED_R, "427df53d5109795a204d26c794826493337502fe82a1837ebe5d105e32e0a3cb");
        verifyFile(MANIFEST, "aafc0f4079f4605752dbfc87de0a0e65b7f22bc96a1825195f8c71adf3a325f2");
        verifyFile(RESOURCES, "c6a7b52218573118468dc75ef5879c484f39c8858ef7f57f630909a764e497b9");
        verifyClass(PhoneActivity.class, BASE_ACTIVITY_SHA, APP_JAR);
        if (arm.equals("baseline")) {
            verifyClass(PhoneBrowserView.class, "c86e52df201969255bec86e4ecf926f8c490cd071a145d149ea0c529c58e1f98", APP_JAR);
        } else {
            Path overlay = Path.of(required("control.picker.browserOverlay"));
            verifyFile(overlay, required("control.picker.browserOverlaySha256"));
            String candidate = required("control.picker.browserSha256");
            assertNotEquals("Candidate cannot silently load baseline",
                "c86e52df201969255bec86e4ecf926f8c490cd071a145d149ea0c529c58e1f98", candidate);
            verifyClass(PhoneBrowserView.class, candidate, overlay);
            verifyBrowserFamily(overlay);
        }
        verifyClass(PhoneAppearance.class, "347f6284a129e0c0c477b18fa992a81ea0d97ff74cbba032bb06b0456ed66c2a", APP_JAR);
        verifyClass(PhoneAppearanceViewport.class, "71e4e02c191178a3d4148d47203b37777b2ac30c0d3b5e2d6e91361a92060d44", APP_JAR);
        verifyClass(ReverbPermissionOnboardingScreen.class,
            "2665d7f5bfdde897c3fa90837e733d36f0162dfbee1005906ee1a00a30bff91f", SHARED_JAR);
        assertOrigin(dev.aicore.app.R.string.class, APP_R);
        assertOrigin(dev.aicore.app.R.style.class, APP_R);
        // AGP's app runtime R jar also contains the linked shared namespace IDs.
        assertOrigin(smallthingz.ui.R.string.class, APP_R);
        Properties config = new Properties();
        try (InputStream input = CurrentPhoneActivityPickerHost.class.getClassLoader()
                .getResourceAsStream("com/android/tools/test_config.properties")) {
            assertNotNull("Current binary-resource config required", input);
            config.load(input);
        }
        assertEquals(MANIFEST.toRealPath(), Path.of(config.getProperty("android_merged_manifest")).toRealPath());
        assertEquals(RESOURCES.toRealPath(), Path.of(config.getProperty("android_resource_apk")).toRealPath());
        assertEquals("dev.aicore.app", config.getProperty("android_custom_package"));
        assertEquals(NATIVE_ASSETS.toRealPath(), Path.of(System.getProperty("java.io.tmpdir"),
            "robolectric-nativeruntime-assets").toRealPath());
        System.out.println("BOUND arm=" + arm + " whole-app=346e9fd8 shared=160589d0 current-PhoneActivity=true; exact artifact/class hashes checked; supplied-WebView-callbacks only");
    }

    private static void verifyBrowserFamily(Path overlay) throws Exception {
        try (var base = new java.util.jar.JarFile(APP_JAR.toFile());
                var candidate = new java.util.jar.JarFile(overlay.toFile())) {
            for (var entries = base.entries(); entries.hasMoreElements();) {
                var entry = entries.nextElement();
                if (isBrowserSourceClass(entry.getName()))
                    assertNotNull("No baseline family member may leak through the overlay: " + entry.getName(),
                        candidate.getEntry(entry.getName()));
            }
            for (var entries = candidate.entries(); entries.hasMoreElements();) {
                var entry = entries.nextElement();
                if (!entry.getName().endsWith(".class")) continue;
                assertTrue("Only the PhoneBrowserView source family belongs in the overlay", isBrowserSourceClass(entry.getName()));
                String name = entry.getName().substring(0, entry.getName().length() - 6).replace('/', '.');
                assertOrigin(Class.forName(name, false, PhoneBrowserView.class.getClassLoader()), overlay);
            }
        }
    }

    private static boolean isBrowserSourceClass(String name) {
        return name.endsWith(".class") && (name.startsWith("dev/aicore/app/phone/browser/PhoneBrowserView") ||
            name.equals("dev/aicore/app/phone/browser/BrowserLoadingProgress.class"));
    }

    private static String required(String key) {
        String value = System.getProperty(key);
        assertNotNull("Root dispatch must bind " + key, value);
        assertFalse(key, value.isBlank());
        return value;
    }
    private static String digest(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
    private static void verifyFile(Path path, String expected) throws Exception {
        try (InputStream input = Files.newInputStream(path)) {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536]; int size;
            while ((size = input.read(buffer)) != -1) hash.update(buffer, 0, size);
            assertEquals("Artifact drift: " + path, expected, HexFormat.of().formatHex(hash.digest()));
        }
    }
    private static void verifyClass(Class<?> type, String expected, Path origin) throws Exception {
        String resource = "/" + type.getName().replace('.', '/') + ".class";
        try (InputStream input = type.getResourceAsStream(resource)) {
            assertNotNull(resource, input);
            assertEquals("Wrong loaded class: " + type.getName(), expected, digest(input.readAllBytes()));
        }
        assertOrigin(type, origin);
    }
    private static void assertOrigin(Class<?> type, Path origin) throws Exception {
        String resource = type.getName().replace('.', '/') + ".class";
        URL url = type.getResource("/" + resource);
        assertNotNull(resource, url);
        if (url.getProtocol().equals("jar")) {
            assertEquals("Wrong class jar: " + type.getName(), origin.toRealPath(),
                Path.of(((JarURLConnection) url.openConnection()).getJarFileURL().toURI()).toRealPath());
        } else {
            assertEquals("Only a bound jar or directory is accepted", "file", url.getProtocol());
            assertEquals("Wrong class directory: " + type.getName(), origin.resolve(resource).toRealPath(), Path.of(url.toURI()).toRealPath());
        }
    }

    @Override public void close() throws Exception {
        try {
            if (controller != null) {
                if (!paused) controller.pause();
                controller.stop().destroy();
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            }
            verifyIsolation();
            System.out.println("FENCES forbidden=" + forbidden.size() + " serviceProbes=" + serviceProbes.get() +
                " rootObservations=" + rootObservations.get() + " nativeInitializations=" + nativeInitializations.get() +
                " nativeObservations=" + nativeObservations.get() + " notificationRequests=" + notificationRequests.get() +
                " deliveredDenials=" + deliveredDenials);
        } finally {
            try {
                if (controller != null) {
                    PhoneActivity.Companion.getWorker().shutdown();
                    assertTrue("Fresh-process worker must terminate", PhoneActivity.Companion.getWorker().awaitTermination(3, TimeUnit.SECONDS));
                }
            } finally {
                if (frameClockOwned) {
                    ShadowChoreographer.setFrameDelay(oldFrameDelay);
                    ShadowChoreographer.setPaused(oldPaused);
                }
            }
        }
    }
}
