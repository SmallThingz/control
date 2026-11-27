package dev.aicore.app.phone;

import static org.junit.Assert.*;
import android.app.Application;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestWatcher;
import org.junit.runner.Description;
import org.junit.runner.JUnitCore;
import org.junit.runner.Request;
import org.junit.runner.Result;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

/** Isolated host JVM only. No Activity/Service instance or real application is started.
 * Read actual compiled static fields; never replace a field, unwrap a delegated executor,
 * construct a substitute factory, shorten keepalive, or alter owner task code.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, manifest=Config.NONE, application=Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class ActualThreeOwnerWorkersTest {
    private static final String METHOD="actualOwnersPreserveFifoThenExitAndRestart";
    private static final String[] OWNERS={
        "dev.aicore.app.phone.browser.BrowserDownloadService",
        "dev.aicore.app.phone.ControlExports",
        "dev.aicore.app.phone.PhoneActivity"
    };
    private final JSONArray bindings=new JSONArray(), observations=new JSONArray();
    private final List<String> failures=new ArrayList<>();
    private String phase="admission";

    public static void main(String[] args) {
        if(args.length!=1 || !METHOD.equals(args[0])) throw new IllegalArgumentException("One exact method required");
        JUnitCore core=new JUnitCore();
        core.addListener(new org.junit.internal.TextListener(System.out));
        Result result=core.run(Request.method(ActualThreeOwnerWorkersTest.class,METHOD));
        System.exit(result.wasSuccessful() && result.getRunCount()==1 && result.getIgnoreCount()==0 ? 0 : 1);
    }

    @Rule public final TestWatcher receipt=new TestWatcher() {
        @Override protected void succeeded(Description d) { write(null); }
        @Override protected void failed(Throwable failure,Description d) { write(failure); }
        private void write(Throwable failure) {
            try {
                JSONObject result=new JSONObject().put("status",failure==null?"PASS":"FAIL")
                    .put("phase",phase).put("method",METHOD)
                    .put("arm",System.getProperty("owners.arm"))
                    .put("appSha256",System.getProperty("owners.appSha256"))
                    .put("bindings",bindings).put("owners",observations)
                    .put("behaviorFailures",new JSONArray(failures))
                    .put("failure",failure==null?JSONObject.NULL:failure.toString())
                    .put("realTime",true).put("keepaliveModified",false)
                    .put("ownerFieldsReplaced",false).put("ownerComponentsStarted",false)
                    .put("deviceOrPssAcceptance",false);
                Files.writeString(Path.of(required("owners.output"),"result.json"),result.toString(2)+"\n",
                    StandardOpenOption.CREATE_NEW);
            } catch(Exception error) { throw new AssertionError("Retain exact outcome",error); }
        }
    };

    private static final class Owner {
        final String name;
        final Field field;
        final ExecutorService worker;
        final CountDownLatch entered=new CountDownLatch(1);
        final AtomicBoolean interrupted=new AtomicBoolean();
        final List<String> order=Collections.synchronizedList(new ArrayList<>());
        final JSONObject out;
        Thread first;
        Future<Thread> active, queued1, queued2;
        long drainedAt;
        Owner(String name,Field field,ExecutorService worker) throws Exception {
            this.name=name;this.field=field;this.worker=worker;
            out=new JSONObject().put("owner",name).put("declaredType",field.getType().getName())
                .put("runtimeType",worker.getClass().getName());
        }
    }

    @Test public void actualOwnersPreserveFifoThenExitAndRestart() throws Exception {
        assertEquals("Root must admit the exact compile/run freeze", "true",required("owners.rootAdmitted"));
        String arm=required("owners.arm");
        assertTrue(Arrays.asList("parent","candidate").contains(arm));
        Path expected=Path.of(required("owners.appJar")).toRealPath();
        try(InputStream in=Files.newInputStream(expected)) {
            assertEquals(required("owners.appSha256"),digest(in));
        }
        List<Owner> owners=new ArrayList<>();
        CountDownLatch release=new CountDownLatch(1);
        try {
            phase="bind-actual-classes";
            // Bind initializer/factory resources too; do not call the factory from this fixture.
            bindClass("dev.aicore.app.phone.IdleSerialWorkerKt",expected);
            for(String name:OWNERS) {
                Class<?> owner=bindClass(name,expected);
                bindClass(name+"$Companion",expected);
                Field field=owner.getDeclaredField("worker");field.setAccessible(true);
                assertTrue(Modifier.isStatic(field.getModifiers()));
                assertTrue(Modifier.isFinal(field.getModifiers()));
                assertEquals("Retain original binary field descriptor",ExecutorService.class,field.getType());
                ExecutorService worker=(ExecutorService)field.get(null);
                Owner o=new Owner(name,field,worker);owners.add(o);observations.put(o.out);
                assertNotNull(worker);assertFalse(worker.isShutdown());
                for(Owner previous:owners) if(previous!=o) assertNotSame("Independent owner queues",previous.worker,worker);
                if(worker instanceof ThreadPoolExecutor) {
                    ThreadPoolExecutor pool=(ThreadPoolExecutor)worker;
                    o.out.put("core",pool.getCorePoolSize()).put("max",pool.getMaximumPoolSize())
                        .put("keepaliveSeconds",pool.getKeepAliveTime(TimeUnit.SECONDS))
                        .put("coreTimeout",pool.allowsCoreThreadTimeOut());
                    assertEquals(1,pool.getCorePoolSize());assertEquals(1,pool.getMaximumPoolSize());
                    assertEquals(15L,pool.getKeepAliveTime(TimeUnit.SECONDS));assertTrue(pool.allowsCoreThreadTimeOut());
                    assertEquals("No owner task has started",0,pool.getPoolSize());
                }
            }
            phase="active-and-queued";
            for(Owner o:owners) {
                o.first=o.worker.submit(()->Thread.currentThread()).get(5,TimeUnit.SECONDS);
                o.out.put("firstThreadId",o.first.getId());
                o.active=o.worker.submit(()->{
                    o.order.add("active-start");o.entered.countDown();
                    try {
                        if(!release.await(50,TimeUnit.SECONDS)) throw new AssertionError("Fixture release deadline");
                    } catch(InterruptedException error) {o.interrupted.set(true);throw error;}
                    o.order.add("active-end");return Thread.currentThread();
                });
                assertTrue(o.entered.await(5,TimeUnit.SECONDS));
                o.queued1=o.worker.submit(()->{o.order.add("queued-1");return Thread.currentThread();});
                o.queued2=o.worker.submit(()->{o.order.add("queued-2");return Thread.currentThread();});
            }
            long heldAt=System.nanoTime();
            assertFalse(release.await(16,TimeUnit.SECONDS)); // Real elapsed time; no virtual-looper advance.
            long heldMs=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-heldAt);
            assertTrue(heldMs>=16_000);
            for(Owner o:owners) {
                boolean intact=o.first.isAlive()&&!o.interrupted.get()&&!o.active.isDone()
                    &&!o.queued1.isDone()&&!o.queued2.isDone()
                    &&o.order.equals(Arrays.asList("active-start"));
                o.out.put("activeHeldMillis",heldMs).put("activeAndQueueIntact",intact);
                if(!intact) failures.add("ACTIVE_OR_QUEUE:"+o.name);
            }
            release.countDown();
            phase="drain";
            for(Owner o:owners) {
                Thread active=o.active.get(5,TimeUnit.SECONDS),one=o.queued1.get(5,TimeUnit.SECONDS),two=o.queued2.get(5,TimeUnit.SECONDS);
                o.drainedAt=System.nanoTime();
                boolean serial=active==o.first && one==o.first && two==o.first &&
                    o.order.equals(Arrays.asList("active-start","active-end","queued-1","queued-2")) && !o.interrupted.get();
                o.out.put("fifo",new JSONArray(o.order)).put("sameThreadSerialDrain",serial);
                if(!serial) failures.add("SERIAL_DRAIN:"+o.name);
            }
            phase="real-idle-exit";
            // A common 22-second upper budget observes all owners without serial 22-second waits.
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(22);
            for(Owner o:owners) {
                long left=deadline-System.nanoTime();
                if(left>0 && o.first.isAlive()) o.first.join(Math.max(1,TimeUnit.NANOSECONDS.toMillis(left)));
            }
            for(Owner o:owners) {
                boolean alive=o.first.isAlive();
                long idleMs=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-o.drainedAt);
                o.out.put("idleObservationMillisAfterDrain",idleMs).put("firstAliveAfterIdleBudget",alive)
                    .put("executorStillOpen",!o.worker.isShutdown());
                if(alive) failures.add("IDLE_EXIT:"+o.name);
                if(o.worker.isShutdown()) failures.add("EXECUTOR_CLOSED:"+o.name);
                assertSame("Idle expiry cannot replace owner field",o.worker,o.field.get(null));
            }
            phase="restart";
            for(Owner o:owners) {
                Thread next=o.worker.submit(()->Thread.currentThread()).get(5,TimeUnit.SECONDS);
                boolean fresh=next!=o.first;
                o.out.put("restartThreadId",next.getId()).put("restartUsesNewThread",fresh);
                if(!fresh) failures.add("RESTART_THREAD:"+o.name);
                if("candidate".equals(arm) && !(o.worker instanceof ThreadPoolExecutor)) failures.add("CANDIDATE_FACTORY:"+o.name);
            }
            phase="behavior-complete";
        } finally {
            release.countDown();
            // Only these three executors in this fresh test JVM. Never installed/live owners.
            for(Owner o:owners) {
                o.worker.shutdown();
                boolean clean=o.worker.awaitTermination(5,TimeUnit.SECONDS);
                o.out.put("gracefulFixtureCleanup",clean);
                if(!clean) {
                    failures.add("FIXTURE_CLEANUP:"+o.name);
                    o.worker.shutdownNow(); // Isolated failure cleanup, after all observable assertions.
                    o.out.put("fallbackFixtureCleanup",o.worker.awaitTermination(5,TimeUnit.SECONDS));
                }
            }
        }
        assertTrue("Actual owner behavior failures: "+failures,failures.isEmpty());
    }

    private Class<?> bindClass(String name,Path expected) throws Exception {
        Class<?> type=Class.forName(name,false,getClass().getClassLoader());
        String entry=name.replace('.','/')+".class";
        URL url=type.getResource("/"+entry);assertNotNull(url);assertEquals("jar",url.getProtocol());
        JarURLConnection connection=(JarURLConnection)url.openConnection();connection.setUseCaches(false);
        assertEquals(entry,connection.getEntryName());assertEquals("file",connection.getJarFileURL().getProtocol());
        assertEquals(expected,Path.of(connection.getJarFileURL().toURI()).toRealPath());
        String hash;try(InputStream in=connection.getInputStream()){hash=digest(in);}
        bindings.put(new JSONObject().put("class",name).put("jar",expected.toString()).put("entrySha256",hash));
        return type;
    }
    private static String required(String key) {String value=System.getProperty(key);assertNotNull(key,value);return value;}
    private static String digest(InputStream in) throws Exception {
        MessageDigest md=MessageDigest.getInstance("SHA-256");byte[] b=new byte[65536];int n;
        while((n=in.read(b))!=-1)md.update(b,0,n);return HexFormat.of().formatHex(md.digest());
    }
}
