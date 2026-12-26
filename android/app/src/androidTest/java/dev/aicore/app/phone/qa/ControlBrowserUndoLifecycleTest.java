package dev.aicore.app.phone.qa;

import android.app.Activity;
import android.os.Build;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Owned non-debuggable QA package/private-display only, after the normal batch.
 * No external URL, user data, account, permission, or global accessibility mutation. */
@RunWith(AndroidJUnit4.class)
public final class ControlBrowserUndoLifecycleTest {
    private static final String UNDO = "browser_undo_close_tab";
    private static final String ADDRESS = "rc_browser_address_hint";
    private static final String DRAFT = "synthetic closed tab draft";

    @Test public void activeDismissedAndExpiredNoticeAcrossActualRecreation() {
        try (ControlUiDriver ui = new ControlUiDriver()) {
            Activity activity = ui.launch();
            ui.home();
            // Use the real production timeout; a QA environment with an extended
            // accessibility timeout is not admitted to this bounded timing fixture.
            AccessibilityManager a11y = activity.getSystemService(AccessibilityManager.class);
            long timeout = Build.VERSION.SDK_INT >= 29 && a11y != null
                    ? a11y.getRecommendedTimeoutMillis(5000, AccessibilityManager.FLAG_CONTENT_TEXT |
                        AccessibilityManager.FLAG_CONTENT_CONTROLS) : 5000L;
            assertEquals("Private QA fixture requires the unmodified five-second timeout", 5000L, timeout);
            ui.click("rc_open_browser");
            ui.expectBrowserTabs(1, false);
            ui.expectEditor(ADDRESS, "");
            ui.expectText("rc_browser_history_empty");

            closeSyntheticSecondTab(ui);
            ui.recreate(); // Real admitted Activity replacement, not a method or fake clock.
            ui.expectEnabled(UNDO, true);
            ui.click(UNDO);
            ui.expectBrowserTabs(2, false);
            ui.expectEditor(ADDRESS, DRAFT);
            assertFalse("Undo must be one shot", ui.hasAction(UNDO));
            ui.phase("offline_tab_undo_recreation_restored_exact_draft_once");

            ui.click("rc_browser_tabs");
            ui.expectBrowserTabs(2, true);
            ui.closeBlankTab(2);
            ui.expectEnabled(UNDO, true);
            ui.dismissBrowserTabUndo();
            ui.recreate();
            assertFalse("Dismissed Undo revived after recreation", ui.hasAction(UNDO));
            ui.expectBrowserTabs(1, false);
            ui.phase("offline_tab_undo_dismissed_notice_not_revived");

            closeSyntheticSecondTab(ui);
            long observed = SystemClock.elapsedRealtime();
            // Ensure a fresh five-second delay started on recreation would still
            // be visibly wrong at the original deadline. Do not adjust settings.
            SystemClock.sleep(1200L);
            ui.recreate();
            assertTrue("Private QA recreation exceeded the active-notice proof window",
                    SystemClock.elapsedRealtime() < observed + timeout - 400L);
            ui.expectEnabled(UNDO, true);
            long checkAt = observed + timeout + 200L;
            for (long remaining; (remaining=checkAt-SystemClock.elapsedRealtime())>0;)
                SystemClock.sleep(Math.min(50L, remaining));
            boolean stillVisible = ui.hasAction(UNDO);
            // Observation must precede even the earliest possible reset deadline.
            // Otherwise a delayed test could accidentally pass the regression.
            assertTrue("Private QA observation missed the deadline discrimination window",
                    SystemClock.elapsedRealtime() < observed + timeout + 1000L);
            assertFalse("Recreation incorrectly restarted the Undo timeout", stillVisible);
            ui.recreate();
            assertFalse("Expired notice revived after recreation", ui.hasAction(UNDO));
            ui.expectBrowserTabs(1, false);
            ui.back();
            ui.home();
            ui.phase("offline_tab_undo_original_deadline_not_reset");
        }
    }

    private static void closeSyntheticSecondTab(ControlUiDriver ui) {
        ui.click("rc_browser_tabs");
        ui.expectBrowserTabs(1, true);
        ui.newBrowserTab();
        ui.expectBrowserTabs(2, false);
        ui.edit(ADDRESS, DRAFT);
        ui.click("rc_browser_tabs");
        ui.expectBrowserTabs(2, true);
        ui.closeBlankTab(2);
        ui.expectBrowserTabs(1, true);
        ui.expectEnabled(UNDO, true);
    }
}
