package app.smallthingz.mcp.provider;

import android.content.ComponentName;
import android.content.Intent;
import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteDatabase;
import android.os.Binder;
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider;
import java.io.File;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowBinder;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

public class ProviderApprovalInventoryTest extends ProviderTestFixture {
    private static final Class<ProviderGrantTest.Notes> NOTES = ProviderGrantTest.Notes.class;
    public static class OtherNotes extends ProviderGrantTest.Notes {}

    private final McpTool read = McpTool.action("read", "Read notes", "1", McpInputs.none(),
            (call, args) -> McpTool.text("ok"));
    private final McpTool edit = McpTool.action("edit", "Edit notes", "1", McpInputs.none(),
            (call, args) -> McpTool.text("ok"));

    private String service(Class<? extends McpProviderService> type) {
        return new ComponentName(app, type).flattenToString();
    }

    private void approveRead(String service, McpCaller who) throws Exception {
        Grants.Pending offer = issue(service, who, List.of(read, edit));
        grants.approve(offer, List.of(read.name), app);
    }

    @Test public void storedInventoryIsOrderedImmutableAndIndependentOfPackageOrCatalog() throws Exception {
        String notes = initialize(NOTES, List.of(read, edit));
        McpCaller other = installCaller("example.second", 17232);
        McpCaller pendingOnly = installCaller("example.pending", 17233);
        McpCaller revoked = installCaller("example.revoked", 17234);
        approveRead(notes, other);
        Grants.Pending choice = issue(notes, caller, List.of(read, edit));
        grants.approve(choice, List.of(read.name, edit.name), app);
        issue(notes, pendingOnly, List.of(read));
        approveRead(notes, revoked);
        grants.revoke(notes, revoked, 1L);
        approve(initialize(OtherNotes.class, List.of(edit)), pendingOnly, edit);

        shadowOf(app.getPackageManager()).removePackage(caller.packageName);
        assertThrows(SecurityException.class, () -> McpCaller.resolve(app, caller.uid));
        List<McpApproval> rows = McpProviderService.approvedClients(app, NOTES);
        assertEquals(2, rows.size());
        McpApproval row = rows.get(0);
        assertTrue(row.installationKey.compareTo(rows.get(1).installationKey) < 0);
        assertEquals(caller.packageName, row.packageName);
        assertEquals(other.packageName, rows.get(1).packageName);
        assertEquals(caller.uid, row.uid);
        assertEquals(caller.firstInstallTime, row.firstInstallTime);
        assertEquals(caller.signerSha256, row.signerSha256);
        assertEquals(choice.revision, row.approvedRevision);
        assertEquals(List.of("edit", "read"), row.scopeNames);
        assertThrows(UnsupportedOperationException.class, rows::clear);
        assertThrows(UnsupportedOperationException.class, row.scopeNames::clear);
        assertThrows(UnsupportedOperationException.class, row.signerSha256::clear);

        McpProviderService.revokeClient(app, NOTES, row.installationKey);
        assertEquals(1, McpProviderService.approvedClients(app, NOTES).size());
        assertEquals(2, rows.size());
        assertEquals(List.of("edit", "read"), row.scopeNames);
        assertEquals(pendingOnly.packageName, McpProviderService.approvedClients(app, OtherNotes.class).get(0).packageName);
    }

    @Test public void keyedRevocationRetiresPendingThroughHighestIssueOnlyForSelectedClient() throws Exception {
        String notes = initialize(NOTES, List.of(read, edit));
        McpCaller other = installCaller("example.second", 17232);
        approveRead(notes, caller);
        String key = McpProviderService.approvedClients(app, NOTES).get(0).installationKey;
        Grants.Pending pending = issue(notes, caller, List.of(read, edit));
        approveRead(notes, other);
        approve(initialize(OtherNotes.class, List.of(read)), caller, read);
        McpProviderService.revokeClient(app, NOTES, "unknown-installation");
        assertSameOffer(pending, current(pending));
        assertEquals(2, McpProviderService.approvedClients(app, NOTES).size());

        McpProviderService.revokeClient(app, NOTES, key);
        assertThrows(SecurityException.class, () -> grants.approve(pending, List.of(edit.name), app));
        forgetProcess();
        grants = Grants.get(app);
        Grants.State selected = grants.read(notes, caller);
        assertEquals(2, selected.issued);
        assertEquals(2, selected.watermark);
        assertFalse(selected.permits(read));
        assertTrue(grants.read(notes, other).permits(read));
        assertTrue(grants.read(service(OtherNotes.class), caller).permits(read));
        assertEquals(3, issue(notes, caller, List.of(read, edit)).revision);
    }

