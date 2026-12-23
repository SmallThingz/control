package dev.aicore.app.phone;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Actual Android preference/store migration and recovery reads. No listener or account calls. */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 36)
public final class CloudflareModeStoreHostTest {
    private Context context;
    private SharedPreferences preferences;
    private File pending;
    private boolean createdPending;

    @Before public void setUp() {
        context = RuntimeEnvironment.getApplication();
        preferences = context.createDeviceProtectedStorageContext()
            .getSharedPreferences("control.tunnel", Context.MODE_PRIVATE);
        assertTrue(preferences.edit().clear().commit());
        pending = ControlImportKt.pendingSettingsImport(context);
        assertFalse("Fresh fixture must not own an existing transaction", pending.exists());
    }

    @After public void tearDown() throws Exception {
        if (createdPending && pending.exists()) {
            Files.deleteIfExists(new File(pending, "rollback").toPath());
            Files.deleteIfExists(new File(pending, "original.json").toPath());
            Files.delete(pending.toPath());
        }
        if (preferences != null) assertTrue(preferences.edit().clear().commit());
    }

    @Test public void legacyAndMalformedPreferencesNeverSelectTemporaryMode() {
        TunnelConfigStore store = new TunnelConfigStore(context);
        assertEquals(CloudflareConnectionMode.NAMED, store.cloudflareMode());
        assertTrue(preferences.edit().putString("cloudflareMode", "QUICK").commit());
        assertEquals(CloudflareConnectionMode.QUICK, store.cloudflareMode());
        assertTrue(preferences.edit().putString("cloudflareMode", "quick").commit());
        assertEquals(CloudflareConnectionMode.NAMED, store.cloudflareMode());
        assertTrue(preferences.edit().putInt("cloudflareMode", 1).commit());
        assertEquals(CloudflareConnectionMode.NAMED, store.cloudflareMode());
    }

    @Test public void unfinishedTransactionReadsOriginalModeUntilRetired() throws Exception {
        assertTrue(preferences.edit().putString("cloudflareMode", "QUICK").commit());
        assertTrue(pending.mkdir());
        createdPending = true;
        Files.writeString(new File(pending, "original.json").toPath(),
            "{\"cloudflareMode\":\"NAMED\"}", StandardCharsets.UTF_8);
        Files.write(new File(pending, "rollback").toPath(), new byte[] {1});
        TunnelConfigStore store = new TunnelConfigStore(context);
        assertEquals(CloudflareConnectionMode.NAMED, store.cloudflareMode());
        Files.delete(new File(pending, "rollback").toPath());
        assertEquals(CloudflareConnectionMode.QUICK, store.cloudflareMode());
    }

    @Test public void legacyRecoverySnapshotDoesNotReadPartiallyAppliedQuickMode() throws Exception {
        assertTrue(preferences.edit().putString("cloudflareMode", "QUICK").commit());
        assertTrue(pending.mkdir());
        createdPending = true;
        Files.writeString(new File(pending, "original.json").toPath(), "{}", StandardCharsets.UTF_8);
        Files.write(new File(pending, "rollback").toPath(), new byte[] {1});
        assertEquals(CloudflareConnectionMode.NAMED, new TunnelConfigStore(context).cloudflareMode());
    }
}
