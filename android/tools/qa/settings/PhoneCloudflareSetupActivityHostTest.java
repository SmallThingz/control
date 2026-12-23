package dev.aicore.app.phone;

import static org.junit.Assert.*;

import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Looper;
import android.text.method.PasswordTransformationMethod;
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;
import dev.aicore.app.R;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipFile;
import kotlin.jvm.functions.Function2;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.annotation.Resetter;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowSystem;
import org.robolectric.shadows.ShadowViewRootImpl;
import smallthingz.ui.components.NativeInputGate;
import smallthingz.ui.components.NativeLabeledTextField;
import smallthingz.ui.components.NativeGroupLayout;
import smallthingz.ui.reverb.ReverbAppFeedbackHostView;
import smallthingz.ui.reverb.ReverbTextSurfaceScope;
import smallthingz.ui.text.view.ParagraphView;

/** SOURCE-PREPARED actual PhoneActivity Cloudflare settings qualification.
 * Existing root isolation and its full VerifyHome15Freeze verification remain mandatory;
 * dispatch must bind them to current app/shared/resources, never bypass the historical verifier.
 * No Sign in action inside the intro, real login, browser, provider, permission or service.
 * Public ActivityController/ViewRoot focus simulation is HOST_COMPONENT, not physical Android.
 * Only the selected case's native PNGs are written; do not enable legacy JSON diagnostics.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class,
    instrumentedPackages = {"smallthingz.ui.animation.view", "smallthingz.ui.components.NativeSelectionIndicator"},
    shadows = {ActualPhoneActivityIsolation.NoPrivateBootstrap.class,
        ActualPhoneActivityIsolation.NoHostRootDiscovery.class,
        ActualPhoneActivityIsolation.NoServiceLaunch.class,
        ActualPhoneActivityIsolation.NativeBridgeFence.class,
        PhoneCloudflareSetupActivityHostTest.NoLoginChild.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class PhoneCloudflareSetupActivityHostTest {
    private static final String METHOD = "emptyNamedIntroSurvivesPauseAndRetiresStaleCancel";
    private static final String MODE_SWITCH_METHOD = "temporaryLinkHidesPendingNamedFields";
    private static final String READ_FAILURE_METHOD = "savedCredentialReadFailureUsesTransientFeedback";
    private static final String RETAINED_UNDO_METHOD = "undoReplacesRetainedReadFailureWithOrdinaryFailure";
    private static final PhoneTunnelCredentialField[] MANAGED = {
        PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY, PhoneTunnelCredentialField.CLIENT_TOKEN,
        PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR, PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN,
        PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL, PhoneTunnelCredentialField.CLOUDFLARE_OAUTH_CLIENT_ID
    };

    /** Negative external boundary only: never produce a login attempt, child or credential. */
    @Implements(value = CloudflareLoginProcess.class, isInAndroidSdk = false)
    public static final class NoLoginChild {
        static final AtomicInteger calls = new AtomicInteger();
        @Resetter public static void reset() { calls.set(0); }
        @Implementation protected CloudflareLoginProcess.Child launch(Context context, long ticket, Function2 callback) {
            calls.incrementAndGet();
            throw new AssertionError("Intro-only case must never launch Cloudflare login");
        }
    }

    private ActualPhoneActivityIsolation isolation;
    private PhoneActivity activity;
    private ActivityController<PhoneActivity> lifecycle;
    private Path output;
    private Map<String, Map<String, Object>> preferences;
    private boolean applyEnabled;

    public static void main(String[] args) {
        String method = METHOD;
        if (args.length == 1 && "--named-draft-mode-switch".equals(args[0])) method = MODE_SWITCH_METHOD;
        else if (args.length == 1 && "--saved-read-failure".equals(args[0])) method = READ_FAILURE_METHOD;
        else if (args.length == 1 && "--retained-read-failure-undo".equals(args[0])) method = RETAINED_UNDO_METHOD;
        else if (args.length != 0) throw new IllegalArgumentException("Select one exact actual-Activity case");
        org.junit.runner.JUnitCore core = new org.junit.runner.JUnitCore();
        int[] assumptions = {0};
        core.addListener(new org.junit.runner.notification.RunListener() {
            @Override public void testAssumptionFailure(org.junit.runner.notification.Failure failure) { assumptions[0]++; }
        });
        org.junit.runner.Result result = core.run(org.junit.runner.Request.method(PhoneCloudflareSetupActivityHostTest.class, method));
        for (org.junit.runner.notification.Failure failure : result.getFailures()) System.err.println(failure.getTrace());
        System.out.println("HOST_COMPONENT_ACTUAL_ACTIVITY run=" + result.getRunCount() + " failures="
            + result.getFailureCount() + " ignored=" + result.getIgnoreCount() + " assumptions=" + assumptions[0]);
        System.exit(result.wasSuccessful() && result.getRunCount() == 1 && result.getIgnoreCount() == 0
            && assumptions[0] == 0 ? 0 : 1);
    }

    @Before public void prepare() throws Exception {
        assertEquals("true", System.getProperty("control.actualActivity.rootAdmitted"));
        assertNull("Do not enable the old adapter's JSON diagnostic writer", System.getProperty("control.theme03.output"));
        bind(PhoneActivity.class, "control.cfActivity.appClasses");
        bind(PhoneCloudflareSetup.class, "control.cfActivity.appClasses");
        bind(CloudflareLoginProcess.class, "control.cfActivity.appClasses");
        bind(R.class, "control.cfActivity.rclasses");
        bind(PhoneCloudflareSetupActivityHostTest.class, "control.cfActivity.fixtureClasses");
        output = Path.of(System.getProperty("control.cfActivity.output")).toAbsolutePath().normalize();
        assertTrue("Existing root-owned PNG directory", Files.isDirectory(output));
        assertEquals(output, output.toRealPath());
        assertFalse(output.startsWith(Path.of("").toRealPath()));
        NoLoginChild.reset();
        assertTrue("Login fence must be installed before constructing the real helper",
            Shadow.extract(CloudflareLoginProcess.INSTANCE) instanceof NoLoginChild);
        isolation = new ActualPhoneActivityIsolation();
        // Existing adapter verifies its complete source/class/dependency freeze before opening.
        activity = isolation.openCommittedLightSettings();
        lifecycle = isolation.pickerLifecycleController(activity);
        assertSame(PhoneActivity.class, activity.getClass());
        assertTrue(PhoneActivityPublicUi.isSettings(activity));
        assertTrue("Fresh synthetic tunnel settings, not a seeded named connection",
            activity.createDeviceProtectedStorageContext().getSharedPreferences("control.tunnel", Context.MODE_PRIVATE).getAll().isEmpty());
        click(action(activity.getWindow().getDecorView(), R.string.rc_tunnel_cloudflare));
        View named = action(activity.getWindow().getDecorView(), R.string.rc_cloudflare_mode_named);
        if (!named.createAccessibilityNodeInfo().isChecked()) click(named);
        assertTrue(named.createAccessibilityNodeInfo().isChecked());
        settle();
        assertHiddenManagedFields();
        assertTrue(signInTrigger().isEnabled());
        preferences = snapshotPreferences();
        applyEnabled = action(activity.getWindow().getDecorView(), R.string.rc_settings_apply).isEnabled();
        assertNoExternalEffects();
    }

    @Test public void emptyNamedIntroSurvivesPauseAndRetiresStaleCancel() throws Exception {
        click(signInTrigger()); // Settings trigger only; never click the intro's Sign in action.
        Dialog first = focusedIntro();
        View retiredCancel = action(first.getWindow().getDecorView(), R.string.rc_main_cancel);
        assertNoExternalEffects();

        lifecycle.pause();
        settle();
        assertFalse("Pause retires the attached modal", first.isShowing());
        assertNoExternalEffects();
        lifecycle.resume();
        lifecycle.windowFocusChanged(true);
        settle();
        Dialog resumed = focusedIntro();
        assertNotSame("Resume creates a new attachment", first, resumed);
        retiredCancel.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null);
        settle();
        assertTrue("Retired Cancel cannot close the resumed modal", resumed.isShowing());
        assertIntroText(resumed);
        assertNoExternalEffects();
        capture(resumed.getWindow().getDecorView(), "01-intro-after-resume");

        View previousCancel = action(resumed.getWindow().getDecorView(), R.string.rc_main_cancel);
        click(previousCancel);
        assertFalse(resumed.isShowing());
        lifecycle.windowFocusChanged(true);
        settle();
        assertSettingsPreserved();

        click(signInTrigger());
        Dialog reopened = focusedIntro();
        assertNotSame(resumed, reopened);
        previousCancel.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null);
        settle();
        assertTrue("Prior cancelled owner cannot close a new intro", reopened.isShowing());
        assertIntroText(reopened);
        click(action(reopened.getWindow().getDecorView(), R.string.rc_main_cancel));
        assertFalse(reopened.isShowing());
        lifecycle.windowFocusChanged(true);
        settle();
        assertSettingsPreserved();
        show(signInTrigger());
        capture(activity.getWindow().getDecorView(), "02-settings-after-cancel-reopen");
    }

    private Dialog focusedIntro() throws Exception {
        settle();
        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull("Actual Activity must attach the setup intro", dialog);
        assertTrue(dialog.isShowing());
        lifecycle.windowFocusChanged(false);
        View decor = dialog.getWindow().getDecorView();
        ShadowViewRootImpl root = Shadow.extract(decor.getParent());
        root.callWindowFocusChanged(true);
        settle();
        assertTrue("Modal receives public framework focus", decor.hasWindowFocus());
        assertFalse(activity.hasWindowFocus());
        assertIntroText(dialog);
        assertTrue(action(decor, R.string.rc_main_cancel).isEnabled());
        assertTrue(action(decor, R.string.rc_cloudflare_sign_in).isEnabled());
        return dialog;
    }

    private void assertIntroText(Dialog dialog) {
        String identity = activity.getString(R.string.app_name);
        int identityHeadings = 0;
        for (View view : PhoneActivityPublicUi.views(dialog.getWindow().getDecorView())) {
            if (!view.isShown()) continue;
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node == null) continue;
            try {
                if (node.isHeading() && identity.contentEquals(node.getText() == null ? "" : node.getText())) identityHeadings++;
            } finally { node.recycle(); }
        }
        assertEquals("Intro identifies the localized application in its heading", 1, identityHeadings);
        String wanted = activity.getString(R.string.rc_cloudflare_sign_in_hint);
        assertTrue("Original intro is retained, not a login/loading/failure substitute",
            PhoneActivityPublicUi.views(dialog.getWindow().getDecorView()).stream().anyMatch(view -> {
                AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
                return view.isShown() && node != null && wanted.contentEquals(node.getText() == null ? "" : node.getText());
            }));
    }

    private void assertSettingsPreserved() throws Exception {
        assertTrue(PhoneActivityPublicUi.isSettings(activity));
        assertTrue(signInTrigger().isEnabled());
        assertTrue(action(activity.getWindow().getDecorView(), R.string.rc_tunnel_cloudflare).createAccessibilityNodeInfo().isChecked());
        assertTrue(action(activity.getWindow().getDecorView(), R.string.rc_cloudflare_mode_named).createAccessibilityNodeInfo().isChecked());
        assertEquals("Cancel does not apply or discard the existing provider draft", applyEnabled,
            action(activity.getWindow().getDecorView(), R.string.rc_settings_apply).isEnabled());
        assertHiddenManagedFields();
        assertNoExternalEffects();
    }

    @Test public void temporaryLinkHidesPendingNamedFields() throws Exception {
        View decor = activity.getWindow().getDecorView();
        returnHomeFromInitialSettings(decor);

        // Ordinary Settings reentry reloads the committed connection from the isolated store.
        String origin = "https://named-mode-fixture.example.invalid";
        String ownerKey = "named-mode-fixture-owner-key-00000000";
        String connector = "named-mode-fixture-connector";
        TunnelConfigStore store = new TunnelConfigStore(activity);
        assertTrue(store.saveCloudflare(connector));
        CloudflareOAuthConfig oauth = CloudflareOAuthConfig.Companion.fromFields(origin, ownerKey);
        assertNotNull(oauth);
        store.saveCloudflareOAuth(oauth, false);
        assertTrue(activity.createDeviceProtectedStorageContext().getSharedPreferences("control.tunnel", Context.MODE_PRIVATE)
            .edit().putString("provider", TunnelProvider.CLOUDFLARE.name())
            .putString("cloudflareMode", CloudflareConnectionMode.NAMED.name()).commit());
        preferences = snapshotPreferences();

        reopenSettings(decor);
        View named = action(decor, R.string.rc_cloudflare_mode_named);
        View quick = action(decor, R.string.rc_cloudflare_mode_quick);
        assertTrue(named.createAccessibilityNodeInfo().isChecked());
        assertFalse(action(decor, R.string.rc_settings_apply).isEnabled());

        View managed = managedCredentialContainer(decor);
        NativeLabeledTextField namedUrl = credentialRows(managed, PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL).get(0);
        assertTrue(namedUrl.isShown());
        assertEquals(origin + "/mcp", namedUrl.getEditor().getText().toString());
        String showOwner = activity.getString(R.string.rc_tunnel_show_field, activity.getString(R.string.rc_cloudflare_owner_key));
        NativeLabeledTextField clientId = credentialRows(managed, PhoneTunnelCredentialField.CLOUDFLARE_OAUTH_CLIENT_ID).get(0);
        String appliedId = store.cloudflareOAuthForExport().getFallbackClientId();
        assertEquals(appliedId, clientId.getEditor().getText().toString());
        click(action(managed, R.string.rc_cloudflare_rotate_fallback_credentials));
        assertEquals("", clientId.getEditor().getText().toString());
        show(clientId);
        assertFalse("Pending client ID has no enabled copy action", PhoneActivityPublicUi.views(clientId).stream()
            .filter(view -> view.isShown() && view.isEnabled())
            .map(View::createAccessibilityNodeInfo)
            .anyMatch(node -> node != null && node.isClickable() &&
                activity.getString(R.string.rc_connection_copy).equals(String.valueOf(node.getContentDescription()))));
        click(action(managed, showOwner));
        NativeLabeledTextField owner = credentialRows(managed, PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY).get(0);
        String generatedOwner = owner.getEditor().getText().toString();
        assertTrue("Owner replacement staged through the real action", owner.getEditor().getTransformationMethod() == null
            && CloudflareOAuthConfig.Companion.validOwnerKey(generatedOwner) && !ownerKey.equals(generatedOwner));

        click(quick);
        assertTrue(quick.createAccessibilityNodeInfo().isChecked());
        assertTrue("The mode switch masks the Owner key before capture",
            owner.getEditor().getTransformationMethod() instanceof PasswordTransformationMethod);
        show(namedUrl.isShown() ? namedUrl : quick); // Frame the stale row if present on the parent.
        capture(decor, "01-quick-with-named-draft");
        assertFalse("Quick must hide the pending Named MCP URL", namedUrl.isShown());
        assertEquals(View.GONE, managed.getVisibility());
        for (NativeLabeledTextField url : credentialRows(decor, PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL))
            assertFalse("Stopped Quick has no published URL", url.isShown());
        assertTrue(action(decor, R.string.rc_settings_apply).isEnabled());
        assertTrue(action(decor, R.string.rc_settings_undo).isEnabled());

        click(named);
        assertTrue(named.createAccessibilityNodeInfo().isChecked());
        assertTrue(namedUrl.isShown());
        assertEquals(origin + "/mcp", namedUrl.getEditor().getText().toString());
        assertTrue("The restored Named Owner key is still masked",
            owner.getEditor().getTransformationMethod() instanceof PasswordTransformationMethod);
        click(action(managed, showOwner));
        assertTrue("Switching modes retains the staged Owner key",
            generatedOwner.contentEquals(owner.getEditor().getText()));

        // The same group action already staged both replacements.
        NativeLabeledTextField client = credentialRows(managed, PhoneTunnelCredentialField.CLIENT_TOKEN).get(0);
        click(action(managed, R.string.rc_client_token_show));
        String generatedClient = client.getEditor().getText().toString();
        assertTrue("Public Reveal exposes the generated synthetic Client token",
            client.getEditor().getTransformationMethod() == null && generatedClient.matches("[0-9a-f]{64}"));
        click(quick);
        assertTrue(quick.createAccessibilityNodeInfo().isChecked());
        assertTrue("Switching to Temporary link masks the revealed Client token",
            client.getEditor().getTransformationMethod() instanceof PasswordTransformationMethod
                && !generatedClient.contentEquals(client.getEditor().getText()));
        assertFalse("A Client token rotation does not expose the managed group in Quick", client.isShown());
        assertTrue(action(decor, R.string.rc_settings_apply).isEnabled());
        click(named);
        assertTrue("Returning to Named tunnel keeps the Client token masked",
            client.getEditor().getTransformationMethod() instanceof PasswordTransformationMethod);
        assertNull("Copy stays hidden until the Client token is revealed again",
            PhoneActivityPublicUi.findAction(activity, R.string.rc_token_copy));
        assertTrue(action(managed, R.string.rc_cloudflare_rotate_fallback_credentials).isEnabled());
        click(action(managed, R.string.rc_client_token_show));
        assertTrue("Public Reveal shows the exact staged Client token after switching modes",
            client.getEditor().getTransformationMethod() == null && generatedClient.contentEquals(client.getEditor().getText()));
        click(action(managed, R.string.rc_client_token_hide));
        assertTrue("Public Hide masks the Client token before capture",
            client.getEditor().getTransformationMethod() instanceof PasswordTransformationMethod
                && !generatedClient.contentEquals(client.getEditor().getText()));
        assertTrue("The mode switch masks the Owner key before capture",
            owner.getEditor().getTransformationMethod() instanceof PasswordTransformationMethod);
        show(clientTokenPendingText(decor).stream().filter(View::isShown).findFirst().orElse(namedUrl));
        capture(decor, "02-restored-named");
        assertTrue("Staging a Client token adds no pending message", clientTokenPendingText(decor).isEmpty());
        assertConnectionBodyHasOnlyProviderForms(managed);
        assertTrue("Staged Client token keeps Apply enabled after returning to Named",
            action(decor, R.string.rc_settings_apply).isEnabled());

        click(quick);
        click(action(decor, R.string.rc_settings_undo));
        assertTrue(named.createAccessibilityNodeInfo().isChecked());
        assertTrue(namedUrl.isShown());
        assertFalse("Undo retires the staged Client token", action(decor, R.string.rc_settings_apply).isEnabled());
        assertTrue(action(managed, R.string.rc_cloudflare_rotate_fallback_credentials).isEnabled());
        assertEquals(appliedId, clientId.getEditor().getText().toString());
        assertTrue("Committed Named values stay intact", connector.equals(store.cloudflareTokenForExport())
            && ownerKey.equals(store.cloudflareOAuthForExport().getConfig().getOwnerKey()));
        assertNoExternalEffects();
    }

    @Test public void savedCredentialReadFailureUsesTransientFeedback() throws Exception {
        View decor = activity.getWindow().getDecorView();
        returnHomeFromInitialSettings(decor);
        ControlStorage storage = new ControlStorage(activity);
        String record = "control-cloudflare";
        assertFalse("Fixture owns a fresh connector record", storage.exists(record));
        try {
            storage.write(record, new byte[]{'!'}); // A real stored value that cannot be a connector token.
            reopenSettings(decor);
            assertEquals("Saved credential read failure is visible in the transient feedback host", 1,
                visibleFeedbackCount(decor, R.string.rc_tunnel_read_failed));
        } finally {
            storage.remove(record);
        }
        assertNoExternalEffects();
    }

    @Test public void undoReplacesRetainedReadFailureWithOrdinaryFailure() throws Exception {
        PhoneActivity original = activity;
        View originalDecor = original.getWindow().getDecorView();
        assertTrue("Cloudflare is a real uncommitted provider choice",
            action(originalDecor, R.string.rc_tunnel_cloudflare).createAccessibilityNodeInfo().isChecked());
        assertTrue(action(originalDecor, R.string.rc_settings_apply).isEnabled());
        assertTrue(action(originalDecor, R.string.rc_settings_undo).isEnabled());
        ControlStorage storage = new ControlStorage(original);
        String record = "control-cloudflare";
        assertFalse("Fixture owns a fresh connector record", storage.exists(record));
        try {
            storage.write(record, new byte[]{'!'});
            activity = isolation.recreateOwnedActivity(original);
            assertNotSame(original, activity);
            assertTrue(original.isDestroyed());
            assertSame("Recreation keeps the same lifecycle controller", activity, lifecycle.get());
            assertTrue(PhoneActivityPublicUi.isSettings(activity));
            assertTrue(activity.hasWindowFocus());

            View decor = activity.getWindow().getDecorView();
            assertEquals("Actual recreation produces the retained-draft read error", 1,
                visibleFeedbackCount(decor, R.string.rc_tunnel_read_failed_retained));
            assertEquals(0, visibleFeedbackCount(decor, R.string.rc_tunnel_read_failed));
            click(action(decor, R.string.rc_settings_undo));
            assertNull("Undo discarded the retained provider draft",
                PhoneActivityPublicUi.findAction(activity, R.string.rc_settings_undo));
            assertEquals("The obsolete retained-draft message disappears on Undo", 0,
                visibleFeedbackCount(decor, R.string.rc_tunnel_read_failed_retained));
            assertEquals("The reread failure is visible immediately after settling", 1,
                visibleFeedbackCount(decor, R.string.rc_tunnel_read_failed));
        } finally {
            storage.remove(record);
        }
        assertNoExternalEffects();
    }

    private int visibleFeedbackCount(View decor, int messageId) {
        String message = activity.getString(messageId);
        int count = 0;
        for (View view : PhoneActivityPublicUi.views(decor)) {
            if (!(view instanceof ReverbAppFeedbackHostView) || !view.isAttachedToWindow() || !view.isShown()) continue;
            for (View child : PhoneActivityPublicUi.views(view)) {
                if (child instanceof ParagraphView paragraph && message.equals(paragraph.getText())
                    && child.isShown() && child.getGlobalVisibleRect(new Rect())) count++;
            }
        }
        return count;
    }

    private void returnHomeFromInitialSettings(View decor) throws Exception {
        click(action(decor, R.string.rc_settings_undo));
        click(action(decor, R.string.rc_back_to_control));
        assertTrue(PhoneActivityPublicUi.isHome(activity));
    }

    private void reopenSettings(View decor) throws Exception {
        View settings = action(decor, R.string.rc_settings_title);
        show(settings);
        assertTrue(settings.requestFocus());
        PhoneActivityPublicUi.press(activity, KeyEvent.KEYCODE_DPAD_CENTER, 0);
        settle();
        assertTrue(PhoneActivityPublicUi.isSettings(activity));
    }

    private List<View> clientTokenPendingText(View decor) {
        // Use the retired text so the same fixture can run with each arm's own resources.
        String oldMessage = "Client token will change when you apply.";
        List<View> matches = new ArrayList<>();
        for (View view : PhoneActivityPublicUi.views(decor)) {
            CharSequence text = view instanceof TextView label ? label.getText() :
                view instanceof ParagraphView paragraph ? paragraph.getText() : null;
            if (text != null && oldMessage.contentEquals(text)) matches.add(view);
        }
        return matches;
    }

    private void assertConnectionBodyHasOnlyProviderForms(View managed) {
        assertTrue(managed.getParent() instanceof ViewGroup);
        ViewGroup cloudflare = (ViewGroup) managed.getParent();
        assertTrue(cloudflare.getParent() instanceof LinearLayout);
        LinearLayout body = (LinearLayout) cloudflare.getParent();
        assertEquals(LinearLayout.VERTICAL, body.getOrientation());
        assertTrue(body instanceof NativeInputGate && body instanceof ReverbTextSurfaceScope);
        assertEquals("Connection body contains all three provider forms, including hidden children", 3, body.getChildCount());
        assertEquals(1, credentialRows(body.getChildAt(0), PhoneTunnelCredentialField.CHATGPT_ID).size());
        assertSame(cloudflare, body.getChildAt(1));
        assertEquals(1, credentialRows(body.getChildAt(2), PhoneTunnelCredentialField.LOCAL_HOST).size());
        for (int index = 0; index < body.getChildCount(); index++) {
            ViewGroup.LayoutParams params = body.getChildAt(index).getLayoutParams();
            assertEquals("Provider form fills the connection body width", ViewGroup.LayoutParams.MATCH_PARENT, params.width);
            assertEquals("Provider form wraps its content height", ViewGroup.LayoutParams.WRAP_CONTENT, params.height);
        }
    }

    private View managedCredentialContainer(View decor) {
        List<NativeLabeledTextField> owners = credentialRows(decor, PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY);
        assertEquals("Unique managed owner-key anchor", 1, owners.size());
        View ownerGroup = owners.get(0);
        while (!(ownerGroup instanceof NativeGroupLayout)) {
            assertTrue("Owner row has a public joined-group ancestor", ownerGroup.getParent() instanceof View);
            ownerGroup = (View) ownerGroup.getParent();
        }
        assertTrue("Managed sections have a common public container", ownerGroup.getParent() instanceof View);
        View managed = (View) ownerGroup.getParent();
        List<NativeLabeledTextField> connectors = credentialRows(decor, PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR);
        assertEquals("Unique managed connector anchor", 1, connectors.size());
        assertTrue("Connector shares the owner-key managed container",
            PhoneActivityPublicUi.views(ownerGroup).contains(connectors.get(0)));
        int managedRows = 0;
        for (View view : PhoneActivityPublicUi.views(managed)) if (view instanceof NativeLabeledTextField) managedRows++;
        assertEquals("Managed container has exactly its configured rows", MANAGED.length, managedRows);
        return managed;
    }

    private void assertHiddenManagedFields() {
        View decor = activity.getWindow().getDecorView();
        String removeLabel = activity.getString(R.string.rc_cloudflare_remove);
        for (View view : PhoneActivityPublicUi.views(decor)) {
            if (!view.isShown()) continue;
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node != null) assertFalse("A fresh account offers sign-in without a removal action",
                android.text.TextUtils.equals(removeLabel, node.getText())
                    || android.text.TextUtils.equals(removeLabel, node.getContentDescription()));
        }
        View managed = managedCredentialContainer(decor);
        assertEquals("Empty managed container is hidden", View.GONE, managed.getVisibility());
        for (PhoneTunnelCredentialField field : MANAGED) {
            List<NativeLabeledTextField> matches = credentialRows(managed, field);
            assertEquals("Actual managed row exists in the tree: " + field, 1, matches.size());
            assertFalse("Empty first-run managed row is not presented: " + field, matches.get(0).isShown());
        }
        List<NativeLabeledTextField> outside = credentialRows((View) managed.getParent(), PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL);
        outside.removeAll(credentialRows(managed, PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL));
        assertEquals("Distinct Quick MCP row remains outside the managed group", 1, outside.size());
        assertFalse("Quick MCP row is hidden in named mode", outside.get(0).isShown());
    }

    private List<NativeLabeledTextField> credentialRows(View root, PhoneTunnelCredentialField field) {
        String label = activity.getString(field.getLabel());
        List<NativeLabeledTextField> matches = new ArrayList<>();
        for (View view : PhoneActivityPublicUi.views(root)) {
            if (!(view instanceof NativeLabeledTextField candidate)) continue;
            AccessibilityNodeInfo node = candidate.getEditor().createAccessibilityNodeInfo();
            if (node != null && label.contentEquals(node.getHintText() == null ? "" : node.getHintText())) matches.add(candidate);
        }
        return matches;
    }

    private Map<String, Map<String, Object>> snapshotPreferences() {
        Map<String, Map<String, Object>> snapshot = new LinkedHashMap<>();
        for (Context context : new Context[]{activity.getApplicationContext(), activity.createDeviceProtectedStorageContext()}) {
            for (String name : new String[]{"control.tunnel", "rc.target-selection", "rc.appearance", "rc.onboarding"}) {
                Map<String, Object> values = new HashMap<>();
                context.getSharedPreferences(name, Context.MODE_PRIVATE).getAll().forEach((key, value) ->
                    values.put(key, value instanceof java.util.Set<?> set ? new HashSet<>(set) : value));
                snapshot.put(context.getDataDir().getAbsolutePath() + "/" + name, values);
            }
        }
        return snapshot;
    }

    private void assertNoExternalEffects() throws Exception {
        assertEquals("No login child launch attempt", 0, NoLoginChild.calls.get());
        assertNull("No browser or external Activity intent", Shadows.shadowOf(activity).getNextStartedActivity());
        assertNull(PhoneSession.Companion.getCurrent());
        for (Context context : new Context[]{activity.getApplicationContext(), activity.createDeviceProtectedStorageContext()}) {
            Path records = context.getNoBackupFilesDir().toPath();
            try (var entries = Files.list(records)) {
                assertFalse("Intro does not allocate login files or a journal", entries.anyMatch(path ->
                    path.getFileName().toString().startsWith("cloudflare-login-") ||
                    path.getFileName().toString().equals("cloudflare-setup")));
            }
        }
        if (preferences != null) assertTrue("Settings preferences unchanged", preferences.equals(snapshotPreferences()));
        isolation.verifyIsolation();
    }

    private View signInTrigger() { return action(activity.getWindow().getDecorView(), R.string.rc_cloudflare_sign_in); }
    private View action(View tree, int label) { return action(tree, activity.getString(label)); }

    private View action(View tree, String wanted) {
        List<View> matches = new ArrayList<>();
        for (View view : PhoneActivityPublicUi.views(tree)) {
            if (!view.isShown() || !view.isClickable()) continue;
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node != null && (wanted.contentEquals(node.getText() == null ? "" : node.getText()) ||
                wanted.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription()))) matches.add(view);
        }
        assertEquals("One actual public action: " + wanted, 1, matches.size());
        return matches.get(0);
    }
    private void show(View view) throws Exception {
        assertTrue(view.isAttachedToWindow() && view.isShown());
        view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()), true);
        settle();
        Rect visible = new Rect();
        assertTrue(view.getGlobalVisibleRect(visible) && !visible.isEmpty());
    }
    private void click(View view) throws Exception {
        show(view);
        assertTrue(view.isEnabled() && view.hasWindowFocus());
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        settle();
    }
    private void settle() throws Exception { isolation.settleLayout(activity); }
    private void advanceCaptureFrames() throws Exception {
        boolean paused = ShadowChoreographer.isPaused();
        Duration delay = ShadowChoreographer.getFrameDelay();
        try {
            // Supported host VSYNC delivery, following the retained shared-frame-clock probe.
            // Instrument both shared clock callers so nanoTime and frame timestamps agree;
            // never alter selector paint, selected state, or animation internals.
            ShadowChoreographer.setPaused(true);
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
            long started = ShadowSystem.nanoTime();
            long first = -1, last = -1, deadline = System.nanoTime() + 2_000_000_000L;
            for (int step = 0; step < 12; step++) {
                assertTrue("Capture frame admission is bounded", System.nanoTime() < deadline);
                long[] frame = {-1};
                Choreographer.getInstance().postFrameCallback(nanos -> frame[0] = nanos);
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
                assertTrue("Real host frame delivered", frame[0] >= started);
                if (first < 0) first = frame[0];
                else assertTrue("Capture frames progress", frame[0] > last);
                last = frame[0];
            }
            assertTrue("Delivered frames span the 160ms selector transition", last - first >= 160_000_000L);
            settle();
            assertTrue("Cloudflare remains semantically selected after frames",
                action(activity.getWindow().getDecorView(), R.string.rc_tunnel_cloudflare).createAccessibilityNodeInfo().isChecked());
            assertFalse("ChatGPT remains semantically unselected after frames",
                action(activity.getWindow().getDecorView(), R.string.rc_tunnel_chatgpt).createAccessibilityNodeInfo().isChecked());
        } finally {
            ShadowChoreographer.setPaused(paused);
            ShadowChoreographer.setFrameDelay(delay);
        }
    }
    private void capture(View view, String name) throws Exception {
        advanceCaptureFrames();
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        try (var destination = Files.newOutputStream(output.resolve(name + ".png"))) {
            view.draw(new Canvas(bitmap));
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, destination));
        } finally { bitmap.recycle(); }
    }
    private static void bind(Class<?> type, String property) throws Exception {
        Path artifact = Path.of(System.getProperty(property)).toRealPath();
        String entry = type.getName().replace('.', '/') + ".class";
        java.net.URL actual = type.getResource("/" + entry);
        assertNotNull(actual);
        if (Files.isDirectory(artifact)) {
            assertEquals(artifact.resolve(entry).toUri().toURL(), actual);
            try (var stream = actual.openStream()) { assertArrayEquals(Files.readAllBytes(artifact.resolve(entry)), stream.readAllBytes()); }
        } else {
            assertEquals("jar:" + artifact.toUri().toURL() + "!/" + entry, actual.toString());
            try (ZipFile zip = new ZipFile(artifact.toFile()); var expected = zip.getInputStream(zip.getEntry(entry));
                    var observed = actual.openStream()) { assertArrayEquals(expected.readAllBytes(), observed.readAllBytes()); }
        }
    }

    @After public void close() throws Exception {
        if (isolation != null) try {
            if (activity != null) assertNoExternalEffects();
        } finally {
            isolation.close(); // Existing adapter asserts termination of the actual public Activity worker.
        }
    }
}