    @Test public void failedKeyedRevokeLeavesStoredApprovalAndPendingConsentUsable() throws Exception {
        String notes = initialize(NOTES, List.of(read, edit));
        approveRead(notes, caller);
        Grants.Pending pending = issue(notes, caller, List.of(read, edit));
        String key = McpProviderService.approvedClients(app, NOTES).get(0).installationKey;
        SQLiteDatabase db = grants.getWritableDatabase();
        db.setForeignKeyConstraintsEnabled(true);
        db.execSQL("CREATE TABLE valid_cutoff (id INTEGER PRIMARY KEY)");
        db.execSQL("CREATE TABLE attempted_cutoff (id INTEGER REFERENCES valid_cutoff(id) DEFERRABLE INITIALLY DEFERRED)");
        db.execSQL("CREATE TRIGGER fail_revoke AFTER INSERT ON grants BEGIN INSERT INTO attempted_cutoff VALUES(2); END");

        assertThrows(SQLiteConstraintException.class, () -> McpProviderService.revokeClient(app, NOTES, key));
        McpApproval saved = McpProviderService.approvedClients(app, NOTES).get(0);
        assertEquals(1, saved.approvedRevision);
        assertEquals(List.of("read"), saved.scopeNames);
        assertEquals(0, grants.read(notes, caller).watermark);
        assertSameOffer(pending, current(pending));
        grants.getWritableDatabase().execSQL("DROP TRIGGER fail_revoke");
        grants.approve(pending, List.of(edit.name), app);
        assertEquals(2, McpProviderService.approvedClients(app, NOTES).get(0).approvedRevision);
        assertTrue(grants.read(notes, caller).permits(edit));
    }

    public static class UpgradedNotes extends McpProviderService {
        private static final String INSTANCE = "upgrade-attempt";
        String reference;
        @Override protected List<McpTool> registeredTools() {
            return List.of(McpTool.action("read", "Read notes", "1", McpInputs.none(), (call, args) -> {
                reference = call.captureForJob("upgraded-job", INSTANCE);
                return McpTool.text("scheduled");
            }));
        }
    }

    @Test public void openingVersionOneSdkDatabasePreservesExistingGrantAndRevokedHistory() throws Exception {
        verifyDatabaseUpgrade(1);
    }

    @Test public void openingVersionTwoDatabasePreservesGrantHistoryAndExistingJobReference() throws Exception {
        verifyDatabaseUpgrade(2);
    }

    @Test public void openingVersionThreeDatabaseAlsoPreservesPendingConsent() throws Exception {
        verifyDatabaseUpgrade(3);
    }

