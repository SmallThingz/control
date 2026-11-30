package app.smallthingz.mcp.provider;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.os.Binder;
import android.os.Looper;
import android.view.View;
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

public class ProviderCaptureLifetimeTest extends ProviderTestFixture {
    public static class CaptureService extends McpProviderService {
        String actionVersion = "1";
        McpTool.Handler advanced;
        McpTool.Action action;
        McpTool.UiAction<ProviderUiTest.NotesScreen> uiAction;

        @Override protected List<McpTool> registeredTools() {
            try {
                McpTool raw = new McpTool(new JSONObject().put("name", "raw")
                        .put("inputSchema", new JSONObject().put("type", "object")),
                        "Run raw action", "1", (call, args) -> advanced.call(call, args));
                return List.of(raw, McpTool.action("action", "Run action", actionVersion, McpInputs.none(),
                                (call, inputs) -> action.call(call, inputs)),
                        McpTool.ui("ui", "Run UI action", "1", McpInputs.none(), ProviderUiTest.NotesScreen.class,
                                (screen, call, inputs) -> uiAction.call(screen, call, inputs)));
            } catch (JSONException e) { throw new IllegalStateException(e); }
        }
    }

    public static class OtherCaptureService extends CaptureService {}
    public static class ResumingCaptureService extends CaptureService {}

    private ServiceController<CaptureService> owner;
    private CaptureService service;
    private IAndroidMcpProvider node;

    @Before public void openService() throws Exception {
        owner = Robolectric.buildService(CaptureService.class).create();
        service = owner.get();
        node = IAndroidMcpProvider.Stub.asInterface(service.onBind(new Intent(McpProviderService.ACTION)));
        Grants.Pending p = issue(new ComponentName(app, CaptureService.class).flattenToString(),
                caller, service.registeredTools());
        grants.approve(p, List.of("raw", "action", "ui"), app);
    }

    @After public void destroyService() { if (owner != null) owner.destroy(); }

    private Reply send(String name) throws Exception {
        return send(node, name);
    }

    private Reply send(IAndroidMcpProvider destination, String name) throws Exception {
        return send(destination, name, caller.uid);
    }

    private static Reply send(IAndroidMcpProvider destination, String name, int uid) throws Exception {
        Reply reply = new Reply();
        int previous = Binder.getCallingUid();
        try {
            ShadowBinder.setCallingUid(uid);
            destination.rpc(request("tools/call", params().put("name", name)), reply);
        } finally { ShadowBinder.setCallingUid(previous); }
        return reply;
    }

    private static JSONObject result(Reply reply) throws Exception {
        reply.await();
        assertEquals(0, reply.status);
        return new JSONObject(reply.message).getJSONObject("result");
    }

    private long jobs() {
        return DatabaseUtils.queryNumEntries(grants.getReadableDatabase(), "jobs");
    }

    private static final class RetainedCall {
        McpCall call;
        Thread thread;
        String reference;

        void retain(McpCall current) {
            call = current;
            thread = Thread.currentThread();
        }

        // requireAccess is a positive control for an authorized, unexpired original call.
        boolean captureRejectedOnOriginalThread(String job) {
            if (Thread.currentThread() != thread) return false;
            call.requireAccess();
            try { call.captureForJob(job); return false; }
            catch (IllegalStateException expected) { return true; }
        }
    }

