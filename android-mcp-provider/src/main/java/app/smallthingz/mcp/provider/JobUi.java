package app.smallthingz.mcp.provider;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseLockedException;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.File;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Worker-only prototype for one expiring, job-authorized UI admission. */
final class JobUi {
    enum Status {
        NOT_FOCUSED, STALE_TARGET, DENIED, BUSY, TIMEOUT_BEFORE_CLAIM,
        CANCELLED_BEFORE_CLAIM, UNAVAILABLE_BEFORE_CLAIM, UNSUPPORTED_API,
        EFFECT_RETURNED, CLAIMED_EFFECT_UNCERTAIN
    }

    static final class Result {
        final Status status;
        final Throwable cause;

        private Result(Status status, Throwable cause) {
            this.status = status;
            this.cause = cause;
        }
    }

    private static final long MAX_HANDOFF_MS = 5000;
    private static final Result CLAIMED = new Result(Status.CLAIMED_EFFECT_UNCERTAIN, null);
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ScheduledThreadPoolExecutor expiry = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "McpJobUiExpiry");
        thread.setDaemon(true);
        return thread;
    });
    static { expiry.setRemoveOnCancelPolicy(true); }

    private JobUi() {}

    static <A extends Activity> Result runJobUi(Context context,
            Class<? extends McpProviderService> serviceClass, String jobId, String reference,
            Class<A> exactActivity, Predicate<? super A> targetIsCurrent, Consumer<? super A> effect,
            long deadlineElapsedRealtime, CancellationSignal cancellation) {
        if (Looper.myLooper() == Looper.getMainLooper())
            throw new IllegalStateException("Job UI admission runs on a worker");
        if (Build.VERSION.SDK_INT < 30) return new Result(Status.UNSUPPORTED_API, null);
        long entryElapsed = SystemClock.elapsedRealtime();
        long entryNanos = System.nanoTime();
        Objects.requireNonNull(context);
        Objects.requireNonNull(serviceClass);
        Objects.requireNonNull(exactActivity);
        Objects.requireNonNull(targetIsCurrent);
        Objects.requireNonNull(effect);
        if (exactActivity == Activity.class || McpConsentActivity.class.isAssignableFrom(exactActivity))
            throw new IllegalArgumentException("Use a concrete application screen");
        Jobs.validateAccess(jobId, reference);

        Attempt attempt = new Attempt(deadlineElapsedRealtime, entryElapsed, entryNanos, cancellation);
        ScheduledFuture<?> expiration = null;
        try {
            if (cancellation != null)
                cancellation.setOnCancelListener(() -> attempt.retire(Status.CANCELLED_BEFORE_CLAIM, null));
            expiration = expiry.schedule(() -> attempt.retire(Status.TIMEOUT_BEFORE_CLAIM, null),
                    Math.max(0, attempt.remainingNanos()), TimeUnit.NANOSECONDS);
            admit(context.getApplicationContext(), serviceClass, jobId, reference,
                    exactActivity, targetIsCurrent, effect, attempt);
            return attempt.result();
        } catch (Throwable failure) {
            attempt.fail(Status.UNAVAILABLE_BEFORE_CLAIM, failure);
            return attempt.result();
        } finally {
            if (expiration != null) expiration.cancel(false);
            if (cancellation != null) cancellation.setOnCancelListener(null);
            if (attempt.readyTask != null) main.removeCallbacks(attempt.readyTask);
            if (attempt.claimTask != null) main.removeCallbacks(attempt.claimTask);
            if (attempt.interrupted) Thread.currentThread().interrupt();
        }
    }

    private static <A extends Activity> void admit(Context app,
            Class<? extends McpProviderService> serviceClass, String jobId, String reference,
            Class<A> exact, Predicate<? super A> guard, Consumer<? super A> effect, Attempt attempt) {
        SQLiteDatabase owned = null;
        boolean transaction = false;
        try {
            if (!attempt.live()) return;
            String service = new ComponentName(app, serviceClass).flattenToString();
            Map<String, String> catalog = McpProviderService.consentCatalog(service);
            if (catalog == null) throw new IllegalStateException("Initialize the current service catalog before resuming jobs");

            final String path, journal, synchronous;
            final Jobs.Authorization initial;
            Grants grants = Grants.get(app);
            synchronized (grants) {
                SQLiteDatabase shared = grants.getWritableDatabase();
                path = shared.getPath();
                journal = pragma(shared, "journal_mode");
                synchronous = pragma(shared, "synchronous");
                initial = Jobs.readAuthorization(shared, service, jobId, reference);
            }

            attempt.readyTask = () -> {
                try {
                    if (!attempt.live()) return;
                    if (McpUi.focusedActivity(exact) == null) attempt.retire(Status.NOT_FOCUSED, null);
                    else attempt.ready();
                } catch (Throwable failure) { attempt.fail(Status.UNAVAILABLE_BEFORE_CLAIM, failure); }
            };
            if (!main.post(attempt.readyTask)) throw new IllegalStateException("Main thread unavailable");
            if (!attempt.awaitReady()) return;

            owned = Api30.open(path, journal, synchronous);
            Api30.configure(owned);
            if (!attempt.live()) return;
            McpCaller caller = McpCaller.resolve(app, initial.callerUid);
            if (!attempt.live()) return;
            owned.beginTransactionNonExclusive();
            transaction = true;
            if (!attempt.live()) return;
            Jobs.Authorization current = Jobs.readAuthorization(owned, service, jobId, reference);
            Jobs.requireCurrent(owned, service, current, caller, catalog);
            if (!attempt.live()) return;

            attempt.claimTask = () -> {
                try {
                    A currentActivity = eligible(exact, guard, attempt);
                    if (currentActivity == null || !attempt.claim()) return;
                    Throwable effectFailure = null;
                    try { effect.accept(currentActivity); }
                    catch (Throwable failure) { effectFailure = failure; }
                    finally { attempt.effectFinished(effectFailure); }
                } catch (Throwable failure) { attempt.fail(Status.UNAVAILABLE_BEFORE_CLAIM, failure); }
            };
            if (!main.post(attempt.claimTask)) throw new IllegalStateException("Main thread unavailable");
            attempt.awaitDecision();
        } catch (InterruptedException failure) {
            attempt.interrupted = true;
            attempt.fail(Status.CANCELLED_BEFORE_CLAIM, failure);
        } catch (SecurityException failure) {
            attempt.fail(Status.DENIED, failure);
        } catch (SQLiteDatabaseLockedException failure) {
            attempt.fail(Status.BUSY, failure);
        } catch (Throwable failure) {
            attempt.fail(Status.UNAVAILABLE_BEFORE_CLAIM, failure);
        } finally {
            // Every path retires an unclaimed permit before releasing the writer barrier.
            attempt.retire(Status.UNAVAILABLE_BEFORE_CLAIM, null);
            if (transaction) {
                try { owned.endTransaction(); }
                catch (Throwable failure) { attempt.cleanupFailed(failure); }
            }
            if (owned != null) {
                try { owned.close(); }
                catch (Throwable failure) { attempt.cleanupFailed(failure); }
            }
        }
    }

    private static <A extends Activity> A eligible(Class<A> exact, Predicate<? super A> guard,
                                                   Attempt attempt) {
        if (!attempt.live()) return null;
        A current = McpUi.focusedActivity(exact);
        if (current == null) {
            attempt.retire(Status.NOT_FOCUSED, null);
            return null;
        }
        if (!guard.test(current)) {
            attempt.retire(Status.STALE_TARGET, null);
            return null;
        }
        return current;
    }

    private static String pragma(SQLiteDatabase db, String name) {
        try (Cursor row = db.rawQuery("PRAGMA " + name, null)) {
            if (!row.moveToFirst() || row.isNull(0)) throw new IllegalStateException("Missing database configuration");
            return row.getString(0);
        }
    }

    private static final class Api30 {
        static SQLiteDatabase open(String path, String journal, String synchronous) {
            SQLiteDatabase.OpenParams params = new SQLiteDatabase.OpenParams.Builder()
                    .setOpenFlags(SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS)
                    .setJournalMode(journal)
                    .setSynchronousMode(synchronous)
                    .setErrorHandler(db -> { throw new IllegalStateException("Corrupt provider grant database"); })
                    .build();
            return SQLiteDatabase.openDatabase(new File(path), params);
        }

        static void configure(SQLiteDatabase db) {
            db.execPerConnectionSQL("PRAGMA busy_timeout=0", null);
        }
    }

    private static Throwable combine(Throwable first, Throwable next) {
        if (first == null) return next;
        if (next != null && next != first) first.addSuppressed(next);
        return first;
    }

    private static final class Attempt {
        private final long deadlineElapsed;
        private final long deadlineNanos;
        private final CancellationSignal cancellation;
        private final Thread owner;
        private Result decision;
        private boolean ready;
        private boolean effectComplete;
        private boolean effectInTime;
        private Throwable effectFailure;
        private Throwable ownerFailure;
        private Throwable cleanupFailure;
        private boolean interrupted;
        private Runnable readyTask;
        private Runnable claimTask;

        Attempt(long requestedDeadline, long entryElapsed, long entryNanos, CancellationSignal cancellation) {
            long budget = requestedDeadline <= entryElapsed ? 0
                    : Math.min(MAX_HANDOFF_MS, requestedDeadline - entryElapsed);
            deadlineElapsed = entryElapsed + budget;
            deadlineNanos = entryNanos + TimeUnit.MILLISECONDS.toNanos(budget);
            this.cancellation = cancellation;
            owner = Thread.currentThread();
        }

        long remainingNanos() {
            long elapsedRemaining = Math.max(0, deadlineElapsed - SystemClock.elapsedRealtime());
            return Math.min(deadlineNanos - System.nanoTime(), TimeUnit.MILLISECONDS.toNanos(elapsedRemaining));
        }

        synchronized boolean live() { return liveLocked(); }

        private boolean liveLocked() {
            if (decision != null) return false;
            if (interrupted || owner.isInterrupted()) {
                interrupted = true;
                retireLocked(Status.CANCELLED_BEFORE_CLAIM,
                        new InterruptedException("Job UI owner interrupted"));
            } else if (remainingNanos() <= 0) retireLocked(Status.TIMEOUT_BEFORE_CLAIM, null);
            else if (cancellation != null && cancellation.isCanceled())
                retireLocked(Status.CANCELLED_BEFORE_CLAIM, null);
            return decision == null;
        }

        synchronized void retire(Status status, Throwable cause) {
            if (liveLocked()) retireLocked(status, cause);
        }

        private void retireLocked(Status status, Throwable cause) {
            decision = new Result(status, cause);
            notifyAll();
        }

        synchronized void fail(Status status, Throwable cause) {
            if (decision == CLAIMED) {
                ownerFailure = combine(ownerFailure, cause);
                notifyAll();
            } else if (liveLocked()) retireLocked(status, cause);
        }

        synchronized void ready() {
            if (liveLocked()) { ready = true; notifyAll(); }
        }

        synchronized boolean awaitReady() throws InterruptedException {
            while (!ready && liveLocked()) waitRemaining();
            return ready && liveLocked();
        }

        synchronized boolean claim() {
            if (!liveLocked()) return false;
            decision = CLAIMED;
            notifyAll(); // The owner can release SQL before the inline effect finishes.
            return true;
        }

        synchronized void awaitDecision() throws InterruptedException {
            while (liveLocked()) waitRemaining();
        }

        private void waitRemaining() throws InterruptedException {
            long remaining = remainingNanos();
            if (remaining > 0) {
                try { TimeUnit.NANOSECONDS.timedWait(this, remaining); }
                catch (InterruptedException failure) {
                    // timedWait clears the flag. Fence claim before releasing this monitor.
                    interrupted = true;
                    if (decision == null) retireLocked(Status.CANCELLED_BEFORE_CLAIM, failure);
                    else if (decision == CLAIMED) {
                        ownerFailure = combine(ownerFailure, failure);
                        notifyAll();
                    }
                    throw failure;
                }
            }
            else if (decision == null) retireLocked(Status.TIMEOUT_BEFORE_CLAIM, null);
        }

        synchronized void effectFinished(Throwable failure) {
            effectFailure = failure;
            effectInTime = remainingNanos() > 0;
            effectComplete = true;
            notifyAll();
        }

        synchronized void cleanupFailed(Throwable failure) {
            cleanupFailure = combine(cleanupFailure, failure);
        }

        synchronized Result result() {
            if (decision != CLAIMED) return new Result(decision.status, combine(decision.cause, cleanupFailure));
            if (interrupted || owner.isInterrupted()) {
                interrupted = true;
                ownerFailure = combine(ownerFailure, new InterruptedException("Job UI owner interrupted"));
            }
            while (!effectComplete && ownerFailure == null && cleanupFailure == null && remainingNanos() > 0
                    && !interrupted && !owner.isInterrupted()
                    && (cancellation == null || !cancellation.isCanceled())) {
                try { waitRemaining(); }
                catch (InterruptedException failure) {
                    interrupted = true;
                    ownerFailure = combine(ownerFailure, failure);
                }
            }
            Throwable failure = combine(combine(ownerFailure, cleanupFailure), effectFailure);
            if (failure == null && effectComplete && effectInTime && remainingNanos() > 0
                    && !interrupted && !owner.isInterrupted()
                    && (cancellation == null || !cancellation.isCanceled()))
                return new Result(Status.EFFECT_RETURNED, null);
            return new Result(Status.CLAIMED_EFFECT_UNCERTAIN, failure);
        }
    }
}
