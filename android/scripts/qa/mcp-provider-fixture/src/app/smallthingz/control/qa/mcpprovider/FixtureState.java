package app.smallthingz.control.qa.mcpprovider;

import android.app.PendingIntent;
import android.content.Context;
import android.content.SharedPreferences;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

/** Access holds this monitor. Caller revisions, grants and watermarks persist. Tokens expire on restart. */
final class FixtureState {
    static final String[] VARIANTS = {"plain", "missing", "long"};
    private static FixtureState instance;
    final Map<String, GrantLedger> grants = new LinkedHashMap<>();
    private final Context context;
    private final SharedPreferences preferences;
    private final Set<String> failedVariants = new HashSet<>();
    private final Map<String, Map<String, PendingIntent>> pendingIntents = new LinkedHashMap<>();

    static synchronized FixtureState get(Context context) {
        if (instance == null) instance = new FixtureState(context.getApplicationContext());
        return instance;
    }

    private FixtureState(Context context) {
        this.context = context;
        preferences = context.getSharedPreferences("fixture", Context.MODE_PRIVATE);
        for (String variant : VARIANTS) restore(variant);
    }

    private void restore(String variant) {
        try {
            int mode = preferences.getInt(variant + ".mode", GrantLedger.CONSENT_REQUIRED);
            GrantLedger ledger = GrantLedger.restore(mode, preferences.getLong(variant + ".generation", 0));
            grants.put(variant, ledger);
            String stored = preferences.getString(variant + ".access_v2", null);
            if (stored != null) {
                JSONObject callers = new JSONObject(stored);
                Iterator<String> identities = callers.keys();
                while (identities.hasNext()) {
                    String identity = identities.next();
                    JSONObject caller = callers.getJSONObject(identity);
                    long grantedRevision = GrantLedger.parseRevision(caller.optString("granted_revision", "0"));
                    ledger.restoreCaller(identity, GrantLedger.parseRevision(caller.getString("revision")),
                            GrantLedger.parseRevision(caller.getString("revoked_through")),
                            grantedRevision, caller.getBoolean("denied"));
                }
            } else if (mode == GrantLedger.OK) {
                String approvedIdentity = preferences.getString(variant + ".identity", null);
                if (approvedIdentity != null) {
                    ledger.migrateLegacyGrant(approvedIdentity, CallerIdentity.current(context));
                }
                save(variant);
            }
        } catch (JSONException | RuntimeException failure) {
            failedVariants.add(variant);
            grants.put(variant, GrantLedger.restore(GrantLedger.UNAVAILABLE, 0));
        }
    }

    GrantLedger ledger(String variant) {
        GrantLedger ledger = grants.get(variant);
        if (ledger == null) throw new IllegalArgumentException("Unknown fixture service");
        return ledger;
    }

    void requireAvailable(String variant) {
        if (failedVariants.contains(variant)) throw new IllegalStateException("Fixture persistence failed");
    }

    void cancelConsent(String variant) {
        Map<String, PendingIntent> intents = pendingIntents.remove(variant);
        if (intents != null) {
            for (PendingIntent intent : intents.values()) intent.cancel();
        }
    }

    void rememberConsent(String variant, String caller, PendingIntent intent) {
        Map<String, PendingIntent> intents = pendingIntents.computeIfAbsent(variant, key -> new LinkedHashMap<>());
        PendingIntent replaced = intents.put(caller, intent);
        if (replaced != null) replaced.cancel();
    }

    void save(String variant) {
        save(variant, null);
    }

    void save(String variant, String event) {
        requireAvailable(variant);
        GrantLedger ledger = ledger(variant);
        try {
            JSONObject callers = new JSONObject();
            for (Map.Entry<String, GrantLedger.Caller> entry : ledger.callers.entrySet()) {
                GrantLedger.Caller caller = entry.getValue();
                callers.put(entry.getKey(), new JSONObject()
                        .put("revision", Long.toString(caller.revision))
                        .put("revoked_through", Long.toString(caller.revokedThrough))
                        .put("granted_revision", Long.toString(caller.grantedRevision))
                        .put("denied", caller.denied));
            }
            SharedPreferences.Editor edit = preferences.edit().putInt(variant + ".mode", ledger.mode)
                    .putLong(variant + ".generation", ledger.generation)
                    .putString(variant + ".access_v2", callers.toString())
                    .remove(variant + ".identity");
            if (event != null) incrementCounter(edit, variant, event);
            if (!edit.commit()) {
                throw new IllegalStateException("Fixture persistence failed");
            }
        } catch (JSONException | RuntimeException failure) {
            failedVariants.add(variant);
            ledger.clearPending();
            cancelConsent(variant);
            throw new IllegalStateException("Fixture persistence failed", failure);
        }
        Map<String, PendingIntent> intents = pendingIntents.get(variant);
        if (intents != null) {
            intents.entrySet().removeIf(entry -> {
                if (ledger.hasPending(entry.getKey())) return false;
                entry.getValue().cancel();
                return true;
            });
        }
    }

    void count(String variant, String event) {
        ledger(variant);
        SharedPreferences.Editor edit = preferences.edit();
        incrementCounter(edit, variant, event);
        if (!edit.commit()) throw new IllegalStateException("Fixture counter persistence failed");
    }

    private void incrementCounter(SharedPreferences.Editor edit, String variant, String event) {
        String key = variant + ".count." + event;
        long value = preferences.getLong(key, 0);
        edit.putLong(key, value == Long.MAX_VALUE ? value : value + 1);
    }

    long countValue(String variant, String event) { return preferences.getLong(variant + ".count." + event, 0); }

    String summary(String variant) {
        GrantLedger ledger = ledger(variant);
        String caller = CallerIdentity.current(context);
        int status = failedVariants.contains(variant) ? GrantLedger.UNAVAILABLE
                : caller == null ? ledger.mode : ledger.access(caller);
        String[] modes = {"Granted", "Consent required", "Denied", "Unavailable"};
        return variant + ": " + modes[status] + "; generation " + ledger.generation
                + "\nBinds " + countValue(variant, "bind") + "; access " + countValue(variant, "access")
                + "; consent " + countValue(variant, "consent") + "; RPC " + countValue(variant, "rpc")
                + "; tool calls " + countValue(variant, "call");
    }
}
