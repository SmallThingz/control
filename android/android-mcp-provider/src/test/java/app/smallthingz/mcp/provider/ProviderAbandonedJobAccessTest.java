package app.smallthingz.mcp.provider;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.sqlite.SQLiteConstraintException;
import android.os.Binder;
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowBinder;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

public class ProviderAbandonedJobAccessTest extends ProviderTestFixture {
    private static final String JOB = "export-47";
    private static final String LEGACY_JOB = "export-48";
    private static final String INSTANCE = "first-attempt";
    private static final String NEXT_INSTANCE = "second-attempt";

    public static class ExportService extends McpProviderService {
        Function<McpCall, String> capture;
        String reference;
        RuntimeException captureFailure;

        @Override protected List<McpTool> registeredTools() {
            return List.of(McpTool.action("export", "Export notes", "1", McpInputs.none(), (call, args) -> {
                try {
                    reference = capture.apply(call);
                } catch (RuntimeException failure) {
                    captureFailure = failure;
                    throw failure;
                }
                return McpTool.text("captured");
            }));
        }
    }

    public static class OtherExportService extends ExportService {}

    private ServiceController<ExportService> owner;
    private List<McpTool> tools;
    private String service;

    @Before public void startAndApprove() throws Exception {
        owner = Robolectric.buildService(ExportService.class).create();
        tools = owner.get().registeredTools();
        service = initialize(ExportService.class, tools);
        approve(service, caller, tools.get(0));
    }

    @After public void stopService() {
        if (owner != null) owner.destroy();
        owner = null;
    }

    private String capture(Function<McpCall, String> action) throws Exception {
        ExportService provider = owner.get();
        provider.capture = action;
        provider.reference = null;
        provider.captureFailure = null;
        IAndroidMcpProvider node = IAndroidMcpProvider.Stub.asInterface(
                provider.onBind(new Intent(McpProviderService.ACTION)));
        Reply reply = new Reply();
        int previous = Binder.getCallingUid();
        try {
            ShadowBinder.setCallingUid(caller.uid);
            node.rpc(request("tools/call", params().put("name", "export")), reply);
        } finally {
            ShadowBinder.setCallingUid(previous);
        }
        reply.await();
        assertEquals(0, reply.status);
        JSONObject result = new JSONObject(reply.message).getJSONObject("result");
        if (provider.captureFailure != null) {
            assertTrue(result.getBoolean("isError"));
            throw provider.captureFailure;
        }
        assertEquals("captured", result.getJSONArray("content").getJSONObject(0).getString("text"));
        assertNotNull(provider.reference);
        return provider.reference;
    }

    private void require(String job, String reference) {
        McpProviderService.requireJobAccess(app, ExportService.class, job, reference);
    }

    private void releaseAbandoned(String instance) {
        McpProviderService.releaseAbandonedJobAccess(app, ExportService.class, JOB, instance);
    }

    private SharedPreferences appJob() {
        return app.getSharedPreferences("abandoned-export", Context.MODE_PRIVATE);
    }

    private void cleanUpAppJob() {
        assertTrue(appJob().getBoolean("abandoned", false));
        assertFalse(appJob().contains("reference"));
        releaseAbandoned(appJob().getString("instance", null));
        assertTrue(appJob().edit().clear().commit());
    }

    @Test public void startupCleansUpCommittedCaptureUsingOnlyTheAbandonedAppRecord() throws Exception {
        String instance = UUID.randomUUID().toString();
        assertTrue(appJob().edit().putString("instance", instance).commit());
        // Keep the reference only in the test to probe the SDK row. The app never saves it.
        String reference = capture(call -> call.captureForJob(JOB, instance));
        Grants.Pending offer = issue(service, caller, tools);
        Grants.State before = grants.read(service, caller);
        stopService();
        reopenStore();
        initialize(ExportService.class, tools);
        require(JOB, reference);

        reopenStore();
        shadowOf(app.getPackageManager()).removePackage(caller.packageName);
        assertThrows(SecurityException.class, () -> McpCaller.resolve(app, caller.uid));
        assertThrows(IllegalStateException.class, () -> require(JOB, reference));
        assertEquals(instance, appJob().getString("instance", null));
        assertTrue(appJob().edit().putBoolean("abandoned", true).commit());
        cleanUpAppJob();
        releaseAbandoned(instance);

        reopenStore();
        caller = installCaller(caller.packageName, caller.uid);
        initialize(ExportService.class, tools);
        assertThrows(SecurityException.class, () -> require(JOB, reference));
        Grants.State after = grants.read(service, caller);
        assertEquals(before.issued, after.issued);
        assertEquals(before.watermark, after.watermark);
        assertEquals(before.approved, after.approved);
        assertTrue(after.permits(tools.get(0)));
        assertSameOffer(offer, current(offer));
    }

