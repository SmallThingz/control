package dev.aicore.app.phone;

import android.app.Application;
import java.io.File;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, shadows = ControlUnifiedImportHostTest.StoppedBridge.class)
public class ControlUnifiedRestartPhaseHostTest {
    @Test public void runPhase() throws Exception {
        String phase = System.getProperty("control.fixture.phase");
        if (!"stage".equals(phase) && !"activate".equals(phase)) throw new IllegalArgumentException("phase");
        File root = new File(System.getProperty("control.fixture.root")).getCanonicalFile();
        File test = new File(".tmp/import-verification").getCanonicalFile();
        if (!root.toPath().startsWith(test.toPath()) || !root.isDirectory() || root.equals(test))
            throw new IllegalArgumentException("fixture directory");
        if ("stage".equals(phase) && root.list().length != 0) throw new IllegalStateException("fixture not empty");
        new ControlUnifiedImportTest().runRestartPhase(root, System.getProperty("control.fixture.apps"), "activate".equals(phase));
    }
}
