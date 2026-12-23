package app.smallthingz.injector.awake;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.drawable.ColorDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

/**
 * Main-thread lease window with a public surface-taker path and plain-View fallback.
 * WindowManager owns registration/removal; failed cleanup remains owned until release succeeds.
 */
final class ScreenAwakeWindow {
    private static final String TAG = "InjectorAwakeWindow";
    private static final int HOLD_FLAGS = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;

    private final Context context;
    private final WindowManager manager;
    private final Handler main = new Handler(Looper.getMainLooper());
    // Retain the factory and both possible roots through release, including failed cleanup.
    // Never call factory.show(), dismiss(), cancel(), or use isShowing() for admission.
    private final Dialog factory;
    private final View primary;
    private View fallback;
    private boolean releasing;
    private boolean surfaceFailed;
    private boolean fallbackActive;
    private boolean terminalFailure;
    private SurfaceHolder currentHolder;
    private final Runnable installFallback = this::installPlainViewFallback;

    private final SurfaceHolder.Callback2 surfaceCallback = new SurfaceHolder.Callback2() {
        @Override public void surfaceCreated(SurfaceHolder holder) {
            if (releasing || surfaceFailed) return;
            currentHolder = holder;
            drawTransparent(holder);
        }
        @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            // Window layout owns geometry/format. Redraw requests own subsequent rendering.
        }
        @Override public void surfaceDestroyed(SurfaceHolder holder) {
            if (currentHolder == holder) currentHolder = null;
            // Framework-owned surface: never release it. A later creation can redraw it.
        }
        @Override public void surfaceRedrawNeeded(SurfaceHolder holder) { drawTransparent(holder); }
        // Callback2's default async method invokes this redraw then drawingFinished exactly once.
        // Draw failures are contained below, so failure cannot strand that completion callback.
    };

    ScreenAwakeWindow(Context service) {
        Display display = service.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        Context displayContext = service.createDisplayContext(display);
        if (Build.VERSION.SDK_INT >= 30) {
            displayContext = displayContext.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
        }
        context = displayContext;
        manager = context.getSystemService(WindowManager.class);
        Dialog preparedFactory;
        View preparedRoot;
        try {
            preparedFactory = new Dialog(context, android.R.style.Theme_Material_Light_NoActionBar);
            Window window = preparedFactory.getWindow();
            if (window == null) throw new IllegalStateException("No screen-awake Window available.");
            window.setWindowManager(manager, null, "injector Caffeine", false);
            window.requestFeature(Window.FEATURE_NO_TITLE);
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setElevation(0f);
            window.setFlags(HOLD_FLAGS, -1);
            window.setAttributes(parameters());
            window.takeSurface(surfaceCallback);
            preparedRoot = window.getDecorView();
            preparedRoot.setElevation(0f);
            preparedRoot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            // Decor installation reads theme defaults. Keep its Window coherent with independently
            // supplied root params; the unused Dialog attribute callback does not update this root.
            window.setAttributes(parameters());
        } catch (RuntimeException | LinkageError | OutOfMemoryError failure) {
            // Nothing has been added yet. Unsupported factory/takeSurface/setup must not prevent
            // the old plain-View lease path. Revoke callbacks on any abandoned partial factory.
            surfaceFailed = true;
            preparedFactory = null;
            preparedRoot = plainView();
            Log.w(TAG, "Taken-surface setup failed; using the original plain-view window.", failure);
        }
        factory = preparedFactory;
        primary = preparedRoot;
    }

    private View plainView() {
        View view = new View(context);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    private static WindowManager.LayoutParams parameters() {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                HOLD_FLAGS, PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.alpha = 0f;
        params.setTitle("injector Caffeine");
        return params;
    }

    void attach() {
        if (releasing) throw new IllegalStateException("Screen-awake window was released.");
        // Deliberately outside the setup fallback: permission/token/add failures propagate once.
        manager.addView(primary, parameters());
    }

    // Admission still means synchronous registration, not first-buffer or OEM hold readiness.
    // The sole extension is fail-closed reporting after an unrecoverable asynchronous draw failure:
    // the unchanged service monitor observes hold_lost and uses its existing cleanup path.
    boolean isRegistered() {
        // A failed decor retained only for cleanup must never mask loss of the active fallback.
        return !terminalFailure && (fallbackActive
                ? fallback != null && fallback.getParent() != null : primary.getParent() != null);
    }

    private void drawTransparent(SurfaceHolder holder) {
        if (releasing || surfaceFailed || currentHolder != holder || holder == null) return;
        Canvas canvas = null;
        Throwable failure = null;
        try {
            canvas = holder.lockCanvas(); // Software only; never lockHardwareCanvas().
            if (canvas == null) throw new IllegalStateException("Screen-awake surface could not be locked.");
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
        } catch (RuntimeException | OutOfMemoryError error) {
            failure = error;
        } finally {
            if (canvas != null) {
                try { holder.unlockCanvasAndPost(canvas); }
                catch (RuntimeException | OutOfMemoryError error) {
                    if (failure == null) failure = error;
                    else if (failure != error) failure.addSuppressed(error);
                }
            }
        }
        if (failure != null) {
            surfaceFailed = true; // One fallback attempt; no retries or drawing loop.
            currentHolder = null;
            Log.w(TAG, "Taken surface draw failed; scheduling plain-view fallback.", failure);
            // Never mutate WindowManager roots reentrantly inside ViewRootImpl's surface callback.
            if (!main.post(installFallback)) {
                terminalFailure = true;
                Log.e(TAG, "Unable to schedule fallback; retained roots require lease cleanup.");
            }
        }
    }

    private void installPlainViewFallback() {
        if (releasing || !surfaceFailed) return;
        try {
            fallback = plainView();
            manager.addView(fallback, parameters());
            if (fallback.getParent() == null) throw new IllegalStateException("Fallback window was not registered.");
            fallbackActive = true;
        } catch (RuntimeException | OutOfMemoryError failure) {
            terminalFailure = true;
            // Even a partially added fallback remains referenced. The service's existing hold_lost
            // monitor releases both roots; failure here must not escape onto the main Looper.
            Log.e(TAG, "Plain-view fallback failed; retained roots require lease cleanup.", failure);
            return;
        }
        // Make-before-break at the same registration boundary used by the existing plain View.
        // This does not promise first-frame readiness or uninterrupted OEM display eligibility.
        try { removeIfRegistered(primary); }
        catch (RuntimeException | OutOfMemoryError failure) {
            // The fallback is registered. Keep the old root owned so release() can retry cleanup.
            Log.w(TAG, "Fallback registered; taken-surface root cleanup remains pending.", failure);
        }
    }

    private void removeIfRegistered(View root) {
        if (root != null && root.getParent() != null) manager.removeViewImmediate(root);
    }

    void release() {
        releasing = true; // Revokes queued fallback and all late surface callbacks before removal.
        currentHolder = null;
        main.removeCallbacks(installFallback);
        RuntimeException failure = null;
        try { removeIfRegistered(primary); }
        catch (RuntimeException error) { failure = error; }
        try { removeIfRegistered(fallback); }
        catch (RuntimeException error) {
            if (failure == null) failure = error;
            else if (failure != error) failure.addSuppressed(error);
        }
        // Never forget a still-attached root on failure. Repeated release retries actual parents.
        // Propagation stays synchronous, preserving the service's existing quarantine behavior.
        if (failure != null) throw failure;
    }
}
