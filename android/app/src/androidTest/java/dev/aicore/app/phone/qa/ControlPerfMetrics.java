package dev.aicore.app.phone.qa;

import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.os.Debug;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.view.Display;
import android.view.FrameMetrics;
import android.view.View;
import android.view.Window;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Test-only, main-process raw recorder. No admission, input injection or performance verdict.
 * Open/begin/end/snapshot/close on the instrumentation thread; attach/detach on main.
 * event() is nonblocking and may be called on main. See performance/COLLECTOR.md.
 */
public final class ControlPerfMetrics implements AutoCloseable {
    public static final String FORMAT = "control-perf-raw-v1";
    private static final int QUEUE_CAPACITY = 1024;
    private static final int MAX_RUNS = 256;
    private static final int MAX_WINDOWS = 32;
    private static final int MAX_ERRORS = 32;
    private static final long MAX_DATA_BYTES = 64L * 1024 * 1024;
    private static final Pattern LABEL = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
    // All public FrameMetrics IDs through compile SDK 37. Unavailable values stay -1.
    private static final String[] METRICS = {
        "unknown_delay_ns", "input_handling_ns", "animation_ns", "layout_measure_ns",
        "draw_ns", "sync_ns", "command_issue_ns", "swap_buffers_ns", "total_duration_ns",
        "first_draw_frame", "intended_vsync_ns", "vsync_ns", "gpu_ns", "deadline_ns", "vsync_id"
    };
    private enum Count {
        FRAMES_RECEIVED, PLATFORM_REPORTS_DROPPED, FRAME_COPY_ERRORS,
        RECORDS_ENQUEUED, QUEUE_LOST_RECORDS, FRAMES_QUEUE_LOST,
        RECORDS_WRITTEN, FRAMES_WRITTEN, EVENTS_WRITTEN, SNAPSHOTS_WRITTEN,
        WRITE_LOST_RECORDS, FILE_CAP_LOST_RECORDS, SERIALIZATION_LOST_RECORDS,
        EVENTS_REQUESTED, SNAPSHOTS_REQUESTED, SNAPSHOTS_COMPLETED, SNAPSHOT_ERRORS,
        WINDOWS_ATTACHED, WINDOWS_DETACHED, ERRORS
    }
    private static final class Run {
        final long id;
        final String label;
        final long startNs;
        final long cpuStartMs;
        final long cpuStartAfterNs;
        final long[] counts = new long[Count.values().length];
        long endNs; // Zero means not ended, not a fabricated end timestamp.
        long cpuEndMs;
        long cpuEndAfterNs;
        Run(long id, String label, long start, long cpu, long after) {
            this.id = id; this.label = label; startNs = start; cpuStartMs = cpu; cpuStartAfterNs = after;
        }
    }
    private abstract static class Record {
        final Run run;
        final String type;
        final long atNs;
        Record(Run run, String type, long atNs) { this.run = run; this.type = type; this.atNs = atNs; }
        JSONObject json() throws JSONException {
            JSONObject j = new JSONObject();
            j.put("type", type).put("at_ns", atNs).put("run_id", run == null ? JSONObject.NULL : run.id);
            return j;
        }
        void complete(String failure) { }
    }
    private static final Record STOP = new Record(null, "stop", 0) { };
    private static final class Marker extends Record {
        final String label;
        Marker(Run run, String type, String label, long at) { super(run, type, at); this.label = label; }
        @Override JSONObject json() throws JSONException { return super.json().put("label", label); }
    }
    private static final class Boundary extends Record {
        final long cpuMs;
        final long afterNs;
        Boundary(Run run, String type, long at, long cpu, long after) {
            super(run, type, at); cpuMs = cpu; afterNs = after;
        }
        @Override JSONObject json() throws JSONException {
            return super.json().put("label", run.label).put("cpu_ms", cpuMs).put("cpu_sample_after_ns", afterNs);
        }
    }
    private static final class Frame extends Record {
        final long windowId;
        final FrameMetrics copy;
        final int dropped;
        Frame(Run run, long id, FrameMetrics copy, int dropped, long callbackNs) {
            super(run, "frame", callbackNs); windowId = id; this.copy = copy; this.dropped = dropped;
        }
        @Override JSONObject json() throws JSONException {
            JSONObject j = super.json().put("window_id", windowId).put("dropped_since_last_callback", dropped);
            JSONObject metrics = new JSONObject();
            for (int id = 0; id < METRICS.length; id++) metrics.put(METRICS[id], copy.getMetric(id));
            return j.put("metrics", metrics);
        }
    }
    private static final class Snapshot extends Record {
        final String label;
        final CountDownLatch done = new CountDownLatch(1);
        volatile String failure;
        Snapshot(Run run, String label, long requestedNs) { super(run, "snapshot", requestedNs); this.label = label; }
        @Override JSONObject json() throws JSONException {
            // Runs only on the writer thread; PSS may be expensive and is never sampled on main.
            long start = System.nanoTime();
            long cpu = Process.getElapsedCpuTime();
            Debug.MemoryInfo info = new Debug.MemoryInfo();
            Debug.getMemoryInfo(info);
            Runtime runtime = Runtime.getRuntime();
            long javaTotal = runtime.totalMemory();
            long javaFree = runtime.freeMemory();
            long nativeBytes = Debug.getNativeHeapAllocatedSize();
            long finish = System.nanoTime();
            return super.json().put("label", label).put("sample_start_ns", start).put("sample_end_ns", finish)
                    .put("cpu_ms", cpu).put("pss_kib", info.getTotalPss())
                    .put("java_total_bytes", javaTotal).put("java_free_bytes", javaFree)
                    .put("java_used_bytes", javaTotal - javaFree).put("native_heap_allocated_bytes", nativeBytes);
        }
        @Override void complete(String error) {
            if (done.getCount() != 0) { failure = error; done.countDown(); }
        }
    }
    private static final class WindowRecord extends Record {
        final long id;
        final String label;
        final int displayId, modeId, physicalWidth, physicalHeight;
        final float refreshHz;
        WindowRecord(String type, long id, String label, int displayId, int modeId,
                     int width, int height, float hz, long at) {
            super(null, type, at); this.id = id; this.label = label; this.displayId = displayId;
            this.modeId = modeId; physicalWidth = width; physicalHeight = height; refreshHz = hz;
        }
        @Override JSONObject json() throws JSONException {
            return super.json().put("window_id", id).put("label", label).put("display_id", displayId)
                    .put("display_mode_id", modeId).put("mode_width_px", physicalWidth).put("mode_height_px", physicalHeight)
                    .put("attach_refresh_hz", Float.isFinite(refreshHz) ? refreshHz : JSONObject.NULL);
        }
    }

