package app.smallthingz.mcp.provider;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

public class ProviderJobAccessTest extends ProviderTestFixture {
    private static final String JOB = "export-47";

    public static class ExportService extends McpProviderService {
        McpCall lastCall;
        IllegalStateException conflict;

        static List<McpTool> catalog(String version, McpTool.Action handler) {
            McpInputs input = McpInputs.none().string("job", "Provider job ID");
            return List.of(McpTool.action("export", "Export notes", version, input, handler),
                    McpTool.action("archive", "Archive notes", "1", input, handler));
        }

        @Override protected Collection<McpTool> registeredTools() {
            return catalog("1", (call, inputs) -> {
                lastCall = call;
                String id = inputs.string("job");
                String ref;
                try {
                    ref = call.captureForJob(id);
                } catch (IllegalStateException rejected) {
                    conflict = rejected;
                    throw rejected;
                }
                if (!getSharedPreferences("scheduled-exports", MODE_PRIVATE).edit().putString(id, ref).commit())
                    throw new IllegalStateException("Could not persist the job");
                return McpTool.text("scheduled");
            });
        }
    }

    private ServiceController<ExportService> owner;
    private IAndroidMcpProvider node;
    private final AtomicInteger effects = new AtomicInteger();

    @Before public void startAndApproveService() throws Exception {
        startService();
        approveBothTools();
    }

    private void startService() {
        owner = Robolectric.buildService(ExportService.class).create();
        node = IAndroidMcpProvider.Stub.asInterface(owner.get().onBind(new Intent(McpProviderService.ACTION)));
    }

    private void approveBothTools() throws Exception {
        String service = new ComponentName(app, ExportService.class).flattenToString();
        Grants.Pending p = issue(service, caller, owner.get().registeredTools());
        grants.approve(p, List.of("export", "archive"), app);
    }

    @After public void stopService() {
        if (owner != null) owner.destroy();
        owner = null;
        node = null;
    }

    private JSONObject submit(String tool, String job) throws Exception {
        int previous = Binder.getCallingUid();
        Reply reply = new Reply();
        try {
            ShadowBinder.setCallingUid(caller.uid);
            node.rpc(request("tools/call", params().put("name", tool)
                    .put("arguments", new JSONObject().put("job", job))), reply);
        } finally {
            ShadowBinder.setCallingUid(previous);
        }
        reply.await();
        assertEquals(0, reply.status);
        return new JSONObject(reply.message).getJSONObject("result");
    }

    private String saved(String job) {
        String reference = app.getSharedPreferences("scheduled-exports", Context.MODE_PRIVATE).getString(job, null);
        assertNotNull(reference);
        return reference;
    }

    private String schedule(String tool, String job) throws Exception {
        JSONObject result = submit(tool, job);
        assertEquals("scheduled", result.getJSONArray("content").getJSONObject(0).getString("text"));
        return saved(job);
    }

    private void effect(String job, String reference) {
        McpProviderService.requireJobAccess(app, ExportService.class, job, reference);
        effects.incrementAndGet();
    }

    @Test public void referenceOutlivesRpcDeadlineAndCannotBeBorrowedByAnotherLiveTool() throws Exception {
        String ref = schedule("export", JOB);
        assertEquals(ref, schedule("export", JOB));
        assertTrue(submit("archive", JOB).getBoolean("isError"));
        assertNotNull(owner.get().conflict);
        assertEquals(ref, saved(JOB));
        String other = schedule("archive", "archive-48");
        assertNotEquals(ref, other);
        McpCall admitted = owner.get().lastCall;
        ShadowSystemClock.advanceBy(Duration.ofMillis(5001));
        assertThrows(IllegalStateException.class, admitted::requireAccess);
        assertThrows(IllegalStateException.class, () -> admitted.captureForJob("late"));
        assertThrows(SecurityException.class, () -> effect(JOB, other));
        assertEquals(0, effects.get());
        effect(JOB, ref);
        assertEquals(1, effects.get());
    }

    @Test public void sameIdAfterReapprovalGetsANewReferenceAndOldReleaseCannotDeleteIt() throws Exception {
        String old = schedule("export", JOB);
        String key = McpProviderService.approvedClients(app, ExportService.class).get(0).installationKey;
        McpProviderService.revokeClient(app, ExportService.class, key);
        assertThrows(SecurityException.class, () -> effect(JOB, old));
        approveBothTools();
        assertThrows(SecurityException.class, () -> effect(JOB, old));
        String replacement = schedule("export", JOB);
        assertNotEquals(old, replacement);
        assertThrows(SecurityException.class, () -> effect(JOB, old));
        assertEquals(0, effects.get());
        McpProviderService.releaseJobAccess(app, ExportService.class, JOB, old);
        effect(JOB, replacement);
        assertEquals(1, effects.get());
    }

