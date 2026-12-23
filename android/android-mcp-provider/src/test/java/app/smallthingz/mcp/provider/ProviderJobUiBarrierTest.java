package app.smallthingz.mcp.provider;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseLockedException;
import android.os.Binder;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.TextView;
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.nativeruntime.DefaultNativeRuntimeLoader;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowNativeSQLiteConnection;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.reflector.Direct;
import org.robolectric.util.reflector.ForType;
import org.robolectric.util.reflector.Static;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.reflector.Reflector.reflector;

@SQLiteMode(SQLiteMode.Mode.NATIVE)
@Config(shadows = ProviderJobUiBarrierTest.SqlThreads.class)
public class ProviderJobUiBarrierTest extends ProviderTestFixture {
    private static final String JOB = "ui-job";

    public static class NotesScreen extends Activity {
        @Override protected void onCreate(Bundle state) {
            super.onCreate(state);
            TextView title = new TextView(this);
            title.setText("Notes");
            setContentView(title);
        }
    }
    public static class DifferentNotesScreen extends NotesScreen {}

    public static class JobService extends McpProviderService {
        String reference;
        @Override protected List<McpTool> registeredTools() {
            return List.of(McpTool.action("schedule", "Edit notes", "1", McpInputs.none(), (call, args) -> {
                reference = call.captureForJob(JOB, "ui-attempt");
                return McpTool.text("scheduled");
            }));
        }
    }

    // Observe native calls without changing their behavior or the real SQLite lock implementation.
    @Implements(className = "android.database.sqlite.SQLiteConnection", isInAndroidSdk = false,
            minSdk = 36, maxSdk = 36, callNativeMethodsByDefault = true)
    public static class SqlThreads extends ShadowNativeSQLiteConnection {
        static volatile boolean watching;
        static volatile String databasePath;
        static final AtomicInteger onMain = new AtomicInteger();
        private static final Set<Long> sdkConnections = ConcurrentHashMap.newKeySet();

        private static void observe(long connection) {
            if (watching && sdkConnections.contains(connection)
                    && Looper.myLooper() == Looper.getMainLooper()) onMain.incrementAndGet();
        }

        @Implementation protected static long nativeOpen(String path, int flags, String label,
                boolean trace, boolean profile, int lookasideSize, int lookasideCount) {
            DefaultNativeRuntimeLoader.injectAndLoad();
            long connection = reflector(NativeCalls.class).nativeOpen(
                    path, flags, label, trace, profile, lookasideSize, lookasideCount);
            if (path.equals(databasePath)) sdkConnections.add(connection);
            observe(connection);
            return connection;
        }
        @Implementation protected static void nativeClose(long connection, boolean finalized) {
            observe(connection);
            reflector(NativeCalls.class).nativeClose(connection, finalized);
            sdkConnections.remove(connection);
        }
        @Implementation protected static long nativePrepareStatement(long connection, String sql) {
            observe(connection);
            return reflector(NativeCalls.class).nativePrepareStatement(connection, sql);
        }
        @Implementation protected static void nativeExecute(long connection, long statement, boolean pragma) {
            observe(connection);
            reflector(NativeCalls.class).nativeExecute(connection, statement, pragma);
        }
        @Implementation protected static long nativeExecuteForLong(long connection, long statement) {
            observe(connection);
            return reflector(NativeCalls.class).nativeExecuteForLong(connection, statement);
        }
        @Implementation protected static String nativeExecuteForString(long connection, long statement) {
            observe(connection);
            return reflector(NativeCalls.class).nativeExecuteForString(connection, statement);
        }
        @Implementation protected static int nativeExecuteForChangedRowCount(long connection, long statement) {
            observe(connection);
            return reflector(NativeCalls.class).nativeExecuteForChangedRowCount(connection, statement);
        }
        @Implementation protected static long nativeExecuteForLastInsertedRowId(long connection, long statement) {
            observe(connection);
            return reflector(NativeCalls.class).nativeExecuteForLastInsertedRowId(connection, statement);
        }
        @Implementation protected static long nativeExecuteForCursorWindow(long connection, long statement,
                long window, int start, int required, boolean countAll) {
            observe(connection);
            return reflector(NativeCalls.class).nativeExecuteForCursorWindow(
                    connection, statement, window, start, required, countAll);
        }
        @Implementation protected static int nativeExecuteForBlobFileDescriptor(long connection, long statement) {
            observe(connection);
            return reflector(NativeCalls.class).nativeExecuteForBlobFileDescriptor(connection, statement);
        }

