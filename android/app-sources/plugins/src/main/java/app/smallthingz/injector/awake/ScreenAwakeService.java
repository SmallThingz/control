package app.smallthingz.injector.awake;

import android.Manifest;
import app.smallthingz.injector.PluginRecovery;
import app.smallthingz.injector.PluginRecoveryCoordinator;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;

/** App-owned foreground service. Wake events can resume its owned session only. */
@SuppressWarnings("deprecation")
public final class ScreenAwakeService extends Service {
    static final String START = "app.smallthingz.injector.awake.START";
    private static final String STOP = "app.smallthingz.injector.awake.STOP";
    private static final String CHANNEL = "screen-awake";
    private static final int NOTIFICATION = 0x434146;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AwakeHoldSlot holds = new AwakeHoldSlot();
    private AwakeLeaseBook.Lease lease;
    private boolean awaitingCommit;
    private boolean receiverRegistered;
    private boolean destroyed;

    private final BroadcastReceiver screenState = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) suspendOrFinish("screen_off");
            else if (Intent.ACTION_SCREEN_ON.equals(action) || Intent.ACTION_USER_PRESENT.equals(action)) resume();
        }
    };

    private final Runnable monitor = new Runnable() {
        @Override public void run() {
            if (lease == null || lease.paused() || ScreenAwakeCapability.cleanupUnconfirmed(lease.id)) return;
            String reason = null;
            if (lease.expired(SystemClock.elapsedRealtime())) reason = "expired";
            else if (!notificationsVisible(ScreenAwakeService.this)) reason = "notifications_unavailable";
            else if (!getSystemService(PowerManager.class).isInteractive()) reason = "screen_off";
            else if (AwakeLeaseBook.TURN_OFF.equals(lease.screenOffBehavior)
                    && getSystemService(KeyguardManager.class).isKeyguardLocked()) reason = "locked";
            else if (!Settings.canDrawOverlays(ScreenAwakeService.this)) reason = "overlay_unavailable";
            else if (!holds.isHeld()) reason = "hold_lost";
            if ("screen_off".equals(reason) || "locked".equals(reason)) {
                suspendOrFinish(reason);
            } else if (reason != null) {
                ScreenAwakeCapability.cancelAllPending(reason);
                finishAutonomously(lease.id, reason, "monitor");
            } else {
                long delay = lease.expiresAt == 0 ? 1000
                        : Math.min(1000, Math.max(1, lease.expiresAt - SystemClock.elapsedRealtime()));
                main.postDelayed(this, delay);
            }
        }
    };

    private void suspendOrFinish(String reason) {
        if (lease != null && ScreenAwakeCapability.cleanupUnconfirmed(lease.id)) return;
        ScreenAwakeCapability.cancelAllPending(reason);
        if (lease == null) {
            stopIfIdle();
            return;
        }
        if (lease.paused()) return;
        if (!notificationsVisible(this)) {
            finishAutonomously(lease.id, "notifications_unavailable", "screen_state");
            return;
        }
        long now = SystemClock.elapsedRealtime();
        synchronized (PluginRecovery.INSTANCE) {
            AwakeLeaseBook.Lease paused = ScreenAwakeCapability.pauseCandidate(lease.id, now);
            if (paused == null) {
                finishAutonomously(lease.id, lease.expired(now) ? "expired" : reason, "screen_state");
                return;
            }
            try { holds.release(lease.id); }
            catch (RuntimeException failure) {
                quarantine("pause", failure);
                return;
            }
            main.removeCallbacks(monitor);
            ScreenAwakeCapability.paused(paused);
            lease = paused;
            try {
                updateNotification();
                PluginRecovery.updateNativeLease(this, ScreenAwakeCapability.changed(paused, "paused"));
            } catch (RuntimeException failure) {
                finishAutonomously(paused.id, "pause_failed", "pause_publication");
            }
        }
    }

    private void resume() {
        if (lease == null || !lease.paused() || awaitingCommit || ScreenAwakeCapability.cleanupUnconfirmed(lease.id)
                || !getSystemService(PowerManager.class).isInteractive()) return;
        boolean requireUnlocked = AwakeLeaseBook.TURN_OFF.equals(lease.screenOffBehavior);
        if (requireUnlocked && getSystemService(KeyguardManager.class).isKeyguardLocked()) return;
        synchronized (PluginRecovery.INSTANCE) {
            if (!PluginRecovery.ownsNativeLease(this, lease.owner, lease.id)) {
                finishAutonomously(lease.id, "resume_cancelled", "resume");
                return;
            }
            try {
                checkReady(this, requireUnlocked);
                long now = SystemClock.elapsedRealtime();
                AwakeLeaseBook.Lease next = ScreenAwakeCapability.resumeCandidate(lease.id, now);
                if (next == null) return;
                acquireHold(next, now, () -> checkReady(this, requireUnlocked));
                lease = next;
                ScreenAwakeCapability.resumed(next);
                updateNotification();
                PluginRecovery.updateNativeLease(this, ScreenAwakeCapability.changed(next, "resumed"));
                main.post(monitor);
            } catch (RuntimeException failure) {
                if (lease.paused() && !getSystemService(PowerManager.class).isInteractive()
                        && notificationsVisible(this)) return;
                finishAutonomously(lease.id, "resume_failed", "resume");
            }
        }
    }

    void confirmAcquisition(String owner, String session) {
        if (!awaitingCommit || lease == null || !lease.owner.equals(owner) || !lease.id.equals(session)) return;
        awaitingCommit = false;
        // A wake received while persistence was pending can now resume the confirmed owner.
        resume();
    }

    void updateSettings(AwakeLeaseBook.Lease next, ScreenAwakeCapability.Event event) {
        long now = SystemClock.elapsedRealtime();
        if (lease == null || !lease.id.equals(next.id) || lease.expired(now)
                || (!lease.paused() && !holds.isHeld())) {
            throw new IllegalStateException("The screen-awake session has ended.");
        }
        synchronized (PluginRecovery.INSTANCE) {
            if (!PluginRecovery.ownsNativeLease(this, lease.owner, lease.id)) {
                throw new IllegalStateException("The screen-awake session has ended.");
            }
            if (next.expiresAt != lease.expiresAt) {
                checkReady(this, false);
                // Check and save the new lease before retiring the old wake lock.
                acquireHold(next, now, () -> {
                    checkReady(this, false);
                    PluginRecovery.updateNativeLease(this, event);
                });
            } else {
                PluginRecovery.updateNativeLease(this, event);
            }
            lease = next;
        }
        if (!next.paused()) {
            main.removeCallbacks(monitor);
            main.post(monitor);
        }
    }

    /** Requiring a visible notification is this capability's policy, not Android's FGS prerequisite. */
    static void checkReady(Context context) { checkReady(context, true); }

    static final class ScreenUnavailable extends IllegalStateException {
        ScreenUnavailable() { super("Unlock the screen before starting."); }
    }

    private static void checkReady(Context context, boolean requireUnlocked) {
        checkReady(context, requireUnlocked, false);
    }

    static void checkRecoveryReady(Context context, String behavior) {
        boolean canPause = AwakeLeaseBook.PAUSE.equals(behavior) || AwakeLeaseBook.RESTART.equals(behavior);
        checkReady(context, !canPause, canPause);
    }

    private static void checkReady(Context context, boolean requireUnlocked, boolean allowScreenOff) {
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(
                CHANNEL, "Screen awake", NotificationManager.IMPORTANCE_LOW));
        if (!notificationsVisible(context)) {
            throw new IllegalStateException("Allow Screen awake notifications first.");
        }
        if (!Settings.canDrawOverlays(context)) {
            throw new IllegalStateException("Allow Display over other apps in injector settings before starting Caffeine.");
        }
        PowerManager power = context.getSystemService(PowerManager.class);
        if (!power.isWakeLockLevelSupported(PowerManager.SCREEN_BRIGHT_WAKE_LOCK)) {
            throw new IllegalStateException("This device does not support screen-awake holds.");
        }
        if ((!allowScreenOff && !power.isInteractive()) ||
                (requireUnlocked && context.getSystemService(KeyguardManager.class).isKeyguardLocked())) {
            throw new ScreenUnavailable();
        }
    }

    private static boolean notificationsVisible(Context context) {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return false;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
        return manager.areNotificationsEnabled() && channel != null
                && channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    @Override public void onCreate() {
        super.onCreate();
        ScreenAwakeCapability.attached(this);
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenState, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(screenState, filter);
        receiverRegistered = true;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (PluginRecoveryCoordinator.stop(this, intent)) {
            if (!PluginRecoveryCoordinator.recovering(this)) stopIfIdle();
            return lease != null || PluginRecoveryCoordinator.recovering(this) ? START_STICKY : START_NOT_STICKY;
        }
        if (intent == null) {
            if (lease == null) PluginRecoveryCoordinator.begin(this, this::stopIfIdle);
            return lease != null || PluginRecoveryCoordinator.recovering(this) ? START_STICKY : START_NOT_STICKY;
        }
        String session = intent.getStringExtra("session");
        if (STOP.equals(intent.getAction())) {
            if (ScreenAwakeCapability.stopCleanupFault(session)) {
                stopIfIdle();
            } else if (lease != null && lease.id.equals(session)) {
                ScreenAwakeCapability.cancelAllPending("notification_stop");
                finishAutonomously(session, "notification_stop", "notification_stop");
            } else {
                // A stale notification must never release a replacement session.
                PluginRecovery.forgetOwner(this, session);
                stopIfIdle();
            }
            return lease != null || PluginRecoveryCoordinator.recovering(this) ? START_STICKY : START_NOT_STICKY;
        }
        if (!START.equals(intent.getAction())) {
            stopIfIdle();
            return lease != null || PluginRecoveryCoordinator.recovering(this) ? START_STICKY : START_NOT_STICKY;
        }
        AwakeLeaseBook.Lease request = ScreenAwakeCapability.pending(session);
        if (request == null) {
            // stopSelf cancels the foreground-start obligation for a canceled memory ticket.
            stopIfIdle();
            return lease != null || PluginRecoveryCoordinator.recovering(this) ? START_STICKY : START_NOT_STICKY;
        }
        boolean recovery = ScreenAwakeCapability.recovering(request.id);
        boolean canPause = !AwakeLeaseBook.TURN_OFF.equals(request.screenOffBehavior);
        try {
            if (recovery) {
                ScreenAwakeCapability.checkRecoveryOwner(this, request.id);
                checkRecoveryReady(this, request.screenOffBehavior);
                if (canPause && !getSystemService(PowerManager.class).isInteractive()) {
                    recoverPaused(request);
                    return START_STICKY;
                }
            } else checkReady(this);
            // Keep the existing notification's Stop token valid if replacement fails.
            foreground(lease == null ? request.id : lease.id, lease != null && lease.paused());
            long now = SystemClock.elapsedRealtime();
            if (request.expired(now)) throw new IllegalStateException("Screen-awake duration expired.");
            AwakeLeaseBook.Lease next = request.runningAt(now);
            acquireHold(next, now, () -> {
                checkReady(this, !recovery || !canPause);
                if (recovery) ScreenAwakeCapability.checkRecoveryOwner(this, request.id);
                if (lease != null) foreground(request.id, false);
            });
            lease = next;
            awaitingCommit = true;
            main.removeCallbacks(monitor);
            ScreenAwakeCapability.acquired(request.id, now);
            main.post(monitor);
        } catch (RuntimeException error) {
            // The screen may turn off between the readiness check and attaching the hold.
            // Keep only the already-reviewed paused owner, never wake the device to finish.
            if (recovery && canPause && error instanceof ScreenUnavailable &&
                    !getSystemService(PowerManager.class).isInteractive()) {
                try { recoverPaused(request); return START_STICKY; }
                catch (RuntimeException pauseError) { error = pauseError; }
            }
            ScreenAwakeCapability.failed(request.id, error);
            // Before commit, an existing hold and its deadline are untouched.
            if (lease != null) {
                try { foreground(lease.id, lease.paused()); }
                catch (RuntimeException notificationError) {
                    finishAutonomously(lease.id, "notifications_unavailable", "start_rollback");
                }
            }
            stopIfIdle();
        }
        return lease != null || PluginRecoveryCoordinator.recovering(this) ? START_STICKY : START_NOT_STICKY;
    }

    private void recoverPaused(AwakeLeaseBook.Lease request) {
        if (lease != null) throw new IllegalStateException("A screen-awake owner is already active.");
        ScreenAwakeCapability.checkRecoveryOwner(this, request.id);
        checkRecoveryReady(this, request.screenOffBehavior);
        long now = SystemClock.elapsedRealtime();
        if (request.expired(now)) throw new IllegalStateException("Screen-awake duration expired.");
        long remaining = request.paused() ? request.pausedRemainingMs
                : AwakeLeaseBook.PAUSE.equals(request.screenOffBehavior) && request.expiresAt != 0
                    ? request.expiresAt - now : request.durationMs;
        AwakeLeaseBook.Lease paused = new AwakeLeaseBook.Lease(request.owner, request.id, request.durationMs,
                0, request.screenOffBehavior, remaining);
        foreground(request.id, true);
        lease = paused;
        awaitingCommit = true;
        main.removeCallbacks(monitor);
        // No overlay, wake lock, or synthetic screen event is created. confirmAcquisition()
        // admits a real early wake only after the new owner has been durably committed.
        ScreenAwakeCapability.acquired(request.id, now, paused);
    }

    private void acquireHold(AwakeLeaseBook.Lease next, long now, Runnable validate) {
        PowerManager.WakeLock candidate = getSystemService(PowerManager.class).newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "Injector:keep-screen-on");
        candidate.setReferenceCounted(false);
        ScreenAwakeWindow window = new ScreenAwakeWindow(this);
        try {
            window.attach();
            if (next.expiresAt == 0) candidate.acquire();
            else candidate.acquire(next.expiresAt - now);
            holds.replace(next, new AwakeHoldSlot.Handle() {
                @Override public boolean isHeld() { return candidate.isHeld() && window.isRegistered(); }
                @Override public void release() {
                    try { window.release(); }
                    finally { if (candidate.isHeld()) candidate.release(); }
                }
            }, validate);
        } catch (RuntimeException failure) {
            try { window.release(); }
            finally { if (candidate.isHeld()) candidate.release(); }
            throw failure;
        }
    }

    private void updateNotification() {
        getSystemService(NotificationManager.class).notify(NOTIFICATION, notification(lease.id, lease.paused()));
    }

    private Notification notification(String session, boolean paused) {
        Intent stop = new Intent(this, ScreenAwakeService.class).setAction(STOP)
                .setData(Uri.parse("injector-awake:stop/" + session)).putExtra("session", session);
        PendingIntent pending = PendingIntent.getService(this, 0, stop,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder notification = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("Caffeine")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(new Notification.Action.Builder(null, "Stop", pending).build());
        if (paused) notification.setContentText("Paused while the screen is off");
        return notification.build();
    }

    private void foreground(String session, boolean paused) {
        Notification notification = notification(session, paused);
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION, notification);
        }
    }

    private void quarantine(String phase, RuntimeException failure) {
        if (lease == null) return;
        main.removeCallbacks(monitor);
        ScreenAwakeCapability.cancelAllPending("cleanup_unconfirmed");
        ScreenAwakeCapability.cleanupUnconfirmed(this, lease, phase, failure);
    }

    void finishAutonomously(String session, String reason, String phase) {
        synchronized (PluginRecovery.INSTANCE) {
            // Publication/reuse must never observe the gap between failed release and latch.
            try { finish(session, reason); }
            catch (RuntimeException failure) { quarantine(phase, failure); }
        }
    }

    ScreenAwakeCapability.Event finish(String session, String reason) {
        if (lease == null || !lease.id.equals(session)) return null;
        try {
            synchronized (PluginRecovery.INSTANCE) {
                String owner = lease.owner;
                holds.release(session);
                // External release failures retain the owner and any scheduled health check.
                // Autonomous callers quarantine the owner and cancel that check on failure.
                main.removeCallbacks(monitor);
                lease = null;
                awaitingCommit = false;
                ScreenAwakeCapability.Event ended = ScreenAwakeCapability.ended(session, reason);
                if (!"service_stopped".equals(reason)) PluginRecovery.stopNative(this, owner, session);
                return ended;
            }
        } finally {
            stopIfIdle();
        }
    }

    void stopIfIdle() {
        if (destroyed) return;
        if (lease != null) return;
        if (PluginRecoveryCoordinator.restoreForeground(this)) {
            getSystemService(NotificationManager.class).cancel(NOTIFICATION);
            return;
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        ScreenAwakeCapability.cancelAllPending("task_removed");
        // A committed foreground session outlives its UI task, including while paused.
        if (lease != null && !awaitingCommit) return;
        if (lease != null && !ScreenAwakeCapability.cleanupUnconfirmed(lease.id))
            finishAutonomously(lease.id, "task_removed", "task_removed");
        stopIfIdle();
    }

    @Override public void onDestroy() {
        destroyed = true;
        try {
            PluginRecoveryCoordinator.detached(this);
            // Never automatically retry a quarantined release. Capability retains this exact
            // resource owner for explicit Stop even after this Service instance is detached.
            if (lease != null && !ScreenAwakeCapability.cleanupUnconfirmed(lease.id))
                finishAutonomously(lease.id, "service_stopped", "destroy");
        } finally {
            main.removeCallbacksAndMessages(null);
            try {
                if (receiverRegistered) unregisterReceiver(screenState);
            } finally {
                receiverRegistered = false;
                ScreenAwakeCapability.detached(this);
                super.onDestroy();
            }
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
