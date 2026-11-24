package dev.aicore.app.phone.qa;

import static android.view.WindowManager.LayoutParams.*;

/** JVM state-machine checks. No Activity, Android runtime, emulator or device is instantiated. */
public final class AdmissionRecordTest {
    private static final int FLAGS = FLAG_ALT_FOCUSABLE_IM | FLAG_SECURE;
    private static final int SOFT = SOFT_INPUT_STATE_ALWAYS_HIDDEN | SOFT_INPUT_ADJUST_NOTHING;
    private static int checks;

    public static void main(String[] args) {
        originalAdmissionStillRequiresPreAttachmentPolicy();
        preservedWindowRequiresNewLifecycleAndSingleUseTransfer();
        unownedIncompleteAndNormallyFinishedWindowsCannotTransfer();
        identityMustMatchByReference();
        unsafeSubmittedFlagsCannotBeRepairedIntoEvidence();
        detachInvalidatesPreservation();
        replacementPreparationMustLeaveSubmittedParametersUntouched();
        appSecurityMayClearAfterPreservedPreparation();
        System.out.println("AdmissionRecord: " + checks + " checks passed (8 scenarios)");
    }

    private static void originalAdmissionStillRequiresPreAttachmentPolicy() {
        AdmissionRecord record = fresh();
        AdmissionRecord.AttachedWindow root = root();
        reject(() -> record.prepared(true, FLAGS, SOFT, 10));
        reject(() -> record.resumed(false, FLAGS, SOFT, 10));
        reject(() -> record.attached(root, 10));
        record.prepared(false, FLAGS, SOFT, 10);
        reject(() -> record.prepared(false, FLAGS, SOFT, 11));
        reject(() -> record.resumed(true, FLAGS, SOFT, 11));
        reject(() -> record.resumed(false, FLAGS, SOFT, 9));
        record.resumed(false, FLAGS, SOFT, 20);
        reject(() -> record.attached(root, 19));
        record.attached(root, 30);
        check(record.complete(), "Initial admission should complete");
        record.resumed(true, FLAGS, SOFT, 35);
        check(record.resumedAt == 20 && record.firstAttachedAt == 30, "Original evidence must not be rewritten");
        record.requireAttached(params(root, FLAGS, SOFT | SOFT_INPUT_IS_FORWARD_NAVIGATION));
        check(record.complete(), "Framework forward-navigation metadata does not change isolation");
        reject(() -> record.attached(root, 36));
        reject(() -> record.requireOwner(new Object(), record.window));
        reject(() -> record.requireOwner(record.activity, new Object()));
    }

    private static void preservedWindowRequiresNewLifecycleAndSingleUseTransfer() {
        AdmissionRecord.AttachedWindow root = root();
        AdmissionRecord prior = eligible(root);
        AdmissionRecord next = AdmissionRecord.inherit(prior, new Object(), new Object(), root, 50);
        check(!prior.complete() && !next.complete(), "Retired and not-yet-resumed records are not ready");
        check(next.attachedAt == -1 && next.firstAttachedAt == 30 && next.generation == 1,
                "Preservation must not fabricate another first attachment");
        reject(() -> AdmissionRecord.inherit(prior, new Object(), new Object(), root, 51));
        reject(() -> next.prepared(false, FLAGS, SOFT, 51));
        reject(() -> next.prepared(true, FLAGS, SOFT, 49));
        reject(() -> next.resumed(true, FLAGS, SOFT, 51));
        next.prepared(true, FLAGS, SOFT, 51);
        reject(() -> next.resumed(false, FLAGS, SOFT, 52));
        next.resumed(true, FLAGS, SOFT, 52);
        next.requireAttached(root);
        check(next.complete(), "New wrapper must establish its own preparation/resume evidence");
        reject(() -> next.attached(root, 53));
        next.retireForRecreation(root, true, true, false, 60);
        AdmissionRecord third = AdmissionRecord.inherit(next, new Object(), new Object(), root, 70);
        third.prepared(true, FLAGS, SOFT, 71);
        third.resumed(true, FLAGS, SOFT, 72);
        check(third.complete() && third.generation == 2 && third.firstAttachedAt == 30,
                "Repeated recreation retains original root proof with a new lifecycle generation");
    }

