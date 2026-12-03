package dev.aicore.app.phone.browser;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.UserManager;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.TextView;
import dev.aicore.app.R;
import dev.aicore.app.phone.PersonalAppsGit;
import dev.aicore.app.phone.PersonalAppsRepository;
import dev.aicore.app.phone.PersonalAppsRepositorySettings;
import dev.aicore.app.phone.PersonalAppsSelection;
import dev.aicore.app.phone.PhoneFeedbackController;
import dev.aicore.app.phone.PhoneStyle;
import dev.aicore.app.phone.TermuxWorkspaceKt;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import kotlin.Unit;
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
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowViewRootImpl;
import smallthingz.ui.components.NativeThemeMode;
import smallthingz.ui.text.view.ParagraphView;
import static org.junit.Assert.*;

/** One SDK36/native-graphics component flow, using the retained Apps host runtime.
 * Termux admission/Intent capture is synthetic; the captured shipped shell, private socket
 * protocol, Kotlin receiver/publication, settings widgets, feedback and Apps Activity are real.
 * Supply control.apps.sandbox, expectedClasses, package, termuxHome and images. No provider
 * requests, installed Termux, phone, full PhoneActivity navigation or native-plugin claim.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, qualifiers = "en-rUS-w380dp-h640dp-port-mdpi",
    shadows = {BrowserAppLaunchIntentHostTest.AppProcess.class, PersonalAppsRepositoryPreviewHostTest.TermuxPaths.class},
    instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class PersonalAppsRepositoryPreviewHostTest {
    private static final String REMOTE = "https://apps.test/apps";
    private static final String FORM = "{\"submit\":\"Save\",\"inputs\":[{\"id\":\"note\",\"label\":\"Repository note\",\"type\":\"text\",\"default\":\"Published from tracked source\"}]}";

    @Implements(value = TermuxWorkspaceKt.class, isInAndroidSdk = false)
    public static class TermuxPaths {
        @Implementation protected static String termuxHomeForUser(int user) {
            return System.getProperty("control.apps.termuxHome");
        }
    }

    public static class Host extends Activity {
        @Override protected void onCreate(Bundle state) {
            setTheme(android.R.style.Theme_Material_Light_NoActionBar);
            super.onCreate(state);
        }
    }

    @Test public void explicitPreviewPublishesTrackedSourceAndOpensWithoutReplacingLocalApp() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        Path sandbox = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
        assertTrue(app.getDataDir().toPath().toRealPath().startsWith(sandbox));
        Path home = Files.createDirectories(Path.of(System.getProperty("control.apps.termuxHome")));
        assertTrue(home.toRealPath().startsWith(sandbox));
        assertEquals(home.toString(), TermuxWorkspaceKt.termuxHomeForUser(0));
        for (Class<?> type : List.of(PersonalAppsGit.class, PersonalAppsRepositorySettings.class, BrowserAppsActivity.class)) {
            String resource = type.getName().replace('.', '/') + ".class";
            assertEquals(Path.of(System.getProperty("control.apps.expectedClasses"), resource).toRealPath(),
                Path.of(type.getResource("/" + resource).toURI()).toRealPath());
        }
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        BrowserAppLaunchIntentHostTest.admitSyntheticTermux(app);
        PersonalAppsSelection selection = PersonalAppsSelection.Companion.create("fixture", REMOTE, false, home.toString());
        Path checkout = Files.createDirectories(Path.of(selection.getCheckout()));
        git(checkout, "init", "-b", "main");
        git(checkout, "remote", "add", "origin", REMOTE);
        Files.writeString(checkout.resolve(".git/control-managed"), "1\n");
        write(checkout.resolve("notes/drawing.ui"), FORM);
        write(checkout.resolve("notes/title.txt"), "Repository notes");
        write(checkout.resolve("collision/index.html"), "repository collision");
        git(checkout, "add", ".");
        git(checkout, "commit", "-m", "fixture");
        git(checkout, "update-ref", "refs/control/synced", "HEAD");
        write(checkout.resolve("notes/new.css"), "/* git-added asset */");
        git(checkout, "add", "notes/new.css");
        write(checkout.resolve("notes/private.json"), "private-untracked");
        Path local = app.getFilesDir().toPath().resolve("apps/collision");
        write(local.resolve("drawing.ui"), FORM.replace("Repository note", "Local note"));
        write(local.resolve("title.txt"), "Local collision");
        PersonalAppsRepository repository = new PersonalAppsRepository(app);
        repository.save(selection, null); // Initial selection only; Preview publication is never injected.
        Path commands = Files.createDirectories(home.resolve("fixture-bin"));
        write(commands.resolve("git"), "#!/bin/bash\nexec /usr/bin/git -c protocol.allow=never \"$@\"\n");
        assertTrue(commands.resolve("git").toFile().setExecutable(true));
        var callbacks = new ArrayList<Integer>();
        FutureTask<String> transport = null;
        Thread consumer = null;
        try (var owner = Robolectric.buildActivity(Host.class).setup().visible().windowFocusChanged(true)) {
            Host activity = owner.get();
            PhoneStyle style = new PhoneStyle(activity, NativeThemeMode.LIGHT);
            FrameLayout content = new FrameLayout(activity);
            activity.setContentView(content);
            View decor = activity.getWindow().getDecorView();
            try (var feedback = new PhoneFeedbackController(content, style.getReverbTheme());
                 var settings = new PersonalAppsRepositorySettings(activity, style, () -> true, id -> {
                     callbacks.add(id);
                     feedback.show(activity.getString(id));
                     return Unit.INSTANCE;
                 })) {
                feedback.bind(style.getReverbTheme(), true, "SETTINGS", 20);
                content.addView(settings.getView(), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                settings.bind();
                settle(decor);
                click(settings.getView());
                Dialog sheet = ShadowDialog.getLatestDialog();
                assertNotNull(sheet);
                owner.windowFocusChanged(false);
                View window = sheet.getWindow().getDecorView();
                ShadowViewRootImpl root = Shadow.extract(window.getParent());
                root.callDispatchResized();
                root.callWindowFocusChanged(true);
                settle(window);
                assertTrue(window.hasWindowFocus());
                assertNotNull(label(window, "fixture"));
                assertNotNull(label(window, REMOTE));
                View auth = requireAction(window, app.getString(R.string.apps_repository_github_cli));
                AccessibilityNodeInfo authNode = auth.createAccessibilityNodeInfo();
                assertFalse(authNode.isChecked());
                authNode.recycle();
                assertTrue(requireAction(window, app.getString(R.string.apps_repository_select)).isEnabled());
                assertFalse(requireAction(window, app.getString(R.string.apps_repository_create)).isEnabled());
                assertTrue(requireAction(window, app.getString(R.string.apps_repository_update)).isEnabled());
                capture(window, "01-selected-repository");
                View preview = requireAction(window, app.getString(R.string.apps_repository_preview));
                reveal(window, preview);
                assertTrue(preview.requestFocusFromTouch());
                capture(window, "02-preview-ready");
                click(preview);
                assertTrue(PersonalAppsGit.INSTANCE.getBusy());
                assertFalse(preview.isEnabled());
                assertNull(repository.read().getPreview());
                Intent intent = await(window, () -> {
                    List<Intent> calls = Shadows.shadowOf(app).getAllStartedServices();
                    return calls.isEmpty() ? null : calls.get(0);
                }, "captured Preview Intent");
                assertEquals(1, Shadows.shadowOf(app).getAllStartedServices().size());
                transport = new FutureTask<>(() -> consumePreview(intent, home, commands, checkout));
                consumer = new Thread(transport, "Offline Preview Intent consumer");
                consumer.start();
                await(window, () -> callbacks.isEmpty() ? null : callbacks.get(0), "Preview completion callback");
                assertEquals(List.of(R.string.apps_repository_preview_ready), callbacks);
                assertEquals("", transport.get(10, TimeUnit.SECONDS));
                assertFalse(PersonalAppsGit.INSTANCE.getBusy());
                assertTrue(preview.isEnabled());
                assertTrue(window.hasWindowFocus());
                capture(window, "03-preview-complete");
                PersonalAppsSelection published = repository.read();
                assertNotNull(published.getPreview());
                Path generation = repository.generationDirectory(published.getPreview()).toPath();
                assertEquals(FORM, Files.readString(generation.resolve("notes/drawing.ui")));
                assertTrue(Files.exists(generation.resolve("notes/new.css")));
                assertFalse(Files.exists(generation.resolve("notes/private.json")));
                assertTrue(Files.exists(generation.resolve("collision/index.html")));
                System.out.println("Preview callback=preview_ready; callbacks=1; errors=0; busy=false; controlsEnabled=true; sheetFocus="
                    + window.hasWindowFocus() + "; focusedView=" + preview.isFocused() + "; shellExit=0; shellOutputBytes=0");
                sheet.dismiss();
                owner.windowFocusChanged(true);
                settings.getView().requestFocusFromTouch();
                await(decor, () -> label(decor, app.getString(R.string.apps_repository_preview_ready)), "rendered completion feedback");
                assertTrue(settings.getView().isFocused());
                capture(decor, "04-completion-feedback");
            }
            owner.windowFocusChanged(false).pause();
            BrowserAppStore store = new BrowserAppStore(app);
            assertEquals(2, store.list().size());
            assertEquals("Local collision", store.read("collision").getTitle());
            try (var apps = Robolectric.buildActivity(BrowserAppsActivity.class,
                new Intent(app, BrowserAppsActivity.class)).setup().visible().windowFocusChanged(true)) {
                View window = apps.get().getWindow().getDecorView();
                View notes = await(window, () -> action(window, "Repository notes"), "published app row");
                assertNotNull(action(window, "Local collision"));
                capture(window, "05-published-apps");
                click(notes);
                await(window, () -> label(window, "Repository note"), "published native form");
                assertNotNull(label(window, "Published from tracked source"));
                capture(window, "06-open-repository-app");
                click(requireAction(window, app.getString(R.string.browser_apps_back_to_list)));
                click(await(window, () -> action(window, "Local collision"), "local collision row"));
                await(window, () -> label(window, "Local note"), "local form wins collision");
                capture(window, "07-local-collision");
                assertEquals(1, Shadows.shadowOf(app).getAllStartedServices().size());
                assertTrue(app.getSharedPreferences("browser_app_backend_approvals", 0).getAll().isEmpty());
                System.out.println("Apps published=2; opened=repository-form,local-form; localCollision=preserved; backendDispatches=0; approvals=0");
            }
        } finally {
            if (consumer != null) { consumer.join(15000); assertFalse(consumer.isAlive()); }
            if (transport != null && transport.isDone()) transport.get();
        }
    }

    private static String consumePreview(Intent intent, Path home, Path commands, Path checkout) throws Exception {
        assertEquals("com.termux.RUN_COMMAND", intent.getAction());
        assertEquals(new ComponentName("com.termux", "com.termux.app.RunCommandService"), intent.getComponent());
        String bin = home.toString().replaceFirst("home$", "usr/bin");
        assertEquals(bin + "/timeout", intent.getStringExtra("com.termux.RUN_COMMAND_PATH"));
        assertEquals(home.toString(), intent.getStringExtra("com.termux.RUN_COMMAND_WORKDIR"));
        String[] arguments = intent.getStringArrayExtra("com.termux.RUN_COMMAND_ARGUMENTS");
        assertNotNull(arguments);
        assertEquals(13, arguments.length);
        assertEquals(List.of("120", bin + "/bash", "-s", "--", "preview", REMOTE, "fixture", "git", checkout.toString()),
            Arrays.asList(arguments).subList(0, 9));
        assertEquals(checkout.toString(), arguments[12]);
        var command = new ArrayList<>(List.of("/usr/bin/timeout"));
        command.addAll(Arrays.asList(arguments));
        command.set(2, "/bin/bash"); // One coherent fixture home; only executable locations are mapped.
        Process process = isolated(new ProcessBuilder(command).directory(home.toFile())).redirectErrorStream(true)
            .start();
        try {
            try (var input = process.getOutputStream()) {
                input.write(intent.getStringExtra("com.termux.RUN_COMMAND_STDIN").getBytes(StandardCharsets.UTF_8));
            }
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(process.waitFor(15, TimeUnit.SECONDS));
            assertEquals(output, 0, process.exitValue());
            return output;
        } finally { if (process.isAlive()) process.destroyForcibly(); }
    }

    private static ProcessBuilder isolated(ProcessBuilder builder) {
        var env = builder.environment();
        env.keySet().removeIf(key -> key.equals("GIT_CONFIG_COUNT") || key.equals("GIT_CONFIG_PARAMETERS") ||
            key.equals("GIT_CONFIG") || key.startsWith("GIT_CONFIG_KEY_") || key.startsWith("GIT_CONFIG_VALUE_"));
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("PATH", System.getProperty("control.apps.termuxHome") + "/fixture-bin:/usr/bin:/bin");
        return builder;
    }

    private static void git(Path directory, String... args) throws Exception {
        var command = new ArrayList<>(List.of("/usr/bin/git", "-c", "user.name=Apps fixture", "-c",
            "user.email=apps@example.invalid", "-c", "protocol.allow=never", "-C", directory.toString()));
        command.addAll(List.of(args));
        Process process = isolated(new ProcessBuilder(command)).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        assertEquals(output, 0, process.exitValue());
    }

    private static void write(Path file, String value) throws Exception {
        Files.createDirectories(file.getParent()); Files.writeString(file, value);
    }

    private static List<View> descendants(View view) {
        var result = new ArrayList<View>(); result.add(view);
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) result.addAll(descendants(group.getChildAt(i)));
        return result;
    }

    private static View label(View root, String label) {
        for (View view : descendants(root)) {
            if (view instanceof TextView text && label.contentEquals(text.getText()) ||
                view instanceof ParagraphView paragraph && label.equals(paragraph.getText())) return view;
            AccessibilityNodeInfo info = view.createAccessibilityNodeInfo();
            if (info == null) continue;
            try {
                if (label.contentEquals(String.valueOf(info.getText())) ||
                    label.contentEquals(String.valueOf(info.getContentDescription())) ||
                    label.contentEquals(String.valueOf(info.getHintText()))) return view;
            } finally { info.recycle(); }
        }
        return null;
    }

    private static View action(View root, String label) {
        for (View view : descendants(root)) {
            AccessibilityNodeInfo info = view.createAccessibilityNodeInfo();
            if (info == null) continue;
            try {
                boolean same = label.contentEquals(String.valueOf(info.getText())) ||
                    label.contentEquals(String.valueOf(info.getContentDescription()));
                if (same && (info.isClickable() || info.isCheckable())) return view;
            } finally { info.recycle(); }
        }
        return null;
    }

    private static View requireAction(View root, String label) {
        View result = action(root, label); assertNotNull(label, result); return result;
    }

    private static void reveal(View window, View view) {
        view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()), true);
        settle(window);
        Rect visible = new Rect(); assertTrue(view.getGlobalVisibleRect(visible));
    }

    private static void click(View view) {
        assertTrue(view.isEnabled());
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
    }

    private static void settle(View view) {
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(48));
        view.measure(View.MeasureSpec.makeMeasureSpec(380, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 380, 640);
    }

    private static <T> T await(View window, Supplier<T> read, String message) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        do { settle(window); T value = read.get(); if (value != null) return value; Thread.sleep(15); }
        while (System.nanoTime() < deadline);
        capture(window, "failure-" + message.replace(' ', '-'));
        throw new AssertionError("Missing " + message);
    }

    private static void capture(View view, String name) throws Exception {
        settle(view);
        Bitmap bitmap = Bitmap.createBitmap(380, 640, Bitmap.Config.ARGB_8888);
        try {
            view.draw(new Canvas(bitmap));
            Path file = Files.createDirectories(Path.of(System.getProperty("control.apps.images"))).resolve(name + ".png");
            try (var out = Files.newOutputStream(file)) { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)); }
            System.out.println("image=" + file);
        } finally { bitmap.recycle(); }
    }
}
