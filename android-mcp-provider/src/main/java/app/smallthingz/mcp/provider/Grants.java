package app.smallthingz.mcp.provider;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.SystemClock;
import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/** Transactions persist a single revision stream per service and exact caller installation. */
final class Grants extends SQLiteOpenHelper {
    // Unanswered offers share one process-wide budget. Approved grants have no offer timeout.
    static final long PENDING_TTL_MS = 600_000L;
    static final int MAX_PENDING = 64;
    private static Grants instance;
    private final Map<String, Pending> pending = new HashMap<>();

    static synchronized Grants get(Context context) {
        if (instance == null) instance = new Grants(context.getApplicationContext());
        return instance;
    }

    private Grants(Context app) {
        super(app, new File(app.getNoBackupFilesDir(), "android-mcp-provider-v2.db").getPath(),
                null, 2, db -> { throw new IllegalStateException("Corrupt provider grant database"); });
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE grants (service TEXT NOT NULL, caller TEXT NOT NULL, issued INTEGER NOT NULL,"
                + " watermark INTEGER NOT NULL, approved INTEGER NOT NULL, scopes TEXT NOT NULL,"
                + " PRIMARY KEY(service, caller), CHECK(0 <= watermark AND watermark <= issued),"
                + " CHECK(approved = 0 OR (watermark < approved AND approved <= issued)))");
        Jobs.createTable(db);
    }
    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        if (from == 1 && to == 2) {
            Jobs.createTable(db);
            return;
        }
        throw new IllegalStateException("Unsupported grant database version");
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
            return new JSONObject().put("revision", Long.toString(issued))
                    .put("revoked_through", Long.toString(watermark)).put("granted", active(tools)).toString();
        }
    }

    synchronized State read(String service, McpCaller caller) {
        return read(service, caller.key());
    }

    private State read(String service, String callerKey) {
        State state = new State();
        try (Cursor c = getReadableDatabase().query("grants",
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
        final String token = UUID.randomUUID().toString();
        final long expiresAt = SystemClock.elapsedRealtime() + PENDING_TTL_MS;
        final String service, activity;
        final McpCaller caller;
        final long revision;
        final Map<String, String> scopes;
        final Map<String, String> fingerprints;
        Pending(String service, String activity, McpCaller caller, long revision, Collection<McpTool> tools) {
            this.service = service;
            this.activity = activity;
            this.caller = caller;
            this.revision = revision;
            Map<String, String> labels = new LinkedHashMap<>();
            Map<String, String> keys = new LinkedHashMap<>();
            for (McpTool tool : tools) {
                labels.put(tool.name, tool.scope);
                keys.put(tool.name, tool.fingerprint);
            }
            scopes = Collections.unmodifiableMap(labels);
            fingerprints = keys;
        }

        boolean isFor(String service, String callerKey) {
            return this.service.equals(service) && caller.key().equals(callerKey);
        }
    }

    synchronized Pending issue(String service, String activity, McpCaller caller, Collection<McpTool> tools) {
        pruneExpired();
        String callerKey = caller.key();
        if (pending.size() >= MAX_PENDING && pending.values().stream().noneMatch(p -> p.isFor(service, callerKey))) {
            throw new IllegalStateException("Too many pending consent requests");
        }
        SQLiteDatabase db = getWritableDatabase();
        Pending next;
        db.beginTransaction();
        try {
            State s = read(service, callerKey);
            if (s.issued == Long.MAX_VALUE) throw new IllegalStateException("Consent revisions exhausted");
            next = new Pending(service, activity, caller, ++s.issued, tools);
            write(service, callerKey, s);
            db.setTransactionSuccessful();
        } finally { endTransaction(db); }
        retire(service, callerKey, next.revision);
        pending.put(next.token, next);
        return next;
    }

    private void retire(String service, String callerKey, long cutoff) {
        pending.values().removeIf(p -> p.isFor(service, callerKey) && p.revision <= cutoff);
    }

    private void pruneExpired() {
        long now = SystemClock.elapsedRealtime();
        pending.values().removeIf(p -> now >= p.expiresAt);
    }

    synchronized Pending current(String token, String activity, Context context) {
        pruneExpired();
        Pending p = pending.get(token);
        if (p == null || !p.activity.equals(activity)
                || !p.caller.key().equals(McpCaller.resolve(context, p.caller.uid).key())) throw new SecurityException();
        State s = read(p.service, p.caller);
        if (p.revision != s.issued || p.revision <= s.watermark) throw new SecurityException();
        return p;
    }

    synchronized void approve(Pending p, Collection<String> selected, Context context) throws JSONException {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            if (current(p.token, p.activity, context) != p || selected.isEmpty()) throw new SecurityException();
            State s = read(p.service, p.caller);
            JSONObject scopes = new JSONObject();
            for (String name : selected) {
                if (!p.fingerprints.containsKey(name)) throw new SecurityException();
                scopes.put(name, p.fingerprints.get(name));
            }
            if (SystemClock.elapsedRealtime() >= p.expiresAt) {
                pending.remove(p.token);
                throw new SecurityException();
            }
            s.approved = p.revision;
            s.scopes = scopes;
            write(p.service, p.caller.key(), s);
            db.setTransactionSuccessful();
        } finally { endTransaction(db); }
        pending.remove(p.token);
    }

    synchronized void cancel(Pending p) { pending.remove(p.token, p); }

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
            db.setTransactionSuccessful();
        } finally { endTransaction(db); }
        retire(service, callerKey, s.watermark);
        return s;
    }

    synchronized void revokeAll(String service) {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("UPDATE grants SET watermark=issued, approved=0, scopes='{}' WHERE service=?",
                new Object[]{service});
        pending.values().removeIf(p -> p.service.equals(service));
    }

    static long cutoff(String value) {
        if (value == null || value.length() > 19 || !value.matches("0|[1-9][0-9]*")) throw new SecurityException();
        try { return Long.parseLong(value); }
        catch (NumberFormatException e) { throw new SecurityException(); }
    }
}
