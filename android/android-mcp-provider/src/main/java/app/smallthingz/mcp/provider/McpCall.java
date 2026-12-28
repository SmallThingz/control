package app.smallthingz.mcp.provider;

import android.database.sqlite.SQLiteException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Authorization for this specific caller, tool and grant revision. */
public final class McpCall {
    static final class Revoked extends SecurityException {}
    static final class Unavailable extends IllegalStateException {
        Unavailable() {}
        Unavailable(Throwable cause) { super("SDK authorization storage is unavailable", cause); }
    }
    @FunctionalInterface
    interface Capture {
        String capture(String jobId, String instanceId, Runnable check);
    }

    public final McpCaller caller;
    private final Runnable check;
    private final Capture capture;
    private final java.util.function.Predicate<String> resource;
    private final ThreadLocal<Integer> invocations = ThreadLocal.withInitial(() -> 0);
    private final AtomicBoolean finished = new AtomicBoolean();

    final long deadline;

    McpCall(McpCaller caller, long deadline, Runnable check) {
        this(caller, deadline, check, null);
    }

    McpCall(McpCaller caller, long deadline, Runnable check, Capture capture) {
        this(caller, deadline, check, capture, id -> false);
    }

    McpCall(McpCaller caller, long deadline, Runnable check, Capture capture,
            java.util.function.Predicate<String> resource) {
        this.deadline = deadline;
        this.caller = caller;
        this.check = check;
        this.capture = capture;
        this.resource = resource;
    }

    /** Recheck within this call's five-second deadline; use a captured job reference for later work. */
    public void requireAccess() {
        try { check.run(); }
        catch (SecurityException e) { throw new Revoked(); }
        catch (RuntimeException e) { throw new Unavailable(); }
    }

    /** Check this exact selected, currently enrolled resource; false never grants access. */
    public boolean permitsResource(String id) {
        requireAccess();
        try { return resource.test(id); }
        catch (SecurityException revoked) { throw new Revoked(); }
        catch (RuntimeException failure) { throw new Unavailable(failure); }
    }

    /** Require both tool approval and this currently selected resource. */
    public void requireResource(String id) {
        if (!permitsResource(id)) throw new Revoked();
    }

    /** Persist the returned reference with a unique app-owned job, then recheck before later effects. */
    public String captureForJob(String jobId) {
        return captureJob(jobId, null);
    }

    /** Bind capture to an instance already recorded durably by the app before making its job runnable. */
    public String captureForJob(String jobId, String instanceId) {
        Jobs.validateInstance(instanceId);
        return captureJob(jobId, instanceId);
    }

    private String captureJob(String jobId, String instanceId) {
        requireCapture();
        if (capture == null) throw new IllegalStateException("Job capture is available only inside an admitted tool handler");
        try { return capture.capture(jobId, instanceId, this::requireCapture); }
        catch (SQLiteException failure) { throw new Unavailable(failure); }
    }

    private void requireCapture() {
        if (finished.get() || invocations.get() == 0)
            throw new IllegalStateException("Capture job authorization synchronously inside the running tool handler");
        requireAccess();
    }

    interface Invocation<T> { T run() throws Exception; }

    <T> T invoke(Invocation<T> handler) throws Exception {
        if (finished.get()) throw new Unavailable();
        int depth = invocations.get();
        invocations.set(depth + 1);
        try { return handler.run(); }
        finally {
            if (depth == 0) invocations.remove();
            else invocations.set(depth);
        }
    }

    void finish() { finished.set(true); }
}
