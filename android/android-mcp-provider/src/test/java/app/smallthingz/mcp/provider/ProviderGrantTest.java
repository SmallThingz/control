package app.smallthingz.mcp.provider;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import android.os.Binder;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.view.ViewGroup;
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider;
import java.util.ArrayList;
import java.util.Collections;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowBinder;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

public class ProviderGrantTest extends ProviderTestFixture {
    private final McpTool read = McpTool.action("read", "Read notes", "1", McpInputs.none(),
            (call, args) -> McpTool.text("ok"));

    @Test public void replacementSurvivesReplayedCutoffAcrossSeparateServiceAndCallerPartitions() throws Exception {
        McpCaller other = installCaller("example.second", 17232);
        String first = notesService();
        String second = initialize(ProviderApprovalInventoryTest.OtherNotes.class, Collections.singleton(read));
        for (String service : new String[]{first, second}) {
            for (McpCaller who : new McpCaller[]{caller, other}) {
                assertEquals(1, approve(service, who, read).revision);
            }
        }

        Grants.Pending replacement = issue(first, caller, Collections.singleton(read));
        assertEquals(2, replacement.revision);
        assertEquals(1, grants.revoke(first, caller, 1L).watermark);
        assertFalse(grants.revoke(first, caller, 1L).permits(read));
        grants.approve(replacement, Collections.singleton(read.name), app);
        Grants.State replayed = grants.revoke(first, caller, 1L);
        assertEquals(2, replayed.approved);
        assertTrue(replayed.permits(read));

        assertTrue(grants.read(first, other).permits(read));
        assertEquals(0, grants.read(first, other).watermark);
        grants.revokeAll(first);
        assertFalse(grants.read(first, caller).permits(read));
        assertFalse(grants.read(first, other).permits(read));
        assertTrue(grants.read(second, caller).permits(read));
        assertTrue(grants.read(second, other).permits(read));
        assertEquals(1, grants.read(second, caller).issued);
    }

    @Test public void dismissedRequestCanBeOpenedAfterStoreRecreationAndApproved() throws Exception {
        String service = notesService();
        Grants.Pending pending = issue(service, caller, Collections.singleton(read));
        ActivityController<McpConsentActivity> first = showConsent(pending);
        first.get().finish();
        first.pause().stop().destroy();
        reopenStore();
        assertFalse(grants.read(service, caller).permits(read));
        assertThrows(SecurityException.class, () -> current(pending));
        ServiceController<Notes> serviceOwner = Robolectric.buildService(Notes.class).create();
        connectConsentActivity(new ComponentName(app, Notes.class),
                serviceOwner.get().onBind(new Intent(McpProviderService.ACTION)));
        ActivityController<McpConsentActivity> restored = showConsent(pending);
        try {
            press(restored.get(), R.string.mcp_consent_allow);
            assertEquals(Activity.RESULT_OK, shadowOf(restored.get()).getResultCode());
        } finally {
            restored.pause().stop().destroy();
            serviceOwner.destroy();
        }
        assertTrue(grants.read(service, caller).permits(read));
        assertThrows(SecurityException.class, () -> current(pending));
    }

    @Test @Config(shadows = DeferredConsentBind.class)
    public void restoredActivityWaitsForFreshServiceCatalogBeforeAllow() throws Exception {
        String service = notesService();
        Grants.Pending pending = issue(service, caller, Collections.singleton(read));
        Intent original = consentIntent(pending);
        ActivityController<McpConsentActivity> first = Robolectric.buildActivity(McpConsentActivity.class, original)
                .setup().visible();
        Bundle saved = new Bundle();
        assertNotNull(first.get().findViewById(R.id.mcp_consent_scope_scroll));
        first.pause().stop().saveInstanceState(saved).destroy();
        reopenStore();
        assertThrows(SecurityException.class, () -> current(pending));

        ComponentName component = new ComponentName(app, Notes.class);
        DeferredConsentBind.provider = component;
        ActivityController<McpConsentActivity> restored = Robolectric.buildActivity(McpConsentActivity.class, original)
                .create(saved).start().restoreInstanceState(saved).postCreate(saved).resume().visible().windowFocusChanged(true);
        ServiceController<Notes> serviceOwner = null;
        try {
            McpConsentActivity activity = restored.get();
            assertNotNull(DeferredConsentBind.connection);
            assertFalse(activity.isFinishing());
            assertNull(activity.findViewById(R.id.mcp_consent_scope_scroll));
            ArrayList<View> decisions = new ArrayList<>();
            activity.getWindow().getDecorView().findViewsWithText(decisions,
                    activity.getString(R.string.mcp_consent_allow), View.FIND_VIEWS_WITH_TEXT);
            assertTrue(decisions.isEmpty());
            assertFalse(grants.read(service, caller).permits(read));

            serviceOwner = Robolectric.buildService(Notes.class).create();
            DeferredConsentBind.connection.onServiceConnected(component,
                    serviceOwner.get().onBind(new Intent(McpProviderService.ACTION).setComponent(component)));
            assertSameOffer(pending, current(pending));
            assertFalse(grants.read(service, caller).permits(read));
            press(activity, R.string.mcp_consent_allow);
            assertEquals(Activity.RESULT_OK, shadowOf(activity).getResultCode());
            assertEquals(pending.revision, grants.read(service, caller).approved);
            assertTrue(grants.read(service, caller).permits(read));
            assertThrows(SecurityException.class, () -> current(pending));
        } finally {
            restored.pause().stop().destroy();
            if (serviceOwner != null) serviceOwner.destroy();
        }
        assertNull(DeferredConsentBind.connection);
    }