    private void verifyDatabaseUpgrade(int version) throws Exception {
        String notes = service(UpgradedNotes.class);
        McpCaller other = installCaller("example.second", 17232);
        File path = new File(app.getNoBackupFilesDir(), "android-mcp-provider-v2.db");
        assertFalse("No SDK database before opening the fixture", path.exists());
        // The released SDK's v1 table, installation-key encoding, and read-tool fingerprint.
        String signer = "54373285aa21746c8f80ccfba6beedbee0b605aafa243d61e676e3558f881d38";
        String callerKey = "17231:example.first:120000:" + signer;
        String scopes = "{\"read\":\"e486f7295aa8682fc34723e17339a2332b6de40328959dd5476cb30bf93a6076\"}";
        String reference = "fc39f64c-ff4d-4f38-82bf-18ca93ca0972";
        String activity = McpConsentActivity.class.getName();
        try (SQLiteDatabase previous = SQLiteDatabase.openOrCreateDatabase(path, null)) {
            previous.execSQL("CREATE TABLE grants (service TEXT NOT NULL, caller TEXT NOT NULL, issued INTEGER NOT NULL,"
                    + " watermark INTEGER NOT NULL, approved INTEGER NOT NULL, scopes TEXT NOT NULL,"
                    + " PRIMARY KEY(service, caller), CHECK(0 <= watermark AND watermark <= issued),"
                    + " CHECK(approved = 0 OR (watermark < approved AND approved <= issued)))");
            previous.execSQL("INSERT INTO grants VALUES(?,?,?,?,?,?)", new Object[]{notes,
                    callerKey, 12, 7, 10, scopes});
            previous.execSQL("INSERT INTO grants VALUES(?,?,?,?,?,?)", new Object[]{notes,
                    "17232:example.second:120000:" + signer, 8, 8, 0, "{}"});
            if (version >= 2) {
                previous.execSQL("CREATE TABLE jobs (reference TEXT PRIMARY KEY NOT NULL, service TEXT NOT NULL,"
                        + " job TEXT NOT NULL, caller_uid INTEGER NOT NULL, caller TEXT NOT NULL,"
                        + " revision INTEGER NOT NULL CHECK(revision > 0), tool TEXT NOT NULL,"
                        + " fingerprint TEXT NOT NULL, UNIQUE(service, job))");
                previous.execSQL("INSERT INTO jobs VALUES(?,?,?,?,?,?,?,?)", new Object[]{reference, notes,
                        "existing-job", caller.uid, callerKey, 10, "read", new JSONObject(scopes).getString("read")});
            }
            if (version == 3) {
                previous.execSQL("CREATE TABLE pending_consent (service TEXT NOT NULL, caller TEXT NOT NULL,"
                        + " uid INTEGER NOT NULL, activity TEXT NOT NULL, revision INTEGER NOT NULL CHECK(revision > 0),"
                        + " scopes TEXT NOT NULL, fingerprints TEXT NOT NULL, PRIMARY KEY(service, caller))");
                previous.execSQL("INSERT INTO pending_consent VALUES(?,?,?,?,?,?,?)", new Object[]{notes,
                        callerKey, caller.uid, activity, 12, "{\"read\":\"Read notes\"}", scopes});
            }
            previous.setVersion(version);
        }
        List<McpApproval> active = McpProviderService.approvedClients(app, UpgradedNotes.class);
        assertEquals(4, grants.getReadableDatabase().getVersion());
        assertEquals(1, active.size());
        assertEquals(caller.packageName, active.get(0).packageName);
        assertEquals(10, active.get(0).approvedRevision);
        Grants.State original = grants.read(notes, caller);
        assertEquals(12, original.issued);
        assertEquals(7, original.watermark);
        assertTrue(original.permits(read));
        assertEquals(8, grants.read(notes, other).watermark);
        assertFalse(grants.read(notes, other).permits(read));
        // The preserved approval must admit a real RPC using the new job table.
        ServiceController<UpgradedNotes> owner = Robolectric.buildService(UpgradedNotes.class).create();
        int previous = Binder.getCallingUid();
        try {
            IAndroidMcpProvider node = IAndroidMcpProvider.Stub.asInterface(
                    owner.get().onBind(new Intent(McpProviderService.ACTION)));
            if (version >= 2) {
                McpProviderService.releaseAbandonedJobAccess(app, UpgradedNotes.class, "existing-job", UpgradedNotes.INSTANCE);
                McpProviderService.requireJobAccess(app, UpgradedNotes.class, "existing-job", reference);
            }
            if (version == 3) {
                Grants.Pending pending = grants.current(notes, callerKey, 12, activity, app);
                assertEquals(12, pending.revision);
                assertEquals("Read notes", pending.scopes.get("read"));
                assertEquals(read.fingerprint, pending.fingerprints.get("read"));
                assertSameOffer(pending, issue(notes, caller, List.of(read)));
                grants.cancel(pending);
            }
            ShadowBinder.setCallingUid(caller.uid);
            Reply reply = new Reply();
            node.rpc(request("tools/call", params().put("name", "read")), reply);
            reply.await();
            assertEquals(0, reply.status);
            assertEquals("scheduled", new JSONObject(reply.message).getJSONObject("result")
                    .getJSONArray("content").getJSONObject(0).getString("text"));
            String captured = owner.get().reference;
            McpProviderService.requireJobAccess(app, UpgradedNotes.class, "upgraded-job", captured);
            McpProviderService.releaseAbandonedJobAccess(app, UpgradedNotes.class, "upgraded-job", UpgradedNotes.INSTANCE);
            assertThrows(SecurityException.class,
                    () -> McpProviderService.requireJobAccess(app, UpgradedNotes.class, "upgraded-job", captured));
        } finally {
            ShadowBinder.setCallingUid(previous);
            owner.destroy();
        }
        assertEquals(9, issue(notes, other, List.of(read)).revision);
        assertEquals(13, approve(notes, caller, read).revision);
        assertTrue(grants.revoke(notes, caller, 12L).permits(read));
    }
}
