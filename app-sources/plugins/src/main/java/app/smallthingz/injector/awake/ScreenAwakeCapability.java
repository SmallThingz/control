package app.smallthingz.injector.awake;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import app.smallthingz.injector.PluginRecovery;
import java.io.Closeable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * In-process native action. The host must check installation approval and explicit foreground
 * user intent BEFORE acquire. Never expose this through an exported component or shell bridge.
 * Callbacks run on main: enqueue persistence, never wait for a runtime lock here.
 */
public final class ScreenAwakeCapability {
    public static final String ACTION = "keep-screen-on";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AwakeLeaseBook BOOK = new AwakeLeaseBook();
    private static final CopyOnWriteArrayList<Consumer<Event>> OBSERVERS = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<Consumer<CleanupFault>> FAULT_OBSERVERS = new CopyOnWriteArrayList<>();
    private static volatile CleanupFault cleanupFault;
    private static volatile Event current;
    private static Event acquisition;
    private static ScreenAwakeService service;
    private static CompletableFuture<Event> pendingResult;
    private static String recoveryOwner;

    private ScreenAwakeCapability() {}

    /** Nonoperational diagnostic; the last confirmed lifecycle Event remains unchanged. */
    public static final class CleanupFault {
        public final String installationId;
        public final String sessionId;
        public final String phase;
        public final RuntimeException failure;
        // Retain this process's resource owner even after Service.onDestroy. An explicit Stop
        // can still release its exact handles; a replacement service cannot acquire past it.
        private final ScreenAwakeService resourceOwner;

        private CleanupFault(ScreenAwakeService service, AwakeLeaseBook.Lease lease,
                             String phase, RuntimeException failure) {
            resourceOwner = service;
            installationId = lease.owner;
            sessionId = lease.id;
            this.phase = phase;
            this.failure = failure;
        }
    }

    /** Process-local latch only. Android retires the old resources on actual process death. */
    static void cleanupUnconfirmed(ScreenAwakeService service, AwakeLeaseBook.Lease lease,
                                   String phase, RuntimeException failure) {
        if (cleanupFault != null) return;
        CleanupFault fault = new CleanupFault(service, lease, phase, failure);
        cleanupFault = fault;
        Log.e("ScreenAwake", "Cleanup unconfirmed for " + lease.owner + "/" + lease.id + " during " + phase, failure);
        for (Consumer<CleanupFault> observer : FAULT_OBSERVERS) deliverFault(observer, fault);
    }

    public static Closeable observeCleanupFaults(Consumer<CleanupFault> observer) {
        FAULT_OBSERVERS.add(observer);
        CleanupFault fault = cleanupFault;
        if (fault != null) deliverFault(observer, fault);
        return () -> FAULT_OBSERVERS.remove(observer);
    }

    private static void deliverFault(Consumer<CleanupFault> observer, CleanupFault fault) {
        try { observer.accept(fault); }
        catch (RuntimeException failure) { Log.e("ScreenAwake", "Cleanup diagnostic observer failed", failure); }
    }

    static boolean cleanupUnconfirmed(String session) {
        CleanupFault fault = cleanupFault;
        return fault != null && fault.sessionId.equals(session);
    }

    /** Caller holds PluginRecovery's existing monitor when reusing/publishing an owner. */
    public static void requireConfirmedOwner(String installationId, String sessionId) {
        CleanupFault fault = cleanupFault;
        if (fault != null && fault.installationId.equals(installationId) && fault.sessionId.equals(sessionId)) {
            throw new IllegalStateException("Screen-awake cleanup is unconfirmed. Use Stop to retry.", fault.failure);
        }
    }

    private static boolean acquisitionQuarantined(Event acquired) {
        CleanupFault fault = cleanupFault;
        return fault != null && fault.installationId.equals(acquired.installationId)
                && fault.sessionId.equals(acquired.sessionId);
    }

    private static void requireConfirmedCleanup() {
        if (cleanupFault != null) throw new IllegalStateException("Screen-awake cleanup is unconfirmed. Use Stop to retry.");
    }

    private static ScreenAwakeService releaseTarget(AwakeLeaseBook.Lease lease) {
        CleanupFault fault = cleanupFault;
        return fault != null && fault.installationId.equals(lease.owner) && fault.sessionId.equals(lease.id)
                ? fault.resourceOwner : service;
    }

    /** A notification can arrive in a new Service instance while the old owner is quarantined. */
    static boolean stopCleanupFault(String session) {
        CleanupFault fault = cleanupFault;
        if (fault == null || !fault.sessionId.equals(session)) return false;
        fault.resourceOwner.finishAutonomously(session, "notification_stop", "notification_stop");
        return true;
    }

