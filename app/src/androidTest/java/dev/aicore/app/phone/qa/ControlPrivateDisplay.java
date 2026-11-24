package dev.aicore.app.phone.qa;

import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.view.Display;

/** Adapted from the reviewed cloud-probe display; no accessibility UI service or global input. */
final class ControlPrivateDisplay implements AutoCloseable {
    static final String NAME_PREFIX = "Control App QA ";
    private static final String TRUST_PERMISSION = "android.permission.ADD_TRUSTED_DISPLAY";
    // Qualified against AOSP Android 16 DisplayManager/Display constants. The public create/getFlags
    // methods carry these platform test flag values without hidden member access.
    private static final int CREATE_TRUSTED = 1 << 10;
    private static final int CREATE_OWN_FOCUS = 1 << 14;
    private static final int CREATE_KEEP_PRIMARY_FOCUS = 1 << 16;
    private static final int DISPLAY_TRUSTED = 1 << 7;
    private static final int DISPLAY_OWN_FOCUS = 1 << 11;
    private static final int DISPLAY_KEEP_PRIMARY_FOCUS = 1 << 12;
    private static final int REQUIRED_DISPLAY_FLAGS =
            Display.FLAG_PRIVATE | DISPLAY_TRUSTED | DISPLAY_OWN_FOCUS | DISPLAY_KEEP_PRIMARY_FOCUS;
    private static final int CREATE_FLAGS = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            | CREATE_TRUSTED | CREATE_OWN_FOCUS | CREATE_KEEP_PRIMARY_FOCUS;
    private static final int HEIGHT = 720;

    private final Object readerLock = new Object();
    private VirtualDisplay virtualDisplay;
    private ImageReader reader;
    private HandlerThread readerThread;
    private int id = -1;
    private int flags;
    private int ownerUid = -1;
    private String name;
    private boolean ownerDiagnosticMatched;

    void open(Instrumentation instrumentation, Context target, String nonce, int width) {
        require(width == 320 || width == 480, "Unknown QA width");
        require(Build.VERSION.SDK_INT == 36, "Private own-focus flags are qualified for Android 16 source");
        require(target.getPackageManager().hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS),
                "Device does not support explicit Activity launches on secondary displays");
        require(ControlQaContract.APP_PACKAGE.equals(target.getPackageName())
                        && target.getApplicationInfo().uid == Process.myUid(),
                "Display creation must be attributed to the exact QA target UID");
        require(target.checkSelfPermission(TRUST_PERMISSION) == PackageManager.PERMISSION_DENIED,
                "QA target unexpectedly holds a persistent trusted display permission");
        name = NAME_PREFIX + nonce;
        DisplayManager manager = target.getSystemService(DisplayManager.class);
        require(manager != null, "DisplayManager unavailable");
        readerThread = new HandlerThread("control-app-qa-image-drain");
        readerThread.start();
        reader = ImageReader.newInstance(width, HEIGHT, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(source -> {
            synchronized (readerLock) {
                if (source == reader) {
                    try (Image ignored = source.acquireLatestImage()) {
                        // Drain only this display. This harness never captures or retains pixels.
                    }
                }
            }
        }, new Handler(readerThread.getLooper()));

        UiAutomation automation = instrumentation.getUiAutomation(
                UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES | UiAutomation.FLAG_DONT_USE_ACCESSIBILITY);
        require(automation != null, "Instrumentation test permission connection unavailable");
        try {
            automation.adoptShellPermissionIdentity(TRUST_PERMISSION);
            virtualDisplay = manager.createVirtualDisplay(name, width, HEIGHT, 160, reader.getSurface(), CREATE_FLAGS);
        } finally {
            automation.dropShellPermissionIdentity();
        }
        require(target.checkSelfPermission(TRUST_PERMISSION) == PackageManager.PERMISSION_DENIED,
                "Temporary trusted display permission did not return to its baseline");

        require(virtualDisplay != null, "Virtual display creation rejected");
        Display actual = virtualDisplay.getDisplay();
        require(actual != null, "Virtual display has no logical display");
        id = actual.getDisplayId();
        require(isOwned(actual), "Device did not retain private trusted own-focus and no-top-focus-steal flags");
        Display resolved = manager.getDisplay(id);
        String owner = ", owner " + target.getPackageName() + " (uid " + Process.myUid() + "),";
        require(isOwned(resolved), "QA target cannot resolve the owned display after dropping test permission");
        // Optional AOSP DisplayInfo corroboration only. OEM diagnostic formatting is not authoritative.
        ownerDiagnosticMatched = actual.toString().contains(owner) && resolved.toString().contains(owner);
        flags = actual.getFlags();
        ownerUid = Process.myUid();
    }

