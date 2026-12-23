package app.smallthingz.mcp.provider;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageInfo;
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

    @Test public void unansweredRequestAndSelectedApprovalSurviveYearsAndStoreReopen() throws Exception {
        String service = initialize(ProviderGrantTest.Notes.class, List.of(read, edit));
        Grants.Pending original = issue(service, caller, List.of(read, edit));
        ShadowSystemClock.advanceBy(Duration.ofDays(3650));
        reopenStore();
        initialize(ProviderGrantTest.Notes.class, List.of(read, edit));
        assertFalse(grants.read(service, caller).active(List.of(read, edit)));
        assertTrue(grants.approvedClients(service).isEmpty());
        assertSameOffer(original, current(original));
        assertSameOffer(original, issue(service, caller, List.of(edit, read)));
        grants.approve(current(original), List.of(read.name), app);

        ShadowSystemClock.advanceBy(Duration.ofDays(3650));
        reopenStore();
        initialize(ProviderGrantTest.Notes.class, List.of(read, edit));
        Grants.State saved = grants.read(service, caller);
        assertEquals(original.revision, saved.issued);
        assertEquals(original.revision, saved.approved);
        assertEquals(0, saved.watermark);
        assertTrue(saved.permits(read));
        assertFalse(saved.permits(edit));
        McpApproval row = grants.approvedClients(service).get(0);
        assertEquals(caller.key(), row.installationKey);
        assertEquals(List.of(read.name), row.scopeNames);
        assertThrows(SecurityException.class, () -> current(original));
    }

    @Test public void changedToolRevisionRequiresNewDecisionAndOldWithdrawalCannotRemoveIt() throws Exception {
        String service = initialize(ProviderGrantTest.Notes.class, List.of(read));
        approve(service, caller, read);
        Grants.Pending original = issue(service, caller, List.of(read));
        reopenStore();
        McpTool updated = McpTool.action(read.name, read.scope, "2", McpInputs.none(),
                (call, args) -> McpTool.text("ok"));
        initialize(ProviderGrantTest.Notes.class, List.of(updated));
        assertFalse(grants.read(service, caller).permits(updated));
        assertThrows(SecurityException.class, () -> current(original));
        assertThrows(SecurityException.class, () -> grants.approve(original, List.of(read.name), app));
        Grants.Pending next = issue(service, caller, List.of(updated));
        assertEquals(original.revision + 1, next.revision);
        grants.cancel(original);
        assertSameOffer(next, current(next));
        grants.cancel(next);
        reopenStore();
        initialize(ProviderGrantTest.Notes.class, List.of(updated));
        assertThrows(SecurityException.class, () -> current(next));
        assertFalse(grants.read(service, caller).permits(updated));
    }

    @Test public void restoringCatalogCannotReviveOfferRejectedForToolChange() throws Exception {
        List<McpTool> catalog = List.of(read, edit);
        String service = initialize(ProviderGrantTest.Notes.class, catalog);
        Grants.Pending approved = issue(service, caller, catalog);
        grants.approve(approved, List.of(read.name), app);
        Grants.Pending unanswered = issue(service, caller, catalog);

        reopenStore();
        McpTool changedRead = McpTool.action(read.name, read.scope, "2", McpInputs.none(),
                (call, args) -> McpTool.text("ok"));
        initialize(ProviderGrantTest.Notes.class, List.of(changedRead, edit));
        assertFalse(grants.read(service, caller).permits(changedRead));
        assertThrows(SecurityException.class, () -> current(unanswered));

        reopenStore();
        initialize(ProviderGrantTest.Notes.class, catalog);
        assertThrows(SecurityException.class, () -> grants.approve(unanswered, List.of(edit.name), app));
        Grants.State restored = grants.read(service, caller);
        assertEquals(approved.revision, restored.approved);
        assertTrue(restored.permits(read));
        assertFalse(restored.permits(edit));

        Grants.Pending fresh = issue(service, caller, catalog);
        assertEquals(unanswered.revision + 1, fresh.revision);
        grants.approve(current(fresh), List.of(edit.name), app);
        assertTrue(grants.read(service, caller).permits(edit));
    }

    @Test public void reinstallCannotResumeOldOfferOrInheritApproval() throws Exception {
        String service = initialize(ProviderGrantTest.Notes.class, List.of(read));
        approve(service, caller, read);
        Grants.Pending original = issue(service, caller, List.of(read));
        PackageManager pm = app.getPackageManager();
        PackageInfo pkg = pm.getPackageInfo(caller.packageName, PackageManager.GET_SIGNING_CERTIFICATES);
        shadowOf(pm).removePackage(caller.packageName);
        pkg.firstInstallTime = caller.firstInstallTime + 1;
        shadowOf(pm).installPackage(pkg);
        shadowOf(pm).setPackagesForUid(caller.uid, caller.packageName);
        reopenStore();
        initialize(ProviderGrantTest.Notes.class, List.of(read));
        McpCaller reinstalled = McpCaller.resolve(app, caller.uid);
        assertNotEquals(caller.key(), reinstalled.key());
        assertEquals(caller.signerSha256, reinstalled.signerSha256);
        assertThrows(SecurityException.class, () -> current(original));
        assertThrows(SecurityException.class, () -> grants.approve(original, List.of(read.name), app));
        assertFalse(grants.read(service, reinstalled).permits(read));
        Grants.Pending fresh = issue(service, reinstalled, List.of(read));
        assertEquals(1, fresh.revision);
        assertFalse(grants.read(service, reinstalled).permits(read));
        grants.approve(current(fresh), List.of(read.name), app);
        assertTrue(grants.read(service, reinstalled).permits(read));
    }

    private static Reply requestConsent(IAndroidMcpProvider node, McpCaller who) throws Exception {
        ShadowBinder.setCallingUid(who.uid);
        Reply reply = new Reply();
        node.requestConsent(reply);
        reply.await();
        return reply;
    }

    private ComponentName consentProvider() throws PackageManager.NameNotFoundException {
        ComponentName component = new ComponentName(app, ProviderGrantTest.Notes.class);
        PackageManager pm = app.getPackageManager();
        ServiceInfo info = shadowOf(pm).addServiceIfNotPresent(component);
        info.processName = pm.getActivityInfo(new ComponentName(app, McpConsentActivity.class), 0).processName;
        shadowOf(pm).addOrUpdateService(info);
        return component;
    }

    @Test public void fullStoreKeepsAllOffersAcrossYearsAndAdmitsNewCallerOnlyAfterWithdrawal() throws Exception {
        McpCaller second = installCaller("example.second", 17232);
        String service = consentProvider().flattenToString();
        Grants.Pending first = issue(service, caller, List.of(read));
        List<Grants.Pending> others = new ArrayList<>();
        for (int i = 0; i < 63; i++) {
            others.add(issue("service-" + (i / 2), (i % 2 == 0) ? caller : second, List.of(read)));
        }

        ShadowSystemClock.advanceBy(Duration.ofDays(3650));
        reopenStore();
        ServiceController<ProviderGrantTest.Notes> owner = Robolectric.buildService(ProviderGrantTest.Notes.class).create();
        int previousUid = Binder.getCallingUid();
        try {
            IAndroidMcpProvider node = IAndroidMcpProvider.Stub.asInterface(
                    owner.get().onBind(new Intent(McpProviderService.ACTION)));
            Reply full = requestConsent(node, second);
            assertEquals(3, full.status);
            assertNull(full.message);
            assertNull(full.consent);
            assertEquals(0, grants.read(service, second).issued);
            Reply same = requestConsent(node, caller);
            assertEquals(0, same.status);
            assertNotNull(same.consent);
            assertEquals(consentIntent(first).getData(), shadowOf(same.consent).getSavedIntent().getData());
            int flags = shadowOf(same.consent).getFlags();
            assertTrue((flags & PendingIntent.FLAG_IMMUTABLE) != 0);
            assertEquals(0, flags & PendingIntent.FLAG_ONE_SHOT);
            assertSameOffer(first, current(first));
            for (Grants.Pending p : others) {
                assertSameOffer(p, issue(p.service, p.caller, List.of(read)));
            }

            Grants.Pending replaced = others.get(0);
            Grants.Pending next = issue(replaced.service, replaced.caller, List.of(edit));
            assertEquals(replaced.revision + 1, next.revision);
            assertEquals(3, requestConsent(node, second).status);
            grants.cancel(next);
            Reply admitted = requestConsent(node, second);
            assertEquals(0, admitted.status);
            assertNotNull(admitted.consent);
            assertEquals(1, grants.read(service, second).issued);
            assertFalse(grants.read(service, second).permits(read));
            assertSameOffer(first, current(first));
        } finally {
            ShadowBinder.setCallingUid(previousUid);
            owner.destroy();
        }
    }

    @Test public void failedFirstOfferCannotDeliverConsentOrAdvanceRevision() throws Exception {
        String service = consentProvider().flattenToString();
        ServiceController<ProviderGrantTest.Notes> owner = Robolectric.buildService(ProviderGrantTest.Notes.class).create();
        int previousUid = Binder.getCallingUid();
        try {
            IAndroidMcpProvider node = IAndroidMcpProvider.Stub.asInterface(
                    owner.get().onBind(new Intent(McpProviderService.ACTION)));
            grants.getWritableDatabase().execSQL("CREATE TRIGGER reject_offer BEFORE INSERT ON pending_consent "
                    + "BEGIN SELECT RAISE(ABORT, 'pending write failed'); END");
            Reply rejected = requestConsent(node, caller);
            assertEquals(3, rejected.status);
            assertNull(rejected.message);
            assertNull(rejected.consent);
        } finally {
            ShadowBinder.setCallingUid(previousUid);
            owner.destroy();
        }
        reopenStore();
        initialize(ProviderGrantTest.Notes.class, List.of(read));
        Grants.State saved = grants.read(service, caller);
        assertEquals(0, saved.issued);
        assertFalse(saved.permits(read));
        grants.getWritableDatabase().execSQL("DROP TRIGGER reject_offer");
        Grants.Pending retry = issue(service, caller, List.of(read));
        assertEquals(1, current(retry).revision);
        assertFalse(grants.read(service, caller).permits(read));
    }

    @Test public void failedReplacementCommitPreservesOriginalLiveOffer() throws Exception {
        String service = initialize(ProviderGrantTest.Notes.class, List.of(read));
        Grants.Pending original = issue(service, caller, List.of(read));
        SQLiteDatabase db = grants.getWritableDatabase();
        db.setForeignKeyConstraintsEnabled(true);
        db.execSQL("CREATE TABLE valid_revision (id INTEGER PRIMARY KEY)");
        db.execSQL("CREATE TABLE checked_revision (id INTEGER REFERENCES valid_revision(id) DEFERRABLE INITIALLY DEFERRED)");
        db.execSQL("CREATE TRIGGER fail_replacement AFTER INSERT ON pending_consent BEGIN INSERT INTO checked_revision VALUES(2); END");

        assertThrows(SQLiteConstraintException.class, () -> issue(service, caller, List.of(edit)));
        reopenStore();
        initialize(ProviderGrantTest.Notes.class, List.of(read));
        assertSameOffer(original, current(original));
        assertFalse(grants.read(service, caller).permits(edit));
        assertEquals(original.revision, grants.read(service, caller).issued);
        grants.getWritableDatabase().execSQL("DROP TRIGGER fail_replacement");
        grants.approve(original, List.of(read.name), app);
        assertTrue(grants.read(service, caller).permits(read));
        assertFalse(grants.read(service, caller).permits(edit));
    }
}
