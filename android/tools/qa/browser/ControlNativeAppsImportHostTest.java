package dev.aicore.app.phone.browser;

import android.app.Activity;
import android.app.Application;
import android.app.KeyguardManager;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import app.smallthingz.injector.NativePluginSource;
import app.smallthingz.injector.PluginDetailActivity;
import app.smallthingz.injector.PluginDetailModel;
import app.smallthingz.injector.PluginStore;
import app.smallthingz.injector.InstalledPlugin;
import app.smallthingz.injector.DeviceTweaks;
import dev.aicore.app.phone.ControlApplication;
import dev.aicore.app.phone.LocalApps;
import dev.aicore.app.phone.PersonalAppsGit;
import dev.aicore.app.phone.PersonalAppsOperation;
import dev.aicore.app.phone.PersonalAppsRepository;
import dev.aicore.app.phone.PersonalAppsSelection;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.FileVisitResult;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.zip.ZipInputStream;
import kotlin.Unit;
import org.json.JSONObject;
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
import org.robolectric.annotation.Resetter;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;
import smallthingz.ui.components.NativeMaterialButtonView;
import smallthingz.ui.reverb.ReverbBrowserPanelSettingRow;
import smallthingz.ui.common.NativeSurfaceInputAdmission;
import static dev.aicore.app.phone.browser.PersonalAppsRepositoryPreviewHostTest.consumePreview;
import static dev.aicore.app.phone.browser.PersonalAppsRepositoryPreviewHostTest.git;
import static org.junit.Assert.*;