        @ForType(className = "android.database.sqlite.SQLiteConnection")
        interface NativeCalls {
            @Static @Direct(format = Direct.DirectFormat.NATIVE)
            long nativeOpen(String path, int flags, String label, boolean trace, boolean profile,
                    int lookasideSize, int lookasideCount);
            @Static @Direct(format = Direct.DirectFormat.NATIVE)
            void nativeClose(long connection, boolean finalized);
            @Static @Direct(format = Direct.DirectFormat.NATIVE)
            long nativePrepareStatement(long connection, String sql);
            @Static @Direct(format = Direct.DirectFormat.NATIVE)
            void nativeExecute(long connection, long statement, boolean pragma);
            @Static @Direct(format = Direct.DirectFormat.NATIVE)
            long nativeExecuteForLong(long connection, long statement);
            @Static @Direct(format = Direct.DirectFormat.NATIVE)
            String nativeExecuteForString(long connection, long statement);
            @Static @Direct(format = Direct.DirectFormat.NATIVE)
            int nativeExecuteForChangedRowCount(long connection, long statement);
            @Static @Direct(format = Direct.DirectFormat.NATIVE)
            long nativeExecuteForLastInsertedRowId(long connection, long statement);
            @Static @Direct(format = Direct.DirectFormat.NATIVE)
            long nativeExecuteForCursorWindow(long connection, long statement, long window,
                    int start, int required, boolean countAll);
            @Static @Direct(format = Direct.DirectFormat.NATIVE)
            int nativeExecuteForBlobFileDescriptor(long connection, long statement);
        }
    }

    private ServiceController<JobService> owner;
    private ActivityController<NotesScreen> ui;
    private ShadowLooper main;
    private ExecutorService workers;
    private Context observedContext;
    private String service;
    private String reference;
    private String databasePath;
    private String journalMode;
    private String synchronousMode;
    private volatile CountDownLatch workerPackageLookupEntered;
    private volatile CountDownLatch resumeWorkerPackageLookup;
    private volatile CountDownLatch workerPackageLookupInterrupted;
    private final AtomicReference<Thread> packageLookupOwner = new AtomicReference<>();
    private final AtomicBoolean packageLookupReturnedInterrupted = new AtomicBoolean();
    private final AtomicBoolean ownerReturnedInterrupted = new AtomicBoolean();
    private final AtomicInteger effects = new AtomicInteger();
    private final AtomicInteger packageLookupsOnMain = new AtomicInteger();

