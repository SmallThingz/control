package dev.aicore.app.phone.browser;

import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Rect;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.widget.TextView;
import android.widget.EditText;
import app.smallthingz.injector.PluginDetailActivity;
import app.smallthingz.injector.PluginToggleActivity;
import smallthingz.ui.components.NativeProgressSwitch;
import app.smallthingz.injector.PluginIncidentsActivity;
import app.smallthingz.injector.PluginStore;
import dev.aicore.app.R;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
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
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;
import smallthingz.ui.text.view.ParagraphView;
import smallthingz.ui.components.NativeMaterialButtonView;
import static org.junit.Assert.*;

/**
 * Run with Robolectric SDK 36 native graphics, the compiled app and shared UI classes,
 * and the matching R classes, merged manifest, and linked Android resources.
 * Set {@code control.apps.package} to the merged manifest's application package and
 * {@code control.apps.sandbox} to a fresh isolated host data root containing the
 * Robolectric app data directory. The keyboard case also binds
 * {@code control.apps.expectedClasses}; optional {@code control.apps.keyboardImages}
 * retains its two native frames. Use synthetic data only.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "en-rUS-w380dp-h640dp-port-mdpi",
    instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class BrowserAppsActivityHostTest {
    private static final String ID = "synthetic-app";
    private static final String TITLE = "Synthetic local app";
    private static final String HTML = "<!doctype html><title>Synthetic fixture</title><p>App body</p>";

    @Implements(Application.class)
    public static class AppProcess extends ShadowApplication {
        @Implementation protected static String getProcessName() {
            return System.getProperty("control.apps.package") + ":browser_apps";
        }
    }

    @Implements(Application.class)
    public static class MainProcess extends ShadowApplication {
        @Implementation protected static String getProcessName() {
            return System.getProperty("control.apps.package");
        }
    }

    @Test @Config(shadows = MainProcess.class)
    public void privateActivityRejectsTheMainProcess() throws Exception {
        Application app = sandbox();
        assertEquals(app.getPackageName(), Application.getProcessName());
        try (var owner = launch(app)) {
            assertTrue(owner.get().isFinishing());
            assertNull(owner.get().findViewById(R.id.browser_app_viewer_page));
            assertNull(action(owner.get().getWindow().getDecorView(), app.getString(R.string.browser_apps_reload_list)));
            assertTrue(new BrowserAppStore(app).list().isEmpty());
        }
    }

    @Test @Config(shadows = AppProcess.class)
    public void disabledAppsRejectDirectEntryAndPreserveInstalledContent() throws Exception {
        Application app = sandbox();
        var store = new BrowserAppStore(app);
        store.put(ID, TITLE, HTML);
        dev.aicore.app.phone.LocalApps.INSTANCE.setEnabled(app, false);
        try (var owner = launch(app)) {
            assertTrue(owner.get().isFinishing());
            assertNull(page(owner.get()));
            assertEquals(HTML, store.read(ID).getHtml());
        } finally {
            dev.aicore.app.phone.LocalApps.INSTANCE.setEnabled(app, true);
        }
    }

    @Test @Config(shadows = AppProcess.class)
    public void disableWhilePausedRetiresViewerEvenIfImmediatelyEnabledAgain() throws Exception {
        Application app = sandbox();
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        new BrowserAppStore(app).put(ID, TITLE, HTML);
        try (var owner = launch(app)) {
            var activity = owner.get();
            View decor = activity.getWindow().getDecorView();
            click(awaitAction(decor, 380, 640, TITLE));
            WebView first = await(decor, 380, 640, () -> page(activity), "app before disabling");
            owner.windowFocusChanged(false).pause();
            dev.aicore.app.phone.LocalApps.INSTANCE.setEnabled(app, false);
            dev.aicore.app.phone.LocalApps.INSTANCE.setEnabled(app, true);
            ShadowLooper.idleMainLooper();
            assertTrue(activity.isFinishing());
            assertTrue(Shadows.shadowOf(first).wasDestroyCalled());
        }
    }

    @Test @Config(shadows = AppProcess.class)
    public void emptyStateReloadOpensAppAndBackReturnsThroughList() throws Exception {
        exercise(380, 640, 1f, false);
    }

    @Test @Config(shadows = AppProcess.class, qualifiers = "ar-rEG-ldrtl-w320dp-h420dp-port-mdpi")
    public void compactRtlAtTwoTimesTextKeepsTheActionsVisible() throws Exception {
        exercise(320, 420, 2f, true);
    }

    @Test @Config(shadows = AppProcess.class)
    public void installedAndBrowserAppsShareOneListAndLaunchDirectly() throws Exception {
        Application app = sandbox();
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        new BrowserAppStore(app).put(ID, TITLE, HTML);
        var bytes = new ByteArrayOutputStream();
        try (var archive = new ZipOutputStream(bytes)) {
            archive.putNextEntry(new ZipEntry("plugin.json"));
            archive.write("""
                {"id":"apps.navigation.fixture","name":"Native fixture","version":"1",
                 "description":"Navigation only","backend":"app","runtime":"binary",
                 "hooks":{"run":"bin/inert"},"ui":{"layout":"detail"}}
                """.getBytes(StandardCharsets.UTF_8));
            archive.closeEntry();
            archive.putNextEntry(new ZipEntry("bin/inert"));
            archive.write("Never executed".getBytes(StandardCharsets.UTF_8));
            archive.closeEntry();
        }
        var fixture = new PluginStore(app).install(new ByteArrayInputStream(bytes.toByteArray()), false);
        try (var owner = launch(app)) {
            var activity = owner.get();
            View decor = activity.getWindow().getDecorView();
            // The folder observer may replace the list between frames. Read both rows together.
            View installed = await(decor, 380, 640, () -> {
                View browser = action(decor, TITLE);
                View nativeRow = action(decor, "Native fixture");
                if (browser == null || nativeRow == null || !browser.isLaidOut() || !nativeRow.isLaidOut()) return null;
                assertTrue("One alphabetized list", visible(nativeRow).bottom <= visible(browser).top);
                return nativeRow;
            }, "installed and browser apps");
            click(installed);
            Intent detail = Shadows.shadowOf(activity).getNextStartedActivity();
            assertNotNull(detail);
            assertEquals(new ComponentName(app, PluginDetailActivity.class), detail.getComponent());
            assertEquals("apps.navigation.fixture", detail.getStringExtra("pluginId"));
            assertEquals(0, detail.getFlags());
            owner.windowFocusChanged(false).pause().resume().windowFocusChanged(true);
            click(awaitAction(decor, 380, 640, app.getString(R.string.browser_apps_incidents)));
            Intent incidents = Shadows.shadowOf(activity).getNextStartedActivity();
            assertNotNull(incidents);
            assertEquals(new ComponentName(app, PluginIncidentsActivity.class), incidents.getComponent());
            assertEquals(0, incidents.getFlags());
            assertFalse(activity.isFinishing());
            View toggle = await(decor, 380, 640, () -> descendants(decor).stream()
                .filter(view -> view instanceof NativeProgressSwitch && view.isShown() && view.isLaidOut())
                .findFirst().orElse(null), "inline native switch");
            AccessibilityNodeInfo info = toggle.createAccessibilityNodeInfo();
            assertTrue(info.isCheckable());
            assertFalse(info.isChecked());
            info.recycle();
            click(toggle);
            Intent request = Shadows.shadowOf(activity).getNextStartedActivity();
            assertNotNull(request);
            assertEquals(new ComponentName(app, PluginToggleActivity.class), request.getComponent());
            assertEquals(fixture.getInstallationId(), request.getStringExtra("installation"));
            assertTrue(request.getBooleanExtra("enabled", false));
            assertFalse("No duplicate submission", toggle.isEnabled());
        } finally {
            // Release only the two sealed directories belonging to this synthetic install.
            Path root = app.getFilesDir().toPath().toRealPath().resolve("plugins/objects")
                .resolve(fixture.getInstallationId());
            assertEquals(root, fixture.getDirectory().toPath().toRealPath());
            for (Path directory : List.of(root, root.resolve("bin"))) {
                assertEquals(directory, directory.toRealPath());
                assertTrue(directory.toFile().setWritable(true, true));
            }
        }
    }

    @Test @Config(shadows = AppProcess.class)
    public void keyboardOpeningAndBackRestoreTheSelectedApp() throws Exception {
        Path expected = Path.of(System.getProperty("control.apps.expectedClasses"));
        String resource = "dev/aicore/app/phone/browser/BrowserAppsActivity.class";
        assertEquals(expected.resolve(resource).toRealPath(),
            Path.of(BrowserAppsActivity.class.getResource("/" + resource).toURI()).toRealPath());
        Application app = sandbox();
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var store = new BrowserAppStore(app);
        store.put("first-app", "First app", HTML);
        store.put("second-app", "Second app", HTML);
        String secondOrigin = "https://" + store.read("second-app").getOriginId() + "-control-app.invalid/";
        try (var owner = launch(app)) {
            var activity = owner.get();
            View decor = activity.getWindow().getDecorView();
            View second = awaitAction(decor, 380, 640, "Second app");
            reachByKeyboard(decor, second);
            captureKeyboard(decor, "01-selected-app");
            key(decor, KeyEvent.KEYCODE_ENTER);
            assertEquals(secondOrigin, await(decor, 380, 640, () -> page(activity), "keyboard-opened app").getUrl());

            View back = awaitAction(decor, 380, 640, app.getString(R.string.browser_apps_back_to_list));
            reachByKeyboard(decor, back);
            key(decor, KeyEvent.KEYCODE_ENTER);
            View returned = awaitAction(decor, 380, 640, "Second app");
            await(decor, 380, 640, () -> decor.findFocus() == returned ? returned : null,
                "keyboard focus restored to the selected app");
            assertNull(page(activity));
            visible(returned);
            captureKeyboard(decor, "02-restored-app-focus");
            key(decor, KeyEvent.KEYCODE_ENTER);
            assertEquals("Enter after Back reopens the same app, not the first row", secondOrigin,
                await(decor, 380, 640, () -> page(activity), "reopened focused app").getUrl());
        }
    }

    private static void reachByKeyboard(View decor, View target) throws Exception {
        for (int step = 0; step < 16 && decor.findFocus() != target; step++) {
            key(decor, KeyEvent.KEYCODE_TAB);
            await(decor, 380, 640, () -> decor.findFocus(), "keyboard focus");
        }
        assertSame("Tab reaches the public semantic action", target, decor.findFocus());
        visible(target);
        AccessibilityNodeInfo info = target.createAccessibilityNodeInfo();
        try { assertTrue(info.isFocused()); } finally { info.recycle(); }
    }

    /** Dispatch through Android's window input stages, including Tab traversal after the Activity. */
    private static void key(View decor, int code) throws Exception {
        Object root = ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl");
        assertNotNull(root);
        var dispatch = root.getClass().getMethod("dispatchInputEvent", InputEvent.class,
            Class.forName("android.view.InputEventReceiver"));
        long down = SystemClock.uptimeMillis();
        for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            dispatch.invoke(root, new KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD), null);
            ShadowLooper.idleMainLooper();
        }
    }

    private static void captureKeyboard(View decor, String name) throws Exception {
        String directory = System.getProperty("control.apps.keyboardImages");
        if (directory == null) return;
        Bitmap image = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            decor.draw(new Canvas(image));
            Path target = Files.createDirectories(Path.of(directory)).resolve(name + ".png");
            try (var out = Files.newOutputStream(target)) {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, out));
            }
        } finally { image.recycle(); }
    }

    @Test @Config(shadows = AppProcess.class)
    public void drawingFolderUsesNativeControlsPreservesPausedDraftAndRecoversFromBadLayout() throws Exception {
        Application app = sandbox();
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        Path folder = Files.createDirectories(app.getFilesDir().toPath().resolve("apps/native-fixture"));
        String title = "Native fixture";
        String form = "{\"submit\":\"Send\",\"inputs\":[{\"id\":\"name\",\"label\":\"Name\",\"type\":\"text\",\"default\":\"Ada\"}]}";
        Files.writeString(folder.resolve("title.txt"), title);
        Files.writeString(folder.resolve("drawing.ui"), form);
        try (var owner = launch(app)) {
            var activity = owner.get();
            View decor = activity.getWindow().getDecorView();
            click(awaitAction(decor, 380, 640, title));
            EditText editor = await(decor, 380, 640, () -> descendants(decor).stream()
                .filter(EditText.class::isInstance).map(EditText.class::cast)
                .filter(it -> it.getText().toString().equals("Ada")).findFirst().orElse(null), "native editor");
            assertNull("Native forms never create a WebView", page(activity));
            View submitLabel = text(decor, "Send");
            assertNotNull("The native submit label is present", submitLabel);
            NativeMaterialButtonView submit = descendants(decor).stream()
                .filter(NativeMaterialButtonView.class::isInstance).map(NativeMaterialButtonView.class::cast)
                .filter(it -> it.getLabel() == submitLabel).findFirst().orElse(null);
            assertNotNull("The native submit button is present", submit);
            assertFalse("Without an approved backend submit is disabled", submit.isEnabled());
            editor.setText("Unsaved Grace");
            owner.windowFocusChanged(false).pause();
            owner.resume().windowFocusChanged(true);
            EditText restored = await(decor, 380, 640, () -> descendants(decor).stream()
                .filter(EditText.class::isInstance).map(EditText.class::cast)
                .filter(it -> it.getText().toString().equals("Unsaved Grace")).findFirst().orElse(null), "retained native draft");
            assertSame(editor, restored);

            owner.windowFocusChanged(false).pause();
            Files.writeString(folder.resolve("drawing.ui"), "{\"submit\":true}");
            owner.resume().windowFocusChanged(true);
            View retry = awaitAction(decor, 380, 640, app.getString(R.string.rc_browser_reload));
            assertNull(page(activity));
            assertFalse(editor.isShown());
            click(retry);
            await(decor, 380, 640, () -> {
                View current = action(decor, app.getString(R.string.rc_browser_reload));
                return current == retry ? null : current;
            }, "new retry action after malformed form reload");
            owner.windowFocusChanged(false).pause();
            Files.writeString(folder.resolve("drawing.ui"), form.replace("Ada", "Lin"));
            owner.resume().windowFocusChanged(true);
            await(decor, 380, 640, () -> text(decor, "Lin"), "repaired native form");
            assertNull(page(activity));
            click(awaitAction(decor, 380, 640, app.getString(R.string.browser_apps_back_to_list)));
            visible(awaitAction(decor, 380, 640, title));
        }
    }

    @Test @Config(shadows = AppProcess.class)
    public void nativeDraftSurvivesActivityRecreationButNeverCrossesAChangedLayout() throws Exception {
        Application app = sandbox();
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        Path folder = Files.createDirectories(app.getFilesDir().toPath().resolve("apps/native-draft"));
        String title = "Native draft";
        String form = "{\"submit\":\"Send\",\"inputs\":[{\"id\":\"name\",\"label\":\"Name\",\"type\":\"text\",\"default\":\"Ada\"}]}";
        Files.writeString(folder.resolve("title.txt"), title);
        Files.writeString(folder.resolve("drawing.ui"), form);
        try (var owner = launch(app)) {
            View decor = owner.get().getWindow().getDecorView();
            click(awaitAction(decor, 380, 640, title));
            EditText original = await(decor, 380, 640, () -> (EditText) text(decor, "Ada"), "initial draft editor");
            original.setText("Unsaved Grace");
            owner.recreate().windowFocusChanged(true);
            View recreated = owner.get().getWindow().getDecorView();
            EditText retained = await(recreated, 380, 640, () -> (EditText) text(recreated, "Unsaved Grace"), "recreated draft");
            assertNotSame(original, retained);
            assertNull(page(owner.get()));
            Files.writeString(folder.resolve("drawing.ui"), form.replace("Ada", "Lin"));
            owner.recreate().windowFocusChanged(true);
            View changed = owner.get().getWindow().getDecorView();
            await(changed, 380, 640, () -> text(changed, "Lin"), "new layout defaults");
            assertNull(text(changed, "Unsaved Grace"));
        }
    }

    @Test @Config(shadows = AppProcess.class)
    public void folderAppServesItsAssetsAndReopensUpdatedContentAfterResume() throws Exception {
        Application app = sandbox();
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        Path folder = app.getFilesDir().toPath().resolve("apps/folder-fixture");
        Path css = Files.createDirectories(folder.resolve("assets")).resolve("fixture.css");
        String title = "Folder fixture";
        String entry = "<!doctype html><link rel=stylesheet href=assets/fixture.css><p>Folder body</p>";
        Files.writeString(folder.resolve("title.txt"), title);
        Files.writeString(folder.resolve("index.html"), entry);
        Files.writeString(css, "p { color: red; }");

        try (var owner = launch(app)) {
            var activity = owner.get();
            View decor = activity.getWindow().getDecorView();
            click(awaitAction(decor, 380, 640, title));
            WebView first = await(decor, 380, 640, () -> page(activity), "folder app");
            String origin = first.getUrl();
            assertResponse(first, origin, true, 200, "text/html", entry);
            assertResponse(first, origin + "assets/fixture.css", false, 200, "text/css", "p { color: red; }");
            assertResponse(first, origin + "assets/missing.css", false, 403, "text/plain", "");

            owner.windowFocusChanged(false).pause();
            Files.writeString(css, "p { color: blue; }");
            owner.resume().windowFocusChanged(true);
            WebView updated = await(decor, 380, 640, () -> {
                WebView current = page(activity);
                return current == first ? null : current;
            }, "folder app with updated asset");
            assertEquals("Editing an asset preserves the installation origin", origin, updated.getUrl());
            assertTrue(Shadows.shadowOf(first).wasDestroyCalled());
            assertResponse(updated, origin + "assets/fixture.css", false, 200, "text/css", "p { color: blue; }");

            click(awaitAction(decor, 380, 640, app.getString(R.string.browser_apps_back_to_list)));
            visible(awaitAction(decor, 380, 640, title));
            assertNull(page(activity));
            assertTrue(Shadows.shadowOf(updated).wasDestroyCalled());
            assertFalse(activity.isFinishing());
            click(awaitAction(decor, 380, 640, app.getString(R.string.rc_back_to_control)));
            assertTrue(activity.isFinishing());
        }
    }

    private static void assertResponse(WebView web, String address, boolean mainFrame,
            int status, String mime, String body) throws Exception {
        WebResourceRequest request = new WebResourceRequest() {
            @Override public Uri getUrl() { return Uri.parse(address); }
            @Override public boolean isForMainFrame() { return mainFrame; }
            @Override public boolean isRedirect() { return false; }
            @Override public boolean hasGesture() { return false; }
            @Override public String getMethod() { return "GET"; }
            @Override public Map<String, String> getRequestHeaders() { return Map.of(); }
        };
        WebResourceResponse response = Shadows.shadowOf(web).getWebViewClient().shouldInterceptRequest(web, request);
        assertNotNull(address, response);
        assertEquals(address, status, response.getStatusCode());
        assertEquals(address, mime, response.getMimeType());
        try (var data = response.getData()) {
            assertEquals(address, body, new String(data.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test @Config(shadows = AppProcess.class)
    public void liveMutationsAndRendererFailureRetireOnlyTheObsoleteViewer() throws Exception {
        Application app = sandbox();
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var store = new BrowserAppStore(app);
        assertTrue(store.list().isEmpty());
        store.put(ID, TITLE, HTML);
        try (var owner = launch(app)) {
            var activity = owner.get();
            View decor = activity.getWindow().getDecorView();
            click(awaitAction(decor, 380, 640, TITLE));
            WebView first = await(decor, 380, 640, () -> page(activity), "initial live app");
            String origin = first.getUrl();

            String renamed = "Renamed synthetic app";
            mutate(() -> store.put(ID, renamed, HTML));
            View header = activity.findViewById(R.id.browser_app_viewer_header);
            await(decor, 380, 640, () -> text(header, renamed), "renamed title");
            assertSame("A title-only commit preserves the live document", first,
                await(decor, 380, 640, () -> page(activity), "visible retained app"));

            mutate(() -> store.put(ID, renamed, HTML + "<p>Updated</p>"));
            WebView updated = await(decor, 380, 640, () -> {
                WebView current = page(activity);
                return current == first ? null : current;
            }, "updated app WebView");
            assertNull(first.getParent());
            assertTrue(Shadows.shadowOf(first).wasDestroyCalled());
            assertEquals("An update keeps its installation origin", origin, updated.getUrl());

            // Deliver the platform renderer-loss callback to the installed production client.
            assertTrue(Shadows.shadowOf(updated).getWebViewClient().onRenderProcessGone(updated, new RenderProcessGoneDetail() {
                @Override public boolean didCrash() { return true; }
                @Override public int rendererPriorityAtExit() { return WebView.RENDERER_PRIORITY_IMPORTANT; }
            }));
            assertNull(updated.getParent());
            assertTrue(Shadows.shadowOf(updated).wasDestroyCalled());
            String retryLabel = app.getString(R.string.rc_browser_reload);
            View retry = awaitAction(decor, 380, 640, retryLabel);
            owner.windowFocusChanged(false).pause().resume().windowFocusChanged(true);
            View afterResume = await(decor, 380, 640, () -> {
                View current = action(decor, retryLabel);
                return current == retry ? null : current;
            }, "Retry after resume revalidated the failed snapshot");
            assertNull(page(activity));
            click(afterResume);
            WebView retried = await(decor, 380, 640, () -> page(activity), "explicit Retry");
            assertNotSame(updated, retried);
            assertEquals(origin, retried.getUrl());

            mutate(() -> {
                assertTrue(store.remove(ID));
                store.put(ID, "Replacement installation", HTML);
            });
            awaitAction(decor, 380, 640, "Replacement installation");
            assertNull("A different installation cannot replace the visible one in place", page(activity));
            assertNull(retried.getParent());
            assertTrue(Shadows.shadowOf(retried).wasDestroyCalled());
        }
    }

    private static void mutate(Runnable change) throws Exception {
        CompletableFuture.runAsync(change).get(5, TimeUnit.SECONDS);
    }

    private static WebView page(BrowserAppsActivity activity) {
        View host = activity.findViewById(R.id.browser_app_viewer_page);
        if (host == null) return null;
        return descendants(host).stream().filter(WebView.class::isInstance).map(WebView.class::cast)
            .filter(web -> web.getUrl() != null).findFirst().orElse(null);
    }

    private static void exercise(int width, int height, float fontScale, boolean rtl) throws Exception {
        RuntimeEnvironment.setFontScale(fontScale);
        Application app = sandbox();
        assertEquals(app.getPackageName() + ":browser_apps", Application.getProcessName());
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var store = new BrowserAppStore(app);
        assertTrue(store.list().isEmpty());
        try (var owner = launch(app)) {
            var activity = owner.get();
            assertFalse(activity.isFinishing());
            View decor = activity.getWindow().getDecorView();
            assertTrue(decor.isAttachedToWindow() && decor.hasWindowFocus());
            await(decor, width, height, () -> text(decor, app.getString(R.string.browser_apps_empty)), "empty Apps onboarding");
            assertNotNull(text(decor, app.getString(R.string.browser_apps_empty_detail)));
            View reload = awaitAction(decor, width, height, app.getString(R.string.browser_apps_reload_list));
            assertEquals(width, decor.getWidth());
            assertEquals(height, decor.getHeight());
            assertEquals(fontScale, activity.getResources().getConfiguration().fontScale, 0.01f);
            assertEquals(rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR, reload.getLayoutDirection());
            visible(reload);
            Rect navigation = visible(awaitAction(decor, width, height, app.getString(R.string.rc_back_to_control)));
            Rect incidents = visible(awaitAction(decor, width, height, app.getString(R.string.browser_apps_incidents)));
            assertTrue("Incidents shares the Back toolbar", incidents.top < navigation.bottom && incidents.bottom > navigation.top);
            assertTrue("Incidents is at logical end", rtl ? incidents.right <= navigation.left : incidents.left >= navigation.right);
            assertNull("Settings belongs to Control", action(decor, app.getString(R.string.rc_settings_title)));
            click(reload);
            View refreshedReload = await(decor, width, height, () -> {
                View current = action(decor, app.getString(R.string.browser_apps_reload_list));
                return current == reload ? null : current;
            }, "reloaded empty Apps list");

            store.put(ID, TITLE, HTML);
            // Live store observation may already have published the new row by the next UI turn.
            if (refreshedReload.isAttachedToWindow() && refreshedReload.isShown()) click(refreshedReload);
            View item = awaitAction(decor, width, height, TITLE);
            visible(item);
            click(item);
            WebView page = await(decor, width, height, () -> page(activity), "selected local WebView");
            assertEquals("https://" + store.read(ID).getOriginId() + "-control-app.invalid/", page.getUrl());
            assertNotNull(text(decor, TITLE));
            assertNull("Incidents is a list action", action(decor, app.getString(R.string.browser_apps_incidents)));
            View back = awaitAction(decor, width, height, app.getString(R.string.browser_apps_back_to_list));
            Rect bounds = visible(back);
            Rect screen = visible(decor);
            assertTrue("Back is at logical start", rtl ? bounds.centerX() > screen.centerX() : bounds.centerX() < screen.centerX());

            click(back);
            visible(awaitAction(decor, width, height, TITLE));
            assertNull("Viewer is detached on Back", page.getParent());
            assertNull(activity.findViewById(R.id.browser_app_viewer_page));
            assertFalse(activity.isFinishing());
            visible(awaitAction(decor, width, height, app.getString(R.string.browser_apps_incidents)));
            View returnToControl = awaitAction(decor, width, height, app.getString(R.string.rc_back_to_control));
            visible(returnToControl);
            click(returnToControl);
            assertTrue("List Back finishes only the private Apps activity", activity.isFinishing());
        }
    }

    private static Application sandbox() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        assertEquals("dev.aicore.app.phone.ControlApplication", app.getClass().getName());
        assertEquals(System.getProperty("control.apps.package"), app.getPackageName());
        Path admitted = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
        assertTrue(app.getDataDir().toPath().toAbsolutePath().normalize().startsWith(admitted));
        assertTrue(app.getNoBackupFilesDir().toPath().toRealPath().startsWith(admitted));
        ActivityInfo info = app.getPackageManager().getActivityInfo(new ComponentName(app, BrowserAppsActivity.class), 0);
        assertFalse(info.exported);
        assertEquals(app.getPackageName() + ":browser_apps", info.processName);
        return app;
    }

    private static ActivityController<BrowserAppsActivity> launch(Context context) {
        return Robolectric.buildActivity(BrowserAppsActivity.class, new Intent(context, BrowserAppsActivity.class))
            .setup().visible().windowFocusChanged(true);
    }

    private static View awaitAction(View decor, int width, int height, String label) throws Exception {
        return await(decor, width, height, () -> action(decor, label), label);
    }

    private static <T> T await(View decor, int width, int height, Supplier<T> get, String description) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(6).toNanos();
        do {
            decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            decor.layout(0, 0, width, height);
            ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(48));
            T result = get.get();
            if (result != null) return result;
            Thread.sleep(15);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Missing visible " + description);
    }

    private static void click(View view) {
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
    }

    private static Rect visible(View view) {
        Rect bounds = new Rect();
        assertTrue(view.isShown() && view.getGlobalVisibleRect(bounds));
        assertEquals(view.getWidth(), bounds.width());
        assertEquals(view.getHeight(), bounds.height());
        return bounds;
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
