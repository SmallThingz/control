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
 * Retained viewport fixture binding: 037afca + renderer guard, not pristine 037afca.
 * PhoneActivity bytes are unchanged through 41466; exact hashes below remain binding.
 * Only external boundaries are shadowed. The exact PhoneActivity owns routing,
 * configuration handling, rebuilding, viewport capture/restoration, and lifecycle.
 * No private product-state access and no calls to PhoneAppearanceViewport.
 *
 * Each arm needs its own fresh JVM/sandbox. Dispatch properties (no generated JSON):
 * control.actualActivity.rootAdmitted=true; control.actualActivity.sandboxRoot;
 * control.viewport.arm=baseline|candidate; control.viewport.classpathSha256;
 * control.viewport.sharedOverlay; control.viewport.sharedScreenSha256;
 * candidate only: control.viewport.activityOverlay; control.viewport.activitySha256.
 * Shared overlay path/hash MUST be identical in both arms. Candidate overlay must
 * contain all PhoneActivity.kt compiler outputs, with the original module/friend ABI.
 * SHA values are frozen at dispatch, never computed from loaded inputs as expectations.
 *
 * Uses Carver's immutable resources/native-assets paths below. Dispatch must link
 * java.io.tmpdir/robolectric-nativeruntime-assets to NATIVE_ASSETS before launching.
 * The pending-notification lifecycle cases use this host's unchanged external fences
 * with a separate dispatch-only rebind to full 9fe/d93, plus the candidate's complete
 * PhoneActivity source overlay. The retained runtime copy records exact bindings.
 * They model a grant observed before the result callback, not a lost Android callback.
 * Run only with the authorized serial slot and fresh per-case sandbox.
 */
