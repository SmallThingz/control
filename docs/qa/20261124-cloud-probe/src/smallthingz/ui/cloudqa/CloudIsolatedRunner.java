package smallthingz.ui.cloudqa;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.UiAutomation;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.WindowManager;
import androidx.test.runner.AndroidJUnitRunner;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Disposable test-only launcher: no global key, touch or screenshot injection. */
public final class CloudIsolatedRunner extends AndroidJUnitRunner {
    private final PrivateFocusDisplay display = new PrivateFocusDisplay();
    private final List<Activity> owned = new CopyOnWriteArrayList<>();
    private boolean opened;
    private boolean finished;
    private boolean poisoned;

    @Override public void onCreate(Bundle arguments) {
        String selection = arguments == null ? null : arguments.getString("class");
        String wrappers = "smallthingz.ui.common.CredentialFieldGroupIntegrationTest,"
                + "smallthingz.ui.components.ReverbLabeledSegmentedSelectorIntegrationTest";
        if (!"smallthingz.ui.cloudqa.CloudDisplayProbeTest".equals(selection)
                && !wrappers.equals(selection)) {
            throw new IllegalArgumentException("This fixture requires the exact reviewed test selection");
        }
        super.onCreate(arguments);
    }

    @Override public UiAutomation getUiAutomation() {
        return super.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
                | UiAutomation.FLAG_DONT_USE_ACCESSIBILITY);
    }

    @Override public void callActivityOnCreate(Activity activity, Bundle state) {
        if ("smallthingz.ui.cloudqa".equals(activity.getPackageName())
                && "smallthingz.ui.components.NativeMenuAccessibilityTestActivity".equals(activity.getClass().getName())) {
            owned.add(activity);
        }
        super.callActivityOnCreate(activity, state);
    }

    @Override public Activity startActivitySync(Intent original) {
        if (poisoned) throw new IllegalStateException("An earlier isolation failure prevents further launches");
        if (original.getComponent() == null
                || !getContext().getPackageName().equals(original.getComponent().getPackageName())
                || !"smallthingz.ui.components.NativeMenuAccessibilityTestActivity"
                    .equals(original.getComponent().getClassName())) {
            throw new IllegalStateException("Only the owned library fixture may be launched");
        }
        if (!opened) {
            try {
                display.open(this, getTargetContext(), Long.toString(SystemClock.elapsedRealtime()), 320);
            } catch (Throwable failure) {
                poisoned = true;
                try { display.close(); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
                throw new IllegalStateException("Private display allocation failed", failure);
            }
            opened = true;
            Bundle receipt = new Bundle();
            receipt.putInt("owned_display", display.id());
            receipt.putInt("owned_display_flags", display.flags());
            receipt.putInt("owned_uid", display.ownerUid());
            sendStatus(0, receipt);
        }
        Intent intent = new Intent(original).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_MULTIPLE_TASK | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        ActivityManager manager = getTargetContext().getSystemService(ActivityManager.class);
        if (manager == null || !manager.isActivityStartAllowedOnDisplay(getTargetContext(), display.id(), intent)) {
            poisoned = true;
            throw new IllegalStateException("Fixture launch is not admitted to its private display");
        }
        try {
            Activity activity = super.startActivitySync(intent,
                    ActivityOptions.makeBasic().setLaunchDisplayId(display.id()).toBundle());
            boolean[] valid = {false};
            runOnMainSync(() -> {
                valid[0] = display.isOwned(activity.getDisplay());
                if (valid[0]) {
                    // View focus and local synthetic keys only; system IME is excluded.
                    activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
                    activity.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
                }
            });
            if (!valid[0]) throw new IllegalStateException("Fixture launched outside the owned display");
            long deadline = SystemClock.uptimeMillis() + 5000;
            boolean[] ready = {false};
            while (!ready[0] && SystemClock.uptimeMillis() < deadline) {
                waitForIdleSync();
                runOnMainSync(() -> ready[0] = display.isOwned(activity.getDisplay())
                        && activity.hasWindowFocus() && activity.getWindow().getDecorView().isShown());
                if (!ready[0]) SystemClock.sleep(20);
            }
            if (!ready[0]) throw new IllegalStateException("Owned fixture did not acquire its private focus");
            return activity;
        } catch (Throwable failure) {
            poisoned = true;
            try { finishOwnedActivities(); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            try { display.close(); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            throw new IllegalStateException("Owned fixture launch failed", failure);
        }
    }

    private void finishOwnedActivities() {
        runOnMainSync(() -> {
            for (Activity activity : owned) {
                if (!activity.isDestroyed()) activity.finishAndRemoveTask();
            }
        });
    }

    @Override public void finish(int resultCode, Bundle results) {
        if (finished) return;
        finished = true;
        Bundle receipt = results == null ? new Bundle() : results;
        try {
            try {
                finishOwnedActivities();
                waitForIdleSync();
            } finally {
                display.close();
            }
            int id = display.id();
            long deadline = SystemClock.uptimeMillis() + 3000;
            DisplayManager manager = getTargetContext().getSystemService(DisplayManager.class);
            while (opened && manager.getDisplay(id) != null && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(20);
            }
            boolean removed = !opened || manager.getDisplay(id) == null;
            receipt.putBoolean("owned_display_released", removed);
            receipt.putInt("owned_activities", owned.size());
            if (!removed) throw new IllegalStateException("Owned display still present after release");
        } catch (Throwable error) {
            receipt.putString("owned_cleanup_error", error.toString());
            resultCode = 0;
        }
        super.finish(resultCode, receipt);
    }
}
