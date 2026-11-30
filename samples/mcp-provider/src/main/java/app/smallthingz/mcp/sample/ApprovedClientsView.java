package app.smallthingz.mcp.sample;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import app.smallthingz.mcp.provider.McpApproval;
import app.smallthingz.mcp.provider.McpProviderService;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class ApprovedClientsView extends LinearLayout {
    // Serialize operations across activity recreation. The worker exits after one idle second.
    private static final Executor WORKER = new ThreadPoolExecutor(0, 1, 1, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), work -> new Thread(work, "Sample MCP approvals"));

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Executor worker;
    private final Supplier<List<McpApproval>> listClients;
    private final Consumer<String> revokeClient;
    private final TextView feedback;
    private final Button refresh;
    private final Button revokeAll;
    private final LinearLayout entries;
    private final Map<String, ApprovalRow> rows = new HashMap<>();
    private boolean active;
    private boolean working;
    private long session;

    ApprovedClientsView(Context context) {
        this(context, context.getApplicationContext());
    }

    private ApprovedClientsView(Context context, Context app) {
        this(context, WORKER,
                () -> McpProviderService.approvedClients(app, SampleProviderService.class),
                key -> McpProviderService.revokeClient(app, SampleProviderService.class, key),
                () -> McpProviderService.revokeAll(app, SampleProviderService.class));
    }

    ApprovedClientsView(Context context, Executor worker, Supplier<List<McpApproval>> listClients,
                        Consumer<String> revokeClient, Runnable revokeAllAccess) {
        super(context);
        this.worker = worker;
        this.listClients = listClients;
        this.revokeClient = revokeClient;
        setOrientation(VERTICAL);

        TextView heading = new TextView(context);
        heading.setText(R.string.approved_clients);
        heading.setTextAppearance(android.R.style.TextAppearance_Material_Title);
        heading.setAccessibilityHeading(true);
        addView(heading);

        feedback = new TextView(context);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(feedback);

        entries = new LinearLayout(context);
        entries.setOrientation(VERTICAL);
        addView(entries);

        refresh = new Button(context);
        refresh.setText(R.string.approvals_refresh);
        refresh.setOnClickListener(view -> load());
        addView(refresh);

        revokeAll = new Button(context);
        revokeAll.setText(R.string.revoke_access);
        revokeAll.setOnClickListener(view -> request(revokeAllAccess, R.string.access_revoked, null));
        addView(revokeAll);
    }

    void resume() {
        active = true;
        load();
    }

    void pause() {
        if (!active) return;
        active = false;
        session++;
    }

    private void load() {
        request(null, 0, null);
    }

    private void request(Runnable revoke, int successMessage, ApprovalRow selected) {
        if (!active || working) return;
        working = true;
        long requestSession = session;
        refresh.setEnabled(false);
        revokeAll.setEnabled(false);
        feedback.setText(revoke == null ? R.string.approvals_loading : R.string.approvals_revoking);

        try {
            worker.execute(() -> {
                int message = 0;
                if (revoke != null) {
                    try {
                        revoke.run();
                        message = successMessage;
                    } catch (RuntimeException failure) {
                        message = R.string.revoke_failed;
                    }
                }
                List<McpApproval> approvals = null;
                if (selected == null || message != R.string.revoke_failed) {
                    try {
                        approvals = listClients.get();
                    } catch (RuntimeException failure) {
                        // Report the inventory error separately from any revocation result.
                    }
                }
                int resultMessage = message;
                List<McpApproval> result = approvals;
                main.post(() -> complete(requestSession, resultMessage, result, selected));
            });
        } catch (RejectedExecutionException failure) {
            complete(requestSession, revoke == null ? 0 : R.string.revoke_failed, null, selected);
        }
    }

    private void complete(long requestSession, int message, List<McpApproval> approvals, ApprovalRow selected) {
        working = false;
        if (!active) return;
        if (session != requestSession) {
            load();
            return;
        }

        refresh.setEnabled(true);
        revokeAll.setEnabled(true);
        if (selected != null && message == R.string.revoke_failed) {
            // Keep the same row and button so the user can retry without losing focus.
            feedback.setText(R.string.revoke_failed);
            return;
        }

        Context context = getContext();
        String actionFeedback = message == 0 ? "" : context.getString(message);
        int listMessage = approvals == null ? R.string.approvals_load_failed
                : approvals.isEmpty() ? R.string.approvals_empty : 0;
        if (listMessage != 0) {
            String listFeedback = context.getString(listMessage);
            actionFeedback = actionFeedback.isEmpty() ? listFeedback : actionFeedback + "\n" + listFeedback;
        }
        feedback.setText(actionFeedback);
        refresh.setText(approvals == null ? R.string.approvals_retry : R.string.approvals_refresh);
        boolean keyboardFocus = selected != null && selected.revoke.isFocused();
        boolean accessibilityFocus = selected != null && selected.revoke.isAccessibilityFocused();
        if (approvals == null && selected != null) {
            // Revocation succeeded, but we only know that this installation can be removed.
            rows.values().remove(selected);
            entries.removeView(selected);
        } else {
            renderApprovals(approvals == null ? Collections.emptyList() : approvals);
        }
        if (selected != null && selected.getParent() != entries) {
            if (keyboardFocus) refresh.requestFocus();
            if (accessibilityFocus) {
                refresh.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
            }
        }
    }

    private void renderApprovals(List<McpApproval> approvals) {
        Set<String> currentKeys = new HashSet<>();
        List<String> signingIds = new ArrayList<>(approvals.size());
        for (McpApproval approval : approvals) {
            currentKeys.add(approval.installationKey);
            signingIds.add(signingId(approval.signerSha256));
        }
        rows.entrySet().removeIf(entry -> {
            if (currentKeys.contains(entry.getKey())) return false;
            entries.removeView(entry.getValue());
            return true;
        });

        // SDK snapshots are ordered by installation key. Keep surviving views mounted.
        TreeSet<String> identifiers = new TreeSet<>(signingIds);
        for (int index = 0; index < approvals.size(); index++) {
            McpApproval approval = approvals.get(index);
            ApprovalRow row = rows.get(approval.installationKey);
            if (row == null) {
                row = new ApprovalRow(approval.installationKey);
                rows.put(approval.installationKey, row);
                entries.addView(row, index);
            }
            String id = signingIds.get(index);
            int shared = Math.max(commonPrefix(id, identifiers.lower(id)), commonPrefix(id, identifiers.higher(id)));
            row.bind(approval, id.substring(0, Math.max(8, shared + 1)));
        }
    }

    private static int commonPrefix(String id, String other) {
        int size = 0;
        while (other != null && size < id.length() && size < other.length()
                && id.charAt(size) == other.charAt(size)) size++;
        return size;
    }

    private static String signingId(List<String> signers) {
        if (signers.size() == 1) return signers.get(0);
        // All recorded signers contribute to the identifier, even when two sets share a certificate.
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(String.join(",", signers).getBytes(StandardCharsets.UTF_8));
            return String.format(Locale.ROOT, "set-%064x", new BigInteger(1, hash));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private final class ApprovalRow extends LinearLayout {
        private final TextView record;
        private final Button revoke;

        ApprovalRow(String installationKey) {
            super(ApprovedClientsView.this.getContext());
            setOrientation(VERTICAL);
            record = new TextView(getContext());
            addView(record);
            revoke = new Button(getContext());
            revoke.setText(R.string.revoke_client_access);
            revoke.setOnClickListener(view -> request(() -> revokeClient.accept(installationKey),
                    R.string.client_access_revoked, this));
            addView(revoke);
        }

        void bind(McpApproval approval, String signingId) {
            Context context = getContext();
            String installed = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM)
                    .format(new Date(approval.firstInstallTime));
            record.setText(context.getString(R.string.approval_summary, approval.packageName, installed,
                    approval.uid, String.join(", ", approval.scopeNames), signingId));
            revoke.setContentDescription(context.getString(R.string.revoke_client_description,
                    approval.packageName, installed, approval.uid, signingId));
        }
    }
}
