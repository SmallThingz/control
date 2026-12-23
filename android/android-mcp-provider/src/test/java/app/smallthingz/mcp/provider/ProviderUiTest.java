package app.smallthingz.mcp.provider;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

public class ProviderUiTest extends ProviderTestFixture {
    public static class NotesScreen extends Activity {
        @Override protected void onCreate(Bundle state) {
            super.onCreate(state);
            TextView title = new TextView(this);
            title.setText("Notes");
            setContentView(title);
        }
    }
    public static class DifferentNotesScreen extends NotesScreen {}

    public static class NotesUiService extends McpProviderService {
        final AtomicInteger actions = new AtomicInteger();
        final McpTool edit = McpTool.ui("edit", "Edit a note", "1", McpInputs.none(), NotesScreen.class,
                (activity, call, args) -> McpTool.text("edit " + actions.incrementAndGet()));
        @Override protected Collection<McpTool> registeredTools() { return Collections.singleton(edit); }
    }

    private ServiceController<NotesUiService> owner;
    private ActivityController<NotesScreen> ui;
    private IAndroidMcpProvider binder;
    private String service;
    private ShadowLooper main;
    private int previousUid;

    @Before public void openUi() throws Exception {
        main = shadowOf(Looper.getMainLooper());
        ComponentName component = new ComponentName(app, NotesUiService.class);
        shadowOf(app.getPackageManager()).addServiceIfNotPresent(component);
        service = component.flattenToString();
        owner = Robolectric.buildService(NotesUiService.class).create();
        binder = IAndroidMcpProvider.Stub.asInterface(owner.get().onBind(new Intent(McpProviderService.ACTION)));
        approve(service, caller, owner.get().edit);
        previousUid = Binder.getCallingUid();
        ui = Robolectric.buildActivity(NotesScreen.class).setup().visible().topActivityResumed(true);
        McpUi.attach(ui.get());
        focusWindow(ui, NotesScreen.class);
        ShadowBinder.setCallingUid(caller.uid);
    }

    private void focusWindow(ActivityController<? extends Activity> controller, Class<?> expectedClass) {
        Activity activity = controller.get();
        View decor = activity.getWindow().getDecorView();
        Object root = ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl");
        assertNotNull("Attached Android window root", root);
        // Deliver the window-manager event to the framework before its focus and traversal.
        ReflectionHelpers.callInstanceMethod(root, "dispatchAppVisibility",
                ReflectionHelpers.ClassParameter.from(boolean.class, true));
        controller.windowFocusChanged(true);
        main.idleFor(Duration.ofMillis(64));
        assertEquals(expectedClass, activity.getClass());
        assertFalse("Activity finishing", activity.isFinishing());
        assertFalse("Activity destroyed", activity.isDestroyed());
        assertTrue("Content laid out", activity.findViewById(android.R.id.content).isLaidOut());
        assertTrue("Activity window focused", activity.hasWindowFocus());
        assertTrue("Decor attached", decor.isAttachedToWindow());
        assertTrue("Decor shown", decor.isShown());
        assertEquals("Decor window visibility", View.VISIBLE, decor.getWindowVisibility());
    }

    @After public void closeUi() {
        if (ui != null) {
            McpUi.detach(ui.get());
            ui.pause().stop().destroy();
        }
        if (owner != null) owner.destroy();
        ShadowBinder.setCallingUid(previousUid);
    }

    // No sleep determines ordering: the paused Android queue must actually contain runnable work.
    private Reply enqueue() throws Exception {
        main.idle();
        assertTrue(main.isIdle());
        Reply reply = new Reply();
        binder.rpc(request("tools/call", params().put("name", "edit").put("arguments", new JSONObject())), reply);
        long stop = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (main.isIdle() && System.nanoTime() < stop) LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        assertFalse("Production service must post its UI task", main.isIdle());
        return reply;
    }

    private void release(Reply reply, int status) throws Exception {
        main.idle();
        reply.await();
        assertEquals(status, reply.status);
    }

    private void assertForegroundRequired() throws Exception {
        Reply reply = enqueue();
        release(reply, 0);
        JSONObject error = new JSONObject(reply.message).getJSONObject("result");
        assertTrue(error.getBoolean("isError"));
        assertEquals("foreground_required", error.getJSONObject("structuredContent").getString("code"));
        assertEquals(0, owner.get().actions.get());
    }

    @Test public void queuedCallCannotBorrowReplacementGrant() throws Exception {
        Reply queued = enqueue();
        Reply revoked = new Reply();
        binder.revokeAccess("1", revoked);
        revoked.await();
        assertEquals(0, revoked.status);
        assertEquals(2, approve(service, caller, owner.get().edit).revision);
        release(queued, 2);
        assertNull(queued.message);
        assertEquals(0, owner.get().actions.get());
        Reply fresh = enqueue();
        release(fresh, 0);
        assertEquals("edit 1", new JSONObject(fresh.message).getJSONObject("result")
                .getJSONArray("content").getJSONObject(0).getString("text"));
        assertEquals(1, owner.get().actions.get());
    }

    @Test public void expiredTaskDequeuedOnMainCannotStartAnAction() throws Exception {
        Reply queued = enqueue();
        ShadowSystemClock.advanceBy(Duration.ofSeconds(6));
        release(queued, 3);
        assertEquals(0, owner.get().actions.get());
        assertNull(queued.message);
    }

    @Test public void focusDetachAndExactActivityClassAreCheckedAtDelivery() throws Exception {
        Reply queued = enqueue();
        McpUi.detach(ui.get());
        release(queued, 0);
        assertEquals("foreground_required", new JSONObject(queued.message).getJSONObject("result")
                .getJSONObject("structuredContent").getString("code"));
        ActivityController<DifferentNotesScreen> other = Robolectric.buildActivity(DifferentNotesScreen.class)
                .setup().visible().topActivityResumed(true);
        try {
            focusWindow(other, DifferentNotesScreen.class);
            McpUi.attach(other.get());
            assertForegroundRequired();
        } finally {
            McpUi.detach(other.get());
            other.pause().stop().destroy();
        }
        McpUi.attach(ui.get());
        ui.windowFocusChanged(false);
        assertForegroundRequired();
    }

    @Test public void visibleConsentBlocksUiEvenWithAnAttachedFocusedApplicationScreen() throws Exception {
        Grants.Pending pending = issue(service, caller, Collections.singleton(owner.get().edit));
        connectConsentActivity(ComponentName.unflattenFromString(service), binder.asBinder());
        Intent intent = consentIntent(pending);
        ActivityController<McpConsentActivity> consent = Robolectric.buildActivity(McpConsentActivity.class, intent)
                .setup().visible();
        try {
            // Keep the application window explicitly focused to isolate the consent-window exclusion.
            focusWindow(ui, NotesScreen.class);
            assertFalse(consent.get().isFinishing());
            assertThrows(IllegalArgumentException.class, () -> McpUi.attach(consent.get()));
            assertForegroundRequired();
        } finally {
            consent.pause().stop().destroy();
        }
        focusWindow(ui, NotesScreen.class);
        release(enqueue(), 0);
        assertEquals(1, owner.get().actions.get());
    }
}
