package app.smallthingz.mcp.sample;

import android.content.Context;
import android.content.SharedPreferences;

final class SampleSettings {
    static final String SHOW_DETAILS = "showDetails";

    private SampleSettings() {}

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("sample", Context.MODE_PRIVATE);
    }

    static synchronized boolean showDetails(SharedPreferences settings) {
        return settings.getBoolean(SHOW_DETAILS, false);
    }

    static synchronized void updateLocally(SharedPreferences settings, boolean enabled) {
        settings.edit().putBoolean(SHOW_DETAILS, enabled).apply();
    }

    static synchronized boolean save(SharedPreferences settings, boolean enabled) {
        boolean previous = showDetails(settings);
        if (settings.edit().putBoolean(SHOW_DETAILS, enabled).commit()) return true;
        // A failed commit can still update the in-memory value that the UI and tools read.
        updateLocally(settings, previous);
        return false;
    }
}
