package app.smallthingz.control.qa.mcpprovider;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.LinkedHashMap;
import java.util.Map;

/** All access holds this monitor. Grants/tokens are process-local; only modes/counters persist. */
final class FixtureState {
    static final String[] VARIANTS = {"plain", "missing", "long"};
    private static FixtureState instance;
    final Map<String, GrantLedger> grants = new LinkedHashMap<>();
    private final SharedPreferences preferences;
    private final Map<String, android.app.PendingIntent> pendingIntents = new LinkedHashMap<>();

    static synchronized FixtureState get(Context context) {
        if (instance == null) instance = new FixtureState(context.getApplicationContext());
        return instance;
    }

    private FixtureState(Context context) {
        preferences = context.getSharedPreferences("fixture", Context.MODE_PRIVATE);
        for (String variant : VARIANTS) grants.put(variant, GrantLedger.restore(
                preferences.getInt(variant + ".mode", GrantLedger.CONSENT_REQUIRED),
                preferences.getLong(variant + ".generation", 0)));
    }

    GrantLedger ledger(String variant) {
        GrantLedger ledger = grants.get(variant);
        if (ledger == null) throw new IllegalArgumentException("Unknown fixture service");
        return ledger;
    }

    void cancelConsent(String variant) {
        android.app.PendingIntent intent = pendingIntents.remove(variant);
        if (intent != null) intent.cancel();
    }

    void rememberConsent(String variant, android.app.PendingIntent intent) {
        cancelConsent(variant);
        pendingIntents.put(variant, intent);
    }

    void save(String variant) {
        GrantLedger g = ledger(variant);
        if (!g.hasPending()) cancelConsent(variant);
        if (!preferences.edit().putInt(variant + ".mode", g.mode)
                .putLong(variant + ".generation", g.generation)
                .remove(variant + ".identity").commit()) {
            g.reset(GrantLedger.UNAVAILABLE);
            throw new IllegalStateException("Fixture persistence failed");
        }
    }

    void count(String variant, String event) {
        ledger(variant);
        String key = variant + ".count." + event;
        long value = preferences.getLong(key, 0);
        if (!preferences.edit().putLong(key, value == Long.MAX_VALUE ? value : value + 1).commit())
            throw new IllegalStateException("Fixture counter persistence failed");
    }

    long countValue(String variant, String event) { return preferences.getLong(variant + ".count." + event, 0); }

    String summary(String variant) {
        GrantLedger g = ledger(variant);
        String[] modes = {"Granted", "Consent required", "Denied", "Unavailable"};
        return variant + ": " + modes[g.mode] + "; generation " + g.generation
                + "\nBinds " + countValue(variant, "bind") + "; access " + countValue(variant, "access")
                + "; consent " + countValue(variant, "consent") + "; RPC " + countValue(variant, "rpc")
                + "; tool calls " + countValue(variant, "call");
    }
}
