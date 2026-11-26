package dev.aicore.app.phone;

import static org.junit.Assert.*;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

/** One isolated JVM only: exercises the actual compiled PhoneSession companion worker.
 * No PhoneSession instance, Android component, service, transport or native connector is started.
 * Current source <clinit> only creates Companion and two lazy executors. Never substitute a
 * copied factory/extracted initializer: field access is the owner-to-factory binding under test.
 * Located only under tools/qa/memory, never app/src/test. The dedicated main launches
 * exactly this control; finally shuts down only that isolated JVM's global worker.
 */
public final class PhoneSessionWorkerFactoryControl {
    /** Explicit standalone launch; this source is outside every app test source set. */
    public static void main(String[] args) {
        if (args.length != 0) throw new IllegalArgumentException("No selectors accepted");
        org.junit.runner.JUnitCore core = new org.junit.runner.JUnitCore();
        core.addListener(new org.junit.internal.TextListener(System.out));
        org.junit.runner.Result result = core.run(org.junit.runner.Request.method(
            PhoneSessionWorkerFactoryControl.class,
            "actualGlobalWorkerDrainsBeforeIdleExitAndRestartsInOrder"));
        System.out.println("phone_session_worker_cases=" + result.getRunCount());
        System.out.println("phone_session_worker_failures=" + result.getFailureCount());
        System.exit(result.wasSuccessful() ? 0 : 1);
    }

    @Test public void actualGlobalWorkerDrainsBeforeIdleExitAndRestartsInOrder() throws Exception {
        Class<?> owner = Class.forName("dev.aicore.app.phone.PhoneSession");
        Field field = owner.getDeclaredField("worker");
        field.setAccessible(true);
        assertTrue("one process-global worker", Modifier.isStatic(field.getModifiers()));
        assertTrue("owner never replaces its queue", Modifier.isFinal(field.getModifiers()));
        ExecutorService worker = (ExecutorService) field.get(null);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean(false);
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        try {
            // Accelerate only the selected production pool's existing idle interval.
            // Parent is a delegated persistent executor: leave it intact, so it reaches
            // and fails the actual idle-thread-exit assertion below, not a type cast.
            if (worker instanceof ThreadPoolExecutor) {
                ThreadPoolExecutor pool = (ThreadPoolExecutor) worker;
                assertEquals(1, pool.getCorePoolSize());
                assertEquals(1, pool.getMaximumPoolSize());
                assertEquals(15L, pool.getKeepAliveTime(TimeUnit.SECONDS));
                assertTrue(pool.allowsCoreThreadTimeOut());
                assertEquals("static initialization does not eagerly start a thread", 0, pool.getPoolSize());
                pool.setKeepAliveTime(20, TimeUnit.MILLISECONDS);
            }
            Future<Thread> active = worker.submit(() -> {
                order.add("old-session-inflight-start");
                entered.countDown();
                try {
                    assertTrue("test releases its held request", release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException unexpected) {
                    interrupted.set(true);
                    throw unexpected;
                }
                order.add("old-session-inflight-end");
                return Thread.currentThread();
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            Future<?> queuedRequest = worker.submit(() -> order.add("old-session-queued-request"));
            Future<?> finalCleanup = worker.submit(() -> order.add("old-session-final-disconnect"));
            ExecutorService nextSessionQueue = (ExecutorService) field.get(null);
            assertSame("new session still shares the global FIFO", worker, nextSessionQueue);
            Future<?> immediateRestart = nextSessionQueue.submit(() -> order.add("new-session-opening"));
            assertFalse("several idle intervals elapse with active work", release.await(100, TimeUnit.MILLISECONDS));
            assertFalse(active.isDone());
            assertFalse(queuedRequest.isDone());
            assertFalse(finalCleanup.isDone());
            assertFalse(immediateRestart.isDone());
            assertFalse(interrupted.get());
            release.countDown();
            Thread first = active.get(5, TimeUnit.SECONDS);
            queuedRequest.get(5, TimeUnit.SECONDS);
            finalCleanup.get(5, TimeUnit.SECONDS);
            immediateRestart.get(5, TimeUnit.SECONDS);
            assertEquals(Arrays.asList("old-session-inflight-start", "old-session-inflight-end",
                "old-session-queued-request", "old-session-final-disconnect", "new-session-opening"), order);
            first.join(5_000);
            assertFalse("IW19-01: actual PhoneSession worker must release its thread after FIFO drains", first.isAlive());
            assertFalse("idle retirement must not close the process-global executor", worker.isShutdown());
            assertSame(worker, field.get(null));
            Thread next = worker.submit(() -> {
                order.add("after-idle-restart");
                return Thread.currentThread();
            }).get(5, TimeUnit.SECONDS);
            assertNotSame("same owner starts a new thread after idle retirement", first, next);
            assertEquals("after-idle-restart", order.get(order.size() - 1));
            assertFalse(interrupted.get());
        } finally {
            release.countDown();
            // Only the isolated test JVM's executor; never an installed or live CM session.
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
        }
    }
}