    @Test public void exactReleaseAllowsJobIdReuseWithoutDeletingTheReplacement() throws Exception {
        releaseAbandoned("unrelated-attempt");
        String original = capture(call -> call.captureForJob(JOB, INSTANCE));
        assertEquals(original, capture(call -> call.captureForJob(JOB, INSTANCE)));
        assertThrows(IllegalStateException.class, () -> capture(call -> call.captureForJob(JOB, NEXT_INSTANCE)));
        releaseAbandoned("unrelated-attempt");
        McpProviderService.releaseAbandonedJobAccess(app, OtherExportService.class, JOB, INSTANCE);
        McpProviderService.releaseAbandonedJobAccess(app, ExportService.class, LEGACY_JOB, INSTANCE);
        require(JOB, original);

        releaseAbandoned(INSTANCE);
        String replacement = capture(call -> call.captureForJob(JOB, NEXT_INSTANCE));
        assertNotEquals(original, replacement);
        stopService();
        reopenStore();
        releaseAbandoned(INSTANCE);
        reopenStore();
        initialize(ExportService.class, tools);
        assertThrows(SecurityException.class, () -> require(JOB, original));
        require(JOB, replacement);
    }

    @Test public void boundAndLegacyCapturesCannotAdoptEachOthersRows() throws Exception {
        String bound = capture(call -> call.captureForJob(JOB, INSTANCE));
        String legacy = capture(call -> call.captureForJob(LEGACY_JOB));
        assertThrows(IllegalStateException.class, () -> capture(call -> call.captureForJob(JOB)));
        assertThrows(IllegalStateException.class, () -> capture(call -> call.captureForJob(LEGACY_JOB, INSTANCE)));
        McpProviderService.releaseAbandonedJobAccess(app, ExportService.class, LEGACY_JOB, INSTANCE);
        require(JOB, bound);
        require(LEGACY_JOB, legacy);
        assertEquals(legacy, capture(call -> call.captureForJob(LEGACY_JOB)));
    }

    @Test public void failedCleanupLeavesTheCaptureAndAbandonedAppRecordAvailableForRetry() throws Exception {
        assertTrue(appJob().edit().putString("instance", INSTANCE).commit());
        String reference = capture(call -> call.captureForJob(JOB, INSTANCE));
        assertTrue(appJob().edit().putBoolean("abandoned", true).commit());
        stopService();
        grants.getWritableDatabase().execSQL("CREATE TRIGGER reject_cleanup BEFORE DELETE ON jobs "
                + "BEGIN SELECT RAISE(ABORT, 'job delete failed'); END");

        reopenStore();
        assertThrows(SQLiteConstraintException.class, this::cleanUpAppJob);
        reopenStore();
        assertTrue(appJob().getBoolean("abandoned", false));
        assertEquals(INSTANCE, appJob().getString("instance", null));
        initialize(ExportService.class, tools);
        require(JOB, reference);
        grants.getWritableDatabase().execSQL("DROP TRIGGER reject_cleanup");
        cleanUpAppJob();
        assertFalse(appJob().contains("instance"));
        reopenStore();
        initialize(ExportService.class, tools);
        assertThrows(SecurityException.class, () -> require(JOB, reference));
    }

    @Test public void instanceValidationIsTheSameForCaptureAndCleanup() throws Exception {
        for (String invalid : new String[]{null, "", "x".repeat(257), "a\0b"}) {
            assertThrows(IllegalArgumentException.class, () -> capture(call -> call.captureForJob(JOB, invalid)));
            assertThrows(IllegalArgumentException.class, () -> releaseAbandoned(invalid));
        }
        String first = capture(call -> call.captureForJob(JOB, "x"));
        require(JOB, first);
        releaseAbandoned("x");
        assertThrows(SecurityException.class, () -> require(JOB, first));
        String longest = "x".repeat(256);
        String second = capture(call -> call.captureForJob(JOB, longest));
        require(JOB, second);
        releaseAbandoned(longest);
        assertThrows(SecurityException.class, () -> require(JOB, second));
    }
}
