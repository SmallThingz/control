package app.smallthingz.mcp.provider;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Map;
import java.util.List;
import org.json.JSONException;

/** Private to the provider app. Approval requires an explicit interaction with this window. */
public final class McpConsentActivity extends Activity {
    private Grants.Pending pending;
    private boolean bound;
    private String service;
    private String callerKey;
    private long revision;
    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (!isFinishing() && !isDestroyed()) showPending();
        }
        @Override public void onServiceDisconnected(ComponentName name) { finish(); }
        @Override public void onBindingDied(ComponentName name) { finish(); }
        @Override public void onNullBinding(ComponentName name) { finish(); }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setResult(RESULT_CANCELED);
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        try {
            Uri uri = getIntent().getData();
            if (uri == null || !McpProviderService.CONSENT_SCHEME.equals(uri.getScheme())
                    || !getPackageName().equals(uri.getAuthority())) throw new SecurityException();
            List<String> ids = uri.getPathSegments();
            if (ids.size() != 3) throw new SecurityException();
            service = ids.get(0);
            callerKey = ids.get(1);
            revision = Grants.cutoff(ids.get(2));
            ComponentName provider = ComponentName.unflattenFromString(service);
            if (provider == null || !getPackageName().equals(provider.getPackageName())
                    || !provider.flattenToString().equals(service)) throw new SecurityException();
            ServiceInfo info = getPackageManager().getServiceInfo(provider, 0);
            if (!info.enabled || !Application.getProcessName().equals(info.processName)) throw new SecurityException();
            // Populate the current catalog even when only the consent Activity was restored.
            bound = bindService(new Intent(McpProviderService.ACTION).setComponent(provider), connection,
                    Context.BIND_AUTO_CREATE);
            if (!bound) finish();
        } catch (RuntimeException | PackageManager.NameNotFoundException invalid) { finish(); }
    }

    private void showPending() {
        if (pending != null) return;
        Window window = getWindow();
        final CharSequence label, providerLabel;
        try {
            pending = Grants.get(this).current(service, callerKey, revision, getClass().getName(), this);
            PackageManager pm = getPackageManager();
            label = pm.getApplicationLabel(pm.getApplicationInfo(pending.caller.packageName, 0));
            ComponentName provider = ComponentName.unflattenFromString(pending.service);
            if (provider == null || !getPackageName().equals(provider.getPackageName())) throw new SecurityException();
            ServiceInfo service = pm.getServiceInfo(provider, 0);
            providerLabel = pm.getApplicationLabel(service.applicationInfo);
        } catch (RuntimeException | PackageManager.NameNotFoundException invalid) { finish(); return; }

        setTitle(R.string.mcp_consent_title);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int inset = Math.round(20 * getResources().getDisplayMetrics().density);
        body.setPadding(inset, inset, inset, inset);
        ScrollView scroll = new ScrollView(this);
        scroll.setId(R.id.mcp_consent_scope_scroll);
        LinearLayout scopes = new LinearLayout(this);
        scopes.setOrientation(LinearLayout.VERTICAL);
        TextView caller = new TextView(this);
        caller.setText(getString(R.string.mcp_consent_requester, safeLabel(label), pending.caller.packageName));
        scopes.addView(caller);
        TextView providing = new TextView(this);
        providing.setText(getString(R.string.mcp_consent_provider, safeLabel(providerLabel), pending.service));
        scopes.addView(providing);
        TextView duration = new TextView(this);
        duration.setText(R.string.mcp_consent_duration);
        scopes.addView(duration);
        for (Map.Entry<String, String> scope : pending.scopes.entrySet()) {
            TextView row = new TextView(this);
            row.setPadding(0, inset / 2, 0, 0);
            row.setText(scope.getKey() + "\n" + scope.getValue());
            scopes.addView(row);
        }
        scroll.addView(scopes);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, -2, 1));
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button deny = new Button(this);
        deny.setText(R.string.mcp_consent_deny);
        deny.setOnClickListener(v -> deny());
        Button allow = new Button(this);
        allow.setText(R.string.mcp_consent_allow);
        allow.setFilterTouchesWhenObscured(true);
        allow.setOnTouchListener((v, event) -> (event.getFlags() & MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0);
        allow.setOnClickListener(v -> approve());
        // Share the available width so a large label cannot push the other decision offscreen.
        for (Button decision : new Button[]{deny, allow}) {
            decision.setMaxLines(Integer.MAX_VALUE);
            decision.setHorizontallyScrolling(false);
            actions.addView(decision, new LinearLayout.LayoutParams(0, -2, 1));
        }
        body.addView(actions);
        setContentView(body);
        // Keep the floating theme's width policy and let the scroll body absorb the height limit.
        window.setLayout(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT);
        window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        window.setWindowAnimations(R.style.McpConsentWindowAnimations);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowManager.LayoutParams attributes = window.getAttributes();
            attributes.setFitInsetsTypes(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            attributes.setFitInsetsSides(WindowInsets.Side.all());
            window.setAttributes(attributes);
        }
    }

    private static String safeLabel(CharSequence label) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < label.length() && out.length() < 100; ) {
            int cp = Character.codePointAt(label, i);
            i += Character.charCount(cp);
            if (!Character.isISOControl(cp) && Character.getType(cp) != Character.FORMAT
                    && cp != 0x2028 && cp != 0x2029) out.appendCodePoint(cp);
        }
        return out.toString();
    }

    private void approve() {
        if (isFinishing() || !hasWindowFocus() || pending == null) return;
        try {
            Grants.get(this).approve(pending, pending.scopes.keySet(), this);
            setResult(RESULT_OK);
        } catch (RuntimeException | JSONException rejected) { setResult(RESULT_CANCELED); }
        finish();
    }

    private void deny() {
        if (isFinishing() || !hasWindowFocus() || pending == null) return;
        try {
            Grants.get(this).cancel(pending);
        } catch (RuntimeException failure) { return; }
        finish();
    }

    @Override protected void onStart() {
        super.onStart();
        McpUi.consentVisible(this, true);
    }
    @Override protected void onStop() {
        McpUi.consentVisible(this, false);
        super.onStop();
    }
    @Override protected void onDestroy() {
        if (bound) unbindService(connection);
        super.onDestroy();
    }
}
