package app.smallthingz.mcp.provider;

import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SystemClock;
import app.smallthingz.mcp.android.v1.IAndroidMcpCallback;
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Subclass and register explicit tools. The SDK authenticates all five Binder methods. */
public abstract class McpProviderService extends Service {
    public static final String ACTION = "app.smallthingz.mcp.android.BIND_PROVIDER_V1";
    static final String CONSENT_SCHEME = "android-mcp-consent";
    private static final int OK = 0, CONSENT_REQUIRED = 1, DENIED = 2, UNAVAILABLE = 3;
    private static final long TIMEOUT_MS = 5000;
    // Component names and idle executors survive Service recreation, without retaining a Context.
    private static final Map<String, ThreadPoolExecutor> WORKERS = new ConcurrentHashMap<>();
    private static final Map<String, Map<String, String>> CATALOGS = new ConcurrentHashMap<>();
    private static final Map<String, McpProviderService> LIVE_SERVICES = new ConcurrentHashMap<>();
    private static final class Resources {
        final boolean required;
        final Map<String, McpResourceScope> entries;
        Resources(Collection<McpResourceScope> scopes) {
            required = scopes != null;
            Map<String, McpResourceScope> catalog = new TreeMap<>();
            if (scopes != null) for (McpResourceScope scope : scopes) {
                if (catalog.put(McpResourceScope.key(scope.id), scope) != null)
                    throw new IllegalArgumentException("Duplicate resource scope");
            }
            entries = Collections.unmodifiableMap(catalog);
        }
        boolean active(Grants.State grant) {
            if (!required) return true;
            for (Map.Entry<String, McpResourceScope> entry : entries.entrySet())
                if (entry.getValue().fingerprint.equals(grant.scopes.opt(entry.getKey()))) return true;
            return false;
        }
    }
    private boolean resourceMode;
    private Map<String, McpTool> tools;
    private String service;
    private Grants grants;
    private ThreadPoolExecutor work;

    protected abstract Collection<McpTool> registeredTools();

    /**
     * Return a fresh, lightweight account/resource snapshot, or null for a tool-only provider.
     * An empty non-null collection means no admitted resources. IDs must never be reused after
     * removal; handlers must check the selected resource at every effect. Do not access the
     * grant database from this method, which may be called during consent validation.
     */
    protected Collection<McpResourceScope> registeredResources() { return null; }

    /** Declare resource-scoped consent without loading account metadata on Service.onCreate. */
    protected boolean requiresResourceSelection() { return false; }

    private Resources resources() {
        Resources snapshot = new Resources(registeredResources());
        if (snapshot.required != resourceMode)
            throw new IllegalStateException("Resource selection mode changed during provider lifetime");
        return snapshot;
    }

    private boolean active(Grants.State grant) {
        return grant.active(tools.values()) && resources().active(grant);
    }