    private final Object guard = new Object();
    private final ArrayBlockingQueue<Record> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final List<Run> runs = new ArrayList<>();
    private final List<Attachment> windows = new ArrayList<>();
    private final List<String> errors = new ArrayList<>();
    private final long[] counts = new long[Count.values().length];
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread frames = new HandlerThread("ControlPerfFrames");
    private final Handler frameHandler;
    private final Thread writer;
    private final File directory;
    private final OwnedOutput file;
    private final BufferedOutputStream output;
    private final CountDownLatch closed = new CountDownLatch(1);
    private final String packageName;
    private final String processName;
    private final int pid = Process.myPid(), uid = Process.myUid();
    private final long processStartUptimeMs = Process.getStartUptimeMillis();
    private final long processStartElapsedMs = Process.getStartElapsedRealtime();
    private final long openedNs = System.nanoTime();
    private final long openedElapsedNs = SystemClock.elapsedRealtimeNanos();
    private final long openedUptimeMs = SystemClock.uptimeMillis();
    private Run active;
    private long nextWindowId;
    private long bytesWritten;
    private boolean closing;
    private boolean writerDead;
    private boolean producersSealed;
    private volatile boolean ioFailed;
    private volatile boolean detachFailed;
    private volatile boolean synced;
    private volatile String closeFailure;

