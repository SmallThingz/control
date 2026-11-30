package app.smallthingz.mcp.sample;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import app.smallthingz.mcp.provider.McpProviderService;
import app.smallthingz.mcp.provider.McpUi;

public final class MainActivity extends Activity {
    private static final String DIALOG_SHOWING = "dialogShowing";

    private SharedPreferences settings;
    private Switch showDetails;
    private ScrollView menu;
    private Button openStatus;
    private View statusDialog;
    private TextView statusMessage;
    private Button closeStatus;
    private OnBackInvokedCallback dialogBack;
    private final SharedPreferences.OnSharedPreferenceChangeListener onSettingChanged =
            (preferences, key) -> refreshSetting();
    private final CompoundButton.OnCheckedChangeListener onSwitchChanged =
            (button, enabled) -> SampleSettings.updateLocally(settings, enabled);

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        settings = SampleSettings.preferences(this);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);

        TextView heading = new TextView(this);
        heading.setText(R.string.app_name);
        heading.setTextAppearance(android.R.style.TextAppearance_Material_Headline);
        content.addView(heading);

        showDetails = new Switch(this);
        showDetails.setText(R.string.show_details);
        showDetails.setMinHeight(Math.round(48 * getResources().getDisplayMetrics().density));
        content.addView(showDetails);

        openStatus = new Button(this);
        openStatus.setText(R.string.open_status);
        openStatus.setOnClickListener(view -> showStatusDialog());
        content.addView(openStatus);

        Button revoke = new Button(this);
        revoke.setText(R.string.revoke_access);
        revoke.setOnClickListener(view -> revokeAccess(revoke));
        content.addView(revoke);

        menu = new ScrollView(this);
        menu.addView(content);

        FrameLayout window = new FrameLayout(this);
        window.addView(menu, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        statusDialog = createStatusDialog(padding);
        window.addView(statusDialog, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (Build.VERSION.SDK_INT >= 35) {
            window.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }
        setContentView(window);
        if (savedInstanceState != null && savedInstanceState.getBoolean(DIALOG_SHOWING)) {
            showStatusDialog();
        }
    }

    private View createStatusDialog(int padding) {
        FrameLayout overlay = new FrameLayout(this);
        overlay.setVisibility(View.GONE);
        overlay.setClickable(true);
        overlay.setBackgroundColor(0x66000000);
        overlay.setAccessibilityPaneTitle(getString(R.string.status_title));

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(padding, padding, padding, padding);
        panel.setBackgroundColor(Color.WHITE);

        TextView title = new TextView(this);
        title.setText(R.string.status_title);
        title.setTextAppearance(android.R.style.TextAppearance_Material_Title);
        title.setAccessibilityHeading(true);
        panel.addView(title);

        statusMessage = new TextView(this);
        statusMessage.setPadding(0, padding / 2, 0, padding / 2);
        panel.addView(statusMessage);

        closeStatus = new Button(this);
        closeStatus.setText(android.R.string.ok);
        closeStatus.setOnClickListener(view -> closeStatusDialog());
        LinearLayout.LayoutParams buttonPlacement = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        buttonPlacement.gravity = Gravity.END;
        panel.addView(closeStatus, buttonPlacement);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        FrameLayout.LayoutParams placement = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        placement.setMargins(padding, padding, padding, padding);
        overlay.addView(scroll, placement);
        return overlay;
    }

    @Override protected void onStart() {
        super.onStart();
        settings.registerOnSharedPreferenceChangeListener(onSettingChanged);
        refreshSetting();
    }

    @Override protected void onResume() {
        super.onResume();
        McpUi.attach(this);
    }

    @Override protected void onPause() {
        McpUi.detach(this);
        super.onPause();
    }

    @Override protected void onStop() {
        settings.unregisterOnSharedPreferenceChangeListener(onSettingChanged);
        super.onStop();
    }

    @Override protected void onDestroy() {
        unregisterDialogBack();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean(DIALOG_SHOWING, statusDialog.getVisibility() == View.VISIBLE);
        super.onSaveInstanceState(state);
    }

    // API 33+ routes Back through the callback registered when the panel opens.
    @SuppressLint("GestureBackNavigation")
    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                && statusDialog.getVisibility() == View.VISIBLE) {
            closeStatusDialog();
        } else {
            super.onBackPressed();
        }
    }

    private void refreshSetting() {
        boolean detailed = SampleSettings.showDetails(settings);
        showDetails.setOnCheckedChangeListener(null);
        showDetails.setChecked(detailed);
        showDetails.setOnCheckedChangeListener(onSwitchChanged);
        statusMessage.setText(detailed ? R.string.status_detail : R.string.status_brief);
    }

    boolean showStatusDialog() {
        if (statusDialog.getVisibility() == View.VISIBLE) return false;
        // Keep the dialog in the activity's window so the SDK still checks the same focused screen.
        menu.setVisibility(View.INVISIBLE);
        statusDialog.setVisibility(View.VISIBLE);
        closeStatus.requestFocus();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            dialogBack = new OnBackInvokedCallback() {
                @Override public void onBackInvoked() {
                    if (dialogBack == this) closeStatusDialog();
                }
            };
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, dialogBack);
        }
        return true;
    }

    private void closeStatusDialog() {
        unregisterDialogBack();
        statusDialog.setVisibility(View.GONE);
        menu.setVisibility(View.VISIBLE);
        openStatus.requestFocus();
    }

    private void unregisterDialogBack() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && dialogBack != null) {
            OnBackInvokedCallback callback = dialogBack;
            dialogBack = null;
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(callback);
        }
    }

    private void revokeAccess(Button button) {
        button.setEnabled(false);
        Context app = getApplicationContext();
        new Thread(() -> {
            int message;
            try {
                McpProviderService.revokeAll(app, SampleProviderService.class);
                message = R.string.access_revoked;
            } catch (RuntimeException failure) {
                message = R.string.revoke_failed;
            }
            int feedback = message;
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    button.setEnabled(true);
                    Toast.makeText(this, feedback, Toast.LENGTH_SHORT).show();
                }
            });
        }, "Revoke sample MCP access").start();
    }
}