    private String notesService() {
        ComponentName id = new ComponentName(app, Notes.class);
        connectConsentActivity(id, new Binder());
        return initialize(Notes.class, Collections.singleton(read));
    }

    private ActivityController<McpConsentActivity> showConsent(Grants.Pending pending) {
        Intent intent = consentIntent(pending);
        return Robolectric.buildActivity(McpConsentActivity.class, intent).setup().visible().windowFocusChanged(true);
    }

    private void press(McpConsentActivity activity, int label) {
        ArrayList<View> views = new ArrayList<>();
        String text = activity.getString(label);
        activity.getWindow().getDecorView().findViewsWithText(views, text, View.FIND_VIEWS_WITH_TEXT);
        views.removeIf(view -> !(view instanceof Button) || !text.contentEquals(((Button) view).getText()));
        assertEquals(1, views.size());
        assertTrue(activity.hasWindowFocus());
        Button button = (Button) views.get(0);
        if (label == R.string.mcp_consent_allow) {
            assertFalse("Allow must wait for an explicit selection", button.isEnabled());
            selectFirst(activity.getWindow().getDecorView());
            assertTrue(button.isEnabled());
        }
        assertTrue(button.performClick());
    }

    private static boolean selectFirst(View view) {
        if (view instanceof CheckBox box) {
            assertFalse(box.isChecked());
            box.performClick();
            assertTrue(box.isChecked());
            return true;
        }
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++)
            if (selectFirst(group.getChildAt(i))) return true;
        return false;
    }

    @Test public void rotationKeepsPendingConsentAndDenyRetiresOnlyThatRequest() throws Exception {
        String service = notesService();
        approve(service, caller, read);
        Grants.Pending p = issue(service, caller, Collections.singleton(read));
        ActivityController<McpConsentActivity> ui = showConsent(p);
        try {
            ui.recreate().windowFocusChanged(true);
            assertSameOffer(p, current(p));
            press(ui.get(), R.string.mcp_consent_deny);
            assertThrows(SecurityException.class, () -> current(p));
            assertTrue(ui.get().isFinishing());
            assertEquals(Activity.RESULT_CANCELED, shadowOf(ui.get()).getResultCode());
        } finally { ui.pause().stop().destroy(); }
        assertThrows(SecurityException.class, () -> current(p));
        assertTrue(grants.read(service, caller).permits(read));
        assertEquals(1, grants.read(service, caller).approved);
    }

    @Test public void visibleAllowCannotReviveRevokedRevision() {
        Grants.Pending pending = issue(notesService(), caller, Collections.singleton(read));
        ActivityController<McpConsentActivity> ui = showConsent(pending);
        try {
            grants.revoke(pending.service, caller, pending.revision);
            press(ui.get(), R.string.mcp_consent_allow);
            assertTrue(ui.get().isFinishing());
            assertEquals(Activity.RESULT_CANCELED, shadowOf(ui.get()).getResultCode());
            assertFalse(grants.read(pending.service, caller).permits(read));
        } finally { ui.pause().stop().destroy(); }
    }

    // The deferred foreign key lets the row write succeed, then fails SQLite's actual COMMIT.
    private void failGrantCommit() {
        SQLiteDatabase db = grants.getWritableDatabase();
        db.setForeignKeyConstraintsEnabled(true);
        db.execSQL("CREATE TABLE valid_key (id INTEGER PRIMARY KEY)");
        db.execSQL("CREATE TABLE commit_check (id INTEGER REFERENCES valid_key(id) DEFERRABLE INITIALLY DEFERRED)");
        db.execSQL("CREATE TRIGGER fail_commit AFTER INSERT ON grants BEGIN INSERT INTO commit_check VALUES (1); END");
    }

    @Test public void failedApprovalCommitCannotReturnActivitySuccess() {
        Grants.Pending pending = issue(notesService(), caller, Collections.singleton(read));
        ActivityController<McpConsentActivity> ui = showConsent(pending);
        try {
            failGrantCommit();
            press(ui.get(), R.string.mcp_consent_allow);
            assertTrue(ui.get().isFinishing());
            assertEquals(Activity.RESULT_CANCELED, shadowOf(ui.get()).getResultCode());
        } finally { ui.pause().stop().destroy(); }
        forgetProcess();
        grants = Grants.get(app);
        assertFalse(grants.read(pending.service, caller).permits(read));
    }

    public static class Notes extends McpProviderService {
        @Override protected java.util.Collection<McpTool> registeredTools() {
            return Collections.singleton(McpTool.action("read", "Read notes", "1", McpInputs.none(),
                    (call, args) -> McpTool.text("ok")));
        }
    }

    @Test public void failedRevokeCommitNeverAcknowledgesBinderSuccess() throws Exception {
        String serviceName = notesService();
        approve(serviceName, caller, read);
        ServiceController<Notes> service = Robolectric.buildService(Notes.class).create();
        int previous = android.os.Binder.getCallingUid();
        try {
            IAndroidMcpProvider binder = IAndroidMcpProvider.Stub.asInterface(
                    service.get().onBind(new Intent(McpProviderService.ACTION)));
            ShadowBinder.setCallingUid(caller.uid);
            Reply before = new Reply();
            binder.getAccess(before);
            before.await();
            assertEquals(0, before.status);
            failGrantCommit();
            Reply reply = new Reply();
            binder.revokeAccess("1", reply);
            reply.await();
            assertEquals(3, reply.status);
            assertNull(reply.message);
            assertNull(reply.consent);
        } finally {
            ShadowBinder.setCallingUid(previous);
            service.destroy();
        }
        forgetProcess();
        grants = Grants.get(app);
        assertTrue(grants.read(serviceName, caller).permits(read));
    }
}
