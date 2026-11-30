package app.smallthingz.mcp.provider;

/** Authorization for this specific caller, tool and grant revision. */
public final class McpCall {
    static final class Revoked extends SecurityException {}
    static final class Unavailable extends IllegalStateException {}
    public final McpCaller caller;
    private final Runnable check;

    final long deadline;

    McpCall(McpCaller caller, long deadline, Runnable check) {
        this.deadline = deadline;
        this.caller = caller;
        this.check = check;
    }

    /** Recheck before starting deferred work or committing a later side effect. */
    public void requireAccess() {
        try { check.run(); }
        catch (SecurityException e) { throw new Revoked(); }
        catch (RuntimeException e) { throw new Unavailable(); }
    }
}