    /** Creates an exclusive 0700 directory and 0600 files only under this QA app's no-backup directory. */
    public static ControlPerfMetrics open(Context target) throws IOException {
        offMain();
        Context app = target.getApplicationContext();
        if (app == null || !app.getPackageName().matches("app\\.smallthingz\\.control\\.uiqa\\.[A-Za-z0-9_.]+")
                || app.getApplicationInfo().uid != Process.myUid()) {
            throw new IllegalArgumentException("An admitted Control QA application context in its own UID is required");
        }
        // No Context, Activity, View, Window or caller callback is retained by this factory.
        File noBackup = app.getNoBackupFilesDir();
        File parent = noBackup.getCanonicalFile();
        File data = new File(app.getApplicationInfo().dataDir).getCanonicalFile();
        File dir = new File(parent, "control-perf-" + UUID.randomUUID());
        try {
            if (!parent.toPath().startsWith(data.toPath()) || parent.equals(data) ||
                    !OsConstants.S_ISDIR(Os.lstat(noBackup.getPath()).st_mode) || Os.lstat(parent.getPath()).st_uid != Process.myUid())
                throw new IOException("QA no-backup directory identity mismatch");
            Os.mkdir(dir.getPath(), 0700);
        } catch (ErrnoException e) { throw new IOException("Cannot create exclusive QA capture directory", e); }
        return new ControlPerfMetrics(dir, app.getPackageName(), Application.getProcessName());
    }

    private ControlPerfMetrics(File dir, String packageName, String processName) throws IOException {
        directory = dir; this.packageName = packageName; this.processName = processName;
        file = exclusive(new File(dir, "records.jsonl"));
        output = new BufferedOutputStream(file, 16384);
        try {
            frames.setUncaughtExceptionHandler((thread, failure) -> {
                synchronized (guard) { error(null, "frame_worker_terminated", failure); }
            });
            frames.start();
            frameHandler = new Handler(frames.getLooper());
            writer = new Thread(this::writeLoop, "ControlPerfWriter");
            // Header precedes any producer. It holds only primitive/string process metadata.
            queue.add(new Record(null, "header", openedNs) {
                @Override JSONObject json() throws JSONException {
                    return super.json().put("format", FORMAT).put("package", ControlPerfMetrics.this.packageName)
                            .put("process_name", ControlPerfMetrics.this.processName).put("pid", pid).put("uid", uid)
                            .put("process_start_uptime_ms", processStartUptimeMs).put("process_start_elapsed_ms", processStartElapsedMs)
                            .put("opened_elapsed_realtime_ns", openedElapsedNs).put("opened_uptime_ms", openedUptimeMs)
                            .put("api", Build.VERSION.SDK_INT).put("fingerprint", Build.FINGERPRINT)
                            .put("clock", "System.nanoTime").put("process_scope", "main_process_only")
                            .put("queue_capacity", QUEUE_CAPACITY).put("max_data_bytes", MAX_DATA_BYTES)
                            .put("presentation_proof", false).put("thermal_coverage", false);
                }
            });
            synchronized (guard) { add(null, Count.RECORDS_ENQUEUED, 1); }
            writer.start();
        } catch (RuntimeException | Error failure) {
            frames.quitSafely();
            boolean interrupted = join(frames);
            try { output.close(); } catch (IOException closeError) { failure.addSuppressed(closeError); }
            if (interrupted) Thread.currentThread().interrupt();
            throw new IOException("Recorder initialization failed; preserve " + dir.getName(), failure);
        }
    }

    public File outputDirectory() { return directory; }

    /** Start a nonoverlapping in-process measurement interval, not an externally timed cold launch. */
    public long begin(String label) {
        offMain(); label(label);
        synchronized (guard) {
            openState();
            if (active != null || runs.size() == MAX_RUNS) throw new IllegalStateException("Active run or run capacity exceeded");
            long start = System.nanoTime(), cpu = Process.getElapsedCpuTime(), after = System.nanoTime();
            Run run = new Run(runs.size() + 1L, label, start, cpu, after);
            runs.add(run); active = run;
            if (!offer(new Boundary(run, "begin", start, cpu, after))) throw new IllegalStateException("Begin record lost; close capture");
            return run.id;
        }
    }

    /** End timestamps/CPU are sampled on the caller, not after waiting for disk or memory sampling. */
    public void end(long runId) {
        offMain();
        synchronized (guard) {
            openState(); Run run = run(runId);
            if (run != active) throw new IllegalStateException("Run is not active");
            run.endNs = System.nanoTime(); run.cpuEndMs = Process.getElapsedCpuTime(); run.cpuEndAfterNs = System.nanoTime();
            active = null;
            if (!offer(new Boundary(run, "end", run.endNs, run.cpuEndMs, run.cpuEndAfterNs)))
                throw new IllegalStateException("End record lost; close capture");
        }
    }