    @Test public void returnedAndFailedHandlersCannotCaptureOnTheirOriginalWorkerInsideANewRpc() throws Exception {
        RetainedCall success = new RetainedCall();
        RetainedCall failure = new RetainedCall();
        service.advanced = (call, args) -> {
            success.retain(call);
            success.reference = call.captureForJob("during-raw");
            return McpTool.text("done");
        };
        assertFalse(result(send("raw")).optBoolean("isError"));
        service.action = (call, args) -> {
            failure.retain(call);
            throw new IllegalArgumentException("handler failed");
        };
        assertTrue(result(send("action")).getBoolean("isError"));

        // The worker thread is inside a new, admitted handler for the same component.
        service.action = (current, args) -> McpTool.result("checked", new JSONObject()
                .put("returned", success.captureRejectedOnOriginalThread("after-success"))
                .put("failed", failure.captureRejectedOnOriginalThread("after-failure")));
        JSONObject checks = result(send("action")).getJSONObject("structuredContent");
        assertTrue(checks.getBoolean("returned"));
        assertTrue(checks.getBoolean("failed"));
        assertEquals(1, jobs());
        McpProviderService.requireJobAccess(app, CaptureService.class, "during-raw", success.reference);
    }

    @Test public void helperThreadCannotCaptureWhileOriginalTypedHandlerIsStillRunning() throws Exception {
        RetainedCall active = new RetainedCall();
        service.action = (call, args) -> {
            FutureTask<String> attempt = new FutureTask<>(() -> {
                call.requireAccess();
                return call.captureForJob("helper");
            });
            Thread helper = new Thread(attempt, "capture lifetime test helper");
            helper.start();
            boolean rejected = false;
            try { attempt.get(3, TimeUnit.SECONDS); }
            catch (ExecutionException e) { rejected = e.getCause() instanceof IllegalStateException; }
            finally {
                attempt.cancel(true);
                helper.join(1000);
            }
            active.reference = call.captureForJob("inside-handler");
            return McpTool.result("checked", new JSONObject().put("helperRejected", rejected));
        };
        assertTrue(result(send("action")).getJSONObject("structuredContent").getBoolean("helperRejected"));
        assertEquals(1, jobs());
        McpProviderService.requireJobAccess(app, CaptureService.class, "inside-handler", active.reference);
    }

    @Test public void mainUiActionCanCaptureButRetainedCallOnSameMainThreadCannot() throws Exception {
        ShadowLooper main = shadowOf(Looper.getMainLooper());
        ActivityController<ProviderUiTest.NotesScreen> ui = Robolectric.buildActivity(ProviderUiTest.NotesScreen.class)
                .setup().visible().topActivityResumed(true);
        try {
            View decor = ui.get().getWindow().getDecorView();
            Object root = ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl");
            ReflectionHelpers.callInstanceMethod(root, "dispatchAppVisibility",
                    ReflectionHelpers.ClassParameter.from(boolean.class, true));
            ui.windowFocusChanged(true);
            main.idleFor(Duration.ofMillis(64));
            assertEquals(View.VISIBLE, decor.getWindowVisibility());
            assertTrue(ui.get().hasWindowFocus());
            McpUi.attach(ui.get());
            RetainedCall uiCall = new RetainedCall();
            service.uiAction = (screen, call, inputs) -> {
                uiCall.retain(call);
                uiCall.reference = call.captureForJob("visible-ui");
                return McpTool.result("scheduled", new JSONObject().put("main", Looper.myLooper() == Looper.getMainLooper()));
            };
            main.idle();
            Reply reply = send("ui");
            long stop = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (main.isIdle() && System.nanoTime() < stop) LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            assertFalse("UI action posted to the paused main looper", main.isIdle());
            main.idle();
            assertTrue(result(reply).getJSONObject("structuredContent").getBoolean("main"));
            assertTrue(uiCall.captureRejectedOnOriginalThread("after-ui"));
            assertEquals(1, jobs());
            McpProviderService.requireJobAccess(app, CaptureService.class, "visible-ui", uiCall.reference);
        } finally {
            McpUi.detach(ui.get());
            ui.pause().stop().destroy();
        }
    }

    private static JSONObject captureBatch(McpCall call, List<String> references) throws Exception {
        for (int i = 0; i < 32; i++) {
            references.add(call.captureForJob("queued-" + references.size()));
        }
        return McpTool.text("scheduled");
    }