    @Override public void onCreate() {
        super.onCreate();
        service = new ComponentName(this, getClass()).flattenToString();
        grants = Grants.get(this);
        TreeMap<String, McpTool> catalog = new TreeMap<>();
        for (McpTool tool : registeredTools()) {
            if (catalog.put(tool.name, tool) != null) throw new IllegalArgumentException("Duplicate tool name");
        }
        if (catalog.isEmpty()) throw new IllegalArgumentException("Register at least one tool");
        tools = Collections.unmodifiableMap(catalog);
        initialize(this, getClass(), tools.values());
        resourceMode = requiresResourceSelection();
        LIVE_SERVICES.put(service, this);
        work = WORKERS.computeIfAbsent(service, component -> {
            ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(16), task -> new Thread(task, "Android MCP provider"));
            executor.allowCoreThreadTimeOut(true);
            return executor;
        });
    }

    @Override public final IBinder onBind(Intent intent) {
        return intent != null && ACTION.equals(intent.getAction()) ? binder : null;
    }

    @Override public void onDestroy() {
        // Close admission on this Binder. The shared executor keeps already accepted work in order.
        synchronized (this) { work = null; }
        LIVE_SERVICES.remove(service, this);
        super.onDestroy();
    }

    private synchronized void enqueueRpc(Runnable task) {
        if (work == null) throw new IllegalStateException("Provider service was destroyed");
        work.execute(task);
    }

    /** Locally revoke this caller's current grant and all issued consent for this service. */
    public static void revoke(Context context, Class<? extends McpProviderService> serviceClass, McpCaller caller) {
        Grants.get(context).revoke(new ComponentName(context, serviceClass).flattenToString(), caller, null);
    }

    /** Off-main provider settings operation. Returns only after durable service-wide revocation. */
    public static void revokeAll(Context context, Class<? extends McpProviderService> serviceClass) {
        Grants.get(context).revokeAll(new ComponentName(context, serviceClass).flattenToString());
    }

    /** Settings inventory of stored approvals, not a statement that each caller is still installed. */
    public static List<McpApproval> approvedClients(Context context, Class<? extends McpProviderService> serviceClass) {
        return Grants.get(context).approvedClients(new ComponentName(context, serviceClass).flattenToString());
    }

    /** Revoke exactly the installation key returned by approvedClients, including outstanding offers. */
    public static void revokeClient(Context context, Class<? extends McpProviderService> serviceClass,
                                    String installationKey) {
        Grants.get(context).revokeClient(new ComponentName(context, serviceClass).flattenToString(), installationKey);
    }

    /** Initialize from Application.onCreate when jobs can resume before the service starts. */
    public static void initialize(Context context, Class<? extends McpProviderService> serviceClass,
                                  Collection<McpTool> registeredTools) {
        String service = new ComponentName(context, serviceClass).flattenToString();
        TreeMap<String, String> catalog = new TreeMap<>();
        for (McpTool tool : registeredTools) {
            if (catalog.put(tool.name, tool.fingerprint) != null) throw new IllegalArgumentException("Duplicate tool name");
        }
        if (catalog.isEmpty()) throw new IllegalArgumentException("Register at least one tool");
        Map<String, String> snapshot = Collections.unmodifiableMap(catalog);
        CATALOGS.compute(service, (key, previous) -> {
            if (previous != null && !previous.equals(snapshot))
                throw new IllegalStateException("Initialize and registeredTools must use the same current tool catalog");
            return snapshot;
        });
    }

    static boolean resourceConsent(String service) {
        McpProviderService live = LIVE_SERVICES.get(service);
        return live != null && live.resourceMode;
    }

    static Map<String, String> consentCatalog(String service) {
        Map<String, String> current = CATALOGS.get(service);
        if (current == null) return null;
        McpProviderService live = LIVE_SERVICES.get(service);
        if (live == null) return current;
        Resources resources = live.resources();
        Map<String, String> all = new TreeMap<>(current);
        for (Map.Entry<String, McpResourceScope> entry : resources.entries.entrySet())
            all.put(entry.getKey(), entry.getValue().fingerprint);
        return all;
    }

    /** Revalidate the original approval immediately before each background-job effect. */
    public static void requireJobAccess(Context context, Class<? extends McpProviderService> serviceClass,
                                        String jobId, String reference) {
        String service = new ComponentName(context, serviceClass).flattenToString();
        Map<String, String> catalog = CATALOGS.get(service);
        if (catalog == null)
            throw new IllegalStateException("Call McpProviderService.initialize from Application.onCreate before resuming jobs");
        Jobs.requireCurrent(context, service, jobId, reference, catalog);
    }

    /** Release a completed or cancelled job's reference. Repeating the same release is harmless. */
    public static void releaseJobAccess(Context context, Class<? extends McpProviderService> serviceClass,
                                        String jobId, String reference) {
        Jobs.release(context, new ComponentName(context, serviceClass).flattenToString(), jobId, reference);
    }

    /**
     * Release only the matching abandoned instance, including after restart or revocation.
     * The app must durably retire the instance and serialize all its capture and cleanup paths.
     */
    public static void releaseAbandonedJobAccess(Context context, Class<? extends McpProviderService> serviceClass,
                                                String jobId, String expectedInstanceId) {
        Jobs.releaseAbandoned(context, new ComponentName(context, serviceClass).flattenToString(),
                jobId, expectedInstanceId);
    }

    private final IAndroidMcpProvider.Stub binder = new IAndroidMcpProvider.Stub() {
        @Override public void getAccess(IAndroidMcpCallback cb) { dispatch(Op.ACCESS, null, cb); }
        @Override public void requestConsent(IAndroidMcpCallback cb) { dispatch(Op.CONSENT, null, cb); }
        @Override public void rpc(String message, IAndroidMcpCallback cb) { dispatch(Op.RPC, message, cb); }
        @Override public void getAccessState(IAndroidMcpCallback cb) { dispatch(Op.STATE, null, cb); }
        @Override public void revokeAccess(String through, IAndroidMcpCallback cb) { dispatch(Op.REVOKE, through, cb); }
    };

    private enum Op { ACCESS, CONSENT, RPC, STATE, REVOKE }

    private void dispatch(Op op, String input, IAndroidMcpCallback cb) {
        if (cb == null) return;
        int uid = Binder.getCallingUid();
        long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
        long calling = Binder.clearCallingIdentity();
        int status = OK;
        String message = null;
        PendingIntent consent = null;
        try {
            McpCaller caller = McpCaller.resolve(this, uid);
            switch (op) {
                case ACCESS:
                    if (!active(grants.read(service, caller))) status = CONSENT_REQUIRED;
                    break;
                case STATE:
                    Grants.State current = grants.read(service, caller);
                    message = current.message(active(current));
                    break;
                case REVOKE:
                    Grants.State revoked = grants.revoke(service, caller, Grants.cutoff(input));
                    message = revoked.message(active(revoked));
                    break;
                case CONSENT:
                    consent = issue(caller);
                    break;
                case RPC:
                    Grants.State captured = grants.read(service, caller);
                    if (!active(captured)) { status = CONSENT_REQUIRED; break; }
                    if (!WireJson.fits(input, WireJson.LIMIT)) { status = DENIED; break; }
                    enqueueRpc(() -> rpc(caller, captured, deadline, input, cb));
                    return; // A one-way Binder node must remain available for revocation.
            }
        } catch (SecurityException invalid) { status = DENIED; }
        catch (Exception failure) { status = UNAVAILABLE; }
        finally { Binder.restoreCallingIdentity(calling); }
        complete(cb, status, message, consent);
    }

    private PendingIntent issue(McpCaller caller) throws PackageManager.NameNotFoundException {
        ComponentName component = new ComponentName(this, McpConsentActivity.class);
        ActivityInfo activity = getPackageManager().getActivityInfo(component, 0);
        String serviceProcess = getPackageManager().getServiceInfo(new ComponentName(this, getClass()), 0).processName;
        if (activity.exported || !activity.enabled || !serviceProcess.equals(activity.processName))
            throw new IllegalStateException("The private SDK consent activity must run in the provider service process");
        Resources resources = resources();
        if (resources.required && resources.entries.isEmpty())
            throw new IllegalStateException("No available provider resources");
        Grants.Pending p = grants.issue(service, component.getClassName(), caller, tools.values(),
                resources.entries.values());
        Intent intent = new Intent().setComponent(component)
                .setData(new Uri.Builder().scheme(CONSENT_SCHEME).authority(getPackageName())
                        .appendPath(p.service).appendPath(p.caller.key()).appendPath(Long.toString(p.revision)).build());
        return PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE);
    }

    private void rpc(McpCaller caller, Grants.State captured, long deadline, String input, IAndroidMcpCallback cb) {
        int status = OK;
        String response = null;
        try {
            check(caller, captured.approved, null, deadline);
            response = Rpc.reply(input, tools, captured,
                    tool -> new McpCall(caller, deadline, () -> check(caller, captured.approved, tool, deadline),
                            (jobId, instanceId, checkCapture) -> {
                                if (resources().required)
                                    throw new SecurityException("Resource-scoped jobs need explicit resource authorization");
                                return Jobs.capture(getApplicationContext(), service, caller,
                                    captured.approved, tool, jobId, instanceId, checkCapture, CATALOGS);
                            }, id -> permitsResource(caller, captured.approved, tool, deadline, id)));
            check(caller, captured.approved, null, deadline);
        } catch (SecurityException revoked) { status = DENIED; }
        catch (Exception failure) { status = UNAVAILABLE; }
        complete(cb, status, response, null);
    }

    private void check(McpCaller caller, long revision, McpTool tool, long deadline) {
        if (!caller.key().equals(McpCaller.resolve(this, caller.uid).key())) throw new SecurityException();
        Grants.State now = grants.read(service, caller);
        if (now.approved != revision || !active(now) || (tool != null && !now.permits(tool)))
            throw new SecurityException();
        if (SystemClock.elapsedRealtime() >= deadline) throw new IllegalStateException("Call expired");
    }

    private boolean permitsResource(McpCaller caller, long revision, McpTool tool, long deadline, String id) {
        check(caller, revision, tool, deadline);
        String key = McpResourceScope.key(id);
        McpResourceScope resource = resources().entries.get(key);
        Grants.State now = grants.read(service, caller);
        if (now.approved != revision || !now.permits(tool)) throw new SecurityException();
        return resource != null && resource.fingerprint.equals(now.scopes.opt(key));
    }

    private static void complete(IAndroidMcpCallback cb, int status, String message, PendingIntent intent) {
        try { cb.complete(status, status == OK ? message : null, status == OK ? intent : null); }
        catch (RemoteException ignored) { /* The requesting process is gone. A call is never replayed. */ }
    }
}
