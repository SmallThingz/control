package app.smallthingz.mcp.provider;

import android.app.Activity;
import android.content.Context;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.json.JSONObject;

/** A provider can explicitly attach its current in-app Activity from onResume and detach in onPause. */
public final class McpUi {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Set<Activity> active = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Set<McpConsentActivity> consentWindows = Collections.newSetFromMap(new WeakHashMap<>());
    private McpUi() {}

    /** The two effect statuses record admission. All other values are pre-claim outcomes. */
    public enum JobStatus {
        NOT_FOCUSED, STALE_TARGET, DENIED, BUSY, TIMEOUT_BEFORE_CLAIM,
        CANCELLED_BEFORE_CLAIM, UNAVAILABLE_BEFORE_CLAIM, UNSUPPORTED_API,
        EFFECT_RETURNED, CLAIMED_EFFECT_UNCERTAIN
    }

    /** Outcome of one attempt. App receipts govern reconciliation and retries across attempts. */
    public static final class JobResult {
        public final JobStatus status;
        /** Optional diagnostic, including {@code null} for an uncertain outcome. */
        public final Throwable cause;

        JobResult(JobStatus status, Throwable cause) {
            this.status = status;
            this.cause = cause;
        }

        /** Whether this attempt was admitted. False establishes no SDK effect invocation for it. */
        public boolean wasClaimed() {
            return status == JobStatus.EFFECT_RETURNED || status == JobStatus.CLAIMED_EFFECT_UNCERTAIN;
        }
    }

    /**
     * Worker-only job-authorized UI admission. Returns UNSUPPORTED_API below API 30.
     * The fixed
     * elapsed-realtime deadline and five-second nano-time cap never extend; actual
     * PackageManager preflight and blocking I/O cannot be hard-preempted. Installation
     * identity is established at worker preflight. The final
     * pure target guard and effect run inline on main. The app owns durable receipts
     * and outcome reconciliation; EFFECT_RETURNED only means the effect returned.
     * Each non-null cancellation signal must be fresh and exclusive to this one
     * attempt. The SDK owns its listener. Callers may only cancel and must never reuse it.
     */
    public static <A extends Activity> JobResult runJob(Context context,
            Class<? extends McpProviderService> serviceClass, String jobId, String reference,
            Class<A> exactActivity, Predicate<? super A> targetIsCurrent, Consumer<? super A> effect,
            long deadlineElapsedRealtime, CancellationSignal cancellation) {
        return JobUi.runJobUi(context, serviceClass, jobId, reference, exactActivity,
                targetIsCurrent, effect, deadlineElapsedRealtime, cancellation);
    }

    public static void attach(Activity activity) {
        requireMain();
        if (activity instanceof McpConsentActivity || activity.getClass() == Activity.class)
            throw new IllegalArgumentException("Register a concrete application screen");
        active.add(activity);
    }
    public static void detach(Activity activity) {
        requireMain();
        active.remove(activity);
    }
    static void consentVisible(McpConsentActivity activity, boolean visible) {
        requireMain();
        if (visible) consentWindows.add(activity); else consentWindows.remove(activity);
    }

    private static Activity focused() {
        if (!consentWindows.isEmpty()) return null;
        Activity focused = null;
        for (Activity activity : active) {
            View decor = activity.getWindow().getDecorView();
            if (activity.isFinishing() || activity.isDestroyed() || !activity.hasWindowFocus()
                    || !decor.isAttachedToWindow() || !decor.isShown() || decor.getWindowVisibility() != View.VISIBLE)
                continue;
            if (focused != null) return null;
            focused = activity;
        }
        return focused;
    }

    static <A extends Activity> A focusedActivity(Class<A> exact) {
        requireMain();
        Activity current = focused();
        return current != null && current.getClass() == exact && !(current instanceof McpConsentActivity)
                ? exact.cast(current) : null;
    }

    private static void requireMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Activity lifecycle runs on main");
    }

    static <A extends Activity> JSONObject run(Class<A> exact, McpCall call, McpInputs.Values inputs,
            McpTool.UiAction<A> handler) throws Exception {
        AtomicBoolean queued = new AtomicBoolean(true);
        FutureTask<JSONObject> task = new FutureTask<>(() -> {
            Activity current = focused();
            if (current == null || current.getClass() != exact || current instanceof McpConsentActivity)
                return McpTool.error("Open and focus the required screen in the provider app.", "foreground_required");
            if (SystemClock.elapsedRealtime() >= call.deadline || !queued.compareAndSet(true, false))
                throw new McpCall.Unavailable();
            // The final grant read orders the admitted start against completed revocation.
            call.requireAccess();
            return call.invoke(() -> handler.call(exact.cast(current), call, inputs));
        });
        if (!main.post(task)) throw new IllegalStateException("Main thread unavailable");
        try {
            return task.get(Math.max(0, call.deadline - SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw new IllegalStateException("UI handler failed", cause);
        } finally {
            queued.set(false);
            main.removeCallbacks(task);
            task.cancel(false);
        }
    }
}