    boolean isOwned(Display display) {
        Display handle = virtualDisplay == null ? null : virtualDisplay.getDisplay();
        return matches(handle) && matches(display);
    }

    private boolean matches(Display display) {
        if (display == null || id <= Display.DEFAULT_DISPLAY || !display.isValid()
                || display.getDisplayId() != id || !name.equals(display.getName())) return false;
        int actual = display.getFlags();
        return (actual & REQUIRED_DISPLAY_FLAGS) == REQUIRED_DISPLAY_FLAGS && (actual & Display.FLAG_SECURE) == 0;
    }

    /** Failure-only observations, never an admission decision or a display-name receipt. */
    void appendHandleDiagnostics(Bundle receipt) {
        receipt.putInt("owned_display", id);
        receipt.putBoolean("qa_handle_read_complete", false);
        try {
            VirtualDisplay handle = virtualDisplay;
            receipt.putBoolean("qa_virtual_handle_present", handle != null);
            appendDisplayDiagnostics(receipt, "qa_handle", handle == null ? null : handle.getDisplay());
        } catch (Throwable ignored) {
            // An unavailable diagnostic must not replace the admission failure.
        }
    }

    void appendDisplayDiagnostics(Bundle receipt, String prefix, Display candidate) {
        receipt.putBoolean(prefix + "_read_complete", false);
        try {
            receipt.putBoolean(prefix + "_present", candidate != null);
            if (candidate != null) {
                receipt.putInt(prefix + "_id", candidate.getDisplayId());
                receipt.putBoolean(prefix + "_valid", candidate.isValid());
                receipt.putBoolean(prefix + "_id_match", id > Display.DEFAULT_DISPLAY && candidate.getDisplayId() == id);
                receipt.putBoolean(prefix + "_name_match", name != null && name.equals(candidate.getName()));
                int actual = candidate.getFlags();
                receipt.putBoolean(prefix + "_required_flags", (actual & REQUIRED_DISPLAY_FLAGS) == REQUIRED_DISPLAY_FLAGS);
                receipt.putBoolean(prefix + "_secure_flag", (actual & Display.FLAG_SECURE) != 0);
            }
            receipt.putBoolean(prefix + "_read_complete", true);
        } catch (Throwable ignored) {
            // Keep partial fields explicitly incomplete; never emit raw names or exception text.
        }
    }

    int id() { return id; }
    int flags() { return flags; }
    int ownerUid() { return ownerUid; }
    boolean ownerDiagnosticMatched() { return ownerDiagnosticMatched; }

    // After release the handle is gone. Never treat a recycled numeric display ID as our display.
    boolean idIsStillOwned(Display candidate) {
        return candidate != null && id > Display.DEFAULT_DISPLAY && candidate.getDisplayId() == id
                && name != null && name.equals(candidate.getName());
    }

    @Override public void close() throws InterruptedException {
        try {
            if (virtualDisplay != null) {
                virtualDisplay.release();
                virtualDisplay = null;
            }
        } finally {
            try {
                synchronized (readerLock) {
                    if (reader != null) {
                        ImageReader closing = reader;
                        reader = null;
                        try { closing.setOnImageAvailableListener(null, null); }
                        finally { closing.close(); }
                    }
                }
            } finally {
                if (readerThread != null) {
                    readerThread.quitSafely();
                    readerThread.join(1000);
                    require(!readerThread.isAlive(), "Owned display image reader did not stop");
                }
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
