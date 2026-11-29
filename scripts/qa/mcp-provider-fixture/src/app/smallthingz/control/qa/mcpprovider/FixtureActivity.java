package app.smallthingz.control.qa.mcpprovider;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Operator-owned revocation/availability controls only; there is deliberately no grant shortcut. */
public final class FixtureActivity extends Activity {
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (!isInMultiWindowMode()) finish();
    }
    @Override protected void onResume() {
        super.onResume();
        if (!isInMultiWindowMode()) { finish(); return; }
        render();
    }

    @Override public void onMultiWindowModeChanged(boolean multiWindow, android.content.res.Configuration config) {
        super.onMultiWindowModeChanged(multiWindow, config);
        if (!multiWindow) finish();
    }

    private void render() {
        if (isFinishing()) return;
        LinearLayout body = FixtureUi.body(this);
        FixtureUi.text(this, body, "Control MCP provider QA fixture");
        FixtureUi.text(this, body, "Only the pinned Control QA signer may request consent. Grants survive provider process restart for the same caller installation. No credentials or production access.");
        FixtureState state = FixtureState.get(this);
        synchronized (state) {
            for (String variant : FixtureState.VARIANTS) {
                FixtureUi.text(this, body, state.summary(variant));
                FixtureUi.button(this, body, variant + ": Revoke / allow new consent", () -> reset(variant, GrantLedger.CONSENT_REQUIRED));
                FixtureUi.button(this, body, variant + ": Deny requests", () -> reset(variant, GrantLedger.DENIED));
                FixtureUi.button(this, body, variant + ": Temporarily unavailable", () -> reset(variant, GrantLedger.UNAVAILABLE));
            }
        }
        FixtureUi.button(this, body, "Refresh counters", this::render);
    }

    private void reset(String variant, int mode) {
        if (!hasWindowFocus() || isFinishing() || isDestroyed()) return;
        FixtureState state = FixtureState.get(this);
        synchronized (state) {
            state.cancelConsent(variant);
            state.ledger(variant).reset(mode);
            state.save(variant);
            state.count(variant, "revoke");
        }
        render();
    }
}

final class FixtureUi {
    static LinearLayout body(Activity activity) {
        ScrollView scroll = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(16 * activity.getResources().getDisplayMetrics().density);
        body.setPadding(padding, padding, padding, padding);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets safe = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                    | android.view.WindowInsets.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        activity.getWindow().setHideOverlayWindows(true);
        scroll.addView(body);
        activity.setContentView(scroll);
        return body;
    }

    static void text(Activity activity, LinearLayout body, String text) {
        TextView view = new TextView(activity);
        view.setText(text); view.setTextSize(16);
        body.addView(view);
    }

    static void button(Activity activity, LinearLayout body, String text, Runnable action) {
        Button button = new Button(activity);
        button.setText(text);
        button.setMinHeight(Math.round(48 * activity.getResources().getDisplayMetrics().density));
        button.setFilterTouchesWhenObscured(true);
        button.setOnClickListener(v -> {
            if (activity.hasWindowFocus() && !activity.isFinishing() && !activity.isDestroyed()) action.run();
        });
        body.addView(button, new LinearLayout.LayoutParams(-1, -2));
    }
}