public final class CurrentPhoneActivityViewportHost implements AutoCloseable {
    private static final Path OUTPUT = Path.of("/dev/shm/control-fresh-compile-rqednrxx/outputs");
    private static final Path APP_JAR = OUTPUT.resolve("app/intermediates/compile_app_classes_jar/release/bundleReleaseClassesToCompileJar/classes.jar");
    private static final Path SHARED_JAR = OUTPUT.resolve("native-ui/intermediates/runtime_library_classes_jar/release/bundleLibRuntimeToJarRelease/classes.jar");
    private static final Path APP_R = OUTPUT.resolve("app/intermediates/compile_and_runtime_r_class_jar/release/processReleaseResources/R.jar");
    private static final Path SHARED_R = OUTPUT.resolve("native-ui/intermediates/compile_r_class_jar/release/generateReleaseRFile/R.jar");
    private static final Path MANIFEST = OUTPUT.resolve("app/intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml");
    private static final Path RESOURCES = Path.of("/dev/shm/control-browser-host-20261129-fE0Zus/resources-binary.ap_");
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
    private int deliveredNotificationCallbacks;
    private boolean notificationGrantedExternally;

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
        return openFreshOnboarding(true);
    }

    public PhoneActivity openFreshOnboardingWithPendingNotification() throws Exception {
        return openFreshOnboarding(false);
    }

    private PhoneActivity openFreshOnboarding(boolean deliverInitialDenial) throws Exception {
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
        if (deliverInitialDenial) deliverRecordedNotification(PackageManager.PERMISSION_DENIED);
        settle();
        verifyIsolation();
        return activity;
    }

    public void deliverRecordedNotification(int result) {
        NotificationBoundary boundary = Shadow.extract(activity);
        ShadowActivity.PermissionsRequest request = boundary.recordedNotification();
        assertNotNull("Actual first-run code must request notification access", request);
        assertEquals(1, notificationRequests.get());
        assertArrayEquals(new String[]{Manifest.permission.POST_NOTIFICATIONS}, request.requestedPermissions);
        activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions.clone(),
            new int[]{result});
        deliveredNotificationCallbacks++;
        if (result == PackageManager.PERMISSION_DENIED) deliveredDenials++;
    }

    public void loseFocus() {
        controller.windowFocusChanged(false);
        assertFalse(activity.hasWindowFocus());
    }

    public void pause() {
        controller.pause();
    }

    public void resume() throws Exception {
        controller.resume();
        settle();
    }

    public void regainFocus() throws Exception {
        controller.windowFocusChanged(true);
        settle();
        assertTrue(activity.hasWindowFocus());
    }

    public void grantNotificationPermissionExternally() {
        // Model only an external OS permission transition; never touch product state
        // or supply its result callback here. Channel availability stays false.
        Shadows.shadowOf(activity.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        notificationGrantedExternally = true;
        assertEquals(PackageManager.PERMISSION_GRANTED, activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS));
    }

    public void assertNotificationBoundary(int callbacks) {
        assertEquals("No prompt replay", 1, notificationRequests.get());
        assertEquals(callbacks, deliveredNotificationCallbacks);
        verifyIsolation();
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
        assertFalse("Onboarding must remain incomplete", app.getSharedPreferences("rc.onboarding", 0).contains("complete"));
        assertFalse(app.getSystemService(NotificationManager.class).areNotificationsEnabled());
        assertEquals(notificationGrantedExternally ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED,
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS));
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
        String arm = required("control.viewport.arm");
        assertTrue(Set.of("baseline", "candidate").contains(arm));
        assertEquals(required("control.viewport.classpathSha256"), digest(System.getProperty("java.class.path").getBytes(StandardCharsets.UTF_8)));
        verifyFile(APP_JAR, "cffd238df764b1dc03b0345deedb1a8920fc94a6557c570404cc30a5be8c70e8");
        verifyFile(SHARED_JAR, "719ac14ef2640475fc489463433490026b4b51567b966d6e26b61d99094d186c");
        verifyFile(APP_R, "b4326679228de6231f6448817c47a9fd6f94db8cff0d13f1f5fc5db8fad60ef3");
        verifyFile(SHARED_R, "427df53d5109795a204d26c794826493337502fe82a1837ebe5d105e32e0a3cb");
        verifyFile(MANIFEST, "aafc0f4079f4605752dbfc87de0a0e65b7f22bc96a1825195f8c71adf3a325f2");
        verifyFile(RESOURCES, "019652e769efd985e4d943656641fc853781dc67c2c26cf499667b01371aed8e");
        if (arm.equals("baseline")) {
            verifyClass(PhoneActivity.class, BASE_ACTIVITY_SHA, APP_JAR);
        } else {
            String candidate = required("control.viewport.activitySha256");
            assertNotEquals("Candidate cannot silently load baseline", BASE_ACTIVITY_SHA, candidate);
            verifyClass(PhoneActivity.class, candidate, Path.of(required("control.viewport.activityOverlay")));
        }
        verifyClass(PhoneAppearance.class, "347f6284a129e0c0c477b18fa992a81ea0d97ff74cbba032bb06b0456ed66c2a", APP_JAR);
        verifyClass(PhoneAppearanceViewport.class, "71e4e02c191178a3d4148d47203b37777b2ac30c0d3b5e2d6e91361a92060d44", APP_JAR);
        verifyClass(ReverbPermissionOnboardingScreen.class, required("control.viewport.sharedScreenSha256"),
            Path.of(required("control.viewport.sharedOverlay")));
        assertOrigin(dev.aicore.app.R.string.class, APP_R);
        assertOrigin(dev.aicore.app.R.style.class, APP_R);
        // AGP's app runtime R jar also contains the linked shared namespace IDs.
        assertOrigin(smallthingz.ui.R.string.class, APP_R);
        Properties config = new Properties();
        try (InputStream input = CurrentPhoneActivityViewportHost.class.getClassLoader()
                .getResourceAsStream("com/android/tools/test_config.properties")) {
            assertNotNull("Current binary-resource config required", input);
            config.load(input);
        }
        assertEquals(MANIFEST.toRealPath(), Path.of(config.getProperty("android_merged_manifest")).toRealPath());
        assertEquals(RESOURCES.toRealPath(), Path.of(config.getProperty("android_resource_apk")).toRealPath());
        assertEquals("dev.aicore.app", config.getProperty("android_custom_package"));
        assertEquals(NATIVE_ASSETS.toRealPath(), Path.of(System.getProperty("java.io.tmpdir"),
            "robolectric-nativeruntime-assets").toRealPath());
        System.out.println("BOUND arm=" + arm + " app=037afca+renderer-guard PhoneActivity-unchanged-through=41466 shared-base=0ab + identical accessor overlay; exact artifact/class hashes checked");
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
                controller.pause().stop().destroy();
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            }
            verifyIsolation();
            System.out.println("FENCES forbidden=" + forbidden.size() + " serviceProbes=" + serviceProbes.get() +
                " rootObservations=" + rootObservations.get() + " nativeInitializations=" + nativeInitializations.get() +
                " nativeObservations=" + nativeObservations.get() + " notificationRequests=" + notificationRequests.get() +
                " deliveredDenials=" + deliveredDenials + " deliveredNotificationCallbacks=" + deliveredNotificationCallbacks);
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