    private static void unownedIncompleteAndNormallyFinishedWindowsCannotTransfer() {
        AdmissionRecord.AttachedWindow root = root();
        reject(() -> AdmissionRecord.inherit(null, new Object(), new Object(), root, 50));
        AdmissionRecord incomplete = fresh();
        incomplete.prepared(false, FLAGS, SOFT, 10);
        incomplete.resumed(false, FLAGS, SOFT, 20);
        reject(() -> incomplete.retireForRecreation(root, true, true, false, 40));
        reject(() -> AdmissionRecord.inherit(incomplete, new Object(), new Object(), root, 50));
        AdmissionRecord live = complete(root);
        reject(() -> AdmissionRecord.inherit(live, new Object(), new Object(), root, 50));
        reject(() -> live.retireForRecreation(root, false, true, false, 40));
        reject(() -> live.retireForRecreation(root, true, false, false, 40));
        reject(() -> live.retireForRecreation(root, true, true, true, 40));
        reject(() -> live.retireForRecreation(root, true, true, false, 29));
        live.retire();
        reject(() -> AdmissionRecord.inherit(live, new Object(), new Object(), root, 50));
        AdmissionRecord retired = eligible(root);
        reject(() -> AdmissionRecord.inherit(retired, retired.activity, new Object(), root, 50));
        reject(() -> AdmissionRecord.inherit(retired, new Object(), retired.window, root, 50));
        reject(() -> AdmissionRecord.inherit(retired, new Object(), new Object(), root, 39));
    }

    private static void identityMustMatchByReference() {
        AdmissionRecord.AttachedWindow root = root();
        AdmissionRecord prior = eligible(root);
        Object[] identity = {root.decor, root.parent, root.windowToken, root.applicationToken};
        for (int i = 0; i < identity.length; i++) {
            Object[] wrong = identity.clone();
            wrong[i] = new EqualObject(); // equals() deliberately considers all these objects equal.
            AdmissionRecord.AttachedWindow changed = new AdmissionRecord.AttachedWindow(
                    wrong[0], wrong[1], wrong[2], wrong[3], root.taskId, root.displayId, FLAGS, SOFT);
            reject(() -> AdmissionRecord.inherit(prior, new Object(), new Object(), changed, 50));
        }
        reject(() -> AdmissionRecord.inherit(prior, new Object(), new Object(),
                new AdmissionRecord.AttachedWindow(root.decor, root.parent, root.windowToken,
                        root.applicationToken, 11, root.displayId, FLAGS, SOFT), 50));
        reject(() -> AdmissionRecord.inherit(prior, new Object(), new Object(),
                new AdmissionRecord.AttachedWindow(root.decor, root.parent, root.windowToken,
                        root.applicationToken, root.taskId, 265, FLAGS, SOFT), 50));
        check(AdmissionRecord.inherit(prior, new Object(), new Object(), root, 50).generation == 1,
                "Rejected identity mismatches must not consume a valid transfer");
    }

    private static void unsafeSubmittedFlagsCannotBeRepairedIntoEvidence() {
        AdmissionRecord.AttachedWindow root = root();
        int[][] bad = {{FLAGS & ~FLAG_ALT_FOCUSABLE_IM, SOFT}, {FLAGS | FLAG_NOT_FOCUSABLE, SOFT},
                {FLAGS, SOFT_INPUT_STATE_VISIBLE}};
        for (int[] values : bad) {
            AdmissionRecord.AttachedWindow changed = params(root, values[0], values[1]);
            AdmissionRecord live = complete(root);
            reject(() -> live.requireAttached(changed));
            reject(() -> live.retireForRecreation(changed, true, true, false, 40));
            AdmissionRecord prior = eligible(root);
            reject(() -> AdmissionRecord.inherit(prior, new Object(), new Object(), changed, 50));
        }
        AdmissionRecord next = AdmissionRecord.inherit(eligible(root), new Object(), new Object(), root, 50);
        reject(() -> next.prepared(true, 0, SOFT, 51));
        reject(() -> next.prepared(true, FLAGS & ~FLAG_SECURE, SOFT, 51));
        next.prepared(true, FLAGS, SOFT, 51);
        reject(() -> next.resumed(true, FLAGS, SOFT_INPUT_STATE_VISIBLE, 52));
        check(!next.complete(), "Bad replacement policy cannot complete admission");
    }

    private static void detachInvalidatesPreservation() {
        AdmissionRecord.AttachedWindow root = root();
        AdmissionRecord live = complete(root);
        live.detached();
        check(!live.complete(), "Detached initial window is not ready");
        reject(() -> live.attached(root, 40));
        AdmissionRecord prior = eligible(root);
        prior.detached();
        reject(() -> AdmissionRecord.inherit(prior, new Object(), new Object(), root, 50));
        AdmissionRecord next = AdmissionRecord.inherit(eligible(root), new Object(), new Object(), root, 50);
        next.detached();
        reject(() -> next.prepared(true, FLAGS, SOFT, 51));
        reject(() -> next.requireAttached(root));
        check(!next.complete(), "Detached inherited root cannot be reused");
    }