    @Before public void prepareJobAndScreen() throws Exception {
        SqlThreads.watching = false;
        SqlThreads.onMain.set(0);
        SqlThreads.databasePath = new java.io.File(app.getNoBackupFilesDir(), "android-mcp-provider-v2.db").getPath();
        main = shadowOf(Looper.getMainLooper());
        workers = Executors.newCachedThreadPool();
        owner = Robolectric.buildService(JobService.class).create();
        service = new ComponentName(app, JobService.class).flattenToString();
        approve(service, caller, owner.get().registeredTools().get(0));
        IAndroidMcpProvider node = binder();
        Reply reply = new Reply();
        int previous = Binder.getCallingUid();
        try {
            ShadowBinder.setCallingUid(caller.uid);
            node.rpc(request("tools/call", params().put("name", "schedule")), reply);
        } finally {
            ShadowBinder.setCallingUid(previous);
        }
        reply.await();
        assertEquals(0, reply.status);
        assertEquals("scheduled", new JSONObject(reply.message).getJSONObject("result")
                .getJSONArray("content").getJSONObject(0).getString("text"));
        reference = owner.get().reference;
        McpProviderService.requireJobAccess(app, JobService.class, JOB, reference);
        SQLiteDatabase db = grants.getWritableDatabase();
        databasePath = db.getPath();
        journalMode = pragma(db, "journal_mode");
        synchronousMode = pragma(db, "synchronous");
        db.execSQL("CREATE TABLE barrier_probe (value INTEGER NOT NULL)");
        db.execSQL("INSERT INTO barrier_probe VALUES(0)");
        observedContext = new ContextWrapper(app) {
            @Override public Context getApplicationContext() { return this; }
            @Override public PackageManager getPackageManager() {
                if (SqlThreads.watching && Looper.myLooper() == Looper.getMainLooper())
                    packageLookupsOnMain.incrementAndGet();
                CountDownLatch entered = workerPackageLookupEntered;
                if (entered != null && Looper.myLooper() != Looper.getMainLooper()) {
                    packageLookupOwner.set(Thread.currentThread());
                    entered.countDown();
                    if (workerPackageLookupInterrupted != null) {
                        awaitUninterruptiblePackageLookup();
                    } else {
                        try {
                            assertTrue("Worker package lookup released", resumeWorkerPackageLookup.await(3, TimeUnit.SECONDS));
                        } catch (InterruptedException failure) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(failure);
                        }
                    }
                }
                PackageManager manager = super.getPackageManager();
                if (workerPackageLookupInterrupted != null)
                    packageLookupReturnedInterrupted.set(Thread.currentThread().isInterrupted());
                return manager;
            }
        };
        ui = Robolectric.buildActivity(NotesScreen.class).setup().visible().topActivityResumed(true);
        McpUi.attach(ui.get());
        focusWindow(ui);
    }

    @After public void closeJobAndScreen() throws Exception {
        SqlThreads.watching = false;
        if (resumeWorkerPackageLookup != null) resumeWorkerPackageLookup.countDown();
        if (workers != null) {
            workers.shutdownNow();
            assertTrue("All attempted UI calls finished", workers.awaitTermination(6, TimeUnit.SECONDS));
        }
        main.idle();
        if (ui != null) {
            McpUi.detach(ui.get());
            ui.pause().stop().destroy();
        }
        if (owner != null) owner.destroy();
    }

    private IAndroidMcpProvider binder() {
        return IAndroidMcpProvider.Stub.asInterface(owner.get().onBind(new Intent(McpProviderService.ACTION)));
    }

    private void awaitUninterruptiblePackageLookup() {
        long stop = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        boolean interrupted = false;
        boolean released = false;
        try {
            while (!released && System.nanoTime() < stop) {
                try {
                    released = resumeWorkerPackageLookup.await(
                            Math.max(0, stop - System.nanoTime()), TimeUnit.NANOSECONDS);
                } catch (InterruptedException failure) {
                    interrupted = true;
                    workerPackageLookupInterrupted.countDown();
                }
            }
            assertTrue("Uninterruptible package lookup released", released);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private void focusWindow(ActivityController<? extends Activity> controller) {
        Activity activity = controller.get();
        View decor = activity.getWindow().getDecorView();
        Object root = ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl");
        assertNotNull("Attached Android window root", root);
        ReflectionHelpers.callInstanceMethod(root, "dispatchAppVisibility",
                ReflectionHelpers.ClassParameter.from(boolean.class, true));
        controller.windowFocusChanged(true);
        main.idleFor(Duration.ofMillis(64));
        assertTrue(activity.hasWindowFocus());
        assertTrue(decor.isAttachedToWindow());
        assertTrue(decor.isShown());
        assertEquals(View.VISIBLE, decor.getWindowVisibility());
    }

    private Future<McpUi.JobResult> start(Predicate<? super NotesScreen> predicate,
            Consumer<? super NotesScreen> effect, long budgetMillis, CancellationSignal cancellation) {
        main.idle();
        assertTrue(main.isIdle());
        long deadline = SystemClock.elapsedRealtime() + budgetMillis;
        return workers.submit(() -> {
            McpUi.JobResult result = McpUi.runJob(observedContext, JobService.class, JOB, reference,
                    NotesScreen.class, predicate, effect, deadline, cancellation);
            ownerReturnedInterrupted.set(Thread.currentThread().isInterrupted());
            return result;
        });
    }

    private void awaitMainPost(Future<McpUi.JobResult> attempt) {
        long stop = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (main.isIdle() && !attempt.isDone() && System.nanoTime() < stop)
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        assertFalse("Production main callback queued", main.isIdle());
        assertFalse("Caller is still awaiting main delivery", attempt.isDone());
    }

    private Future<McpUi.JobResult> ready(Predicate<? super NotesScreen> predicate,
            Consumer<? super NotesScreen> effect, long budgetMillis, CancellationSignal cancellation) {
        Future<McpUi.JobResult> attempt = start(predicate, effect, budgetMillis, cancellation);
        awaitMainPost(attempt);
        main.runOneTask();
        return attempt;
    }

    private Future<McpUi.JobResult> queued(Predicate<? super NotesScreen> predicate,
            Consumer<? super NotesScreen> effect, long budgetMillis, CancellationSignal cancellation) {
        Future<McpUi.JobResult> attempt = ready(predicate, effect, budgetMillis, cancellation);
        awaitMainPost(attempt);
        return attempt;
    }

    private Future<McpUi.JobResult> queued() {
        return queued(activity -> true, activity -> effects.incrementAndGet(), 3000, null);
    }

    private McpUi.JobResult result(Future<McpUi.JobResult> attempt, McpUi.JobStatus expected) throws Exception {
        McpUi.JobResult result = attempt.get(6, TimeUnit.SECONDS);
        assertEquals(expected, result.status);
        assertEquals(result.status == McpUi.JobStatus.EFFECT_RETURNED
                || result.status == McpUi.JobStatus.CLAIMED_EFFECT_UNCERTAIN, result.wasClaimed());
        return result;
    }

    private SQLiteDatabase independentDatabase() {
        SQLiteDatabase.OpenParams configuration = new SQLiteDatabase.OpenParams.Builder()
                .setOpenFlags(SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS)
                .setJournalMode(journalMode).setSynchronousMode(synchronousMode).build();
        SQLiteDatabase db = SQLiteDatabase.openDatabase(new java.io.File(databasePath), configuration);
        try {
            db.execPerConnectionSQL("PRAGMA busy_timeout=0", null);
            assertEquals("0", pragma(db, "busy_timeout"));
            assertEquals(journalMode, pragma(db, "journal_mode"));
            assertEquals(synchronousMode, pragma(db, "synchronous"));
            return db;
        } catch (RuntimeException | Error failure) {
            try { db.close(); }
            catch (RuntimeException closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }

    private static String pragma(SQLiteDatabase db, String name) {
        try (Cursor value = db.rawQuery("PRAGMA " + name, null)) {
            assertTrue(value.moveToFirst());
            return value.getString(0);
        }
    }

    private void commitProbe(SQLiteDatabase db) {
        db.beginTransactionNonExclusive();
        try {
            db.execSQL("UPDATE barrier_probe SET value=value+1");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    @Test public void unchangedJobRunsOnceWithNoNativeSqlOrPackageManagerGetterOnMain() throws Exception {
        SqlThreads.watching = true;
        try {
            Future<McpUi.JobResult> attempt = queued(activity -> true, activity -> {
                assertSame(Looper.getMainLooper(), Looper.myLooper());
                assertSame(ui.get(), activity);
                effects.incrementAndGet();
            }, 3000, null);
            main.runOneTask();
            assertNull(result(attempt, McpUi.JobStatus.EFFECT_RETURNED).cause);
            main.idle();
            assertEquals(1, effects.get());
            assertEquals(0, SqlThreads.onMain.get());
            assertEquals(0, packageLookupsOnMain.get());
        } finally {
            SqlThreads.watching = false;
        }
    }

    @Test public void completedRevocationAndReapprovalCannotAuthorizeTheOldJob() throws Exception {
        McpProviderService.revoke(app, JobService.class, caller);
        assertEquals(2, approve(service, caller, owner.get().registeredTools().get(0)).revision);
        Future<McpUi.JobResult> attempt = ready(activity -> true, activity -> effects.incrementAndGet(), 3000, null);
        result(attempt, McpUi.JobStatus.DENIED);
        main.idle();
        assertEquals(0, effects.get());
    }

    @Test public void nativeWriterIsBlockedUntilIndependentExpiryAndLateMainDeliveryIsInert() throws Exception {
        AtomicInteger predicates = new AtomicInteger();
        try (SQLiteDatabase writer = independentDatabase()) {
            Future<McpUi.JobResult> attempt = queued(activity -> {
                predicates.incrementAndGet();
                return true;
            }, activity -> effects.incrementAndGet(), 1000, null);
            long androidTime = SystemClock.elapsedRealtime();
            // This handle owns a separate native connection pool and never enters the Grants monitor.
            assertThrows(SQLiteDatabaseLockedException.class, () -> commitProbe(writer));
            assertFalse("The valid LIVE attempt still owns its barrier", attempt.isDone());
            result(attempt, McpUi.JobStatus.TIMEOUT_BEFORE_CLAIM);
            assertEquals("Independent expiry does not require Android clock progress",
                    androidTime, SystemClock.elapsedRealtime());
            commitProbe(writer);
            try (Cursor row = writer.rawQuery("SELECT value FROM barrier_probe", null)) {
                assertTrue(row.moveToFirst());
                assertEquals(1, row.getInt(0));
            }
            main.idle();
            assertEquals(0, predicates.get());
            assertEquals(0, effects.get());
        }
    }

    @Test public void existingNativeWriterReturnsOneBusyAttemptWithoutAnEffect() throws Exception {
        try (SQLiteDatabase writer = independentDatabase()) {
            writer.beginTransactionNonExclusive();
            try {
                Future<McpUi.JobResult> attempt = ready(activity -> true,
                        activity -> effects.incrementAndGet(), 3000, null);
                result(attempt, McpUi.JobStatus.BUSY);
                main.idle();
                assertEquals(0, effects.get());
            } finally {
                writer.endTransaction();
            }
            commitProbe(writer);
        }
    }

    @Test public void finalDeliveryRechecksFocusAttachmentAndExactScreen() throws Exception {
        Future<McpUi.JobResult> detached = queued();
        McpUi.detach(ui.get());
        main.runOneTask();
        result(detached, McpUi.JobStatus.NOT_FOCUSED);
        McpUi.attach(ui.get());

        workerPackageLookupEntered = new CountDownLatch(1);
        resumeWorkerPackageLookup = new CountDownLatch(1);
        try {
            Future<McpUi.JobResult> unfocused = ready(activity -> true,
                    activity -> effects.incrementAndGet(), 3000, null);
            assertTrue(workerPackageLookupEntered.await(3, TimeUnit.SECONDS));
            // No FINAL exists yet, so the public window event can deliver before that callback.
            ui.windowFocusChanged(false);
            main.idle();
            assertFalse(ui.get().hasWindowFocus());
            assertFalse(ui.get().getWindow().getDecorView().hasWindowFocus());
            resumeWorkerPackageLookup.countDown();
            awaitMainPost(unfocused);
            assertFalse(ui.get().hasWindowFocus());
            assertFalse(ui.get().getWindow().getDecorView().hasWindowFocus());
            main.runOneTask();
            result(unfocused, McpUi.JobStatus.NOT_FOCUSED);
        } finally {
            resumeWorkerPackageLookup.countDown();
            workerPackageLookupEntered = null;
        }
        focusWindow(ui);

        ActivityController<DifferentNotesScreen> other = Robolectric.buildActivity(DifferentNotesScreen.class)
                .setup().visible().topActivityResumed(true);
        try {
            focusWindow(other);
            focusWindow(ui);
            Future<McpUi.JobResult> wrongScreen = queued();
            McpUi.detach(ui.get());
            McpUi.attach(other.get());
            main.runOneTask();
            result(wrongScreen, McpUi.JobStatus.NOT_FOCUSED);
        } finally {
            McpUi.detach(other.get());
            other.pause().stop().destroy();
            McpUi.attach(ui.get());
        }
        assertEquals(0, effects.get());
    }

    @Test public void visibleConsentAndAStaleTargetEachPreventClaim() throws Exception {
        AtomicInteger predicates = new AtomicInteger();
        Grants.Pending pending = issue(service, caller, owner.get().registeredTools());
        connectConsentActivity(ComponentName.unflattenFromString(service), binder().asBinder());
        ActivityController<McpConsentActivity> consent = Robolectric.buildActivity(
                McpConsentActivity.class, consentIntent(pending)).create();
        try {
            Future<McpUi.JobResult> attempt = queued(activity -> {
                predicates.incrementAndGet();
                return true;
            }, activity -> effects.incrementAndGet(), 3000, null);
            // onStart registers consent before ActivityController drains the queued FINAL.
            consent.start().resume();
            assertFalse(consent.get().isFinishing());
            main.idle();
            result(attempt, McpUi.JobStatus.NOT_FOCUSED);
            assertEquals(0, predicates.get());
        } finally {
            consent.pause().stop().destroy();
        }
        focusWindow(ui);
        Future<McpUi.JobResult> stale = queued(activity -> false, activity -> effects.incrementAndGet(), 3000, null);
        main.runOneTask();
        result(stale, McpUi.JobStatus.STALE_TARGET);
        assertEquals(0, effects.get());
    }

    @Test public void predicateAndEffectFailuresRetainTheirDifferentClaimOutcomes() throws Exception {
        IllegalStateException predicateFailure = new IllegalStateException("target lookup failed");
        Future<McpUi.JobResult> predicate = queued(activity -> { throw predicateFailure; },
                activity -> effects.incrementAndGet(), 3000, null);
        main.runOneTask();
        assertSame(predicateFailure, result(predicate, McpUi.JobStatus.UNAVAILABLE_BEFORE_CLAIM).cause);
        assertEquals(0, effects.get());

        IllegalStateException effectFailure = new IllegalStateException("effect result unknown");
        Future<McpUi.JobResult> effect = queued(activity -> true, activity -> {
            effects.incrementAndGet();
            throw effectFailure;
        }, 3000, null);
        main.runOneTask();
        assertSame(effectFailure, result(effect, McpUi.JobStatus.CLAIMED_EFFECT_UNCERTAIN).cause);
        assertEquals(1, effects.get());
    }

    @Test public void cancellationBeforeFinalDeliveryRetiresTheAttemptAndReleasesItsBarrier() throws Exception {
        CancellationSignal cancellation = new CancellationSignal();
        Future<McpUi.JobResult> attempt = queued(activity -> true,
                activity -> effects.incrementAndGet(), 3000, cancellation);
        cancellation.cancel();
        result(attempt, McpUi.JobStatus.CANCELLED_BEFORE_CLAIM);
        try (SQLiteDatabase writer = independentDatabase()) {
            commitProbe(writer);
        }
        main.idle();
        assertEquals(0, effects.get());
    }

    @Test public void ownerInterruptedDuringPackagePreflightRetiresBeforeClaimAndPreservesInterrupt() throws Exception {
        AtomicInteger predicates = new AtomicInteger();
        workerPackageLookupEntered = new CountDownLatch(1);
        resumeWorkerPackageLookup = new CountDownLatch(1);
        workerPackageLookupInterrupted = new CountDownLatch(1);
        try {
            Future<McpUi.JobResult> attempt = ready(activity -> {
                predicates.incrementAndGet();
                return true;
            }, activity -> effects.incrementAndGet(), 3000, null);
            assertTrue(workerPackageLookupEntered.await(3, TimeUnit.SECONDS));
            Thread actualOwner = packageLookupOwner.get();
            assertNotNull(actualOwner);
            assertNotSame(Thread.currentThread(), actualOwner);
            actualOwner.interrupt();
            assertTrue("The PM gate caught the actual owner interruption",
                    workerPackageLookupInterrupted.await(3, TimeUnit.SECONDS));
            assertFalse("The getter is still waiting normally", attempt.isDone());
            resumeWorkerPackageLookup.countDown();
            result(attempt, McpUi.JobStatus.CANCELLED_BEFORE_CLAIM);
            assertTrue("The actual PM getter returned normally with interrupt status",
                    packageLookupReturnedInterrupted.get());
            assertTrue("JobUi preserved the flag before the executor could clear it",
                    ownerReturnedInterrupted.get());
            try (SQLiteDatabase writer = independentDatabase()) {
                commitProbe(writer);
            }
            main.idle();
            assertEquals(0, predicates.get());
            assertEquals(0, effects.get());
        } finally {
            resumeWorkerPackageLookup.countDown();
            workerPackageLookupEntered = null;
            workerPackageLookupInterrupted = null;
        }
    }

    @Test public void effectCompletingAfterTheFixedBudgetRemainsClaimedAndUncertain() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch releaseEffect = new CountDownLatch(1);
        AtomicReference<McpUi.JobResult> observed = new AtomicReference<>();
        Future<McpUi.JobResult> attempt = queued(activity -> true, activity -> {
            entered.countDown();
            try {
                assertTrue("Owner stops waiting independently of main",
                        releaseEffect.await(6, TimeUnit.SECONDS));
            } catch (InterruptedException failure) {
                throw new AssertionError(failure);
            }
            effects.incrementAndGet();
        }, 3000, null);
        Future<?> observation = workers.submit(() -> {
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                try (SQLiteDatabase writer = independentDatabase()) {
                    long stop = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                    boolean committed = false;
                    while (!committed && System.nanoTime() < stop) {
                        assertFalse("Claim releases the barrier before the owner stops waiting", attempt.isDone());
                        try {
                            commitProbe(writer);
                            committed = true;
                        } catch (SQLiteDatabaseLockedException stillReleasing) {
                            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
                        }
                    }
                    assertTrue("Independent writer committed while the claimed callback was held", committed);
                    assertFalse("Writer committed before the owner wait ended", attempt.isDone());
                    assertEquals(1, releaseEffect.getCount());
                    assertEquals(0, effects.get());
                }
                observed.set(result(attempt, McpUi.JobStatus.CLAIMED_EFFECT_UNCERTAIN));
            } finally {
                releaseEffect.countDown();
            }
            return null;
        });
        main.runOneTask();
        observation.get(6, TimeUnit.SECONDS);
        assertSame(observed.get(), attempt.get());
        assertEquals(1, effects.get());
    }
}