    /** Nonblocking logical marker. No UI text, URLs or credentials; false means counted queue loss. */
    public boolean event(long runId, String marker) {
        label(marker);
        synchronized (guard) {
            openState(); Run run = run(runId);
            if (run != active) throw new IllegalStateException("Event requires active run");
            add(run, Count.EVENTS_REQUESTED, 1);
            return offer(new Marker(run, "event", marker, System.nanoTime()));
        }
    }

    /** Wait off main for one actual PSS/heap snapshot and its serialization; no forced GC or polling. */
    public void snapshot(long runId, String marker) throws IOException {
        offMain(); notWorker(); label(marker);
        Snapshot request;
        synchronized (guard) {
            openState(); Run run = run(runId);
            request = new Snapshot(run, marker, System.nanoTime());
            add(run, Count.SNAPSHOTS_REQUESTED, 1);
            if (!offer(request)) throw new IOException("Snapshot queue loss");
        }
        boolean interrupted = await(request.done);
        if (interrupted) { Thread.currentThread().interrupt(); throw new InterruptedIOException("Snapshot completed after interruption"); }
        if (request.failure != null) throw new IOException("Snapshot failed: " + request.failure);
    }

    /** Install on main after the Window exists but before its decor first attaches/is shown. */
    public Attachment attach(Window window, String name) {
        onMain(); label(name);
        if (window.getContext().getApplicationInfo().uid != uid || !packageName.equals(window.getContext().getPackageName()))
            throw new IllegalArgumentException("Window is outside the admitted QA application");
        View decor = window.peekDecorView();
        if (decor != null && decor.isAttachedToWindow()) throw new IllegalStateException("Attach recorder before first visible work");
        synchronized (guard) {
            openState();
            if (windows.size() == MAX_WINDOWS) throw new IllegalStateException("Close retired window attachments before adding more");
            Attachment a = new Attachment(window, ++nextWindowId, name);
            window.addOnFrameMetricsAvailableListener(a.listener, frameHandler);
            windows.add(a);
            add(null, Count.WINDOWS_ATTACHED, 1);
            Display display = window.getWindowManager().getDefaultDisplay();
            Display.Mode mode = display == null ? null : display.getMode();
            offer(new WindowRecord("window_attach", a.id, name, display == null ? -1 : display.getDisplayId(),
                    mode == null ? -1 : mode.getModeId(), mode == null ? -1 : mode.getPhysicalWidth(),
                    mode == null ? -1 : mode.getPhysicalHeight(), display == null ? Float.NaN : display.getRefreshRate(), System.nanoTime()));
            return a;
        }
    }

    /** This token references its Window weakly; closing it on main removes the actual listener. */
    public final class Attachment implements AutoCloseable {
        private final WeakReference<Window> window;
        private final long id;
        private final String name;
        private boolean detached;
        private final Window.OnFrameMetricsAvailableListener listener;
        private Attachment(Window window, long id, String name) {
            this.window = new WeakReference<>(window); this.id = id; this.name = name;
            listener = (ignored, metrics, dropped) -> frame(id, metrics, dropped);
        }
        public long windowId() { return id; }
        @Override public void close() {
            onMain();
            synchronized (guard) {
                if (detached) return;
                Window current = window.get();
                if (current == null) error(null, "window_collected_before_listener_removal", null);
                else current.removeOnFrameMetricsAvailableListener(listener);
                detached = true; window.clear(); windows.remove(this);
                add(null, Count.WINDOWS_DETACHED, 1);
                offer(new WindowRecord("window_detach", id, name, -1, -1, -1, -1, Float.NaN, System.nanoTime()));
            }
        }
    }

