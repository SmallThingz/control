package app.smallthingz.mcp.provider;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/** Transactions persist a single revision stream per service and exact caller installation. */
final class Grants extends SQLiteOpenHelper {
    static final int MAX_PENDING = 64;
    private static Grants instance;

    static synchronized Grants get(Context context) {
        if (instance == null) instance = new Grants(context.getApplicationContext());
        return instance;
    }

    private Grants(Context app) {
        super(app, new File(app.getNoBackupFilesDir(), "android-mcp-provider-v2.db").getPath(),
                null, 4, db -> { throw new IllegalStateException("Corrupt provider grant database"); });
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE grants (service TEXT NOT NULL, caller TEXT NOT NULL, issued INTEGER NOT NULL,"
                + " watermark INTEGER NOT NULL, approved INTEGER NOT NULL, scopes TEXT NOT NULL,"
                + " PRIMARY KEY(service, caller), CHECK(0 <= watermark AND watermark <= issued),"
                + " CHECK(approved = 0 OR (watermark < approved AND approved <= issued)))");
        Jobs.createTable(db);
        createPendingTable(db);
    }
    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        if (to != 4 || from < 1 || from > 3) throw new IllegalStateException("Unsupported grant database version");
        if (from == 1) Jobs.createTable(db);
        else db.execSQL("ALTER TABLE jobs ADD COLUMN instance TEXT");
        if (from < 3) createPendingTable(db);
    }

    private static void createPendingTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE pending_consent (service TEXT NOT NULL, caller TEXT NOT NULL,"
                + " uid INTEGER NOT NULL, activity TEXT NOT NULL, revision INTEGER NOT NULL CHECK(revision > 0),"
                + " scopes TEXT NOT NULL, fingerprints TEXT NOT NULL, PRIMARY KEY(service, caller))");
    }

    static final class State {
        long issued, watermark, approved;
        JSONObject scopes = new JSONObject();

        boolean permits(McpTool tool) {
            return tool != null && approved > watermark && tool.fingerprint.equals(scopes.opt(tool.name));
        }
        boolean active(Collection<McpTool> tools) {
            for (McpTool tool : tools) if (permits(tool)) return true;
            return false;
        }
        String message(Collection<McpTool> tools) throws JSONException {
            return message(active(tools));
        }
        String message(boolean active) throws JSONException {
            return new JSONObject().put("revision", Long.toString(issued))
                    .put("revoked_through", Long.toString(watermark)).put("granted", active).toString();
        }
    }

    synchronized State read(String service, McpCaller caller) {
        return read(service, caller.key());
    }

    private State read(String service, String callerKey) {
        return read(getReadableDatabase(), service, callerKey);
    }

    static State read(SQLiteDatabase db, String service, String callerKey) {
        State state = new State();
        try (Cursor c = db.query("grants",
                new String[]{"issued", "watermark", "approved", "scopes"}, "service=? AND caller=?",
                new String[]{service, callerKey}, null, null, null)) {
            if (c.moveToFirst()) {
                state.issued = c.getLong(0);
                state.watermark = c.getLong(1);
                state.approved = c.getLong(2);
                state.scopes = new JSONObject(c.getString(3));
            }
        } catch (JSONException e) { throw new IllegalStateException("Invalid stored scopes", e); }
        return state;
    }

    synchronized List<McpApproval> approvedClients(String service) {
        List<McpApproval> approvals = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().query("grants",
                new String[]{"caller", "approved", "scopes"}, "service=? AND approved > watermark",
                new String[]{service}, null, null, "caller ASC")) {
            while (rows.moveToNext()) {
                JSONObject scopes = new JSONObject(rows.getString(2));
                if (scopes.length() == 0) continue;
                List<String> names = new ArrayList<>(scopes.length());
                for (Iterator<String> keys = scopes.keys(); keys.hasNext();) names.add(keys.next());
                approvals.add(new McpApproval(rows.getString(0), rows.getLong(1), names));
            }
        } catch (JSONException e) { throw new IllegalStateException("Invalid stored scopes", e); }
        return Collections.unmodifiableList(approvals);
    }

    private void write(String service, String callerKey, State s) {
        ContentValues v = new ContentValues();
        v.put("service", service);
        v.put("caller", callerKey);
        v.put("issued", s.issued);
        v.put("watermark", s.watermark);
        v.put("approved", s.approved);
        v.put("scopes", s.scopes.toString());
        getWritableDatabase().replaceOrThrow("grants", null, v);
    }

    void endTransaction(SQLiteDatabase db) {
        try {
            db.endTransaction();
        } catch (RuntimeException failure) {
            // Android can return a connection to the pool after a failed COMMIT with
            // uncommitted changes still visible. Reopen from disk on the next operation.
            try { close(); }
            catch (RuntimeException closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }

    static final class Pending {
        final String service, activity;
        final McpCaller caller;
        final long revision;
        final Map<String, String> scopes;
        final Map<String, String> fingerprints;
        Pending(String service, String activity, McpCaller caller, long revision,
                Map<String, String> scopes, Map<String, String> fingerprints) {
            this.service = service;
            this.activity = activity;
            this.caller = caller;
            this.revision = revision;
            this.scopes = Collections.unmodifiableMap(scopes);
            this.fingerprints = Collections.unmodifiableMap(fingerprints);
        }

        boolean matches(String activity, Map<String, String> scopes, Map<String, String> fingerprints) {
            return this.activity.equals(activity) && this.scopes.equals(scopes) && this.fingerprints.equals(fingerprints);
        }
    }

    synchronized Pending issue(String service, String activity, McpCaller caller, Collection<McpTool> tools) {
        return issue(service, activity, caller, tools, Collections.emptyList());
    }

    synchronized Pending issue(String service, String activity, McpCaller caller, Collection<McpTool> tools,
                                Collection<McpResourceScope> resources) {
        Map<String, String> scopes = new LinkedHashMap<>();
        Map<String, String> fingerprints = new LinkedHashMap<>();
        for (McpTool tool : tools) {
            scopes.put(tool.name, tool.scope);
            fingerprints.put(tool.name, tool.fingerprint);
        }
        for (McpResourceScope resource : resources) {
            String key = McpResourceScope.key(resource.id);
            if (scopes.put(key, resource.label) != null) throw new IllegalArgumentException("Duplicate resource scope");
            fingerprints.put(key, resource.fingerprint);
        }
        String callerKey = caller.key();
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            State s = read(service, callerKey);
            Pending existing = readPending(db, service, caller);
            if (existing != null && existing.revision == s.issued && existing.revision > s.watermark
                    && existing.matches(activity, scopes, fingerprints)) {
                db.setTransactionSuccessful();
                return existing;
            }
            if (existing == null) try (Cursor count = db.rawQuery("SELECT COUNT(*) FROM pending_consent", null)) {
                if (!count.moveToFirst() || count.getInt(0) >= MAX_PENDING)
                    throw new IllegalStateException("Too many pending consent requests");
            }
            if (s.issued == Long.MAX_VALUE) throw new IllegalStateException("Consent revisions exhausted");
            Pending next = new Pending(service, activity, caller, ++s.issued, scopes, fingerprints);
            write(service, callerKey, s);
            ContentValues row = new ContentValues();
            row.put("service", service);
            row.put("caller", callerKey);
            row.put("uid", caller.uid);
            row.put("activity", activity);
            row.put("revision", next.revision);
            row.put("scopes", new JSONObject(scopes).toString());
            row.put("fingerprints", new JSONObject(fingerprints).toString());
            db.replaceOrThrow("pending_consent", null, row);
            db.setTransactionSuccessful();
            return next;
        } finally { endTransaction(db); }
    }

    private static Map<String, String> stringMap(String raw) throws JSONException {
        JSONObject object = new JSONObject(raw);
        Map<String, String> values = new LinkedHashMap<>();
        for (Iterator<String> keys = object.keys(); keys.hasNext();) {
            String key = keys.next();
            values.put(key, object.getString(key));
        }
        return values;
    }

    private Pending readPending(SQLiteDatabase db, String service, McpCaller caller) {
        try (Cursor row = db.query("pending_consent", new String[]{"uid", "activity", "revision", "scopes", "fingerprints"},
                "service=? AND caller=?", new String[]{service, caller.key()}, null, null, null)) {
            if (!row.moveToFirst()) return null;
            if (caller.uid != row.getInt(0)) throw new SecurityException();
            return new Pending(service, row.getString(1), caller, row.getLong(2),
                    stringMap(row.getString(3)), stringMap(row.getString(4)));
        } catch (JSONException e) { throw new IllegalStateException("Invalid stored pending consent", e); }
    }

    synchronized Pending current(String service, String callerKey, long revision, String activity, Context context) {
        SQLiteDatabase db = getWritableDatabase();
        Pending pending;
        db.beginTransaction();
        try {
            pending = validatePending(db, service, callerKey, revision, activity, context);
            db.setTransactionSuccessful();
        } finally { endTransaction(db); }
        if (pending == null) throw new SecurityException();
        return pending;
    }

    /** Null means rejected. The caller commits any exact withdrawal before reporting rejection. */
    private Pending validatePending(SQLiteDatabase db, String service, String callerKey, long revision,
                                    String activity, Context context) {
        final int uid;
        try (Cursor row = db.query("pending_consent", new String[]{"uid"},
                "service=? AND caller=? AND revision=? AND activity=?",
                new String[]{service, callerKey, Long.toString(revision), activity}, null, null, null)) {
            if (!row.moveToFirst()) return null;
            uid = row.getInt(0);
        }
        State s = read(service, callerKey);
        if (revision != s.issued || revision <= s.watermark) return null;

        // An unresolved lookup throws without withdrawal. A resolved replacement is conclusive.
        McpCaller caller = McpCaller.resolve(context, uid);
        if (!callerKey.equals(caller.key())) {
            deletePending(db, service, callerKey, revision);
            return null;
        }
        Pending p = readPending(db, service, caller);
        if (p == null || p.revision != revision || !p.activity.equals(activity)) return null;
        Map<String, String> catalog = McpProviderService.consentCatalog(service);
        if (catalog == null) return null;
        if (!catalog.equals(p.fingerprints)) {
            deletePending(db, p);
            return null;
        }
        return p;
    }

    synchronized void approve(Pending p, Collection<String> selected, Context context) throws JSONException {
        SQLiteDatabase db = getWritableDatabase();
        Pending now;
        db.beginTransaction();
        try {
            now = validatePending(db, p.service, p.caller.key(), p.revision, p.activity, context);
            if (now != null) {
                if (!now.matches(p.activity, p.scopes, p.fingerprints) || selected.isEmpty()) throw new SecurityException();
                State s = read(p.service, p.caller);
                JSONObject scopes = new JSONObject();
                if (!selectionValid(p.scopes.keySet(), selected)) throw new SecurityException();
                for (String name : selected) {
                    if (!p.fingerprints.containsKey(name)) throw new SecurityException();
                    scopes.put(name, p.fingerprints.get(name));
                }
                s.approved = p.revision;
                s.scopes = scopes;
                write(p.service, p.caller.key(), s);
                deletePending(db, p);
            }
            db.setTransactionSuccessful();
        } finally { endTransaction(db); }
        if (now == null) throw new SecurityException();
    }

    static boolean selectionValid(Collection<String> offered, Collection<String> selected) {
        if (!offered.containsAll(selected)) return false;
        boolean tool = false, resource = false, requiresResource = false;
        for (String key : offered) if (McpResourceScope.isResource(key)) requiresResource = true;
        for (String key : selected) {
            if (McpResourceScope.isResource(key)) resource = true;
            else tool = true;
        }
        return tool && (!requiresResource || resource);
    }

    private static void deletePending(SQLiteDatabase db, Pending p) {
        deletePending(db, p.service, p.caller.key(), p.revision);
    }

    private static void deletePending(SQLiteDatabase db, String service, String callerKey, long revision) {
        db.delete("pending_consent", "service=? AND caller=? AND revision=?",
                new String[]{service, callerKey, Long.toString(revision)});
    }

    synchronized void cancel(Pending p) { deletePending(getWritableDatabase(), p); }

    synchronized State revoke(String service, McpCaller caller, Long cutoff) {
        return revoke(service, caller.key(), cutoff);
    }

    synchronized void revokeClient(String service, String installationKey) {
        if (installationKey == null) throw new IllegalArgumentException("Missing installation key");
        revoke(service, installationKey, null);
    }

    private State revoke(String service, String callerKey, Long cutoff) {
        SQLiteDatabase db = getWritableDatabase();
        State s;
        db.beginTransaction();
        try {
            s = read(service, callerKey);
            long through = cutoff == null ? s.issued : cutoff;
            if (through < 0 || through > s.issued) throw new SecurityException();
            if (through > s.watermark) {
                s.watermark = through;
                if (s.approved <= through) { s.approved = 0; s.scopes = new JSONObject(); }
                write(service, callerKey, s);
            }
            db.delete("pending_consent", "service=? AND caller=? AND revision<=?",
                    new String[]{service, callerKey, Long.toString(s.watermark)});
            db.setTransactionSuccessful();
        } finally { endTransaction(db); }
        return s;
    }

    synchronized void revokeAll(String service) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.execSQL("UPDATE grants SET watermark=issued, approved=0, scopes='{}' WHERE service=?",
                    new Object[]{service});
            db.delete("pending_consent", "service=?", new String[]{service});
            db.setTransactionSuccessful();
        } finally { endTransaction(db); }
    }

    static long cutoff(String value) {
        if (value == null || value.length() > 19 || !value.matches("0|[1-9][0-9]*")) throw new SecurityException();
        try { return Long.parseLong(value); }
        catch (NumberFormatException e) { throw new SecurityException(); }
    }
}
