package dev.aicore.app.phone;

import static org.junit.Assert.*;
import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Looper;
import android.os.UserManager;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import dev.aicore.app.R;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowViewRootImpl;
import smallthingz.ui.components.NativeSettingsRow;
import smallthingz.ui.reverb.ReverbSheetButton;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, application=Application.class, qualifiers="en-rUS-w380dp-h720dp-port-mdpi",
    instrumentedPackages={"smallthingz.ui.animation.view"},
    shadows={ControlExportPublicUiTest.ExternalStorage.class, ActualPhoneActivityIsolation.NoPrivateBootstrap.class,
        ActualPhoneActivityIsolation.NoHostRootDiscovery.class, ActualPhoneActivityIsolation.NoServiceLaunch.class,
        ActualPhoneActivityIsolation.NativeBridgeFence.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class ControlExportPublicUiTest {
    @org.robolectric.annotation.Implements(android.os.Environment.class)
    public static class ExternalStorage extends org.robolectric.shadows.ShadowEnvironment {
        @org.robolectric.annotation.Implementation protected static boolean isExternalStorageManager() { return false; }
    }
    private PhoneActivity activity;
    private ActivityController<PhoneActivity> owner;
    private View decor() { return activity.getWindow().getDecorView(); }
    private void settle() { Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32)); }
    private void click(View view) {
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        settle();
    }
    private void await(BooleanSupplier predicate) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!predicate.getAsBoolean() && System.nanoTime() < end) { settle(); Thread.sleep(10); }
        assertTrue(predicate.getAsBoolean());
    }
    private NativeSettingsRow row(int resource) {
        NativeSettingsRow found = null;
        for (View view : PhoneActivityPublicUi.views(decor())) {
            if (!(view instanceof NativeSettingsRow) || !view.isShown()) continue;
            NativeSettingsRow row = (NativeSettingsRow)view;
            if (activity.getString(resource).contentEquals(row.getTitleView().getText())) {
                assertNull("Multiple rows for the same action", found);
                found = row;
            }
        }
        return found;
    }
    @Test public void exportConfirmsOneZipDestination() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        assertTrue(app.getSharedPreferences("rc.onboarding", 0).edit().putBoolean("complete", true).commit());
        owner = Robolectric.buildActivity(PhoneActivity.class);
        try {
            activity = owner.setup().visible().windowFocusChanged(true).get();
            settle();
            click(PhoneActivityPublicUi.action(activity, R.string.rc_settings_title));
            await(() -> row(R.string.rc_unified_export) != null && row(R.string.rc_unified_export).isClickable());
            assertNull(row(R.string.rc_transfer_export_browser));
            assertNull(row(R.string.rc_transfer_export_app));
            View export = row(R.string.rc_unified_export);
            export.requestRectangleOnScreen(new Rect(0, 0, export.getWidth(), export.getHeight()), true);
            settle();
            click(export);
            ShadowActivity shadow = Shadows.shadowOf(activity);
            assertNull("Disclosure precedes the picker", shadow.getNextStartedActivityForResult());
            Dialog dialog = ShadowDialog.getLatestDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
            View sheet = dialog.getWindow().getDecorView();
            owner.windowFocusChanged(false);
            ShadowViewRootImpl dialogRoot = Shadow.extract(sheet.getParent());
            dialogRoot.callWindowFocusChanged(true);
            settle();
            View confirm = null;
            boolean disclosure = false;
            for (View view : PhoneActivityPublicUi.views(sheet)) {
                AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
                try {
                    String label = activity.getString(R.string.rc_unified_export_warning);
                    if (label.equals(String.valueOf(node.getText())) || label.equals(String.valueOf(node.getContentDescription()))) disclosure = true;
                } finally { node.recycle(); }
                if (view instanceof ReverbSheetButton) {
                    View surface = ((ReverbSheetButton)view).getAccessibilitySemanticView();
                    java.util.ArrayList<View> children = new java.util.ArrayList<>();
                    surface.addChildrenForAccessibility(children);
                    for (View child : children) {
                        AccessibilityNodeInfo n = child.createAccessibilityNodeInfo();
                        String label = activity.getString(R.string.rc_transfer_choose_location);
                        try {
                            if (label.equals(String.valueOf(n.getText())) || label.equals(String.valueOf(n.getContentDescription()))) confirm = surface;
                        } finally { n.recycle(); }
                    }
                }
            }
            assertTrue("The dialog exposes the full export disclosure", disclosure);
            assertNotNull(confirm);
            click(confirm);
            assertFalse(dialog.isShowing());
            ShadowActivity.IntentForResult picker = shadow.getNextStartedActivityForResult();
            assertNotNull(picker);
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.intent.getAction());
            assertTrue(picker.intent.hasCategory(Intent.CATEGORY_OPENABLE));
            assertEquals("application/zip", picker.intent.getType());
            assertEquals("control-data.zip", picker.intent.getStringExtra(Intent.EXTRA_TITLE));
            assertNull(shadow.getNextStartedActivityForResult());
            shadow.receiveResult(picker.intent, Activity.RESULT_CANCELED, null);
            owner.windowFocusChanged(true);
            await(() -> row(R.string.rc_transfer_import_backup).isClickable());
        } finally { if (activity != null) owner.pause().stop().destroy(); }
    }
}