    @Test public void capacityIsSharedAndAChangedCatalogReclaimsOnlyRetiredReferences() throws Exception {
        List<String> references = new ArrayList<>();
        service.action = (call, inputs) -> captureBatch(call, references);
        service.advanced = (call, args) -> captureBatch(call, references);
        // The final 32 jobs use a second approved tool whose scope survives the update.
        for (int batch = 0; batch < 32; batch++) {
            String tool = batch == 31 ? "raw" : "action";
            assertEquals("scheduled", result(send(tool)).getJSONArray("content").getJSONObject(0).getString("text"));
        }
        assertEquals(1024, references.size());
        String first = references.get(0);
        String last = references.get(1023);
        service.action = (call, args) -> McpTool.text(first.equals(call.captureForJob("queued-0")) ? "existing" : "changed");
        assertEquals("existing", result(send("action")).getJSONArray("content").getJSONObject(0).getString("text"));

        String unknownReference;
        ServiceController<OtherCaptureService> other = Robolectric.buildService(OtherCaptureService.class).create();
        try {
            String component = new ComponentName(app, OtherCaptureService.class).flattenToString();
            Grants.Pending offer = issue(component, caller, other.get().registeredTools());
            grants.approve(offer, List.of("action"), app);
            IAndroidMcpProvider otherNode = IAndroidMcpProvider.Stub.asInterface(
                    other.get().onBind(new Intent(McpProviderService.ACTION)));
            List<String> admitted = new ArrayList<>();
            other.get().action = (call, args) -> {
                admitted.add(call.captureForJob("other-" + admitted.size()));
                return McpTool.text("scheduled");
            };
            assertTrue(result(send(otherNode, "action")).getBoolean("isError"));
            McpProviderService.releaseJobAccess(app, OtherCaptureService.class, "queued-0", first);
            assertTrue(result(send(otherNode, "action")).getBoolean("isError"));
            assertTrue(admitted.isEmpty());
            McpProviderService.requireJobAccess(app, CaptureService.class, "queued-0", first);
            McpProviderService.requireJobAccess(app, CaptureService.class, "queued-1023", last);

            McpProviderService.releaseJobAccess(app, CaptureService.class, "queued-0", first);
            assertThrows(SecurityException.class,
                    () -> McpProviderService.requireJobAccess(app, CaptureService.class, "queued-0", first));
            assertEquals("scheduled", result(send(otherNode, "action")).getJSONArray("content").getJSONObject(0).getString("text"));
            assertTrue(result(send(otherNode, "action")).getBoolean("isError"));
            assertEquals(1, admitted.size());
            unknownReference = admitted.get(0);
            McpProviderService.requireJobAccess(app, OtherCaptureService.class, "other-0", unknownReference);
            McpProviderService.requireJobAccess(app, CaptureService.class, "queued-1023", last);
        } finally { other.destroy(); }

        String resumed = new ComponentName(app, ResumingCaptureService.class).flattenToString();
        Grants.Pending offer = issue(resumed, caller, service.registeredTools());
        grants.approve(offer, List.of("action"), app);
        owner.destroy();
        owner = null;
        grants.close();
        ClassLoader sdk = ProviderJobAccessTest.freshSdk(CapacityAfterRestart.class);
        CapacityAfterRestart check = CapacityAfterRestart.class.cast(sdk.loadClass(RestoredCapacity.class.getName())
                .getConstructor().newInstance());
        check.verify(app, caller.uid, references.get(1), last, unknownReference);
    }

    public interface CapacityAfterRestart {
        void verify(Context app, int uid, String stale, String unchanged, String unknown) throws Exception;
    }

