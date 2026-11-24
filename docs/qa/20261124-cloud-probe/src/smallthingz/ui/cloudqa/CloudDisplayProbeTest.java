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
import java.io.FileOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class CloudDisplayProbeTest {
    @Test public void ownWindowRendersAndOneLocalActionChangesItsState() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Activity activity = instrumentation.startActivitySync(new Intent().setClassName(
                instrumentation.getContext().getPackageName(),
                "smallthingz.ui.components.NativeMenuAccessibilityTestActivity"));
        Button[] button = new Button[1];
        CountDownLatch rendered = new CountDownLatch(1);
        try {
            instrumentation.runOnMainSync(() -> {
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
            Bitmap bitmap = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
            CountDownLatch captured = new CountDownLatch(1);
            int[] status = {-1};
            instrumentation.runOnMainSync(() -> PixelCopy.request(activity.getWindow(), bitmap,
                    result -> { status[0] = result; captured.countDown(); }, new Handler(Looper.getMainLooper())));
            assertTrue(captured.await(5, TimeUnit.SECONDS));
            assertEquals(PixelCopy.SUCCESS, status[0]);
            int magenta = 0;
            for (int y = 0; y < bitmap.getHeight(); y += 4) {
                for (int x = 0; x < bitmap.getWidth(); x += 4) {
                    if (bitmap.getPixel(x, y) == Color.MAGENTA) magenta++;
                }
            }
            assertTrue("Owned window did not render its distinctive surface", magenta > 1000);
            try (FileOutputStream out = activity.openFileOutput("cloud-display-probe.png", 0)) {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
            }
            bitmap.recycle();
            instrumentation.runOnMainSync(() -> {
                assertTrue(activity.hasWindowFocus());
                assertEquals("Before", button[0].getText().toString());
                assertTrue(button[0].performClick());
                assertEquals("After", button[0].getText().toString());
            });
        } finally {
            instrumentation.runOnMainSync(activity::finish);
        }
    }
}