/** One consumer flow with actual tracked-source publication, packaging, FileProvider, hosted
 * Detail, Back and keyboard reopen. Only Termux transport and Android process/lifecycle delivery are simulated;
 * both Activities run in the host JVM despite their production manifest process separation.
 * Final explicit Install is held before worker execution while Back retires the source URI.
 * It installs disabled; no hook, MCP, privilege or device workflow runs.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = ControlApplication.class,
    qualifiers = "en-rUS-w380dp-h640dp-port-mdpi",
    shadows = {ControlNativeAppsImportHostTest.RoutedProcess.class,
        PersonalAppsRepositoryPreviewHostTest.TermuxPaths.class},
    instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class ControlNativeAppsImportHostTest {
    private static final int WIDTH = 380, HEIGHT = 640;

    @Implements(Application.class)
    public static class RoutedProcess extends ShadowApplication {
        private static String suffix = ""; // Application creation precedes the test: main owns host install.
        @Implementation protected static String getProcessName() {
            return System.getProperty("control.apps.package") + suffix;
        }
        @Resetter public static void resetProcess() { suffix = ""; }
    }

    private static void process(Application app, String suffix) {
        assertTrue(suffix.isEmpty() || suffix.equals(":browser_apps"));
        RoutedProcess.suffix = suffix;
        assertEquals(app.getPackageName() + suffix, Application.getProcessName());
    }

    @Test public void preparedReviewCannotOpenAfterRepositorySelectionChanges() throws Exception {
        assertPreparedReviewRejected(true);
    }

    @Test public void preparedReviewCannotOpenAfterPhoneLocksWithSameSelection() throws Exception {
        assertPreparedReviewRejected(false);
    }

    private static void assertPreparedReviewRejected(boolean switchRepository) throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        process(app, "");
        assertProductionClass(BrowserAppsActivity.class, "control.apps.expectedClasses");
        assertProductionClass(PersonalAppsRepository.class, "control.apps.expectedClasses");
        Path sandbox = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
        assertTrue(app.getDataDir().toPath().toRealPath().startsWith(sandbox));
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        keyguard.setIsDeviceLocked(false);
        keyguard.setKeyguardLocked(false);

        // This constructor uses the production commit operation with notification delivery held.
        PersonalAppsRepository repository = new PersonalAppsRepository(app.getFilesDir(), app.getNoBackupFilesDir(),
            System.getProperty("control.apps.termuxHome"), () -> null);
        PersonalAppsSelection first = nativePreview(repository, "first", "Caffeine");
        PersonalAppsSelection next = switchRepository ? nativePreview(repository, "second", "Current Caffeine") : first;
        repository.save(first, null);
        BrowserAppStore browserApps = new BrowserAppStore(app);
        var local = browserApps.put("local-notes", "Local notes", "<p>Local edit</p>");
        PluginStore plugins = new PluginStore(app);
        var packageBytes = new ByteArrayOutputStream();
        NativePluginSource.writePackage(repository.generationDirectory(first.getPreview()).toPath()
            .resolve("caffeine").toFile(), packageBytes);
        InstalledPlugin installed = plugins.install(new ByteArrayInputStream(packageBytes.toByteArray()), false);
        assertFalse(installed.getEnabled());

        var instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation();
        instrumentation.setInTouchMode(false);
        process(app, ":browser_apps");
        var caller = Robolectric.buildActivity(BrowserAppsActivity.class, new Intent(app, BrowserAppsActivity.class))
            .setup().visible().windowFocusChanged(true);
        BrowserAppsActivity activity = caller.get();
        ExecutorService worker = callerWorker(activity);
        CountDownLatch releasePrepare = new CountDownLatch(1);
        String lease = null;
        try {
            View window = activity.getWindow().getDecorView();
            await(window, () -> nativeRow(window, "Caffeine"), "initial native source row");
            reachNativeRowByKeyboard(window, "Caffeine");
            View oldRow = nativeRow(window, "Caffeine");
            assertSame(oldRow, window.findFocus());
            var blocked = worker.submit(() -> {
                assertTrue("Prepare barrier timed out", releasePrepare.await(10, TimeUnit.SECONDS));
                return null;
            });
            key(window, KeyEvent.KEYCODE_ENTER);
            lease = ReflectionHelpers.getField(activity, "nativeReviewLease");
            assertNotNull("Native activation must pin before preparing", lease);
            assertNotNull("The keyboard activation owns a pending focus return",
                ReflectionHelpers.getField(activity, "nativeFocusReturn"));
            long ticket = ReflectionHelpers.getField(activity, "generation");
            var prepared = worker.submit(() -> {});
            releasePrepare.countDown();
            blocked.get(10, TimeUnit.SECONDS);
            prepared.get(10, TimeUnit.SECONDS);
            // FIFO proves the real preparation has posted its UI callback. Main has yet to deliver it.
            Path archive = repository.reviewArchive(lease).toPath();
            Path stage = archive.resolveSibling(lease + ".part");
            Path owner = app.getNoBackupFilesDir().toPath().resolve("apps-repository/viewers").resolve(lease);
            assertTrue(Files.size(archive) > 0);
            assertEquals(first.getPreview(), Files.readAllLines(owner).get(0));
            assertFalse(Files.exists(stage));
            assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());

            if (switchRepository) repository.save(next, first);
            else keyguard.setIsDeviceLocked(true);
            assertEquals(next, new PersonalAppsRepository(app).read());
            assertEquals(!switchRepository, app.getSystemService(KeyguardManager.class).isDeviceLocked());
            assertTrue(activity.hasWindowFocus());
            assertTrue((Boolean) ReflectionHelpers.getField(activity, "resumed"));
            assertTrue(LocalApps.INSTANCE.isEnabled(app));
            assertEquals("No change notification has invalidated the read ticket", ticket,
                ((Number) ReflectionHelpers.getField(activity, "generation")).longValue());
            settle(window);
            assertNull("The already-prepared archive must not open a review",
                Shadows.shadowOf(activity).getNextStartedActivityForResult());
            assertFalse(Files.exists(owner));
            assertFalse(Files.exists(archive));
            assertFalse(Files.exists(stage));
            assertNull(ReflectionHelpers.getField(activity, "nativeReviewLease"));
            assertNull(ReflectionHelpers.getField(activity, "nativeFocusReturn"));
            assertFalse(oldRow.isAttachedToWindow());

            keyguard.setIsDeviceLocked(false);
            String title = switchRepository ? "Current Caffeine" : "Caffeine";
            await(window, () -> nativeRow(window, title), "current native source row");
            reachNativeRowByKeyboard(window, title);
            assertSame(nativeRow(window, title), window.findFocus());
            if (switchRepository) capture(window, "selection-handoff-current-source");
            assertEquals(local.getOriginId(), browserApps.read("local-notes").getOriginId());
            assertEquals("<p>Local edit</p>", browserApps.read("local-notes").getHtml());
            InstalledPlugin current = plugins.get("caffeine");
            assertNotNull(current);
            assertEquals(installed.getInstallationId(), current.getInstallationId());
            assertFalse(current.getEnabled());
        } finally {
            releasePrepare.countDown();
            keyguard.setIsDeviceLocked(false);
            try {
                caller.close();
                assertTrue("Caller worker drained", worker.awaitTermination(10, TimeUnit.SECONDS));
                if (lease != null) repository.release(lease);
                releaseOwnedDirectoryPermissions(app, sandbox, installed);
            } finally {
                process(app, "");
                instrumentation.setInTouchMode(true);
            }
        }
    }

    private static PersonalAppsSelection nativePreview(PersonalAppsRepository repository, String account, String name)
        throws Exception {
        String home = System.getProperty("control.apps.termuxHome");
        var selection = PersonalAppsSelection.Companion.create(account, "https://apps.test/" + account, false, home);
        String generation = UUID.randomUUID().toString();
        Path source = Files.createDirectories(repository.getPreviews().toPath().resolve(generation).resolve("caffeine"));
        Path fixture = Path.of(System.getProperty("control.apps.nativeFixture"));
        for (String hook : List.of("acquire.json", "release.json")) Files.copy(fixture.resolve(hook), source.resolve(hook));
        var manifest = new JSONObject(Files.readString(fixture.resolve("plugin.json"))).put("name", name);
        Files.writeString(source.resolve("plugin.json"), manifest.toString());
        Files.writeString(source.getParent().resolve(".control-preview"), "1");
        return selection.copy(selection.getAccount(), selection.getRemote(), selection.getGithubCli(),
            selection.getCheckout(), generation);
    }

    @Test public void trackedNativeSourceOpensPrivateReviewAndBackRestoresRecreatedCaller() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        process(app, "");
        Path sandbox = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
        assertTrue(app.getDataDir().toPath().toRealPath().startsWith(sandbox));
        assertProductionClass(ControlApplication.class, "control.apps.expectedClasses");
        assertProductionClass(PluginDetailModel.class, "control.apps.expectedPluginClasses");
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        keyguard.setIsDeviceLocked(false);
        keyguard.setKeyguardLocked(false);
        BrowserAppLaunchIntentHostTest.admitSyntheticTermux(app);
        Path home = Files.createDirectories(Path.of(System.getProperty("control.apps.termuxHome")));
        assertTrue(home.toRealPath().startsWith(sandbox));
        PersonalAppsSelection selection = PersonalAppsSelection.Companion.create(
            "fixture", "https://apps.test/apps", false, home.toString());
        Path checkout = Files.createDirectories(Path.of(selection.getCheckout()));
        git(checkout, "init", "-b", "main");
        git(checkout, "remote", "add", "origin", selection.getRemote());
        Files.writeString(checkout.resolve(".git/control-managed"), "1\n");
        Path source = Files.createDirectories(checkout.resolve("caffeine"));
        Path fixture = Path.of(System.getProperty("control.apps.nativeFixture"));
        for (String name : List.of("plugin.json", "acquire.json", "release.json"))
            Files.copy(fixture.resolve(name), source.resolve(name));
        Files.writeString(source.resolve("notes.bin"), "tracked source closure");
        git(checkout, "add", ".");
        git(checkout, "commit", "-m", "native source fixture");
        git(checkout, "update-ref", "refs/control/synced", "HEAD");
        Files.writeString(source.resolve("private.txt"), "untracked private data");
        Path commands = Files.createDirectories(home.resolve("fixture-bin"));
        Path gitShim = commands.resolve("git");
        Files.writeString(gitShim, "#!/bin/bash\nexec /usr/bin/git -c protocol.allow=never \"$@\"\n");
        assertTrue(gitShim.toFile().setExecutable(true));
        PersonalAppsRepository repository = new PersonalAppsRepository(app);
        repository.save(selection, null); // Selection only; the shipped Preview path publishes the generation.
        AtomicInteger completions = new AtomicInteger();
        try (var subscriber = PersonalAppsGit.INSTANCE.run(app, selection, PersonalAppsOperation.PREVIEW,
                ignored -> { completions.incrementAndGet(); return Unit.INSTANCE; })) {
            Intent preview = await(null, () -> {
                List<Intent> intents = Shadows.shadowOf(app).getAllStartedServices();
                return intents.isEmpty() ? null : intents.get(0);
            }, "captured Preview Intent");
            FutureTask<String> transport = new FutureTask<>(() -> consumePreview(preview, home, commands, checkout));
            Thread consumer = new Thread(transport, "Offline native-source Preview");
            consumer.start();
            try {
                await(null, () -> completions.get() == 1 ? Boolean.TRUE : null, "native source publication");
                assertEquals("", transport.get(15, TimeUnit.SECONDS));
            } finally { consumer.join(15000); assertFalse(consumer.isAlive()); }
        }
        assertFalse(PersonalAppsGit.INSTANCE.getBusy());
        String generation = repository.read().getPreview();
        assertNotNull(generation);
        Path published = repository.generationDirectory(generation).toPath().resolve("caffeine");
        assertEquals("tracked source closure", Files.readString(published.resolve("notes.bin")));
        assertFalse(Files.exists(published.resolve("private.txt")));
        PluginStore store = new PluginStore(app);
        assertTrue(store.list().isEmpty());

        Intent listIntent = new Intent(app, BrowserAppsActivity.class);
        // API 36 ViewRoot sends display touch mode through IWindowManager. Robolectric 4.18.1
        // only propagates it from the older IWindowSession into its add-window mode flag.
        // Establish keyboard input before all windows, without later focus/mode repair.
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false);
        assertFalse(org.robolectric.shadows.ShadowWindowManagerGlobal.getInTouchMode());
        process(app, ":browser_apps");
        ActivityController<BrowserAppsActivity> caller = Robolectric.buildActivity(BrowserAppsActivity.class, listIntent)
            .setup().visible().windowFocusChanged(true);
        ActivityController<PluginDetailActivity> child = null;
        List<ExecutorService> ownedWorkers = new ArrayList<>();
        try {
            View callerWindow = caller.get().getWindow().getDecorView();
            await(callerWindow, () -> nativeRow(callerWindow, "Caffeine"), "native source row");
            reachNativeRowByKeyboard(callerWindow, "Caffeine");
            capture(callerWindow, "01-native-source-row");
            key(callerWindow, KeyEvent.KEYCODE_ENTER);
            BrowserAppsActivity launchingCaller = caller.get();
            var launch = await(callerWindow, () -> Shadows.shadowOf(launchingCaller).getNextStartedActivityForResult(), "native review Intent");
            traceReturnFocus(launchingCaller, "launched");
            assertEquals(new ComponentName(app, PluginDetailActivity.class), launch.intent.getComponent());
            assertEquals(0, launch.intent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK);
            assertTrue((launch.intent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
            Uri uri = launch.intent.getData();
            assertNotNull(uri);
            assertEquals("content", uri.getScheme());
            assertEquals(app.getPackageName() + ".apps.review", uri.getAuthority());
            assertEquals("review", uri.getPathSegments().get(0));
            String lease = uri.getLastPathSegment().replaceFirst("\\.zip$", "");
            Path archive = repository.reviewArchive(lease).toPath();
            assertEquals(app.getFilesDir().toPath().resolve(".apps-repository-reviews"), archive.getParent());
            assertArchive(app, uri);
            caller.windowFocusChanged(false).pause().stop();
            process(app, "");
            child = Robolectric.buildActivity(PluginDetailActivity.class, launch.intent)
                .setup().visible().windowFocusChanged(true);
            ownedWorkers.add(reviewWorker(child.get()));
            View reviewWindow = child.get().getWindow().getDecorView();
            View install = await(reviewWindow, () -> action(reviewWindow, "Install"), "explicit Install review");
            assertTrue(install.isEnabled());
            assertTrue("Opening the review has not installed anything", store.list().isEmpty());
            capture(reviewWindow, "02-fresh-install-review");

            // Android lifecycle delivery is explicit; the real saved lease/return identity is retained.
            process(app, ":browser_apps");
            Bundle saved = new Bundle();
            caller.saveInstanceState(saved).destroy();
            ownedWorkers.add(callerWorker(caller.get()));
            System.out.println("savedNativeReturnSlug=" + saved.getString("browser_apps_native_return_slug"));
            caller = Robolectric.buildActivity(BrowserAppsActivity.class, listIntent).create(saved);
            traceReturnFocus(caller.get(), "recreated");
            assertTrue(Files.isRegularFile(archive));
            assertEquals(archive, repository.reviewArchive(lease).toPath());
            assertArchive(app, uri);
            assertTrue(store.list().isEmpty());
            process(app, "");
            key(reviewWindow, KeyEvent.KEYCODE_BACK);
            PluginDetailActivity reviewing = child.get();
            await(reviewWindow, () -> reviewing.isFinishing() ? Boolean.TRUE : null, "review Back");
            child.pause().stop().destroy();
            child = null;
            process(app, ":browser_apps");
            // Simulated Activity result delivery; this is not framework-managed cross-process routing.
            caller.get().onActivityResult(launch.requestCode, Activity.RESULT_CANCELED, null);
            caller.start().resume().visible().windowFocusChanged(true);
            View restoredWindow = caller.get().getWindow().getDecorView();
            View restored;
            try {
                restored = await(restoredWindow, () -> {
                    View candidate = nativeRow(restoredWindow, "Caffeine");
                    return candidate != null && candidate.isFocused() ? candidate : null;
                }, "exact invoking row focus");
            } finally { traceReturnFocus(caller.get(), "returned"); }
            assertSame(restored, restoredWindow.findFocus());
            fullyVisible(restored);
            capture(restoredWindow, "03-caller-back-focus");
            assertFalse(Files.exists(archive));
            assertFalse(app.getNoBackupFilesDir().toPath().resolve("apps-repository/viewers/" + lease).toFile().exists());
            assertThrows(java.io.FileNotFoundException.class, () -> app.getContentResolver().openInputStream(uri));
            assertTrue(store.list().isEmpty());
            assertTrue(reviewSnapshots(app).isEmpty());

            // Reopen directly from the restored row: no Tab, mode change or focus repair.
            assertSame(restored, restoredWindow.findFocus());
            assertFalse(restored.isInTouchMode());
            key(restoredWindow, KeyEvent.KEYCODE_ENTER);
            BrowserAppsActivity reopeningCaller = caller.get();
            var reopen = await(restoredWindow,
                () -> Shadows.shadowOf(reopeningCaller).getNextStartedActivityForResult(), "keyboard reopen Intent");
            assertEquals(new ComponentName(app, PluginDetailActivity.class), reopen.intent.getComponent());
            assertEquals(0, reopen.intent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK);
            assertTrue((reopen.intent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
            Uri reopenedUri = reopen.intent.getData();
            assertNotNull(reopenedUri);
            assertNotEquals(uri, reopenedUri);
            assertEquals("content", reopenedUri.getScheme());
            assertEquals(app.getPackageName() + ".apps.review", reopenedUri.getAuthority());
            assertEquals("review", reopenedUri.getPathSegments().get(0));
            String reopenedLease = reopenedUri.getLastPathSegment().replaceFirst("\\.zip$", "");
            assertNotEquals(lease, reopenedLease);
            Path reopenedArchive = repository.reviewArchive(reopenedLease).toPath();
            assertEquals(archive.getParent(), reopenedArchive.getParent());
            assertArchive(app, reopenedUri);
            caller.windowFocusChanged(false).pause().stop();
            process(app, "");
            child = Robolectric.buildActivity(PluginDetailActivity.class, reopen.intent)
                .setup().visible().windowFocusChanged(true);
            ownedWorkers.add(reviewWorker(child.get()));
            View reopenedReviewWindow = child.get().getWindow().getDecorView();
            View reopenedInstall = await(reopenedReviewWindow,
                () -> action(reopenedReviewWindow, "Install"), "reopened uninstalled review");
            assertTrue(reopenedInstall.isEnabled());
            assertTrue("Reopening has not installed anything", store.list().isEmpty());
            capture(reopenedReviewWindow, "04-keyboard-reopened-review");
            key(reopenedReviewWindow, KeyEvent.KEYCODE_BACK);
            PluginDetailActivity reopenedReviewing = child.get();
            await(reopenedReviewWindow, () -> reopenedReviewing.isFinishing() ? Boolean.TRUE : null, "reopened review Back");
            child.pause().stop().destroy();
            child = null;
            process(app, ":browser_apps");
            caller.get().onActivityResult(reopen.requestCode, Activity.RESULT_CANCELED, null);
            caller.restart().resume().windowFocusChanged(true);
            View returnedAgain = await(restoredWindow, () -> {
                View candidate = nativeRow(restoredWindow, "Caffeine");
                return candidate != null && candidate.isFocused() ? candidate : null;
            }, "same source focus after reopened review");
            assertSame(returnedAgain, restoredWindow.findFocus());
            fullyVisible(returnedAgain);
            capture(restoredWindow, "05-reopened-review-back-focus");
            assertFalse(Files.exists(reopenedArchive));
            assertFalse(app.getNoBackupFilesDir().toPath().resolve("apps-repository/viewers/" + reopenedLease).toFile().exists());
            assertThrows(java.io.FileNotFoundException.class, () -> app.getContentResolver().openInputStream(reopenedUri));
            assertFalse(Files.exists(archive));
            assertThrows(java.io.FileNotFoundException.class, () -> app.getContentResolver().openInputStream(uri));
            assertTrue(store.list().isEmpty());
            assertTrue(reviewSnapshots(app).isEmpty());

            // Qualify the Control handoff lifetime: source URI removal precedes accepted work.
            assertSame(returnedAgain, restoredWindow.findFocus());
            key(restoredWindow, KeyEvent.KEYCODE_ENTER);
            var installLaunch = await(restoredWindow,
                () -> Shadows.shadowOf(reopeningCaller).getNextStartedActivityForResult(), "Install lifetime review Intent");
            assertEquals(new ComponentName(app, PluginDetailActivity.class), installLaunch.intent.getComponent());
            Uri installUri = installLaunch.intent.getData();
            assertNotNull(installUri);
            assertNotEquals(uri, installUri);
            assertNotEquals(reopenedUri, installUri);
            String installLease = installUri.getLastPathSegment().replaceFirst("\\.zip$", "");
            Path installArchive = repository.reviewArchive(installLease).toPath();
            assertArchive(app, installUri);
            caller.windowFocusChanged(false).pause().stop();
            process(app, "");
            child = Robolectric.buildActivity(PluginDetailActivity.class, installLaunch.intent)
                .setup().visible().windowFocusChanged(true);
            ownedWorkers.add(reviewWorker(child.get()));
            View installWindow = child.get().getWindow().getDecorView();
            View installAction = await(installWindow, () -> {
                View candidate = action(installWindow, "Install");
                return candidate != null && inputAdmitted(candidate) ? candidate : null;
            }, "Install action admission");
            PluginDetailModel acceptedModel = new androidx.lifecycle.ViewModelProvider(child.get()).get(PluginDetailModel.class);
            Object reviewedManifest = ReflectionHelpers.getField(ReflectionHelpers.getField(acceptedModel, "state"), "manifest");
            List<Path> snapshots = reviewSnapshots(app);
            assertEquals(1, snapshots.size());
            assertTrue(store.list().isEmpty());
            ExecutorService acceptedWorker = ReflectionHelpers.getField(acceptedModel, "worker");
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            boolean previousFramePaused = ShadowChoreographer.isPaused();
            Duration previousFrameDelay = ShadowChoreographer.getFrameDelay();
            var barrier = acceptedWorker.submit(() -> {
                entered.countDown();
                if (!release.await(20, TimeUnit.SECONDS)) throw new AssertionError("Install worker barrier timed out");
                return null;
            });
            try {
                // Auto-vsync can drain an indeterminate busy animation until the worker finishes.
                // All windows are already attached; advance real frames only through settle().
                ShadowChoreographer.setPaused(true);
                ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
                await(installWindow, () -> entered.getCount() == 0 ? Boolean.TRUE : null, "held Install worker");
                reachActionByKeyboard(installWindow, installAction);
                capture(installWindow, "06-explicit-install-keyboard");
                assertFalse("Worker must still be held before Install", barrier.isDone());
                key(installWindow, KeyEvent.KEYCODE_ENTER);
                assertFalse("Key/frame delivery must not wait for accepted work", barrier.isDone());
                Object acceptedState = ReflectionHelpers.getField(acceptedModel, "state");
                assertEquals("Installing…", ReflectionHelpers.getField(acceptedState, "loading"));
                Object retainedArchive = ReflectionHelpers.getField(acceptedModel, "zipArchive");
                assertNotNull(retainedArchive);
                assertEquals(1, ((Number) ReflectionHelpers.getField(retainedArchive, "leases")).intValue());
                assertTrue(store.list().isEmpty());
                capture(installWindow, "07-install-queued-before-back");
                key(installWindow, KeyEvent.KEYCODE_BACK);
                PluginDetailActivity installing = child.get();
                await(installWindow, () -> installing.isFinishing() ? Boolean.TRUE : null, "accepted Install Back");
                child.pause().stop().destroy();
                child = null;
                assertEquals(Boolean.TRUE, ReflectionHelpers.getField(acceptedModel, "cleared"));
                assertTrue(acceptedWorker.isShutdown());
                assertFalse(acceptedWorker.isTerminated());
                process(app, ":browser_apps");
                caller.get().onActivityResult(installLaunch.requestCode, Activity.RESULT_CANCELED, null);
                caller.restart().resume().windowFocusChanged(true);
                assertFalse(Files.exists(installArchive));
                assertFalse(app.getNoBackupFilesDir().toPath().resolve("apps-repository/viewers/" + installLease).toFile().exists());
                assertThrows(java.io.FileNotFoundException.class, () -> app.getContentResolver().openInputStream(installUri));
                assertEquals(snapshots, reviewSnapshots(app));
                assertTrue(store.list().isEmpty());
                View afterAcceptedBack = await(restoredWindow, () -> {
                    View candidate = nativeRow(restoredWindow, "Caffeine");
                    return candidate != null && candidate.isFocused() ? candidate : null;
                }, "caller focus with accepted Install queued");
                assertSame(afterAcceptedBack, restoredWindow.findFocus());
                fullyVisible(afterAcceptedBack);
                capture(restoredWindow, "08-source-retired-work-retained");
            } finally {
                release.countDown();
                ShadowChoreographer.setFrameDelay(previousFrameDelay);
                ShadowChoreographer.setPaused(previousFramePaused);
            }
            barrier.get(5, TimeUnit.SECONDS);
            await(restoredWindow, () -> acceptedWorker.isTerminated() ? Boolean.TRUE : null, "accepted Install completion after Back");
            var installed = store.get("caffeine");
            assertNotNull(installed);
            assertEquals(reviewedManifest, installed.getManifest());
            assertEquals(1, store.list().size());
            assertFalse(installed.getEnabled());
            assertNull(installed.getSourcePin());
            for (String name : List.of("plugin.json", "acquire.json", "release.json"))
                assertArrayEquals(Files.readAllBytes(fixture.resolve(name)), Files.readAllBytes(installed.getDirectory().toPath().resolve(name)));
            assertEquals("tracked source closure", Files.readString(installed.getDirectory().toPath().resolve("notes.bin")));
            assertTrue(reviewSnapshots(app).isEmpty());
            assertFalse(Files.exists(installArchive));
            for (String prefs : List.of("plugin-execution-approval", "plugin-session-owners", "integration_receipts"))
                assertTrue(app.getSharedPreferences(prefs, 0).getAll().isEmpty());
            Object runtime = ReflectionHelpers.getField(acceptedModel, "runtime");
            SQLiteDatabase receipts = ReflectionHelpers.getField(runtime, "db");
            try (var rows = receipts.rawQuery("SELECT COUNT(*) FROM receipts", null)) {
                assertTrue(rows.moveToFirst());
                assertEquals(0, rows.getLong(0));
            }
            assertEquals(1, completions.get());
            assertEquals(1, Shadows.shadowOf(app).getAllStartedServices().size());
            assertTrue(app.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
            System.out.println("Preview=real-tracked-source; Termux=simulated-transport; FileProvider=real-private-URI; "
                + "freshReviews=3-uninstalled; explicitInstall=queued-before-Back-completed-disabled; callerRecreated=true; BackFocus=exact-native-row; "
                + "keyboardReopen=Enter-from-restored-row; archivesReleased=3; moduleSnapshotsReleased=true; nativeExecution=none; "
                + "processes=asserted-phases-in-single-JVM; resultDelivery=simulated");
        } finally {
            try {
                if (child != null) { process(app, ""); child.close(); }
                process(app, ":browser_apps");
                caller.close();
                ownedWorkers.add(callerWorker(caller.get()));
                process(app, "");
                await(null, () -> ownedWorkers.stream().allMatch(ExecutorService::isTerminated) ? Boolean.TRUE : null,
                    "all owned Activity workers drained");
                var hostBarrier = DeviceTweaks.INSTANCE.getWorker().submit(() -> {});
                await(null, () -> hostBarrier.isDone() ? Boolean.TRUE : null, "host worker drained");
                hostBarrier.get(1, TimeUnit.SECONDS);
                // Behavior assertions and worker completion precede test-only permission cleanup.
                for (InstalledPlugin plugin : store.list()) releaseOwnedDirectoryPermissions(app, sandbox, plugin);
            } finally {
                process(app, "");
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(true);
            }
        }
    }

    private static ExecutorService reviewWorker(PluginDetailActivity activity) {
        return ReflectionHelpers.getField(new androidx.lifecycle.ViewModelProvider(activity).get(PluginDetailModel.class), "worker");
    }

    private static ExecutorService callerWorker(BrowserAppsActivity activity) {
        kotlin.Lazy<?> delegate = ReflectionHelpers.getField(activity, "worker$delegate");
        assertTrue(delegate.isInitialized());
        return (ExecutorService) delegate.getValue();
    }

    /** Match the qualified upstream fixture: no-follow directory-only cleanup of its installed object. */
    private static void releaseOwnedDirectoryPermissions(Application app, Path sandbox, InstalledPlugin plugin) throws Exception {
        Path files = app.getFilesDir().toPath().toAbsolutePath().normalize();
        Path objects = files.resolve("plugins/objects");
        Path root = plugin.getDirectory().toPath().toAbsolutePath().normalize();
        assertEquals("caffeine", plugin.getManifest().getId());
        assertFalse(plugin.getEnabled());
        assertTrue(files.startsWith(sandbox));
        assertEquals(objects, root.getParent());
        assertEquals(objects.resolve(plugin.getInstallationId()), root);
        assertEquals("Fixture ancestors must not traverse symlinks", root, root.toRealPath());
        for (Path ancestor : List.of(files, objects.getParent(), objects, root))
            assertTrue(Files.isDirectory(ancestor, java.nio.file.LinkOption.NOFOLLOW_LINKS));
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes ignored) throws java.io.IOException {
                PosixFileAttributeView view = Files.getFileAttributeView(directory, PosixFileAttributeView.class,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS);
                assertNotNull(view);
                var attrs = view.readAttributes();
                assertTrue(attrs.isDirectory());
                assertFalse(attrs.isSymbolicLink());
                var permissions = new HashSet<>(attrs.permissions());
                permissions.add(PosixFilePermission.OWNER_WRITE);
                view.setPermissions(permissions);
                return FileVisitResult.CONTINUE;
            }
        });
        System.out.println("fixtureOwnedDirectoryCleanup=ready; filesRemainSealed=true; workersDrained=true");
    }

    private static void assertProductionClass(Class<?> type, String property) throws Exception {
        String resource = type.getName().replace('.', '/') + ".class";
        assertEquals(Path.of(System.getProperty(property), resource).toRealPath(),
            Path.of(type.getResource("/" + resource).toURI()).toRealPath());
    }

    private static List<Path> reviewSnapshots(Application app) throws Exception {
        try (var entries = Files.list(app.getCacheDir().toPath())) {
            return entries.filter(path -> path.getFileName().toString().startsWith("zip-review-")
                && path.getFileName().toString().endsWith(".zip")).sorted().toList();
        }
    }

    private static boolean inputAdmitted(View action) {
        if (!action.isAttachedToWindow() || !action.isShown() || !action.isEnabled()) return false;
        boolean hasOwner = false;
        for (var parent = action.getParent(); parent instanceof View ancestor; parent = ancestor.getParent()) {
            if (ancestor instanceof NativeSurfaceInputAdmission admission) {
                hasOwner = true;
                if (!admission.admitsSurfaceInput(action)) return false;
            }
        }
        return hasOwner;
    }

    private static void reachActionByKeyboard(View window, View target) throws Exception {
        for (int count = 0; count < 24 && window.findFocus() != target; count++) key(window, KeyEvent.KEYCODE_TAB);
        assertSame(target, window.findFocus());
        assertFalse(target.isInTouchMode());
        assertTrue(inputAdmitted(target));
        fullyVisible(target);
    }

    private static void traceReturnFocus(BrowserAppsActivity activity, String phase) {
        Object pending = ReflectionHelpers.getField(activity, "nativeFocusReturn");
        View window = activity.getWindow().getDecorView();
        System.out.println("nativeFocusPhase=" + phase + "; pending=" + (pending != null)
            + "; launched=" + ReflectionHelpers.getField(activity, "nativeReviewLaunched")
            + "; resumed=" + ReflectionHelpers.getField(activity, "resumed")
            + "; windowFocus=" + window.hasWindowFocus() + "; touch=" + window.isInTouchMode()
            + "; actual=" + window.findFocus()
            + (pending == null ? "" : "; handedOff=" + ReflectionHelpers.getField(pending, "handedOff")
                + "; fallback=" + ReflectionHelpers.getField(pending, "fallback")
                + "; target=" + ReflectionHelpers.getField(pending, "target")));
    }

    private static void assertArchive(Application app, Uri uri) throws Exception {
        Set<String> names = new HashSet<>();
        try (var zip = new ZipInputStream(app.getContentResolver().openInputStream(uri))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                names.add(entry.getName());
                if (entry.getName().equals("notes.bin"))
                    assertEquals("tracked source closure", new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        assertEquals(Set.of("plugin.json", "acquire.json", "release.json", "notes.bin"), names);
    }

    private static View action(View view, String text) {
        if (view instanceof NativeMaterialButtonView button && text.equals(button.getLabel().getText())) return view;
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        if (node != null) {
            try {
                if (node.isClickable() && (String.valueOf(node.getText()).contains(text) ||
                    String.valueOf(node.getContentDescription()).contains(text))) return view;
            } finally { node.recycle(); }
        }
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View found = action(group.getChildAt(i), text); if (found != null) return found;
        }
        return null;
    }

    private static View nativeRow(View view, String title) {
        if (view instanceof ReverbBrowserPanelSettingRow row && title.contentEquals(row.getTitleView().getText())
                && row.isAttachedToWindow() && row.isEnabled() && row.isClickable() && row.isFocusable()) return row;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View found = nativeRow(group.getChildAt(i), title); if (found != null) return found;
        }
        return null;
    }

    private static void reachNativeRowByKeyboard(View window, String title) throws Exception {
        View previous = nativeRow(window, title);
        for (int count = 0; count <= 24; count++) {
            View target = nativeRow(window, title);
            if (target != previous) {
                System.out.println("nativeRowReplacedDuringLoad=true; priorAttached=" + (previous != null && previous.isAttachedToWindow()));
                previous = target;
            }
            if (target != null && window.findFocus() == target) {
                assertTrue(target.isFocused());
                assertFalse(target.isInTouchMode());
                fullyVisible(target);
                return;
            }
            if (count < 24) key(window, KeyEvent.KEYCODE_TAB);
        }
        capture(window, "failure-native-row-keyboard");
        throw new AssertionError("Tab did not reach live native row; target=" + nativeRow(window, title)
            + "; focus=" + window.findFocus());
    }

    private static void key(View window, int code) throws Exception {
        Object root = ReflectionHelpers.callInstanceMethod(window, "getViewRootImpl");
        assertNotNull(root);
        var dispatch = root.getClass().getMethod("dispatchInputEvent", InputEvent.class,
            Class.forName("android.view.InputEventReceiver"));
        long down = SystemClock.uptimeMillis();
        for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            dispatch.invoke(root, new KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD), null);
            settle(window);
        }
    }

    private static void fullyVisible(View view) {
        Rect rect = new Rect();
        assertTrue(view.getGlobalVisibleRect(rect));
        assertEquals(view.getWidth(), rect.width());
        assertEquals(view.getHeight(), rect.height());
    }

    private static void settle(View view) {
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(48));
        if (view != null) {
            view.measure(View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY));
            view.layout(0, 0, WIDTH, HEIGHT);
        }
    }

    private static <T> T await(View window, Supplier<T> read, String label) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        do { settle(window); T value = read.get(); if (value != null) return value; Thread.sleep(15); }
        while (System.nanoTime() < deadline);
        if (window != null) capture(window, "failure-" + label.replace(' ', '-'));
        throw new AssertionError("Missing " + label);
    }

    private static void capture(View view, String name) throws Exception {
        settle(view);
        Bitmap bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        try {
            view.draw(new Canvas(bitmap));
            Path file = Files.createDirectories(Path.of(System.getProperty("control.apps.images"))).resolve(name + ".png");
            try (var output = Files.newOutputStream(file)) { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)); }
            System.out.println("image=" + file);
        } finally { bitmap.recycle(); }
    }
}