    public static class RestoredCapacity implements CapacityAfterRestart {
        @Override public void verify(Context app, int uid, String stale, String unchanged, String unknown) throws Exception {
            ServiceController<ResumingCaptureService> resumed = Robolectric.buildService(ResumingCaptureService.class).create();
            ServiceController<CaptureService> updated = null;
            try {
                IAndroidMcpProvider node = IAndroidMcpProvider.Stub.asInterface(
                        resumed.get().onBind(new Intent(McpProviderService.ACTION)));
                RetainedCall newJob = new RetainedCall();
                resumed.get().action = (call, inputs) -> {
                    newJob.reference = call.captureForJob("after-update");
                    return McpTool.text("scheduled");
                };
                // This service has a live approval. All 1024 jobs still have unknown catalogs.
                assertTrue(result(send(node, "action", uid)).getBoolean("isError"));
                assertNull(newJob.reference);
                updated = Robolectric.buildService(CaptureService.class);
                updated.get().actionVersion = "2";
                updated.create();
                // Only registered metadata changed. Capture from a different service must
                // reclaim the 991 old action jobs, keeping 32 raw jobs and one unknown job.
                assertEquals("scheduled", result(send(node, "action", uid)).getJSONArray("content")
                        .getJSONObject(0).getString("text"));
                McpProviderService.requireJobAccess(app, ResumingCaptureService.class, "after-update", newJob.reference);
                assertEquals(34, DatabaseUtils.queryNumEntries(Grants.get(app).getReadableDatabase(), "jobs"));
                assertThrows(SecurityException.class,
                        () -> McpProviderService.requireJobAccess(app, CaptureService.class, "queued-1", stale));
                McpProviderService.requireJobAccess(app, CaptureService.class, "queued-1023", unchanged);

                IAndroidMcpProvider updatedNode = IAndroidMcpProvider.Stub.asInterface(
                        updated.get().onBind(new Intent(McpProviderService.ACTION)));
                updated.get().advanced = (call, args) -> {
                    newJob.reference = call.captureForJob("unchanged-scope");
                    return McpTool.text("scheduled");
                };
                assertEquals("scheduled", result(send(updatedNode, "raw", uid)).getJSONArray("content")
                        .getJSONObject(0).getString("text"));
                McpProviderService.requireJobAccess(app, CaptureService.class, "unchanged-scope", newJob.reference);

                assertThrows(IllegalStateException.class,
                        () -> McpProviderService.requireJobAccess(app, OtherCaptureService.class, "other-0", unknown));
                McpProviderService.initialize(app, OtherCaptureService.class, resumed.get().registeredTools());
                McpProviderService.requireJobAccess(app, OtherCaptureService.class, "other-0", unknown);
            } finally {
                if (updated != null) updated.destroy();
                resumed.destroy();
                Grants.get(app).close();
            }
        }
    }

    @Test public void failedJobCommitReturnsUnavailableWithNoPayloadOrPersistedJob() throws Exception {
        RetainedCall active = new RetainedCall();
        service.action = (call, args) -> {
            active.reference = call.captureForJob("commit-probe");
            return McpTool.text("scheduled");
        };
        SQLiteDatabase db = grants.getWritableDatabase();
        db.setForeignKeyConstraintsEnabled(true);
        db.execSQL("CREATE TABLE permitted_job (id INTEGER PRIMARY KEY)");
        db.execSQL("CREATE TABLE checked_job (id INTEGER REFERENCES permitted_job(id) DEFERRABLE INITIALLY DEFERRED)");
        db.execSQL("CREATE TRIGGER fail_job_commit AFTER INSERT ON jobs BEGIN INSERT INTO checked_job VALUES(1); END");

        Reply rejected = send("action");
        rejected.await();
        assertEquals(3, rejected.status);
        assertNull(rejected.message);
        assertNull(rejected.consent);
        assertNull(active.reference);
        assertEquals(0, jobs());
        grants.getWritableDatabase().execSQL("DROP TRIGGER fail_job_commit");
        assertEquals("scheduled", result(send("action")).getJSONArray("content").getJSONObject(0).getString("text"));
        assertEquals(1, jobs());
        McpProviderService.requireJobAccess(app, CaptureService.class, "commit-probe", active.reference);
    }
}
