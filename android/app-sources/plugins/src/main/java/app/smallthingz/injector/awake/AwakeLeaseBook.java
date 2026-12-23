package app.smallthingz.injector.awake;

import java.util.UUID;

/** Main-thread session ownership; no Android dependencies or persisted active state. */
final class AwakeLeaseBook {
    static final String TURN_OFF = "turn_off";
    static final String PAUSE = "pause";
    static final String RESTART = "restart";
    static final long RUNNING = -1;

    static final class Lease {
        final String owner;
        final String id;
        final long durationMs;
        final long expiresAt;
        final String screenOffBehavior;
        final long pausedRemainingMs;

        Lease(String owner, String id, long durationMs, long expiresAt) {
            this(owner, id, durationMs, expiresAt, TURN_OFF, RUNNING);
        }

        Lease(String owner, String id, long durationMs, long expiresAt, String behavior, long remaining) {
            this.owner = owner;
            this.id = id;
            this.durationMs = durationMs;
            this.expiresAt = expiresAt;
            this.screenOffBehavior = behavior;
            this.pausedRemainingMs = remaining;
        }

        boolean paused() { return pausedRemainingMs != RUNNING; }

        Lease runningAt(long now) {
            long remaining = paused() ? pausedRemainingMs : durationMs;
            long deadline = expiresAt != 0 ? expiresAt : remaining == 0 ? 0 : Math.addExact(now, remaining);
            return new Lease(owner, id, durationMs, deadline, screenOffBehavior, RUNNING);
        }

        boolean expired(long now) { return expiresAt != 0 && now >= expiresAt; }
    }

    private Lease pending;
    private Lease active;

    static long durationMillis(String value) {
        if ("indefinite".equals(value)) return 0;
        if ("300".equals(value) || "900".equals(value)
                || "1800".equals(value) || "3600".equals(value) || "18000".equals(value)) {
            return Long.parseLong(value) * 1000;
        }
        throw new IllegalArgumentException("Choose a listed duration.");
    }

    Lease request(String owner, String duration) {
        return request(owner, duration, 0);
    }

    Lease request(String owner, String duration, long deadline) {
        return request(owner, duration, deadline, TURN_OFF, RUNNING);
    }

    Lease request(String owner, String duration, long deadline, String behavior, long remaining) {
        checkBehavior(behavior);
        if (deadline < 0 || remaining < RUNNING || (remaining != RUNNING && deadline != 0)) {
            throw new IllegalArgumentException("Invalid recovery duration.");
        }
        if (owner == null || owner.isEmpty() || owner.length() > 256) {
            throw new IllegalArgumentException("Missing installation identity.");
        }
        long millis = durationMillis(duration);
        if (remaining != RUNNING && (remaining > millis || (remaining == 0 && millis != 0))) {
            throw new IllegalArgumentException("Invalid paused duration.");
        }
        if (pending != null || (active != null && !active.owner.equals(owner))) {
            throw new IllegalStateException("Another screen-awake request is active.");
        }
        pending = new Lease(owner, UUID.randomUUID().toString(), millis, deadline, behavior, remaining);
        return pending;
    }

    private static void checkBehavior(String behavior) {
        if (!TURN_OFF.equals(behavior) && !PAUSE.equals(behavior) && !RESTART.equals(behavior)) {
            throw new IllegalArgumentException("Choose a listed screen-off behavior.");
        }
    }

    Lease settingsCandidate(String owner, String id, String duration, String behavior, long now) {
        if (active == null || !active.owner.equals(owner) || !active.id.equals(id) || active.expired(now)) {
            throw new IllegalStateException("The screen-awake session has ended.");
        }
        if (pending != null) throw new IllegalStateException("Wait for the screen-awake request to finish.");
        checkBehavior(behavior);
        long millis = durationMillis(duration);
        if (millis == active.durationMs && behavior.equals(active.screenOffBehavior)) return active;
        if (millis == active.durationMs) {
            return new Lease(owner, id, millis, active.expiresAt, behavior, active.pausedRemainingMs);
        }
        return active.paused()
                ? new Lease(owner, id, millis, 0, behavior, millis)
                : new Lease(owner, id, millis, 0, behavior, RUNNING).runningAt(now);
    }

    void updated(Lease lease) { active = lease; }

    Lease pending(String id) {
        return pending != null && pending.id.equals(id) ? pending : null;
    }

    Lease activate(String id, long now) {
        Lease request = pending(id);
        if (request == null) return null;
        active = request.runningAt(now);
        pending = null;
        return active;
    }

    Lease pause(String id, long now) {
        Lease next = pauseCandidate(id, now);
        if (next != null) paused(next);
        return next;
    }

    Lease pauseCandidate(String id, long now) {
        if (active == null || !active.id.equals(id) || active.paused()
                || TURN_OFF.equals(active.screenOffBehavior) || active.expired(now)) return null;
        long remaining = PAUSE.equals(active.screenOffBehavior) && active.expiresAt != 0
                ? active.expiresAt - now : active.durationMs;
        return new Lease(active.owner, id, active.durationMs, 0, active.screenOffBehavior, remaining);
    }

    void paused(Lease next) {
        if (active == null || !active.id.equals(next.id) || active.paused() || !next.paused()) {
            throw new IllegalStateException("Screen-awake session is no longer running.");
        }
        active = next;
    }

    Lease resumeCandidate(String id, long now) {
        return active != null && active.id.equals(id) && active.paused() ? active.runningAt(now) : null;
    }

    void resumed(Lease lease) {
        if (active == null || !active.id.equals(lease.id) || !active.paused()) {
            throw new IllegalStateException("Screen-awake session is no longer paused.");
        }
        active = lease;
    }

    Lease cancelPending(String owner) {
        if (pending == null || !pending.owner.equals(owner)) return null;
        Lease result = pending;
        pending = null;
        return result;
    }

    Lease stop(String id) {
        if (active == null || !active.id.equals(id)) return null;
        Lease result = active;
        active = null;
        return result;
    }

    Lease active() { return active; }
    boolean cancelPendingRequest(String id) {
        if (pending(id) == null) return false;
        pending = null;
        return true;
    }

    Lease pending() { return pending; }
}
