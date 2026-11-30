package app.smallthingz.mcp.provider;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteDatabase;
import android.os.Binder;
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

public class ProviderPendingOfferTest extends ProviderTestFixture {
    private final McpTool read = McpTool.action("read", "Read notes", "1", McpInputs.none(),
            (call, args) -> McpTool.text("ok"));
    private final McpTool edit = McpTool.action("edit", "Edit notes", "1", McpInputs.none(),
            (call, args) -> McpTool.text("ok"));

    private Grants.Pending current(Grants.Pending p) {
        return grants.current(p.token, p.activity, app);
    }

    @Test public void offerExpiresAtTenMinutesWithoutChangingDurableGrantOrWatermark() throws Exception {
        String service = "notes";
        approve(service, caller, read);
        grants.revoke(service, caller, 1L);
        approve(service, caller, read);
        Grants.Pending offer = issue(service, caller, List.of(read, edit));
        assertEquals(3, offer.revision);
        ShadowSystemClock.advanceBy(Duration.ofMillis(599999));
        assertSame(offer, current(offer));
        ShadowSystemClock.advanceBy(Duration.ofMillis(1));
        // Attempt Allow first, without reopening the activity to prune stale offers.
        assertThrows(SecurityException.class, () -> grants.approve(offer, List.of(edit.name), app));
        assertThrows(SecurityException.class, () -> current(offer));

        forgetProcess();
        grants = Grants.get(app);
        Grants.State saved = grants.read(service, caller);
        assertEquals(3, saved.issued);
        assertEquals(1, saved.watermark);
        assertEquals(2, saved.approved);
        assertTrue(saved.permits(read));
        assertFalse(saved.permits(edit));
        Grants.Pending fresh = issue(service, caller, List.of(edit));
        assertEquals(4, fresh.revision);
        grants.revoke(service, caller, 1L);
        grants.approve(fresh, List.of(edit.name), app);
        assertTrue(grants.read(service, caller).permits(edit));
    }

    private static Reply requestConsent(IAndroidMcpProvider node, McpCaller who) throws Exception {
        ShadowBinder.setCallingUid(who.uid);
        Reply reply = new Reply();
        node.requestConsent(reply);
        reply.await();
        return reply;
    }

    private Grants.Pending offered(Reply reply) {
        assertEquals(0, reply.status);
        assertNotNull(reply.consent);
        Intent intent = shadowOf(reply.consent).getSavedIntent();
        return grants.current(intent.getStringExtra(McpProviderService.TOKEN),
                McpConsentActivity.class.getName(), app);
    }

    @Test public void processCapKeepsAllLiveOffersAndReusesOnlyAReleasedSlot() throws Exception {
        McpCaller second = installCaller("example.second", 17232);
        ComponentName component = new ComponentName(app, ProviderGrantTest.Notes.class);
        String service = component.flattenToString();
        PackageManager pm = app.getPackageManager();
        ServiceInfo info = shadowOf(pm).addServiceIfNotPresent(component);
        info.processName = pm.getActivityInfo(new ComponentName(app, McpConsentActivity.class), 0).processName;
        shadowOf(pm).addOrUpdateService(info);
        ServiceController<ProviderGrantTest.Notes> owner = Robolectric.buildService(ProviderGrantTest.Notes.class).create();
        int previousUid = Binder.getCallingUid();
        try {
            IAndroidMcpProvider node = IAndroidMcpProvider.Stub.asInterface(
                    owner.get().onBind(new Intent(McpProviderService.ACTION)));
            Grants.Pending oldest = offered(requestConsent(node, caller));
            ShadowSystemClock.advanceBy(Duration.ofMillis(1));
            List<Grants.Pending> others = new ArrayList<>();
            for (int i = 0; i < 63; i++) {
                others.add(issue("service-" + (i / 2), (i % 2 == 0) ? caller : second, List.of(read)));
            }

            Reply full = requestConsent(node, second);
            assertEquals(3, full.status);
            assertNull(full.message);
            assertNull(full.consent);
            assertEquals(0, grants.read(service, second).issued);
            assertSame(oldest, current(oldest));
            for (Grants.Pending live : others) assertSame(live, current(live));

            Grants.Pending replaced = others.get(0);
            Grants.Pending next = issue(replaced.service, replaced.caller, List.of(edit));
            assertEquals(replaced.revision + 1, next.revision);
            assertThrows(SecurityException.class, () -> current(replaced));
            others.set(0, next);
            // Only the first offer has reached age 600000. Issuance itself must reclaim it.
            ShadowSystemClock.advanceBy(Duration.ofMillis(599999));
            Grants.Pending admitted = offered(requestConsent(node, second));
            assertEquals(1, admitted.revision);
            assertThrows(SecurityException.class, () -> current(oldest));
            assertEquals(oldest.revision, grants.read(service, caller).issued);
            for (Grants.Pending live : others) assertSame(live, current(live));
        } finally {
            ShadowBinder.setCallingUid(previousUid);
            owner.destroy();
        }
    }

    @Test public void failedReplacementCommitPreservesOriginalLiveOffer() throws Exception {
        Grants.Pending original = issue("notes", caller, List.of(read));
        SQLiteDatabase db = grants.getWritableDatabase();
        db.setForeignKeyConstraintsEnabled(true);
        db.execSQL("CREATE TABLE valid_revision (id INTEGER PRIMARY KEY)");
        db.execSQL("CREATE TABLE checked_revision (id INTEGER REFERENCES valid_revision(id) DEFERRABLE INITIALLY DEFERRED)");
        db.execSQL("CREATE TRIGGER fail_replacement AFTER INSERT ON grants BEGIN INSERT INTO checked_revision VALUES(2); END");

        assertThrows(SQLiteConstraintException.class, () -> issue("notes", caller, List.of(edit)));
        assertSame(original, current(original));
        assertEquals(original.revision, grants.read("notes", caller).issued);
        grants.getWritableDatabase().execSQL("DROP TRIGGER fail_replacement");
        grants.approve(original, List.of(read.name), app);
        assertTrue(grants.read("notes", caller).permits(read));
        assertFalse(grants.read("notes", caller).permits(edit));
    }
}
