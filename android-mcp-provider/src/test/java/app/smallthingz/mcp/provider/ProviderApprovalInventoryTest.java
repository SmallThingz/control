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

    @Test public void storedInventoryIsOrderedImmutableAndIndependentOfPackageOrCatalog() throws Exception {
        String notes = service(NOTES);
        McpCaller other = installCaller("example.second", 17232);
        McpCaller pendingOnly = installCaller("example.pending", 17233);
        McpCaller revoked = installCaller("example.revoked", 17234);
        approve(notes, other, read);
        Grants.Pending choice = issue(notes, caller, List.of(read, edit));
        grants.approve(choice, List.of(read.name, edit.name), app);
        issue(notes, pendingOnly, List.of(read));
        approve(notes, revoked, read);
        grants.revoke(notes, revoked, 1L);
        approve(service(OtherNotes.class), pendingOnly, edit);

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
        String notes = service(NOTES);
        McpCaller other = installCaller("example.second", 17232);
        approve(notes, caller, read);
        String key = McpProviderService.approvedClients(app, NOTES).get(0).installationKey;
        Grants.Pending pending = issue(notes, caller, List.of(edit));
        approve(notes, other, read);
        approve(service(OtherNotes.class), caller, read);
        McpProviderService.revokeClient(app, NOTES, "unknown-installation");
        assertSame(pending, grants.current(pending.token, pending.activity, app));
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
        assertEquals(3, issue(notes, caller, List.of(edit)).revision);
    }

    @Test public void failedKeyedRevokeLeavesStoredApprovalAndPendingConsentUsable() throws Exception {
        String notes = service(NOTES);
        approve(notes, caller, read);
        Grants.Pending pending = issue(notes, caller, List.of(edit));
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
        assertSame(pending, grants.current(pending.token, pending.activity, app));
        grants.getWritableDatabase().execSQL("DROP TRIGGER fail_revoke");
        grants.approve(pending, List.of(edit.name), app);
        assertEquals(2, McpProviderService.approvedClients(app, NOTES).get(0).approvedRevision);
        assertTrue(grants.read(notes, caller).permits(edit));
    }

    public static class UpgradedNotes extends McpProviderService {
        String reference;
        @Override protected List<McpTool> registeredTools() {
            return List.of(McpTool.action("read", "Read notes", "1", McpInputs.none(), (call, args) -> {
                reference = call.captureForJob("upgraded-job");
                return McpTool.text("scheduled");
            }));
        }
    }

    @Test public void openingVersionOneSdkDatabasePreservesExistingGrantAndRevokedHistory() throws Exception {
        String notes = service(UpgradedNotes.class);
        McpCaller other = installCaller("example.second", 17232);
        File path = new File(app.getNoBackupFilesDir(), "android-mcp-provider-v2.db");
        assertFalse("No v2 database before opening the fixture", path.exists());
        // The released SDK's v1 table, installation-key encoding, and read-tool fingerprint.
        String signer = "54373285aa21746c8f80ccfba6beedbee0b605aafa243d61e676e3558f881d38";
        String scopes = "{\"read\":\"e486f7295aa8682fc34723e17339a2332b6de40328959dd5476cb30bf93a6076\"}";
        try (SQLiteDatabase v1 = SQLiteDatabase.openOrCreateDatabase(path, null)) {
            v1.execSQL("CREATE TABLE grants (service TEXT NOT NULL, caller TEXT NOT NULL, issued INTEGER NOT NULL,"
                    + " watermark INTEGER NOT NULL, approved INTEGER NOT NULL, scopes TEXT NOT NULL,"
                    + " PRIMARY KEY(service, caller), CHECK(0 <= watermark AND watermark <= issued),"
                    + " CHECK(approved = 0 OR (watermark < approved AND approved <= issued)))");
            v1.execSQL("INSERT INTO grants VALUES(?,?,?,?,?,?)", new Object[]{notes,
                    "17231:example.first:120000:" + signer, 12, 7, 10, scopes});
            v1.execSQL("INSERT INTO grants VALUES(?,?,?,?,?,?)", new Object[]{notes,
                    "17232:example.second:120000:" + signer, 8, 8, 0, "{}"});
            v1.setVersion(1);
        }
        List<McpApproval> active = McpProviderService.approvedClients(app, UpgradedNotes.class);
        assertEquals(2, grants.getReadableDatabase().getVersion());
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
            ShadowBinder.setCallingUid(caller.uid);
            Reply reply = new Reply();
            node.rpc(request("tools/call", params().put("name", "read")), reply);
            reply.await();
            assertEquals(0, reply.status);
            assertEquals("scheduled", new JSONObject(reply.message).getJSONObject("result")
                    .getJSONArray("content").getJSONObject(0).getString("text"));
            McpProviderService.requireJobAccess(app, UpgradedNotes.class, "upgraded-job", owner.get().reference);
        } finally {
            ShadowBinder.setCallingUid(previous);
            owner.destroy();
        }
        assertEquals(9, issue(notes, other, List.of(read)).revision);
        assertEquals(13, approve(notes, caller, read).revision);
        assertTrue(grants.revoke(notes, caller, 12L).permits(read));
    }
}
