package smallthingz.ui.cloudqa;

import static android.view.WindowManager.LayoutParams.*;

/** No Android runtime or device: checks that late repair cannot manufacture admission evidence. */
public final class AdmissionRecordTest {
    private static final int FLAGS = FLAG_ALT_FOCUSABLE_IM | FLAG_SECURE;
    private static final int SOFT = SOFT_INPUT_STATE_ALWAYS_HIDDEN | SOFT_INPUT_ADJUST_NOTHING;
    private static int checks;

    public static void main(String[] args) {
        AdmissionRecord good = new AdmissionRecord();
        good.prepared(false, FLAGS, SOFT, 10);
        good.resumed(false, FLAGS, SOFT, 10);
        good.attached(FLAGS, SOFT | SOFT_INPUT_IS_FORWARD_NAVIGATION, 11);
        check(good.complete());
        good.resumed(true, FLAGS, SOFT, 12); // A subsequent dialog focus cycle is permitted.
        check(good.resumedAt == 10 && good.attachedAt == 11);

        reject(() -> new AdmissionRecord().prepared(true, FLAGS, SOFT, 10));
        reject(() -> new AdmissionRecord().resumed(false, FLAGS, SOFT, 10));
        reject(() -> new AdmissionRecord().attached(FLAGS, SOFT, 10));
        reject(() -> AdmissionRecord.requireIsolated(0, SOFT));
        reject(() -> AdmissionRecord.requireIsolated(FLAGS | FLAG_NOT_FOCUSABLE, SOFT));
        reject(() -> AdmissionRecord.requireIsolated(FLAGS, SOFT_INPUT_STATE_UNCHANGED));
        AdmissionRecord changed = new AdmissionRecord();
        changed.prepared(false, FLAGS, SOFT, 10);
        reject(() -> changed.resumed(true, FLAGS, SOFT, 11));
        reject(() -> changed.resumed(false, 0, SOFT, 11));
        reject(() -> changed.resumed(false, FLAGS, SOFT, 9));
        changed.resumed(false, FLAGS, SOFT, 11);
        reject(() -> changed.attached(0, SOFT, 12));
        check(!changed.complete());
        System.out.println("AdmissionRecord: " + checks + " checks passed");
    }

    private static void check(boolean value) {
        checks++;
        if (!value) throw new AssertionError();
    }
    private static void reject(Runnable action) {
        checks++;
        try { action.run(); } catch (IllegalStateException expected) { return; }
        throw new AssertionError("Unsafe or out-of-order admission accepted");
    }
}