    /** The native start was rejected before dispatch because the foreground was unavailable. */
    public static final class StartDeferred extends IllegalStateException {
        public StartDeferred(String message) { super(message); }
    }

    public static final class RollbackUnconfirmed extends Exception {
        private RollbackUnconfirmed(Exception failure, Exception rollback) {
            super("Screen-awake rollback could not be confirmed.", failure);
            addSuppressed(rollback);
        }
    }

    public static final class Event {
        public final String installationId;
        public final String sessionId;
        public final boolean active;
        public final String reason;
        /** Monotonic elapsed realtime deadline; zero means no timer. */
        public final long expiresAtElapsedRealtime;
        public final String duration;
        public final String screenOffBehavior;
        /** -1 when running; zero while paused means Unlimited. */
        public final long pausedRemainingMs;
        private volatile String endReason;

        private Event(AwakeLeaseBook.Lease lease, boolean active, String reason) {
            installationId = lease.owner;
            sessionId = lease.id;
            this.active = active;
            this.reason = reason;
            expiresAtElapsedRealtime = lease.expiresAt;
            duration = lease.durationMs == 0 ? "indefinite" : Long.toString(lease.durationMs / 1000);
            screenOffBehavior = lease.screenOffBehavior;
            pausedRemainingMs = lease.pausedRemainingMs;
        }

        /** The stop reason for this acquisition, if it has ended. */
        public String endReason() { return endReason; }
    }

    /** Null means no owned session. Paused sessions stay enabled and can be explicitly stopped. */
    public static Event snapshot(String installationId) {
        Event event = current;
        return event != null && event.installationId.equals(installationId) ? event : null;
    }

    /** Future events only. Register before reconciling persisted native state with snapshot(). */
    public static Closeable observe(Consumer<Event> observer) {
        OBSERVERS.add(observer);
        return () -> OBSERVERS.remove(observer);
    }

    public static CompletableFuture<Event> acquire(Context context, String installationId, String duration) {
        return acquire(context, installationId, duration, 0);
    }

    public static CompletableFuture<Event> acquire(Context context, String installationId, String duration, long deadline) {
        return acquire(context, installationId, duration, deadline, AwakeLeaseBook.TURN_OFF, AwakeLeaseBook.RUNNING);
    }

    public static CompletableFuture<Event> acquire(Context context, String installationId, String duration,
            long deadline, String screenOffBehavior, long pausedRemainingMs) {
        return acquire(context, installationId, duration, deadline, screenOffBehavior, pausedRemainingMs, () -> {});
    }

    public static CompletableFuture<Event> acquire(Context context, String installationId, String duration,
            long deadline, String screenOffBehavior, long pausedRemainingMs, Runnable beforeDispatch) {
        return start(context, installationId, duration, deadline, screenOffBehavior, pausedRemainingMs, null, beforeDispatch);
    }

    /** Only the reviewed recovery path supplies a persisted owner. A paused recovery installs no
     * display hold; it waits for the service's normal screen events after durable publication. */
    public static CompletableFuture<Event> recover(Context context, String installationId, String previousOwner,
            String duration, long deadline, String screenOffBehavior, long pausedRemainingMs, Runnable beforeDispatch) {
        if (previousOwner == null) throw new IllegalArgumentException("Missing recovery owner.");
        return start(context, installationId, duration, deadline, screenOffBehavior, pausedRemainingMs, previousOwner, beforeDispatch);
    }

    private static CompletableFuture<Event> start(Context context, String installationId, String duration,
            long deadline, String screenOffBehavior, long pausedRemainingMs, String previousOwner, Runnable beforeDispatch) {
        CompletableFuture<Event> result = new CompletableFuture<>();
        Context app = context.getApplicationContext();
        MAIN.post(() -> {
            AwakeLeaseBook.Lease request;
            try {
                requireConfirmedCleanup();
                beforeDispatch.run();
                if (previousOwner != null) {
                    if (!PluginRecovery.ownsNativeLease(app, installationId, previousOwner))
                        throw new IllegalStateException("Recovery owner changed.");
                    ScreenAwakeService.checkRecoveryReady(app, screenOffBehavior);
                } else ScreenAwakeService.checkReady(app);
                request = BOOK.request(installationId, duration, deadline, screenOffBehavior, pausedRemainingMs);
            } catch (ScreenAwakeService.ScreenUnavailable error) {
                result.completeExceptionally(new StartDeferred(error.getMessage()));
                return;
            } catch (RuntimeException error) {
                result.completeExceptionally(error);
                return;
            }
            pendingResult = result;
            recoveryOwner = previousOwner;
            try {
                app.startForegroundService(new Intent(app, ScreenAwakeService.class)
                        .setAction(ScreenAwakeService.START).putExtra("session", request.id));
            } catch (RuntimeException error) {
                failed(request.id, error);
            }
            // A canceled/timed-out delivery cannot resurrect a session: intents carry only a
            // memory ticket, never sufficient authority to recreate a request after process death.
            MAIN.postDelayed(() -> {
                if (BOOK.pending(request.id) != null) {
                    failed(request.id, new IllegalStateException("Screen-awake service did not start."));
                    if (service != null) service.stopIfIdle();
                }
            }, 15_000);
        });
        return result;
    }

