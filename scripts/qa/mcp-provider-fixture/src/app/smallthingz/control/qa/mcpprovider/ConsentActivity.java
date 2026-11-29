package app.smallthingz.control.qa.mcpprovider;

import android.app.Activity;
import android.os.Bundle;
import android.widget.LinearLayout;

/** Private, one-shot provider consent; Intent extras alone can never create a grant. */
public final class ConsentActivity extends Activity {
    private String variant, token;
    private long revision;
    private boolean decided;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        variant = getIntent().getStringExtra("variant");
        token = getIntent().getStringExtra("token");
        revision = getIntent().getLongExtra("revision", 0);
        if (!isInMultiWindowMode() || !isPending()) { finish(); return; }
        LinearLayout body = FixtureUi.body(this);
        FixtureUi.text(this, body, "Allow Control QA to use this fixture?");
        FixtureUi.text(this, body, CallerIdentity.QA_PACKAGE + "\nPinned SHA-256: " + TrustedCaller.SHA256 + "\nService: " + variant
                + "\nScopes: fixture_status and fixture_echo. Read-only synthetic data; no network or device changes.");
        FixtureUi.button(this, body, "Allow these two tools", () -> decide(true));
        FixtureUi.button(this, body, "Deny", () -> decide(false));
    }

    @Override protected void onResume() {
        super.onResume();
        if (!isInMultiWindowMode() || !isPending()) finish();
    }

    @Override public void onMultiWindowModeChanged(boolean multiWindow, android.content.res.Configuration config) {
        super.onMultiWindowModeChanged(multiWindow, config);
        if (!multiWindow) finish();
    }

    private boolean isPending() {
        FixtureState state = FixtureState.get(this);
        synchronized (state) {
            return state.grants.containsKey(variant)
                    && state.ledger(variant).pending(CallerIdentity.current(this), token, revision);
        }
    }

    private void decide(boolean allow) {
        if (decided || !isInMultiWindowMode() || !hasWindowFocus() || isFinishing() || isDestroyed()) return;
        decided = true;
        setResult(recordDecision(allow, allow ? "grant" : "deny") && allow ? RESULT_OK : RESULT_CANCELED);
        finish();
    }

    private boolean recordDecision(boolean allow, String event) {
        FixtureState state = FixtureState.get(this);
        synchronized (state) {
            if (!state.grants.containsKey(variant)
                    || !state.ledger(variant).decide(CallerIdentity.current(this), token, revision, allow)) {
                return false;
            }
            try {
                state.save(variant, event);
            } catch (IllegalStateException failure) {
                return false;
            }
            return true;
        }
    }

    @Override protected void onDestroy() {
        if (isFinishing() && !decided) recordDecision(false, null);
        super.onDestroy();
    }
}
