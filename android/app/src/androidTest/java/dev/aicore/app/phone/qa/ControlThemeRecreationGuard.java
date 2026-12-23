package dev.aicore.app.phone.qa;

import java.util.IdentityHashMap;
import java.util.Map;

/** Android-free, identity-based admission ledger for the major-UI mode only. */
final class ControlThemeRecreationGuard {
    static final int REQUIRED_TICKETS = 3;
    private static final class Generation {
        boolean resumed, ready, transitioned, destroyed;
    }
    static final class Snapshot {
        final int requiredRecreations;
        final int requested, consumed, pending, creations, destructions, owned, rejected, unowned, taskId;
        final int closeRequests, unownedCleanupDebt;
        final boolean closeDispatchReturned;
        final boolean sameTask, poisoned, cleanup, complete;
        Snapshot(ControlThemeRecreationGuard g) {
            requiredRecreations = g.requiredRecreations;
            requested = g.requested; consumed = g.consumed; pending = g.ticket == null ? 0 : 1;
            creations = g.creations; destructions = g.destructions; owned = g.generations.size();
            rejected = g.rejected; unowned = g.unowned; taskId = g.taskId;
            closeRequests = g.closeRequests; unownedCleanupDebt = g.cleanupDebt.size();
            closeDispatchReturned = g.closeDispatchReturned;
            sameTask = g.sameTask; poisoned = g.poisoned; cleanup = g.cleanup;
            complete = cleanup && !poisoned && sameTask && requested == requiredRecreations
                    && consumed == requiredRecreations && pending == 0 && creations == requiredRecreations + 1
                    && destructions == requiredRecreations + 1 && owned == requiredRecreations + 1 && rejected == 0 && unowned == 0
                    && closeRequests == 1 && closeDispatchReturned && unownedCleanupDebt == 0
                    && g.generations.values().stream().allMatch(v -> v.ready && v.destroyed);
        }
    }
    private final String component, nonce;
    private final int requiredRecreations;
    private final Map<Object, Generation> generations = new IdentityHashMap<>();
    private final Map<Object, Boolean> destroyedObjects = new IdentityHashMap<>();
    private final Map<Object, Boolean> cleanupDebt = new IdentityHashMap<>();
    private int closeRequests;
    private boolean closeDispatchReturned;
    private Object current, ticket;
    private int requested, consumed, creations, destructions, rejected, unowned, taskId = -1, launchFlags;
    private boolean sameTask = true, poisoned, cleanup;

    ControlThemeRecreationGuard(String component, String nonce) {
        this(component, nonce, REQUIRED_TICKETS);
    }

    /** Only the reviewed in-place workload or the retained three-recreation workload. */
    ControlThemeRecreationGuard(String component, String nonce, int requiredRecreations) {
        if (component == null || nonce == null || nonce.isEmpty()) throw new IllegalArgumentException("Identity required");
        if (requiredRecreations != 0 && requiredRecreations != REQUIRED_TICKETS)
            throw new IllegalArgumentException("Only zero or three recreations are reviewed");
        this.component = component; this.nonce = nonce;
        this.requiredRecreations = requiredRecreations;
    }

    /** Counts every observed create, including duplicates and post-cleanup arrivals. */
    synchronized void create(Object token, int task, boolean root, boolean freshTask,
            String component, String nonce, int flags, boolean externallyArmed, int rootLaunchFlags) {
        creations++;
        boolean initial = current == null;
        if (!initial && task != taskId) sameTask = false;
        boolean identity = token != null && root && freshTask && task >= 0
                && this.component.equals(component) && this.nonce.equals(nonce);
        Generation old = generations.get(ticket);
        boolean permitted = initial
                ? externallyArmed && (flags & rootLaunchFlags) == rootLaunchFlags
                : !externallyArmed && ticket == current && old != null && old.transitioned && old.destroyed && flags == launchFlags;
        if (poisoned || cleanup || !identity || generations.containsKey(token) || !permitted
                || (!initial && task != taskId)) {
            rejected++;
            if (!identity || (!initial && task != taskId)) unowned++;
            throw fail("Unsolicited, duplicate, late or unowned creation");
        }
        if (initial) { taskId = task; launchFlags = flags; }
        else { consumed++; ticket = null; }
        generations.put(token, new Generation());
        current = token;
    }

    synchronized void arm(Object token, boolean positivelyReady, int task, boolean root,
            boolean freshTask, String component, String nonce) {
        Generation g = generations.get(token);
        if (poisoned || cleanup || token != current || g == null || !g.ready || !g.resumed
                || g.destroyed || !positivelyReady || ticket != null || requested >= requiredRecreations
                || task != taskId || !root || !freshTask || !this.component.equals(component)
                || !this.nonce.equals(nonce)) throw fail("Recreation arm requires the current ready owned generation");
        ticket = token;
        requested++;
    }

    synchronized void resumed(Object token) {
        Generation g = generations.get(token);
        if (poisoned || cleanup || token != current || g == null || g.destroyed || ticket != null)
            throw fail("Unexpected resume during recreation");
        g.resumed = true;
    }

    synchronized boolean ready(Object token) {
        Generation g = generations.get(token);
        if (poisoned || cleanup || token != current || ticket != null || g == null || !g.resumed || g.destroyed)
            return false;
        g.ready = true;
        return true;
    }

    synchronized void transition(Object token) {
        Generation g = generations.get(token);
        if (g != null) { g.transitioned = true; g.resumed = false; }
    }

    /** Called only after Android's real onDestroy returns. Never fabricates destruction at cleanup. */
    synchronized void destroyed(Object token, boolean changingConfigurations) {
        if (destroyedObjects.put(token, Boolean.TRUE) != null) throw fail("Duplicate destruction");
        destructions++;
        Generation g = generations.get(token);
        if (g == null) { unowned++; throw fail("Unowned destruction"); }
        g.destroyed = true; g.resumed = false;
        if (requiredRecreations == 0 && changingConfigurations)
            throw fail("In-place theme workload cannot destroy for configuration recreation");
        if (!cleanup && (ticket != token || !g.transitioned || !changingConfigurations)) throw fail("Unticketed destruction");
    }

    synchronized boolean eligible(Object token) {
        Generation g = generations.get(token);
        return !poisoned && !cleanup && current == token && ticket == null && g != null && !g.destroyed;
    }

    /**
     * The only task-close dispatcher. Admission identity AND present identity are required.
     * Mark before invoking Android: asynchronous, throwing, and reentrant requests never retry.
     * A returned dispatch is not destruction evidence; real callbacks remain mandatory.
     */
    synchronized boolean requestTaskClose(Object token, int task, boolean root, boolean freshTask,
            String component, String nonce, Runnable dispatch) {
        Generation g = generations.get(token);
        if (g == null || task != taskId || !root || !freshTask
                || !this.component.equals(component) || !this.nonce.equals(nonce)) {
            denyCleanup(token);
            return false;
        }
        if (g.destroyed || closeRequests != 0) return true;
        cleanup = true;
        closeRequests = 1;
        try {
            dispatch.run();
            closeDispatchReturned = true;
        } catch (RuntimeException | Error failure) {
            poisoned = true;
            throw failure;
        }
        return true;
    }

    synchronized void denyCleanup(Object token) {
        cleanupDebt.put(token, Boolean.TRUE);
        poisoned = true;
    }

    synchronized void beginCleanup() { cleanup = true; }
    synchronized void poison() { poisoned = true; }
    synchronized Snapshot snapshot() { return new Snapshot(this); }
    private IllegalStateException fail(String message) { poisoned = true; return new IllegalStateException(message); }
}
