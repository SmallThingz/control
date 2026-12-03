package app.smallthingz.mcp.provider;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Durable references to an existing approval; a job never creates or extends a grant. */
final class Jobs {
    static final int MAX_REFERENCES = 1024;

    static final class Authorization {
        final int callerUid;
        final String callerKey;
        final long revision;
        final String tool;
        final String fingerprint;

        Authorization(int callerUid, String callerKey, long revision, String tool, String fingerprint) {
            this.callerUid = callerUid;
            this.callerKey = callerKey;
            this.revision = revision;
            this.tool = tool;
            this.fingerprint = fingerprint;
        }
    }

    static void createTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE jobs (reference TEXT PRIMARY KEY NOT NULL, service TEXT NOT NULL,"
                + " job TEXT NOT NULL, caller_uid INTEGER NOT NULL, caller TEXT NOT NULL,"
                + " revision INTEGER NOT NULL CHECK(revision > 0), tool TEXT NOT NULL,"
                + " fingerprint TEXT NOT NULL, instance TEXT, UNIQUE(service, job))");
    }

    static String capture(Context context, String service, McpCaller caller, long revision,
                          McpTool tool, String jobId, String instanceId, Runnable check,
                          Map<String, Map<String, String>> catalogs) {
        validateJob(jobId);
        if (instanceId != null) validateInstance(instanceId);
        Grants grants = Grants.get(context);
        synchronized (grants) {
            SQLiteDatabase db = grants.getWritableDatabase();
            db.beginTransaction();
            try {
                check.run();
                // Retired approvals cannot authorize their jobs again, even after reapproval.
                db.delete("jobs", "NOT EXISTS (SELECT 1 FROM grants g WHERE g.service=jobs.service"
                        + " AND g.caller=jobs.caller AND g.approved=jobs.revision"
                        + " AND g.approved>g.watermark)", null);
                // An update can retire a tool without changing another tool's valid approval.
                // Unknown services keep their records until their current catalog is initialized.
                List<String> obsolete = new ArrayList<>();
                try (Cursor rows = db.query("jobs", new String[]{"reference", "service", "tool", "fingerprint"},
                        null, null, null, null, null)) {
                    while (rows.moveToNext()) {
                        Map<String, String> current = catalogs.get(rows.getString(1));
                        if (current != null && !rows.getString(3).equals(current.get(rows.getString(2))))
                            obsolete.add(rows.getString(0));
                    }
                }
                for (String expired : obsolete) db.delete("jobs", "reference=?", new String[]{expired});
                String reference;
                try (Cursor row = db.query("jobs", new String[]{"reference", "caller", "revision", "tool", "fingerprint", "instance"},
                        "service=? AND job=?", new String[]{service, jobId}, null, null, null)) {
                    if (row.moveToFirst()) {
                        if (!caller.key().equals(row.getString(1)) || revision != row.getLong(2)
                                || !tool.name.equals(row.getString(3)) || !tool.fingerprint.equals(row.getString(4))
                                || !Objects.equals(instanceId, row.getString(5)))
                            throw new IllegalStateException("Job ID already belongs to another call scope; use a new job ID");
                        reference = row.getString(0);
                    } else {
                        try (Cursor count = db.rawQuery("SELECT COUNT(*) FROM jobs", null)) {
                            count.moveToFirst();
                            if (count.getLong(0) >= MAX_REFERENCES)
                                throw new IllegalStateException("Job authorization storage is full; release finished or cancelled jobs");
                        }
                        reference = UUID.randomUUID().toString();
                        ContentValues value = new ContentValues();
                        value.put("reference", reference);
                        value.put("service", service);
                        value.put("job", jobId);
                        value.put("caller_uid", caller.uid);
                        value.put("caller", caller.key());
                        value.put("revision", revision);
                        value.put("tool", tool.name);
                        value.put("fingerprint", tool.fingerprint);
                        value.put("instance", instanceId);
                        db.insertOrThrow("jobs", null, value);
                    }
                }
                check.run();
                db.setTransactionSuccessful();
                return reference;
            } finally { grants.endTransaction(db); }
        }
    }

    static void requireCurrent(Context context, String service, String jobId, String reference,
                               Map<String, String> catalog) {
        validateAccess(jobId, reference);
        Grants grants = Grants.get(context);
        synchronized (grants) {
            SQLiteDatabase db = grants.getReadableDatabase();
            Authorization authorization = readAuthorization(db, service, jobId, reference);
            McpCaller caller = McpCaller.resolve(context, authorization.callerUid);
            requireCurrent(db, service, authorization, caller, catalog);
        }
    }

    static void validateAccess(String jobId, String reference) {
        validateJob(jobId);
        validateReference(reference);
    }

    static Authorization readAuthorization(SQLiteDatabase db, String service, String jobId, String reference) {
        try (Cursor row = db.query("jobs",
                new String[]{"caller_uid", "caller", "revision", "tool", "fingerprint"},
                "service=? AND job=? AND reference=?", new String[]{service, jobId, reference},
                null, null, null)) {
            if (!row.moveToFirst()) throw new SecurityException("Job authorization is missing or has been released");
            return new Authorization(row.getInt(0), row.getString(1), row.getLong(2),
                    row.getString(3), row.getString(4));
        }
    }

    static void requireCurrent(SQLiteDatabase db, String service, Authorization authorization,
                               McpCaller caller, Map<String, String> catalog) {
        if (caller.uid != authorization.callerUid || !caller.key().equals(authorization.callerKey))
            throw new SecurityException("The job's requesting app installation changed");
        Grants.State current = Grants.read(db, service, caller.key());
        String tool = authorization.tool, fingerprint = authorization.fingerprint;
        if (current.approved != authorization.revision || current.approved <= current.watermark
                || !fingerprint.equals(current.scopes.opt(tool)) || !fingerprint.equals(catalog.get(tool)))
            throw new SecurityException("Job access was revoked or its approved tool scope changed");
    }

    static void release(Context context, String service, String jobId, String reference) {
        validateJob(jobId);
        validateReference(reference);
        Grants grants = Grants.get(context);
        synchronized (grants) {
            grants.getWritableDatabase().delete("jobs", "service=? AND job=? AND reference=?",
                    new String[]{service, jobId, reference});
        }
    }

    static void releaseAbandoned(Context context, String service, String jobId, String expectedInstanceId) {
        validateJob(jobId);
        validateInstance(expectedInstanceId);
        Grants grants = Grants.get(context);
        synchronized (grants) {
            grants.getWritableDatabase().delete("jobs", "service=? AND job=? AND instance=?",
                    new String[]{service, jobId, expectedInstanceId});
        }
    }

    private static void validateJob(String jobId) {
        if (jobId == null || jobId.isEmpty() || jobId.length() > 256 || jobId.indexOf('\0') >= 0)
            throw new IllegalArgumentException("jobId must contain 1 to 256 characters without NUL");
    }

    static void validateInstance(String instanceId) {
        if (instanceId == null || instanceId.isEmpty() || instanceId.length() > 256 || instanceId.indexOf('\0') >= 0)
            throw new IllegalArgumentException("instanceId must contain 1 to 256 characters without NUL");
    }

    private static void validateReference(String reference) {
        if (reference == null || !reference.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Use the opaque reference returned by captureForJob");
    }
}