    private void frame(long windowId, FrameMetrics original, int dropped) {
        long received = System.nanoTime();
        FrameMetrics copy;
        try { copy = new FrameMetrics(original); }
        catch (RuntimeException failure) {
            synchronized (guard) {
                add(null, Count.FRAMES_RECEIVED, 1); add(null, Count.FRAME_COPY_ERRORS, 1);
                add(null, Count.PLATFORM_REPORTS_DROPPED, Math.max(0, dropped));
                error(null, "frame_copy", failure);
            }
            return;
        }
        synchronized (guard) {
            Run owner = at(copy.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP));
            add(owner, Count.FRAMES_RECEIVED, 1);
            add(owner, Count.PLATFORM_REPORTS_DROPPED, Math.max(0, dropped));
            if (dropped < 0) error(owner, "invalid_platform_drop_count", null);
            offer(new Frame(owner, windowId, copy, dropped, received));
        }
    }

    // All these state helpers are called under guard. No disk I/O or waits occur under it.
    private Run run(long id) {
        if (id <= 0 || id > runs.size()) throw new IllegalArgumentException("Unknown run ID");
        return runs.get((int) id - 1);
    }
    private Run at(long intendedNs) {
        for (int i = runs.size() - 1; i >= 0; i--) {
            Run r = runs.get(i);
            if (intendedNs >= r.startNs && (r.endNs == 0 || intendedNs < r.endNs)) return r;
        }
        return null;
    }
    private void openState() { if (closing || writerDead) throw new IllegalStateException("Recorder is closing/failed"); }
    private void add(Run run, Count count, long amount) {
        counts[count.ordinal()] += amount;
        if (run != null) run.counts[count.ordinal()] += amount;
    }
    private void error(Run run, String code, Throwable failure) {
        add(run, Count.ERRORS, 1);
        // Keep classes/codes only. Throwable messages and callback payloads could contain app data.
        if (errors.size() < MAX_ERRORS) errors.add(code + (failure == null ? "" : ":" + failure.getClass().getName()));
    }
    private boolean offer(Record record) {
        if (!writerDead && !producersSealed && queue.offer(record)) { add(record.run, Count.RECORDS_ENQUEUED, 1); return true; }
        add(record.run, Count.QUEUE_LOST_RECORDS, 1);
        if (record instanceof Frame) add(record.run, Count.FRAMES_QUEUE_LOST, 1);
        record.complete("queue_full_or_writer_failed");
        return false;
    }

    private void writeLoop() {
        Record current = null;
        try {
            while ((current = queue.take()) != STOP) {
                String failure = null;
                try {
                    if (ioFailed) {
                        failure = "previous_io_failure";
                        synchronized (guard) { add(current.run, Count.WRITE_LOST_RECORDS, 1); }
                    } else {
                        byte[] bytes = (current.json().toString() + "\n").getBytes(StandardCharsets.UTF_8);
                        if (bytesWritten + bytes.length > MAX_DATA_BYTES) {
                            failure = "data_file_capacity";
                            synchronized (guard) { add(current.run, Count.FILE_CAP_LOST_RECORDS, 1); }
                        } else {
                            output.write(bytes);
                            bytesWritten += bytes.length;
                            synchronized (guard) {
                                add(current.run, Count.RECORDS_WRITTEN, 1);
                                if (current instanceof Frame) add(current.run, Count.FRAMES_WRITTEN, 1);
                                if ("event".equals(current.type)) add(current.run, Count.EVENTS_WRITTEN, 1);
                                if (current instanceof Snapshot) add(current.run, Count.SNAPSHOTS_WRITTEN, 1);
                            }
                        }
                    }
                } catch (IOException e) {
                    ioFailed = true; failure = "io_failure";
                    synchronized (guard) { add(current.run, Count.WRITE_LOST_RECORDS, 1); error(current.run, failure, e); }
                } catch (JSONException | RuntimeException e) {
                    failure = "sample_or_serialization_failure";
                    synchronized (guard) { add(current.run, Count.SERIALIZATION_LOST_RECORDS, 1); error(current.run, failure, e); }
                } catch (Error fatal) {
                    failure = "writer_terminated";
                    throw fatal;
                } finally {
                    if (current instanceof Snapshot) synchronized (guard) {
                        add(current.run, failure == null ? Count.SNAPSHOTS_COMPLETED : Count.SNAPSHOT_ERRORS, 1);
                    }
                    current.complete(failure);
                }
                current = null;
            }
        } catch (Throwable fatal) {
            synchronized (guard) {
                writerDead = true; ioFailed = true;
                error(current == null ? null : current.run, "writer_terminated", fatal);
                if (current != null && current != STOP) {
                    add(current.run, Count.WRITE_LOST_RECORDS, 1);
                    current.complete("writer_terminated");
                }
                Record abandoned;
                while ((abandoned = queue.poll()) != null) if (abandoned != STOP) {
                    add(abandoned.run, Count.WRITE_LOST_RECORDS, 1);
                    if (abandoned instanceof Snapshot) add(abandoned.run, Count.SNAPSHOT_ERRORS, 1);
                    abandoned.complete("writer_terminated");
                }
            }
        } finally { synchronized (guard) { writerDead = true; } }
    }

    /**
     * Off-main only. Detaches listeners on main, drains/joins the frame worker, drains/joins
     * the writer, then syncs/closes data and persists the separate final receipt. No timeout,
     * force-stop, global executor shutdown, settings change or forced GC is used.
     */
    @Override public void close() throws IOException {
        offMain(); notWorker();
        boolean first;
        synchronized (guard) { first = !closing; closing = true; }
        boolean interrupted = false;
        if (!first) {
            interrupted = await(closed);
        } else {
            try {
                CountDownLatch detached = new CountDownLatch(1);
                if (!main.post(() -> {
                    try {
                        List<Attachment> owned;
                        synchronized (guard) { owned = new ArrayList<>(windows); }
                        for (Attachment a : owned) try { a.close(); }
                        catch (RuntimeException e) {
                            detachFailed = true;
                            synchronized (guard) { error(null, "listener_removal", e); }
                        }
                    } finally { detached.countDown(); }
                })) {
                    detachFailed = true;
                    synchronized (guard) { error(null, "main_detach_not_posted", null); }
                } else interrupted |= await(detached);
                frames.quitSafely();
                interrupted |= join(frames);
                // No callback or public producer may enqueue beyond this point.
                synchronized (guard) {
                    producersSealed = true;
                    if (active != null) error(active, "run_not_ended", null);
                }
                boolean dead;
                synchronized (guard) { dead = writerDead; }
                if (!dead) {
                    boolean sent = false;
                    while (!sent) try { queue.put(STOP); sent = true; }
                    catch (InterruptedException e) { interrupted = true; }
                }
                interrupted |= join(writer);
                try {
                    if (!ioFailed) { output.flush(); file.sync(); synced = true; }
                }
                catch (IOException e) { ioFailed = true; synchronized (guard) { error(null, "data_sync", e); } }
                finally {
                    // Do not replay a partly written buffer after an I/O failure.
                    try { file.close(); }
                    catch (IOException e) { ioFailed = true; synced = false; synchronized (guard) { error(null, "data_close", e); } }
                }
                synchronized (guard) {
                    if (detachFailed || ioFailed || counts[Count.ERRORS.ordinal()] > 0 || losses(counts) > 0)
                        closeFailure = "Recorder has errors/loss; preserve records.jsonl and summary.json";
                }
                writeSummary(interrupted);
            } catch (IOException | RuntimeException e) {
                closeFailure = "Recorder finalization failed: " + e.getClass().getName();
                throw new IOException(closeFailure, e);
            } finally { closed.countDown(); if (interrupted) Thread.currentThread().interrupt(); }
        }
        if (interrupted) { Thread.currentThread().interrupt(); throw new InterruptedIOException("Recorder closed after interruption"); }
        if (closeFailure != null) throw new IOException(closeFailure);
    }

    private void writeSummary(boolean interrupted) throws IOException {
        try {
            JSONObject j = new JSONObject();
            synchronized (guard) {
                j.put("format", FORMAT).put("type", "summary").put("closed_ns", System.nanoTime())
                        .put("pid", pid).put("uid", uid).put("package", packageName)
                        .put("process_start_uptime_ms", processStartUptimeMs).put("process_start_elapsed_ms", processStartElapsedMs)
                        .put("bytes_submitted", bytesWritten).put("data_synced", synced)
                        .put("frame_worker_joined", !frames.isAlive()).put("writer_joined", !writer.isAlive())
                        .put("listeners_remaining", windows.size()).put("close_interrupted", interrupted)
                        .put("local_recorder_complete", closeFailure == null && !interrupted && synced)
                        .put("presentation_proof", false).put("all_owned_windows_proven", false)
                        .put("thermal_coverage", false).put("retired_owner_proof", false)
                        .put("physical_performance_acceptance", false).put("real_ime_acceptance", false)
                        .put("counts", jsonCounts(counts)).put("error_details_limit", MAX_ERRORS)
                        .put("errors", new JSONArray()).put("runs", new JSONArray());
                for (String error : errors) j.append("errors", error);
                for (Run r : runs) {
                    JSONObject row = new JSONObject().put("id", r.id).put("label", r.label).put("start_ns", r.startNs)
                            .put("end_ns", r.endNs == 0 ? JSONObject.NULL : r.endNs)
                            .put("cpu_start_ms", r.cpuStartMs).put("cpu_start_after_ns", r.cpuStartAfterNs)
                            .put("cpu_end_ms", r.endNs == 0 ? JSONObject.NULL : r.cpuEndMs)
                            .put("cpu_end_after_ns", r.endNs == 0 ? JSONObject.NULL : r.cpuEndAfterNs)
                            .put("counts", jsonCounts(r.counts));
                    j.append("runs", row);
                }
            }
            try (OwnedOutput receipt = exclusive(new File(directory, "summary.json"))) {
                receipt.write((j.toString() + "\n").getBytes(StandardCharsets.UTF_8)); receipt.sync();
            }
        } catch (JSONException e) { throw new IOException("Cannot serialize collector summary", e); }
    }
    private static JSONObject jsonCounts(long[] values) throws JSONException {
        JSONObject j = new JSONObject();
        for (Count c : Count.values()) j.put(c.name().toLowerCase(Locale.ROOT), values[c.ordinal()]);
        return j;
    }
    private static long losses(long[] c) {
        return c[Count.QUEUE_LOST_RECORDS.ordinal()] + c[Count.PLATFORM_REPORTS_DROPPED.ordinal()]
                + c[Count.FRAME_COPY_ERRORS.ordinal()] + c[Count.WRITE_LOST_RECORDS.ordinal()]
                + c[Count.FILE_CAP_LOST_RECORDS.ordinal()] + c[Count.SERIALIZATION_LOST_RECORDS.ordinal()];
    }
    /** Own the Os.open descriptor explicitly; Android stream wrappers need not own supplied FDs. */
    private static final class OwnedOutput extends OutputStream {
        final FileDescriptor fd;
        boolean closed;
        OwnedOutput(FileDescriptor fd) { this.fd = fd; }
        @Override public void write(int value) throws IOException { write(new byte[] { (byte) value }); }
        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            if (closed) throw new IOException("Recorder descriptor already closed");
            while (length > 0) try {
                int n = Os.write(fd, bytes, offset, length);
                if (n <= 0) throw new IOException("Recorder write made no progress");
                offset += n; length -= n;
            } catch (ErrnoException e) {
                if (e.errno != OsConstants.EINTR) throw new IOException("Recorder write failed", e);
            }
        }
        void sync() throws IOException {
            while (true) try { Os.fsync(fd); return; }
            catch (ErrnoException e) { if (e.errno != OsConstants.EINTR) throw new IOException("Recorder sync failed", e); }
        }
        @Override public void close() throws IOException {
            if (closed) return;
            closed = true;
            try { Os.close(fd); } catch (ErrnoException e) { throw new IOException("Recorder descriptor close failed", e); }
        }
    }
    private static OwnedOutput exclusive(File path) throws IOException {
        try {
            FileDescriptor fd = Os.open(path.getPath(), OsConstants.O_WRONLY | OsConstants.O_CREAT |
                    OsConstants.O_EXCL | OsConstants.O_NOFOLLOW | OsConstants.O_CLOEXEC, 0600);
            return new OwnedOutput(fd);
        } catch (ErrnoException e) { throw new IOException("Cannot create exclusive QA recorder file", e); }
    }
    private void notWorker() {
        if (Thread.currentThread() == writer || Thread.currentThread() == frames)
            throw new IllegalStateException("Do not wait for the recorder from its own worker");
    }
    private static void offMain() {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("Recorder operation must run off main");
    }
    private static void onMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Window attachment/removal must run on main");
    }
    private static void label(String label) {
        if (label == null || !LABEL.matcher(label).matches())
            throw new IllegalArgumentException("Use a bounded contract label, never UI content");
    }
    private static boolean await(CountDownLatch latch) {
        boolean interrupted = false;
        while (true) try { latch.await(); return interrupted; }
        catch (InterruptedException e) { interrupted = true; }
    }
    private static boolean join(Thread thread) {
        boolean interrupted = false;
        while (true) try { thread.join(); return interrupted; }
        catch (InterruptedException e) { interrupted = true; }
    }
}
