package dev.aicore.app.phone.qa;

/** New Android-free controls against the actual zero-recreation ledger; no legacy suite invocation. */
public final class ControlThemeInPlaceGuardControls {
    private static final String COMPONENT = "dev.aicore.app.phone.PhoneActivity";
    private static final String NONCE = "0123456789abcdef0123456789abcdef";
    private static final int TASK = 41, FLAGS = 0x18000000;
    private static int checks;

    // Deliberately equal objects: admission and cleanup must still use reference identity.
    private static final class Token {
        @Override public boolean equals(Object other) { return other instanceof Token; }
        @Override public int hashCode() { return 1; }
    }
    private static final class Run {
        final ControlThemeRecreationGuard guard = new ControlThemeRecreationGuard(COMPONENT, NONCE, 0);
        final Object owner = new Token();
        int closes;
        Run(boolean ready) {
            guard.create(owner, TASK, true, true, COMPONENT, NONCE, FLAGS, true, FLAGS);
            if (ready) { guard.resumed(owner); check(guard.ready(owner), "current owner ready"); }
        }
        void close() {
            guard.beginCleanup();
            check(guard.requestTaskClose(owner, TASK, true, true, COMPONENT, NONCE, () -> closes++), "owned close");
        }
        void destroyed() { guard.transition(owner); guard.destroyed(owner, false); }
    }
    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
    private static void rejected(ControlThemeRecreationGuard guard, Runnable action, String message) {
        boolean threw = false;
        try { action.run(); } catch (IllegalStateException expected) { threw = true; }
        check(threw && guard.snapshot().poisoned && !guard.snapshot().complete, message);
    }
    private static Run completed() {
        Run r = new Run(true);
        r.close();
        check(r.guard.snapshot().destructions == 0 && !r.guard.snapshot().complete,
                "returned task close cannot fabricate actual destruction");
        r.destroyed();
        ControlThemeRecreationGuard.Snapshot s = r.guard.snapshot();
        check(s.complete && s.requiredRecreations == 0 && s.requested == 0 && s.consumed == 0 && s.pending == 0
                && s.creations == 1 && s.destructions == 1 && s.owned == 1
                && s.sameTask && s.taskId == TASK && s.rejected == 0 && s.unowned == 0
                && s.closeRequests == 1 && s.closeDispatchReturned && s.unownedCleanupDebt == 0 && r.closes == 1,
                "one real owner and cleanup, no recreation, exact complete snapshot");
        return r;
    }
    private static void lifecycleControls() {
        Run stable = new Run(true);
        for (int i = 0; i < 6; i++) check(stable.guard.eligible(stable.owner) && stable.guard.ready(stable.owner),
                "in-place actions retain the same owner without adding generations");
        check(stable.guard.snapshot().creations == 1 && !stable.guard.snapshot().complete, "readiness is not cleanup");
        stable.close(); stable.destroyed(); check(stable.guard.snapshot().complete, "stable owner completes");

        Run arm = new Run(true);
        rejected(arm.guard, () -> arm.guard.arm(arm.owner, true, TASK, true, true, COMPONENT, NONCE), "v2 arm forbidden");
        check(arm.guard.snapshot().requested == 0 && arm.guard.snapshot().pending == 0, "failed arm fabricates no ticket");
        Run extra = new Run(true);
        rejected(extra.guard, () -> extra.guard.create(new Token(), TASK, true, true, COMPONENT, NONCE, FLAGS, false, FLAGS),
                "same-task same-nonce extra generation forbidden");
        check(extra.guard.snapshot().creations == 2 && extra.guard.snapshot().rejected == 1
                && extra.guard.snapshot().owned == 1, "extra create remains actual rejected evidence");
        Run duplicate = new Run(true);
        rejected(duplicate.guard, () -> duplicate.guard.create(duplicate.owner, TASK, true, true, COMPONENT, NONCE, FLAGS, true, FLAGS),
                "duplicate object creation forbidden");
        for (boolean configuration : new boolean[] {false, true}) {
            Run early = new Run(true);
            rejected(early.guard, () -> { early.guard.transition(early.owner); early.guard.destroyed(early.owner, configuration); },
                    "unticketed pre-cleanup destruction forbidden");
            check(early.guard.snapshot().destructions == 1, "real failing destruction is counted");
        }
        Run configurationAtClose = new Run(true); configurationAtClose.close();
        rejected(configurationAtClose.guard, () -> configurationAtClose.guard.destroyed(configurationAtClose.owner, true),
                "configuration recreation cannot pass by racing cleanup");
        Run notReady = new Run(false); notReady.close(); notReady.destroyed();
        check(!notReady.guard.snapshot().complete, "unready owner cannot qualify");
        Run noDispatch = new Run(true); noDispatch.guard.beginCleanup(); noDispatch.destroyed();
        check(!noDispatch.guard.snapshot().complete && noDispatch.guard.snapshot().closeRequests == 0,
                "destruction without authorized returned dispatch cannot qualify");

        Run late = completed(); ControlThemeRecreationGuard.Snapshot prior = late.guard.snapshot();
        rejected(late.guard, () -> late.guard.create(new Token(), TASK, true, true, COMPONENT, NONCE, FLAGS, false, FLAGS),
                "late creation invalidates completion");
        check(prior.complete && late.guard.snapshot().creations == 2, "old snapshot never substitutes for live ledger");
        Run lateResume = completed();
        rejected(lateResume.guard, () -> lateResume.guard.resumed(lateResume.owner), "late resume invalidates completion");
        Run duplicateDestroy = completed();
        rejected(duplicateDestroy.guard, () -> duplicateDestroy.guard.destroyed(duplicateDestroy.owner, false),
                "duplicate real destroy invalidates completion");
    }
    private static void identityAndCleanupControls() {
        for (int fault = 0; fault < 8; fault++) {
            final int f = fault;
            ControlThemeRecreationGuard g = new ControlThemeRecreationGuard(COMPONENT, NONCE, 0);
            rejected(g, () -> g.create(f == 0 ? null : new Token(), f == 1 ? -1 : TASK, f != 2, f != 3,
                    f == 4 ? "wrong" : COMPONENT, f == 5 ? "wrong" : NONCE, f == 6 ? 0 : FLAGS, f != 7, FLAGS),
                    "initial identity fault " + f);
            check(g.snapshot().creations == 1 && g.snapshot().rejected == 1 && g.snapshot().owned == 0,
                    "bad create counted but never owned");
        }
        for (int fault = 0; fault < 6; fault++) {
            Run r = new Run(true); final int f = fault;
            check(!r.guard.requestTaskClose(f == 0 ? new Token() : r.owner, f == 1 ? TASK + 1 : TASK,
                    f != 2, f != 3, f == 4 ? "wrong" : COMPONENT, f == 5 ? "wrong" : NONCE, () -> r.closes++),
                    "cleanup rejects changed ownership " + f);
            check(r.closes == 0 && r.guard.snapshot().closeRequests == 0
                    && r.guard.snapshot().unownedCleanupDebt == 1 && !r.guard.snapshot().complete,
                    "unowned cleanup never dispatches and retains debt");
        }
        Run foreign = new Run(true); Object stray = new Token();
        rejected(foreign.guard, () -> foreign.guard.create(stray, TASK + 1, true, true, COMPONENT, NONCE, FLAGS, false, FLAGS),
                "foreign task rejected");
        check(!foreign.guard.snapshot().sameTask && foreign.guard.snapshot().unowned == 1, "foreign creation evidence retained");
        check(!foreign.guard.requestTaskClose(stray, TASK + 1, true, true, COMPONENT, NONCE, () -> foreign.closes++),
                "foreign task not cleaned by this owner");
        check(foreign.closes == 0 && foreign.guard.snapshot().unownedCleanupDebt == 1, "foreign debt retained");

        Run once = new Run(true);
        check(once.guard.requestTaskClose(once.owner, TASK, true, true, COMPONENT, NONCE, () -> {
            once.closes++;
            check(!once.guard.snapshot().closeDispatchReturned, "return flag not fabricated during dispatch");
            once.close();
        }), "reentrant owned cleanup admitted once");
        once.close(); once.destroyed(); once.close();
        check(once.closes == 1 && once.guard.snapshot().complete, "reentrant/repeated cleanup dispatches exactly once");
        Run throwing = new Run(true);
        rejected(throwing.guard, () -> throwing.guard.requestTaskClose(throwing.owner, TASK, true, true, COMPONENT, NONCE,
                () -> { throwing.closes++; throw new IllegalStateException("unknown outcome"); }), "throwing dispatch poisons");
        throwing.close(); throwing.destroyed();
        check(throwing.closes == 1 && !throwing.guard.snapshot().closeDispatchReturned && !throwing.guard.snapshot().complete,
                "unknown cleanup outcome cannot retry or qualify");
    }
    public static void main(String[] args) {
        check(new ControlThemeRecreationGuard(COMPONENT, NONCE).snapshot().requiredRecreations == 3,
                "retained constructor still requires three recreations");
        for (int count : new int[] {-1, 1, 2, 4, Integer.MAX_VALUE}) {
            boolean rejected = false;
            try { new ControlThemeRecreationGuard(COMPONENT, NONCE, count); }
            catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected, "unreviewed generation allowance rejected: " + count);
        }
        completed(); lifecycleControls(); identityAndCleanupControls();
        System.out.println("PASS in-place guard: " + checks + " focused assertions");
    }
}
