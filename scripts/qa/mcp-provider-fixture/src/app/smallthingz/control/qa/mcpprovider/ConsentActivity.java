package app.smallthingz.control.qa.mcpprovider;

import android.app.Activity;
import android.os.Bundle;
import android.widget.LinearLayout;

/** Private, one-shot provider consent; Intent extras alone can never create a grant. */
public final class ConsentActivity extends Activity {
    private String variant, token;
    private boolean decided;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        variant = getIntent().getStringExtra("variant");
        token = getIntent().getStringExtra("token");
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
            if (!state.grants.containsKey(variant)) return false;
            boolean pending = state.ledger(variant).pending(token, CallerIdentity.current(this));
            state.save(variant);
            return pending;
        }
    }

    private void decide(boolean allow) {
        if (decided || !hasWindowFocus() || isFinishing() || isDestroyed()) return;
        FixtureState state = FixtureState.get(this);
        synchronized (state) {
            if (!state.grants.containsKey(variant)) { finish(); return; }
            decided = true;
            boolean accepted = state.ledger(variant).decide(token, CallerIdentity.current(this), allow);
            if (accepted) { state.save(variant); state.count(variant, allow ? "grant" : "deny"); }
            setResult(accepted && allow ? RESULT_OK : RESULT_CANCELED);
        }
        finish();
    }

    @Override protected void onDestroy() {
        if (isFinishing() && !decided && variant != null) {
            FixtureState state = FixtureState.get(this);
            synchronized (state) {
                if (state.grants.containsKey(variant)
                        && state.ledger(variant).decide(token, CallerIdentity.current(this), false)) state.save(variant);
            }
        }
        super.onDestroy();
    }
}