    @Test public void reinstallWithSamePackageUidAndSignerCannotUsePreviousJob() throws Exception {
        String ref = schedule("export", JOB);
        PackageManager pm = app.getPackageManager();
        PackageInfo pkg = pm.getPackageInfo(caller.packageName, PackageManager.GET_SIGNING_CERTIFICATES);
        shadowOf(pm).removePackage(caller.packageName);
        pkg.firstInstallTime = caller.firstInstallTime + 1234;
        shadowOf(pm).installPackage(pkg);
        shadowOf(pm).setPackagesForUid(caller.uid, caller.packageName);
        McpCaller now = McpCaller.resolve(app, caller.uid);
        assertEquals(caller.uid, now.uid);
        assertEquals(caller.packageName, now.packageName);
        assertEquals(caller.signerSha256, now.signerSha256);
        assertNotEquals(caller.firstInstallTime, now.firstInstallTime);
        assertThrows(SecurityException.class, () -> effect(JOB, ref));
        assertEquals(0, effects.get());
    }

    // Only platform values cross this boundary. Each loader starts with new SDK statics,
    // while the Android installation, app job preferences and real SQLite file survive.
    public interface Worker extends AutoCloseable {
        void initialize(String version);
        void require(String job, String reference);
        void release(String job, String reference);
        @Override void close();
    }

    public static class RestoredWorker implements Worker {
        private final Context context;
        public RestoredWorker(Context context) { this.context = context; }

        @Override public void initialize(String version) {
            McpProviderService.initialize(context, ExportService.class, ExportService.catalog(version,
                    (call, args) -> { throw new AssertionError("Checking a job must not dispatch the tool"); }));
        }
        @Override public void require(String job, String ref) {
            McpProviderService.requireJobAccess(context, ExportService.class, job, ref);
        }
        @Override public void release(String job, String ref) {
            McpProviderService.releaseJobAccess(context, ExportService.class, job, ref);
        }
        @Override public void close() { Grants.get(context).close(); }
    }

    static ClassLoader freshSdk(Class<?> sharedInterface) {
        ClassLoader parent = sharedInterface.getClassLoader();
        return new ClassLoader(parent) {
            @Override protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.startsWith("app.smallthingz.mcp.provider.") || name.equals(sharedInterface.getName()))
                    return super.loadClass(name, resolve);
                Class<?> type = findLoadedClass(name);
                if (type == null) {
                    try (InputStream in = parent.getResourceAsStream(name.replace('.', '/') + ".class")) {
                        if (in == null) throw new ClassNotFoundException(name);
                        byte[] bytes = in.readAllBytes();
                        type = defineClass(name, bytes, 0, bytes.length);
                    } catch (IOException e) { throw new ClassNotFoundException(name, e); }
                }
                if (resolve) resolveClass(type);
                return type;
            }
        };
    }

    private Worker freshWorker() throws ReflectiveOperationException {
        return Worker.class.cast(freshSdk(Worker.class).loadClass(RestoredWorker.class.getName())
                .getConstructor(Context.class).newInstance(app));
    }

    @Test public void restartedWorkerNeedsRegistrationAndReleaseSurvivesAnotherReopen() throws Exception {
        schedule("export", JOB);
        stopService();
        startService();
        McpProviderService.requireJobAccess(app, ExportService.class, JOB, saved(JOB));
        stopService();
        grants.close();
        try (Worker worker = freshWorker()) {
            String ref = saved(JOB);
            assertThrows(IllegalStateException.class, () -> worker.require(JOB, ref));
            worker.initialize("1");
            worker.require(JOB, ref);
            worker.release(JOB, ref);
            worker.release(JOB, ref);
        }
        try (Worker restored = freshWorker()) {
            restored.initialize("1");
            assertThrows(SecurityException.class, () -> restored.require(JOB, saved(JOB)));
        }
    }

    @Test public void restartedCatalogWithChangedScopeCannotAuthorizeTheStoredJob() throws Exception {
        String ref = schedule("export", JOB);
        stopService();
        grants.close();
        try (Worker worker = freshWorker()) {
            worker.initialize("2");
            assertThrows(SecurityException.class, () -> {
                worker.require(JOB, ref);
                effects.incrementAndGet();
            });
            assertEquals(0, effects.get());
            assertThrows(IllegalStateException.class, () -> worker.initialize("1"));
        }
        try (Worker unchanged = freshWorker()) {
            unchanged.initialize("1");
            unchanged.require(JOB, ref);
        }
    }
}
