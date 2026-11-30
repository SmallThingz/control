package app.smallthingz.mcp.sample;

import android.content.Context;
import android.os.Looper;
import android.view.View;
import app.smallthingz.mcp.provider.McpApproval;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public final class ApprovedClientsViewTest {
    private static final String SIGNER = "54373285aa21746c8f80ccfba6beedbee0b605aafa243d61e676e3558f881d38";
    private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
    private final List<McpApproval> approvals = new ArrayList<>();
    private Context context;
    private ApprovedClientsView view;
    private boolean failLoad;
    private boolean failRevoke;
    private String revokedKey;
    private int revokeAllCount;

    @Before public void setUp() {
        context = RuntimeEnvironment.getApplication();
        view = new ApprovedClientsView(context, tasks::addLast, () -> {
            checkWorker();
            if (failLoad) throw new IllegalStateException("test load failure");
            return new ArrayList<>(approvals);
        }, key -> {
            checkWorker();
            revokedKey = key;
            if (failRevoke) throw new IllegalStateException("test revoke failure");
            approvals.removeIf(approval -> approval.installationKey.equals(key));
        }, () -> {
            checkWorker();
            revokeAllCount++;
            approvals.clear();
        });
    }

    @Test public void selectedInstallationAndRevokeAllRefreshTheList() throws Exception {
        McpApproval first = approval("example.reader", 10234);
        String secondSigner = SIGNER.substring(0, 8) + "b" + SIGNER.substring(9);
        McpApproval second = approval("example.reader", 10234, secondSigner);
        approvals.add(first);
        approvals.add(second);
        view.resume();
        runNext();

        List<View> actions = matching(context.getString(R.string.revoke_client_access));
        assertEquals(2, actions.size());
        String firstId = SIGNER.substring(0, 9);
        String secondId = secondSigner.substring(0, 9);
        assertTrue(visible("Signing ID " + firstId));
        assertTrue(visible("Signing ID " + secondId));
        assertTrue(actions.get(0).getContentDescription().toString().endsWith(firstId));
        assertTrue(actions.get(1).getContentDescription().toString().endsWith(secondId));
        assertFalse(visible(SIGNER));
        assertTrue(actions.get(1).performClick());
        runNext();
        assertEquals(second.installationKey, revokedKey);
        assertEquals(0, revokeAllCount);
        assertTrue(visible(context.getString(R.string.client_access_revoked)));
        assertEquals(1, matching(context.getString(R.string.revoke_client_access)).size());

        assertTrue(matching(context.getString(R.string.revoke_access)).get(0).performClick());
        runNext();
        assertEquals(1, revokeAllCount);
        assertTrue(visible(context.getString(R.string.approvals_empty)));
    }

    @Test public void failedRevokeKeepsTheFocusedButtonAndSuccessfulRetryMovesToRefresh() throws Exception {
        McpApproval client = approval("example.reader", 10234);
        approvals.add(client);
        view.resume();
        runNext();
        View action = matching(context.getString(R.string.revoke_client_access)).get(0);
        View refresh = matching(context.getString(R.string.approvals_refresh)).get(0);
        refresh.setFocusableInTouchMode(true);
        focus(action);

        failRevoke = true;
        assertTrue(action.performClick());
        runNext();
        assertEquals(client.installationKey, revokedKey);
        assertTrue(visible(context.getString(R.string.revoke_failed)));
        assertSame(action, matching(context.getString(R.string.revoke_client_access)).get(0));
        assertSame(action, view.findFocus());

        failRevoke = false;
        assertTrue(action.performClick());
        runNext();
        assertSame(refresh, view.findFocus());
        assertTrue(visible(context.getString(R.string.approvals_empty)));
    }

    @Test public void completedRevokeKeepsFocusOnAnotherApprovalTheUserSelected() throws Exception {
        checkFocusAfterRevoke(false);
    }

    @Test public void failedReloadAfterRevokeKeepsFocusOnAnotherApprovalAndOffersRetry() throws Exception {
        checkFocusAfterRevoke(true);
        assertTrue(visible(context.getString(R.string.approvals_load_failed)));
        assertTrue(matching(context.getString(R.string.approvals_retry)).get(0).isEnabled());
    }

    private void checkFocusAfterRevoke(boolean reloadFails) throws Exception {
        approvals.add(approval("example.first", 10234));
        approvals.add(approval("example.second", 10235));
        view.resume();
        runNext();
        List<View> actions = matching(context.getString(R.string.revoke_client_access));
        View selected = actions.get(0);
        View other = actions.get(1);
        focus(selected);
        assertTrue(selected.performClick());
        focus(other);
        failLoad = reloadFails;
        runNext();
        assertEquals(1, matching(context.getString(R.string.revoke_client_access)).size());
        assertSame(other, matching(context.getString(R.string.revoke_client_access)).get(0));
        assertSame(other, view.findFocus());
    }

    @Test public void failedLoadAllowsRetryAndShowsEmptyState() throws Exception {
        failLoad = true;
        view.resume();
        assertTrue(visible(context.getString(R.string.approvals_loading)));
        runNext();
        assertTrue(visible(context.getString(R.string.approvals_load_failed)));
        assertTrue(matching(context.getString(R.string.revoke_access)).get(0).isEnabled());

        failLoad = false;
        assertTrue(matching(context.getString(R.string.approvals_retry)).get(0).performClick());
        runNext();
        assertTrue(visible(context.getString(R.string.approvals_empty)));
    }

    @Test public void pausedLoadCannotRenderIntoTheNextResume() throws Exception {
        approvals.add(approval("example.obsolete", 10234));
        view.resume();
        view.pause();
        view.resume();
        assertEquals(1, tasks.size());
        runNext();
        assertFalse(visible("example.obsolete"));
        assertEquals(1, tasks.size());

        approvals.clear();
        approvals.add(approval("example.current", 10235));
        runNext();
        assertTrue(visible("example.current"));
    }

    private static McpApproval approval(String packageName, int uid) {
        return approval(packageName, uid, SIGNER);
    }

    private static McpApproval approval(String packageName, int uid, String signer) {
        String key = uid + ":" + packageName + ":1620000000000:" + signer;
        return ReflectionHelpers.callConstructor(McpApproval.class,
                from(String.class, key), from(long.class, 1L), from(List.class, List.of("get_status")));
    }

    private static void focus(View target) {
        target.setFocusableInTouchMode(true);
        assertTrue(target.requestFocus());
    }

    private static void checkWorker() {
        assertNotEquals(Looper.getMainLooper(), Looper.myLooper());
    }

    private void runNext() throws Exception {
        FutureTask<Void> task = new FutureTask<>(tasks.removeFirst(), null);
        new Thread(task, "Sample approval test worker").start();
        task.get(5, TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private List<View> matching(String text) {
        ArrayList<View> result = new ArrayList<>();
        view.findViewsWithText(result, text, View.FIND_VIEWS_WITH_TEXT);
        return result;
    }

    private boolean visible(String text) {
        return !matching(text).isEmpty();
    }
}
