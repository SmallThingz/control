package smallthingz.ui.cloudqa;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class CloudDisplayProbeTest {
    @Test public void ownWindowRendersAndOneLocalActionChangesItsState() throws Exception {
        var instrumentation = (CloudIsolatedRunner) InstrumentationRegistry.getInstrumentation();
        Activity activity = instrumentation.startActivitySync(new Intent().setClassName(
                instrumentation.getContext().getPackageName(),
                "smallthingz.ui.components.NativeMenuAccessibilityTestActivity"));
        Button[] button = new Button[1];
        CountDownLatch rendered = new CountDownLatch(1);
        Bitmap bitmap = null;
        boolean captureCompleted = false;
        try {
            instrumentation.runOnMainSync(() -> {
                instrumentation.assertAdmission(activity);
                FrameLayout root = new FrameLayout(activity);
                root.setBackgroundColor(Color.MAGENTA);
                root.setForceDarkAllowed(false);
                button[0] = new Button(activity);
                button[0].setText("Before");
                button[0].setOnClickListener(v -> button[0].setText("After"));
                root.addView(button[0], new FrameLayout.LayoutParams(240, 80));
                activity.setContentView(root);
                root.getViewTreeObserver().registerFrameCommitCallback(rendered::countDown);
                root.invalidate();
            });
            instrumentation.waitForIdleSync();
            assertTrue("Owned window did not commit a rendered frame", rendered.await(5, TimeUnit.SECONDS));
            View decor = activity.getWindow().getDecorView();
            bitmap = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
            Bitmap capture = bitmap;
            CountDownLatch captured = new CountDownLatch(1);
            int[] status = {-1};
            instrumentation.runOnMainSync(() -> PixelCopy.request(activity.getWindow(), capture,
                    result -> { status[0] = result; captured.countDown(); }, new Handler(Looper.getMainLooper())));
            assertTrue(captured.await(5, TimeUnit.SECONDS));
            captureCompleted = true;
            assertEquals(PixelCopy.SUCCESS, status[0]);
            int magenta = 0;
            for (int y = 0; y < bitmap.getHeight(); y += 4) {
                for (int x = 0; x < bitmap.getWidth(); x += 4) {
                    if (bitmap.getPixel(x, y) == Color.MAGENTA) magenta++;
                }
            }
            assertTrue("Owned window did not render its distinctive surface", magenta > 1000);
            // Retain metadata only; this new probe does not save an image or read another window.
            android.os.Bundle receipt = new android.os.Bundle();
            receipt.putInt("owned_magenta_samples", magenta);
            receipt.putInt("owned_capture_width", bitmap.getWidth());
            receipt.putInt("owned_capture_height", bitmap.getHeight());
            instrumentation.sendStatus(0, receipt);
            instrumentation.phase("own_frame_verified", null);
            instrumentation.runOnMainSync(() -> {
                instrumentation.assertAdmission(activity);
                assertTrue(activity.hasWindowFocus());
                assertEquals("Before", button[0].getText().toString());
                assertTrue(button[0].performClick());
                assertEquals("After", button[0].getText().toString());
            });
            instrumentation.phase("own_local_click_verified", null);
        } finally {
            // A timed-out PixelCopy may still own its destination; process cleanup reclaims it.
            if (bitmap != null && captureCompleted) bitmap.recycle();
            instrumentation.runOnMainSync(activity::finish);
        }
    }
}