    /** Worker only. Publish the acquired owner or wait for that owner's rollback before returning. */
    public static void commitAcquisition(Context context, Event acquired, Runnable persist) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Screen-awake acquisition must be committed on a worker.");
        }
        // Defensive precheck before invoking any persistence callback. Runtime also checks at
        // its existing Recovery-locked publication point; do not invert Runtime -> Recovery.
        requireConfirmedOwner(acquired.installationId, acquired.sessionId);
        try {
            persist.run();
        } catch (Exception failure) {
            if (acquisitionQuarantined(acquired)) throw failure;
            Context app = context.getApplicationContext();
            CompletableFuture<Void> rollback = new CompletableFuture<>();
            if (!MAIN.post(() -> {
                try {
                    // A fault may have arrived after the worker's catch but before this task.
                    requireConfirmedOwner(acquired.installationId, acquired.sessionId);
                    Event active = snapshot(acquired.installationId);
                    if (active != null && active.sessionId.equals(acquired.sessionId)) {
                        if (service == null || service.finish(acquired.sessionId, "start_rollback") == null) {
                            throw new IllegalStateException("Screen-awake hold could not be located for rollback.");
                        }
                    } else {
                        PluginRecovery.stopNative(app, acquired.installationId, acquired.sessionId);
                    }
                    rollback.complete(null);
                } catch (RuntimeException error) {
                    rollback.completeExceptionally(error);
                }
            })) {
                throw new RollbackUnconfirmed(failure, new IllegalStateException("Screen-awake main thread stopped."));
            }
            try {
                rollback.get();
            } catch (Exception error) {
                if (error instanceof InterruptedException) Thread.currentThread().interrupt();
                throw new RollbackUnconfirmed(failure, error);
            }
            throw failure;
        }
        MAIN.post(() -> {
            if (service != null) service.confirmAcquisition(acquired.installationId, acquired.sessionId);
        });
    }

    /** Update only the active owner the caller observed. This cannot start a service or session. */
    public static CompletableFuture<Event> updateSettings(String installationId, String expectedSessionId,
            String duration, String screenOffBehavior) {
        return updateSettings(installationId, expectedSessionId, duration, screenOffBehavior, () -> {});
    }

    /** Optional command admission, checked on main immediately before applying the setting. */
    public static CompletableFuture<Event> updateSettings(String installationId, String expectedSessionId,
            String duration, String screenOffBehavior, Runnable beforeDispatch) {
        CompletableFuture<Event> result = new CompletableFuture<>();
        MAIN.post(() -> {
            try {
                beforeDispatch.run();
                requireConfirmedCleanup();
                AwakeLeaseBook.Lease next = BOOK.settingsCandidate(installationId, expectedSessionId, duration,
                        screenOffBehavior, SystemClock.elapsedRealtime());
                if (service == null) throw new IllegalStateException("The screen-awake session has ended.");
                if (next == BOOK.active()) {
                    result.complete(current);
                    return;
                }
                Event event = new Event(next, true, "settings_changed");
                service.updateSettings(next, event);
                BOOK.updated(next);
                current = event;
                emit(event);
                result.complete(event);
            } catch (RuntimeException error) {
                result.completeExceptionally(error);
            }
        });
        return result;
    }

    public static CompletableFuture<Event> release(String installationId) {
        return release(installationId, () -> {});
    }

    /** Explicit command only; safety cleanup keeps using the unguarded overload. */
    public static CompletableFuture<Event> release(String installationId, Runnable beforeDispatch) {
        CompletableFuture<Event> result = new CompletableFuture<>();
        if (!MAIN.post(() -> {
            try {
                beforeDispatch.run();
                cancelPending(installationId, "disabled");
                AwakeLeaseBook.Lease active = BOOK.active();
                ScreenAwakeService target = active == null ? null : releaseTarget(active);
                if (active != null && active.owner.equals(installationId) && target != null) {
                    result.complete(target.finish(active.id, "disabled"));
                } else {
                    result.complete(new Event(new AwakeLeaseBook.Lease(installationId, "", 0, 0), false, "inactive"));
                }
            } catch (RuntimeException error) { result.completeExceptionally(error); }
        })) result.completeExceptionally(new IllegalStateException("Screen-awake main thread stopped."));
        return result;
    }

    /** A delayed recovery Stop must never release a later user-created owner. */
    public static CompletableFuture<Void> releaseOwned(String installationId, String expectedSessionId) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        // Notification Stop cannot block main for a receipt. Preserve the exceptional result and
        // log its exact owner even when the bounded recovery host has already finished. No retry,
        // synthetic ended event, or successful restoration is inferred from a failed release.
        result.whenComplete((ignored, failure) -> {
            if (failure != null) Log.e("InjectorRecovery",
                    "Screen-awake recovery Stop unconfirmed for " + installationId + "/" + expectedSessionId, failure);
        });
        if (!MAIN.post(() -> {
            try {
                AwakeLeaseBook.Lease active = BOOK.active();
                if (active != null && active.owner.equals(installationId) && active.id.equals(expectedSessionId)) {
                    ScreenAwakeService target = releaseTarget(active);
                    if (target == null || target.finish(expectedSessionId, "disabled") == null)
                        throw new IllegalStateException("Screen-awake owner could not be stopped.");
                }
                result.complete(null);
            } catch (RuntimeException error) { result.completeExceptionally(error); }
        })) result.completeExceptionally(new IllegalStateException("Screen-awake main thread stopped."));
        return result;
    }

    static AwakeLeaseBook.Lease pending(String id) { return BOOK.pending(id); }

    static void attached(ScreenAwakeService instance) { service = instance; }

    static void detached(ScreenAwakeService instance) {
        if (service != instance) return;
        service = null;
        AwakeLeaseBook.Lease pending = BOOK.pending();
        if (pending != null) failed(pending.id, new IllegalStateException("Screen-awake service stopped."));
    }

    static boolean recovering(String id) { return BOOK.pending(id) != null && recoveryOwner != null; }

    static void checkRecoveryOwner(Context context, String id) {
        AwakeLeaseBook.Lease request = BOOK.pending(id);
        if (request == null || recoveryOwner == null || !PluginRecovery.ownsNativeLease(context, request.owner, recoveryOwner))
            throw new IllegalStateException("Recovery owner changed.");
    }

    static void acquired(String id, long now) { acquired(id, now, null); }

    static void acquired(String id, long now, AwakeLeaseBook.Lease paused) {
        AwakeLeaseBook.Lease lease = BOOK.activate(id, now);
        if (lease == null) throw new IllegalStateException("Screen-awake request was canceled.");
        if (paused != null) { BOOK.updated(paused); lease = paused; }
        recoveryOwner = null;
        CompletableFuture<Event> result = pendingResult;
        pendingResult = null;
        Event event = new Event(lease, true, "acquired");
        acquisition = event;
        current = event;
        emit(event);
        if (result != null) result.complete(event);
    }

    static void failed(String id, RuntimeException error) {
        if (!BOOK.cancelPendingRequest(id)) return;
        recoveryOwner = null;
        CompletableFuture<Event> result = pendingResult;
        pendingResult = null;
        if (result != null) result.completeExceptionally(error);
    }

    static void cancelAllPending(String reason) {
        AwakeLeaseBook.Lease pending = BOOK.pending();
        if (pending != null) cancelPending(pending.owner, reason);
    }

    private static void cancelPending(String owner, String reason) {
        AwakeLeaseBook.Lease pending = BOOK.pending();
        if (pending != null && pending.owner.equals(owner)) {
            failed(pending.id, new IllegalStateException("Screen-awake request ended: " + reason));
        }
    }

    static Event ended(String id, String reason) {
        AwakeLeaseBook.Lease lease = BOOK.stop(id);
        if (lease == null) return null;
        if (cleanupUnconfirmed(id)) cleanupFault = null;
        Event event = new Event(lease, false, reason);
        if (acquisition != null && acquisition.sessionId.equals(id)) {
            acquisition.endReason = reason;
            acquisition = null;
        }
        current = null;
        emit(event);
        return event;
    }

    static AwakeLeaseBook.Lease pause(String id, long now) { return BOOK.pause(id, now); }

    static AwakeLeaseBook.Lease pauseCandidate(String id, long now) { return BOOK.pauseCandidate(id, now); }

    static void paused(AwakeLeaseBook.Lease lease) { BOOK.paused(lease); }

    static AwakeLeaseBook.Lease resumeCandidate(String id, long now) { return BOOK.resumeCandidate(id, now); }

    static void resumed(AwakeLeaseBook.Lease lease) { BOOK.resumed(lease); }

    static Event changed(AwakeLeaseBook.Lease lease, String reason) {
        Event event = new Event(lease, true, reason);
        current = event;
        emit(event);
        return event;
    }

    private static void emit(Event event) {
        for (Consumer<Event> observer : OBSERVERS) {
            try { observer.accept(event); }
            catch (RuntimeException error) { Log.e("ScreenAwake", "Session observer failed", error); }
        }
    }
}