    private static void replacementPreparationMustLeaveSubmittedParametersUntouched() {
        AdmissionRecord.AttachedWindow root = root();
        AdmissionRecord.requireUnchangedSubmission(root, params(root, FLAGS, SOFT));
        check(true, "Reading the same submitted state is allowed");
        reject(() -> AdmissionRecord.requireUnchangedSubmission(root, params(root, FLAGS | FLAG_FULLSCREEN, SOFT)));
        reject(() -> AdmissionRecord.requireUnchangedSubmission(root, params(root, FLAGS & ~FLAG_SECURE, SOFT)));
        reject(() -> AdmissionRecord.requireUnchangedSubmission(root,
                params(root, FLAGS, SOFT_INPUT_STATE_ALWAYS_HIDDEN | SOFT_INPUT_ADJUST_RESIZE)));
        reject(() -> AdmissionRecord.requireUnchangedSubmission(params(root, 0, SOFT), root));
        reject(() -> AdmissionRecord.requireUnchangedSubmission(root, root()));
    }

    private static void appSecurityMayClearAfterPreservedPreparation() {
        AdmissionRecord.AttachedWindow secureDraft = root();
        AdmissionRecord next = AdmissionRecord.inherit(eligible(secureDraft), new Object(), new Object(),
                secureDraft, 50);
        // No security loss is allowed during the runner's replacement-wrapper preparation.
        reject(() -> next.prepared(true, FLAGS & ~FLAG_SECURE, SOFT, 51));
        next.prepared(true, FLAGS, SOFT, 51);
        next.resumed(true, FLAGS, SOFT, 52);
        check(next.complete(), "Secure draft recreation must be admitted");

        // Undo empties the actual credentials; the app may now clear its privacy flag.
        AdmissionRecord.AttachedWindow emptyEditor = params(secureDraft, FLAGS & ~FLAG_SECURE, SOFT);
        next.requireAttached(emptyEditor);
        AdmissionRecord.requireIsolated(emptyEditor.flags, emptyEditor.softInputMode);
        check(next.complete(), "Legitimate app security clearing must not invalidate IME admission");
        next.resumed(true, emptyEditor.flags, SOFT, 53);
        check(next.complete(), "Later resume must not restore a lifetime secure requirement");
        reject(() -> next.requireAttached(params(emptyEditor, emptyEditor.flags & ~FLAG_ALT_FOCUSABLE_IM, SOFT)));
        reject(() -> next.resumed(true, emptyEditor.flags | FLAG_NOT_FOCUSABLE, SOFT, 54));
        reject(() -> next.requireAttached(params(emptyEditor, emptyEditor.flags, SOFT_INPUT_STATE_VISIBLE)));

        // Another recreation inherits the CURRENT clear state, not historical draft security.
        next.retireForRecreation(emptyEditor, true, true, false, 60);
        AdmissionRecord third = AdmissionRecord.inherit(next, new Object(), new Object(), emptyEditor, 70);
        third.prepared(true, emptyEditor.flags, SOFT, 71);
        third.resumed(true, emptyEditor.flags, SOFT, 72);
        check(third.complete() && third.generation == 2, "Cleared app security must survive a later transfer");

        // App policy can also legitimately clear security inside onCreate, before first resume.
        AdmissionRecord clearedOnCreate = AdmissionRecord.inherit(eligible(secureDraft), new Object(),
                new Object(), secureDraft, 50);
        clearedOnCreate.prepared(true, FLAGS, SOFT, 51);
        clearedOnCreate.requireAttached(emptyEditor);
        clearedOnCreate.resumed(true, emptyEditor.flags, SOFT, 52);
        check(clearedOnCreate.complete(), "Post-preparation app policy belongs to the app lifecycle");
    }

    private static AdmissionRecord fresh() { return new AdmissionRecord(new Object(), new Object()); }
    private static AdmissionRecord complete(AdmissionRecord.AttachedWindow root) {
        AdmissionRecord record = fresh();
        record.prepared(false, FLAGS, SOFT, 10);
        record.resumed(false, FLAGS, SOFT, 20);
        record.attached(root, 30);
        return record;
    }
    private static AdmissionRecord eligible(AdmissionRecord.AttachedWindow root) {
        AdmissionRecord record = complete(root);
        record.retireForRecreation(root, true, true, false, 40);
        return record;
    }
    private static AdmissionRecord.AttachedWindow root() {
        return new AdmissionRecord.AttachedWindow(new EqualObject(), new EqualObject(), new EqualObject(),
                new EqualObject(), 10, 264, FLAGS, SOFT);
    }
    private static AdmissionRecord.AttachedWindow params(AdmissionRecord.AttachedWindow root, int flags, int soft) {
        return new AdmissionRecord.AttachedWindow(root.decor, root.parent, root.windowToken,
                root.applicationToken, root.taskId, root.displayId, flags, soft);
    }
    private static final class EqualObject {
        @Override public boolean equals(Object other) { return other instanceof EqualObject; }
        @Override public int hashCode() { return 1; }
    }
    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
    private static void reject(Runnable operation) {
        checks++;
        try { operation.run(); } catch (IllegalStateException expected) { return; }
        throw new AssertionError("Unsafe admission transition accepted");
    }
}
