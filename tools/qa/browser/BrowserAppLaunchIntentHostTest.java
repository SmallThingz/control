package dev.aicore.app.phone.browser;

import android.app.Application;
import android.app.Dialog;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.UserManager;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.webkit.WebView;
import android.widget.TextView;
import dev.aicore.app.R;
import dev.aicore.app.phone.LocalApps;
import dev.aicore.app.phone.TermuxWorkspace;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowViewRootImpl;
import smallthingz.ui.text.view.ParagraphView;
import static org.junit.Assert.*;

/**
 * Actual Apps Activity and permission dialog, SDK 36 native graphics. Uses the same
 * control.apps.package / control.apps.sandbox and linked resources as the retained Apps
 * host suite. control.apps.expectedClasses must identify the loaded production classes.
 * Only the existing worker is read reflectively, to queue a finite barrier.
 * No launch-state mutation, provider fixture, real Termux installation or backend execution.
 * One case supplies static package/permission metadata and captures the real service Intent.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "en-rUS-w380dp-h640dp-port-mdpi",
    shadows = BrowserAppLaunchIntentHostTest.AppProcess.class,
    instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class BrowserAppLaunchIntentHostTest {
    private static final String ID = "launch-fixture";
    private static final String TITLE = "Launch fixture";
    private static final String SCRIPT = "printf 'reviewed launch fixture\\n'\n";
    private static final String HTML = "<!doctype html><title>Launch fixture</title><p>Static frontend</p>";

    @Implements(Application.class)
    public static class AppProcess extends ShadowApplication {
        @Implementation protected static String getProcessName() {
            return System.getProperty("control.apps.package") + ":browser_apps";
        }
    }

    @Test public void storeRefreshWhileOpeningStillShowsExactBackendApproval() throws Exception {
        try (var f = new Fixture(false)) {
            try (var gate = new Gate(f.worker)) {
                f.open();
                refresh(f.app); // Supersedes the explicit-open read before either read can finish.
            }
            Dialog dialog = f.approval();
            assertNotNull(text(dialog.getWindow().getDecorView(), f.app.getString(
                R.string.browser_app_backend_scope, "18766", SCRIPT)));
            assertEquals(f.origin, f.store.read(ID).getOriginId());
            f.assertNoApprovalOrDispatch();
        }
    }

    @Test public void refreshKeepsOpenConfirmationAndDenyCannotBeReplayed() throws Exception {
        try (var f = new Fixture(false)) {
            f.open();
            Dialog original = f.approval();
            f.focus(original);
            try (var gate = new Gate(f.worker)) { refresh(f.app); }
            f.drain();
            assertSame("Unchanged refresh retains the actual pending dialog", original, showingApproval());
            assertFalse("Dialog owns focus, not the Activity", f.activity.hasWindowFocus());
            click(action(original.getWindow().getDecorView(), f.app.getString(R.string.rc_main_cancel)));
            f.owner.windowFocusChanged(true);
            f.drain();
            refresh(f.app);
            f.drain();
            assertFalse(original.isShowing());
            assertNull(showingApproval());
            assertNotNull(f.page());
            f.assertNoApprovalOrDispatch();
        }
    }

    @Test public void pauseCancelsBlockedOpenAcrossResumeAndRefresh() throws Exception {
        try (var f = new Fixture(false)) {
            try (var gate = new Gate(f.worker)) {
                f.open();
                refresh(f.app);
                f.owner.windowFocusChanged(false).pause();
                f.owner.resume().windowFocusChanged(true);
                refresh(f.app);
            }
            f.drain();
            assertNull(showingApproval());
            assertNotNull(f.page());
            f.assertNoApprovalOrDispatch();
        }
    }

    @Test public void backCancelsBlockedOpenAndASeparateOpenCanAskAgain() throws Exception {
        try (var f = new Fixture(false)) {
            try (var gate = new Gate(f.worker)) {
                f.open();
                click(f.awaitAction(f.app.getString(R.string.browser_apps_back_to_list)));
                refresh(f.app);
            }
            f.drain();
            assertNull(showingApproval());
            assertNull(f.page());
            assertNotNull(f.awaitAction(TITLE));
            f.assertNoApprovalOrDispatch();
            f.open();
            assertNotNull("Only a new explicit open asks again", f.approval());
            f.assertNoApprovalOrDispatch();
        }
    }

    @Test public void disableCancelsBlockedOpenEvenIfEnabledAgain() throws Exception {
        try (var f = new Fixture(false)) {
            try (var gate = new Gate(f.worker)) {
                f.open();
                LocalApps.INSTANCE.setEnabled(f.app, false);
                LocalApps.INSTANCE.setEnabled(f.app, true);
                ShadowLooper.idleMainLooper();
            }
            f.drain();
            assertTrue(f.activity.isFinishing());
            assertNull(showingApproval());
            assertNull(f.page());
            f.assertNoApprovalOrDispatch();
        }
    }

    @Test public void replacementInstallationCannotInheritBlockedOpen() throws Exception {
        try (var f = new Fixture(false)) {
            try (var gate = new Gate(f.worker)) {
                f.open();
                Files.move(f.folder, f.app.getCacheDir().toPath().resolve("removed-launch-fixture"));
                writeFolder(f.folder, false);
                assertNotEquals(f.origin, f.store.read(ID).getOriginId());
                refresh(f.app);
            }
            f.drain();
            assertNull(showingApproval());
            assertNull(f.page());
            assertNotNull(f.awaitAction(TITLE));
            f.assertNoApprovalOrDispatch();
        }
    }

    @Test public void changedReviewedScriptCannotUseQueuedAllow() throws Exception {
        try (var f = new Fixture(false)) {
            f.open();
            Dialog original = f.approval();
            f.focus(original);
            try (var gate = new Gate(f.worker)) {
                click(action(original.getWindow().getDecorView(), f.app.getString(R.string.browser_app_backend_run)));
                f.owner.windowFocusChanged(true);
                Files.writeString(f.folder.resolve("start.sh"), "printf 'replacement script\\n'\n");
                refresh(f.app);
            }
            f.drain();
            assertFalse(original.isShowing());
            assertNull(showingApproval());
            assertNotNull(f.page());
            assertEquals("This is a script change within the same installation", f.origin, f.store.read(ID).getOriginId());
            f.assertNoApprovalOrDispatch();
            refresh(f.app);
            f.drain();
            assertNull("A later refresh must not revive the canceled Allow", showingApproval());
            f.assertNoApprovalOrDispatch();
        }
    }

    @Test public void bootApprovalSaveCannotReviveLaunchCanceledByPause() throws Exception {
        try (var f = new Fixture(true)) {
            f.open();
            Dialog original = f.approval();
            f.focus(original);
            try (var readGate = new Gate(f.worker)) {
                click(action(original.getWindow().getDecorView(), f.app.getString(R.string.browser_app_backend_run)));
                f.owner.windowFocusChanged(true);
            }
            // Finish validation on the worker without delivering its UI callback yet.
            f.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
            try (var saveGate = new Gate(f.worker)) {
                ShadowLooper.idleMainLooper(); // Validation enqueues the durable save behind this gate.
                f.owner.windowFocusChanged(false).pause();
            }
            f.drain();
            assertFalse(original.isShowing());
            assertNull(showingApproval());
            assertEquals("Accepted durable consent survives pause; its launch does not", 1,
                new LocalAppBootStore(f.app).approvals().size());
            f.assertNoApprovalOrDispatch();
        }
    }

    @Test public void allowWaitsForNormalFocusAndRechecksTheReviewedSnapshot() throws Exception {
        try (var f = new Fixture(false)) {
            f.open();
            Dialog original = f.approval();
            f.focus(original);
            click(action(original.getWindow().getDecorView(), f.app.getString(R.string.browser_app_backend_run)));
            assertFalse("Run dismisses its own focused dialog", original.isShowing());
            assertFalse("Window focus has not yet returned to the Activity", f.activity.hasWindowFocus());
            f.drain();
            assertNull("Do not silently publish a backend-less page while waiting for focus", f.page());
            f.assertNoApprovalOrDispatch();

            Files.writeString(f.folder.resolve("start.sh"), "printf 'changed during focus handback\\n'\n");
            // No refresh here: the normal window focus event itself must cause a fresh read.
            f.owner.windowFocusChanged(true);
            f.drain();
            assertNotNull(f.page());
            assertNull(showingApproval());
            f.assertNoApprovalOrDispatch();
        }
    }

    @Test public void lockedReadCancelsThePriorTapBeforeUnlockRefresh() throws Exception {
        try (var f = new Fixture(false)) {
            var keyguard = Shadows.shadowOf(f.app.getSystemService(KeyguardManager.class));
            try {
                try (var gate = new Gate(f.worker)) {
                    f.open();
                    keyguard.setIsDeviceLocked(true);
                    refresh(f.app);
                }
                f.drain();
                assertNull(showingApproval());
                assertNotNull(f.page());
                f.assertNoApprovalOrDispatch();
                keyguard.setIsDeviceLocked(false);
                refresh(f.app);
                f.drain();
                assertNull("Unlock and refresh cannot resurrect the earlier tap", showingApproval());
                assertNotNull(f.page());
                f.assertNoApprovalOrDispatch();
            } finally { keyguard.setIsDeviceLocked(false); }
        }
    }

    @Test public void queuedRefreshPreservesBootSaveFailureForOnlyTheReviewedRevision() throws Exception {
        try (var f = new Fixture(true)) {
            LocalAppBootStore approvals = new LocalAppBootStore(f.app);
            for (int i = 1; i <= 8; i++) {
                assertTrue(approvals.approve(new LocalAppBootApproval("occupied-" + i,
                    String.format(java.util.Locale.ROOT, "%032x", i),
                    LocalBackendSessionKt.backendApproval("occupied " + i, null))));
            }
            f.open();
            Dialog original = f.approval();
            f.focus(original);
            try (var readGate = new Gate(f.worker)) {
                click(action(original.getWindow().getDecorView(), f.app.getString(R.string.browser_app_backend_run)));
                f.owner.windowFocusChanged(true);
            }
            f.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
            try (var saveGate = new Gate(f.worker)) {
                ShadowLooper.idleMainLooper(); // Queue the real capacity-limited save first.
                refresh(f.app); // Its later read must not overwrite the failed-save status.
            }
            f.drain();
            String failure = f.app.getString(R.string.browser_app_backend_boot_not_saved);
            assertNotNull(text(f.decor, failure));
            assertNull(f.page());
            assertNull(showingApproval());
            assertEquals(8, approvals.approvals().size());
            f.assertNoApprovalOrDispatch();
            refresh(f.app);
            f.drain();
            assertNotNull("Same revision keeps the failed-save result", text(f.decor, failure));
            assertNull(f.page());

            Files.writeString(f.folder.resolve("start.sh"), "printf 'new revision after save failure\\n'\n");
            refresh(f.app);
            f.drain();
            assertNull("The old failure cannot label a different revision", text(f.decor, failure));
            assertNotNull(f.page());
            assertNull(showingApproval());
            f.assertNoApprovalOrDispatch();
        }
    }

    @Test public void unchangedAllowSurvivesRefreshAndHandsOffExactlyOnceAfterFocusReturns() throws Exception {
        var priorThreads = Thread.getAllStackTraces().keySet();
        var leases = new ArrayList<Thread>();
        try {
            try (var f = new Fixture(false)) {
                admitSyntheticTermux(f.app);
                assertEquals("Actual static admission accepts the synthetic target", "probe_required",
                    TermuxWorkspace.INSTANCE.accessState(f.activity));
                f.open();
                Dialog original = f.approval();
                f.focus(original);
                try (var gate = new Gate(f.worker)) {
                    click(action(original.getWindow().getDecorView(), f.app.getString(R.string.browser_app_backend_run)));
                    assertFalse(original.isShowing());
                    assertFalse(f.activity.hasWindowFocus());
                    refresh(f.app);
                }
                f.drain();
                f.assertNoApprovalOrDispatch();
                assertNull("Confirmed launch waits for normal focus handback", f.page());

                f.owner.windowFocusChanged(true);
                f.drain();
                for (Thread thread : Thread.getAllStackTraces().keySet()) {
                    if (!priorThreads.contains(thread) && thread.getName().equals("Local backend lease")) leases.add(thread);
                }
                assertEquals("Actual LocalBackendSession is observing its private lease", 1, leases.size());
                List<Intent> commands = Shadows.shadowOf(f.app).getAllStartedServices();
                assertEquals("Exactly one actual Context service handoff", 1, commands.size());
                Intent command = commands.get(0);
                assertEquals("com.termux.RUN_COMMAND", command.getAction());
                assertEquals(new ComponentName("com.termux", "com.termux.app.RunCommandService"), command.getComponent());
                assertEquals("/data/data/com.termux/files/usr/bin/setsid", command.getStringExtra("com.termux.RUN_COMMAND_PATH"));
                assertEquals(SCRIPT, command.getStringExtra("com.termux.RUN_COMMAND_STDIN"));
                assertEquals("/data/data/com.termux/files/home", command.getStringExtra("com.termux.RUN_COMMAND_WORKDIR"));
                assertTrue(command.getBooleanExtra("com.termux.RUN_COMMAND_BACKGROUND", false));
                assertFalse(command.hasExtra("com.termux.RUN_COMMAND_PENDING_INTENT"));
                String[] arguments = command.getStringArrayExtra("com.termux.RUN_COMMAND_ARGUMENTS");
                assertNotNull(arguments);
                assertEquals("https://" + f.origin + "-control-app.invalid", arguments[4]);
                assertEquals("18766", arguments[5]);
                assertEquals(LocalBackendSessionKt.backendApproval(SCRIPT, 18766), f.app.getSharedPreferences(
                    "browser_app_backend_approvals", Context.MODE_PRIVATE).getString(f.origin, null));

                refresh(f.app);
                f.drain();
                refresh(f.app);
                f.drain();
                assertEquals("Consumed launch cannot be dispatched by later refreshes", 1,
                    Shadows.shadowOf(f.app).getAllStartedServices().size());
                assertNull(showingApproval());
            }
        } finally {
            // No peer ever connects and no script runs; Activity destruction closes accept().
            for (Thread lease : leases) {
                lease.join(3000);
                assertFalse("Activity teardown reaped the actual lease observer", lease.isAlive());
            }
        }
    }

    private static void admitSyntheticTermux(Application app) {
        ApplicationInfo application = new ApplicationInfo();
        application.packageName = "com.termux";
        application.uid = 19321;
        application.enabled = true;
        application.flags = ApplicationInfo.FLAG_INSTALLED;
        ActivityInfo activity = new ActivityInfo();
        activity.packageName = application.packageName;
        activity.name = "com.termux.app.TermuxActivity";
        activity.applicationInfo = application;
        activity.enabled = true;
        activity.exported = true;
        ServiceInfo service = new ServiceInfo();
        service.packageName = application.packageName;
        service.name = "com.termux.app.RunCommandService";
        service.applicationInfo = application;
        service.enabled = true;
        service.exported = true;
        service.permission = "com.termux.permission.RUN_COMMAND";
        PackageInfo installed = new PackageInfo();
        installed.packageName = application.packageName;
        installed.applicationInfo = application;
        installed.activities = new ActivityInfo[] { activity };
        installed.services = new ServiceInfo[] { service };
        var packages = Shadows.shadowOf(app.getPackageManager());
        packages.installPackage(installed);
        ResolveInfo launcher = new ResolveInfo();
        launcher.activityInfo = activity;
        packages.addResolveInfoForIntent(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(application.packageName), launcher);
        Shadows.shadowOf(app).grantPermissions(service.permission);
    }

    private static void writeFolder(Path folder, boolean boot) throws Exception {
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("title.txt"), TITLE);
        Files.writeString(folder.resolve("index.html"), HTML);
        Files.writeString(folder.resolve("start.sh"), SCRIPT);
        Files.writeString(folder.resolve("backend.port"), "18766\n");
        if (boot) Files.writeString(folder.resolve("autostart"), "boot\n");
    }

    private static void refresh(Application app) {
        app.sendBroadcast(new Intent(BrowserAppStore.ACTION_CHANGED).setPackage(app.getPackageName()));
        ShadowLooper.idleMainLooper();
    }

    private static final class Fixture implements AutoCloseable {
        final Application app = RuntimeEnvironment.getApplication();
        final BrowserAppStore store = new BrowserAppStore(app);
        final Path folder;
        final String origin;
        final ActivityController<BrowserAppsActivity> owner;
        final BrowserAppsActivity activity;
        final View decor;
        final ThreadPoolExecutor worker;

        Fixture(boolean boot) throws Exception {
            Path expected = Path.of(System.getProperty("control.apps.expectedClasses"));
            String resource = "dev/aicore/app/phone/browser/BrowserAppsActivity.class";
            assertEquals(expected.resolve(resource).toRealPath(),
                Path.of(BrowserAppsActivity.class.getResource("/" + resource).toURI()).toRealPath());
            assertEquals(System.getProperty("control.apps.package"), app.getPackageName());
            Path sandbox = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
            assertTrue(app.getDataDir().toPath().toRealPath().startsWith(sandbox));
            assertTrue(app.getNoBackupFilesDir().toPath().toRealPath().startsWith(sandbox));
            ActivityInfo info = app.getPackageManager().getActivityInfo(new ComponentName(app, BrowserAppsActivity.class), 0);
            assertFalse(info.exported);
            assertEquals(app.getPackageName() + ":browser_apps", info.processName);
            Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
            assertTrue(store.list().isEmpty());
            folder = app.getFilesDir().toPath().resolve("apps/" + ID);
            writeFolder(folder, boot);
            origin = store.read(ID).getOriginId();
            owner = Robolectric.buildActivity(BrowserAppsActivity.class, new Intent(app, BrowserAppsActivity.class))
                .setup().visible().windowFocusChanged(true);
            activity = owner.get();
            decor = activity.getWindow().getDecorView();
            awaitAction(TITLE);
            Field field = BrowserAppsActivity.class.getDeclaredField("worker$delegate");
            field.setAccessible(true);
            worker = (ThreadPoolExecutor) ((kotlin.Lazy<?>) field.get(activity)).getValue();
            assertNoApprovalOrDispatch();
        }

        void open() throws Exception { click(awaitAction(TITLE)); }

        View awaitAction(String label) throws Exception {
            return await(decor, () -> action(decor, label), label);
        }

        Dialog approval() throws Exception {
            Dialog dialog = await(decor, BrowserAppLaunchIntentHostTest::showingApproval,
                "backend approval after read-generation refresh");
            layout(dialog.getWindow().getDecorView());
            assertNotNull(text(dialog.getWindow().getDecorView(), app.getString(R.string.browser_app_backend_title)));
            return dialog;
        }

        void focus(Dialog dialog) {
            owner.windowFocusChanged(false);
            View window = dialog.getWindow().getDecorView();
            ShadowViewRootImpl root = Shadow.extract(window.getParent());
            root.callDispatchResized();
            root.callWindowFocusChanged(true);
            ShadowLooper.idleMainLooper();
            layout(window);
            assertTrue(window.hasWindowFocus());
        }

        void drain() throws Exception {
            for (int i = 0; i < 4; i++) {
                worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
                ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(150));
                layout(decor);
            }
        }

        WebView page() {
            return descendants(decor).stream().filter(WebView.class::isInstance).map(WebView.class::cast)
                .filter(view -> view.getUrl() != null).findFirst().orElse(null);
        }

        void assertNoApprovalOrDispatch() {
            assertTrue("No foreground startup grant was written", app.getSharedPreferences(
                "browser_app_backend_approvals", Context.MODE_PRIVATE).getAll().isEmpty());
            assertTrue("No service dispatch, including Termux", Shadows.shadowOf(app).getAllStartedServices().isEmpty());
        }

        @Override public void close() throws Exception {
            try { owner.close(); }
            finally {
                assertTrue("Activity-owned worker terminated after destruction", worker.awaitTermination(5, TimeUnit.SECONDS));
            }
        }
    }

    private static final class Gate implements AutoCloseable {
        private final CountDownLatch release = new CountDownLatch(1);
        private final CountDownLatch done = new CountDownLatch(1);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();

        Gate(ThreadPoolExecutor worker) throws Exception {
            CountDownLatch entered = new CountDownLatch(1);
            worker.execute(() -> {
                entered.countDown();
                try { assertTrue("Finite worker barrier timed out", release.await(10, TimeUnit.SECONDS)); }
                catch (Throwable problem) { failure.set(problem); }
                finally { done.countDown(); }
            });
            assertTrue("Existing Activity worker reached barrier", entered.await(3, TimeUnit.SECONDS));
        }

        @Override public void close() throws Exception {
            release.countDown();
            assertTrue("Worker barrier was reaped", done.await(3, TimeUnit.SECONDS));
            if (failure.get() != null) throw new AssertionError(failure.get());
        }
    }

    private static Dialog showingApproval() {
        Dialog dialog = ShadowDialog.getLatestDialog();
        if (dialog == null || !dialog.isShowing() || dialog.getWindow() == null) return null;
        View decor = dialog.getWindow().getDecorView();
        layout(decor);
        Context context = dialog.getContext();
        return text(decor, context.getString(R.string.browser_app_backend_title)) != null &&
            action(decor, context.getString(R.string.browser_app_backend_run)) != null ? dialog : null;
    }

    private static <T> T await(View decor, Supplier<T> get, String description) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(6).toNanos();
        do {
            layout(decor);
            ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(48));
            T result = get.get();
            if (result != null) return result;
            Thread.sleep(15);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Missing visible " + description);
    }

    private static void layout(View view) {
        view.measure(View.MeasureSpec.makeMeasureSpec(380, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 380, 640);
    }

    private static void click(View view) {
        assertNotNull("Visible semantic action", view);
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
    }

    private static View action(View root, String label) {
        for (View view : descendants(root)) {
            AccessibilityNodeInfo info = view.createAccessibilityNodeInfo();
            if (info == null) continue;
            try {
                boolean same = (info.getText() != null && label.contentEquals(info.getText())) ||
                    (info.getContentDescription() != null && label.contentEquals(info.getContentDescription()));
                if (same && info.isEnabled() && info.isVisibleToUser() &&
                    info.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)) return view;
            } finally { info.recycle(); }
        }
        return null;
    }

    private static View text(View root, String label) {
        for (View view : descendants(root)) {
            if (view instanceof TextView text && label.contentEquals(text.getText())) return text;
            if (view instanceof ParagraphView paragraph && label.equals(paragraph.getText())) return paragraph;
        }
        return null;
    }

    private static List<View> descendants(View view) {
        var result = new ArrayList<View>();
        if (!view.isShown()) return result;
        result.add(view);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) result.addAll(descendants(group.getChildAt(i)));
        }
        return result;
    }
}
