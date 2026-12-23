package dev.aicore.app.phone.qa;

import java.util.ArrayList;
import java.util.List;

/**
 * Retained host controls against the production pure ledger, not a duplicated model.
 * No Android, JUnit, UI fixture, device, network, or build system dependencies.
 * Compile only this file and ControlThemeRecreationGuard.java with javac -d <RAM-dir>;
 * run dev.aicore.app.phone.qa.ControlThemeRecreationGuardControls from that directory.
 */
public final class ControlThemeRecreationGuardControls {
    private static final String COMPONENT = "dev.aicore.app.phone.MainActivity";
    private static final String NONCE = "0123456789abcdef0123456789abcdef";
    private static final int FLAGS = 0x18000000, TASK = 41;
    private static int checks, traces;

    private static final class Run {
        final ControlThemeRecreationGuard g = new ControlThemeRecreationGuard(COMPONENT, NONCE);
        final List<Object> history = new ArrayList<>();
        Object current = new Token();
        Run() { create(current); history.add(current); ready(); }
        void create(Object token) { g.create(token, TASK, true, true, COMPONENT, NONCE, FLAGS, history.isEmpty(), FLAGS); }
        void ready() { g.resumed(current); check(g.ready(current), "resumed owner must become ready"); }
        void arm() { g.arm(current, true, TASK, true, true, COMPONENT, NONCE); }
        void replace() {
            Object old = current;
            arm();
            check(!g.eligible(old) && !g.ready(old), "arming must immediately exclude old owner");
            g.transition(old);
            g.destroyed(old, true);
            current = new Token(); create(current); history.add(current);
            check(!g.ready(current), "creation cannot substitute for resume");
            check(!g.eligible(old) && !g.ready(old), "destroyed old owner cannot reappear");
            ready();
        }
        void cleanup() {
            g.beginCleanup();
            check(g.requestTaskClose(current, TASK, true, true, COMPONENT, NONCE, () -> {}), "owned closure authorized");
            g.transition(current); g.destroyed(current, false);
        }
    }
    /** All tokens deliberately compare equal: ownership must use reference identity. */
    private static final class Token {
        @Override public boolean equals(Object other) { return other instanceof Token; }
        @Override public int hashCode() { return 1; }
    }
    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    private static void denied(Runnable operation, ControlThemeRecreationGuard g, String label) {
        boolean rejected = false;
        try { operation.run(); } catch (IllegalStateException expected) { rejected = true; }
        check(rejected, label + " must throw");
        check(g.snapshot().poisoned && !g.snapshot().complete, label + " must permanently prevent success");
    }
    private static Run completeRun() {
        Run r = new Run();
        for (int i = 0; i < 3; i++) r.replace();
        check(!r.g.snapshot().complete, "success requires real cleanup destructions");
        r.cleanup();
        ControlThemeRecreationGuard.Snapshot s = r.g.snapshot();
        check(s.complete && s.creations == 4 && s.destructions == 4 && s.owned == 4
                && s.requested == 3 && s.consumed == 3 && s.pending == 0
                && s.rejected == 0 && s.unowned == 0 && s.sameTask && s.taskId == TASK
                && s.closeRequests == 1 && s.closeDispatchReturned && s.unownedCleanupDebt == 0,
                "four real generations / three tickets / same task must complete");
        return r;
    }
    private static void attacks() {
        Run r = completeRun();
        ControlThemeRecreationGuard.Snapshot before = r.g.snapshot();
        denied(() -> r.create(new Token()), r.g, "creation after successful cleanup snapshot");
        check(before.complete && !r.g.snapshot().complete && r.g.snapshot().creations == 5
                && r.g.snapshot().rejected == 1, "late callback must invalidate live ledger, not mutate old snapshot");
        denied(() -> r.g.resumed(r.current), r.g, "resume cannot clear late poison");

        Run unsolicited = new Run();
        denied(() -> unsolicited.create(new Token()), unsolicited.g, "unsolicited second generation");
        Run duplicate = new Run();
        duplicate.arm(); duplicate.g.transition(duplicate.current); duplicate.g.destroyed(duplicate.current, true);
        denied(() -> duplicate.create(duplicate.current), duplicate.g, "same object cannot consume ticket");
        Run doubleArm = new Run(); doubleArm.arm();
        denied(doubleArm::arm, doubleArm.g, "duplicate ticket");
        check(doubleArm.g.snapshot().requested == 1 && doubleArm.g.snapshot().pending == 1,
                "duplicate arm must not overwrite or multiply ticket");
        Run early = new Run(); early.arm(); early.g.transition(early.current);
        denied(() -> early.create(new Token()), early.g, "pause without real destruction");
        Run noTransition = new Run(); noTransition.arm();
        denied(() -> noTransition.g.destroyed(noTransition.current, true), noTransition.g, "missing lifecycle transition");
        Run manualFinish = new Run(); manualFinish.arm(); manualFinish.g.transition(manualFinish.current);
        denied(() -> manualFinish.g.destroyed(manualFinish.current, false), manualFinish.g, "finish is not configuration recreation");
        Run unticketed = new Run(); unticketed.g.transition(unticketed.current);
        denied(() -> unticketed.g.destroyed(unticketed.current, true), unticketed.g, "unticketed destroy");
        Run fourth = new Run(); for (int i = 0; i < 3; i++) fourth.replace();
        denied(fourth::arm, fourth.g, "fourth ticket");
        check(fourth.g.snapshot().requested == 3, "max-three bound retained");
        Run pending = new Run(); pending.arm(); pending.cleanup();
        check(pending.g.snapshot().pending == 1 && !pending.g.snapshot().complete,
                "cleanup must retain unresolved ticket and fail");
        denied(() -> pending.create(new Token()), pending.g, "pending ticket cannot admit after cleanup");
        Run shortRun = new Run(); shortRun.replace(); shortRun.cleanup();
        check(!shortRun.g.snapshot().complete, "partial workload cannot pass");
        Run missingReady = new Run();
        for (int i = 0; i < 2; i++) missingReady.replace();
        missingReady.arm(); missingReady.g.transition(missingReady.current); missingReady.g.destroyed(missingReady.current, true);
        missingReady.current = new Token(); missingReady.create(missingReady.current); missingReady.cleanup();
        check(!missingReady.g.snapshot().complete, "unresumed/unfocused final generation cannot pass cleanup");
        Run repeatedDestroy = completeRun();
        denied(() -> repeatedDestroy.g.destroyed(repeatedDestroy.current, false), repeatedDestroy.g, "duplicate destroy after snapshot");
        Run unknownDestroy = new Run();
        denied(() -> unknownDestroy.g.destroyed(new Token(), false), unknownDestroy.g, "unknown destruction");
        check(unknownDestroy.g.snapshot().unowned == 1, "unowned callback counted");
        Run oldResume = new Run(); Object old = oldResume.current; oldResume.replace();
        denied(() -> oldResume.g.resumed(old), oldResume.g, "old resume cannot replace current owner");
        Run unfocused = new Run();
        denied(() -> unfocused.g.arm(unfocused.current, false, TASK, true, true, COMPONENT, NONCE),
                unfocused.g, "lost positive readiness");
        Run impostor = new Run();
        denied(() -> impostor.g.arm(new Token(), true, TASK, true, true, COMPONENT, NONCE),
                impostor.g, "equal object is not owned object");
    }
    private static void identityAttacks() {
        for (boolean replacement : new boolean[] {false, true}) {
            for (int fault = 0; fault < 8; fault++) {
                Run r = replacement ? new Run() : null;
                ControlThemeRecreationGuard g = replacement ? r.g : new ControlThemeRecreationGuard(COMPONENT, NONCE);
                if (replacement) { r.arm(); g.transition(r.current); g.destroyed(r.current, true); }
                final int f = fault;
                denied(() -> g.create(f == 0 ? null : new Token(), f == 1 ? (replacement ? TASK + 1 : -1) : TASK,
                        f != 2, f != 3, f == 4 ? "wrong.Component" : COMPONENT,
                        f == 5 ? "wrong-nonce" : NONCE, f == 6 ? 0 : FLAGS,
                        replacement ? f == 7 : f != 7, FLAGS), g, (replacement ? "replacement" : "initial") + " identity fault " + fault);
                check(g.snapshot().rejected == 1 && g.snapshot().creations == (replacement ? 2 : 1),
                        "rejected observed create must be counted once");
                if (replacement && f == 1) check(!g.snapshot().sameTask, "different task recorded");
            }
        }
    }
    private static void cleanupControls() {
        for (int fault = 0; fault < 7; fault++) {
            Run r = new Run(); int[] called = {0};
            Object token = fault == 0 ? new Token() : r.current;
            check(!r.g.requestTaskClose(token, fault == 1 ? TASK + 1 : TASK, fault != 2,
                    fault != 3, fault == 4 ? "wrong.Component" : COMPONENT,
                    fault == 5 ? "wrong-nonce" : fault == 6 ? null : NONCE, () -> called[0]++),
                    "unknown object or changed identity cannot authorize cleanup " + fault);
            check(called[0] == 0 && r.g.snapshot().closeRequests == 0
                    && r.g.snapshot().unownedCleanupDebt == 1 && r.g.snapshot().poisoned,
                    "denied cleanup retains debt and NEVER invokes callback " + fault);
        }
        Run unadmitted = new Run(); Object stray = new Token(); int[] called = {0};
        denied(() -> unadmitted.create(stray), unadmitted.g, "unsolicited creation before cleanup");
        ControlThemeRecreationGuard.Snapshot original = unadmitted.g.snapshot();
        check(!unadmitted.g.requestTaskClose(stray, TASK, true, true, COMPONENT, NONCE, () -> called[0]++),
                "matching task/nonce cannot authorize an unadmitted generation");
        check(called[0] == 0 && unadmitted.g.snapshot().rejected == original.rejected
                && unadmitted.g.snapshot().creations == original.creations
                && unadmitted.g.snapshot().unownedCleanupDebt == 1,
                "cleanup denial preserves original rejection counters and adds debt");

        Run once = new Run(); int[] closes = {0};
        Runnable dispatch = () -> {
            closes[0]++;
            check(once.g.snapshot().closeRequests == 1, "close is marked BEFORE dispatch");
            check(once.g.requestTaskClose(once.current, TASK, true, true, COMPONENT, NONCE,
                    () -> closes[0]++), "reentrant owned close is recognized");
        };
        check(once.g.requestTaskClose(once.current, TASK, true, true, COMPONENT, NONCE, dispatch), "first close");
        for (int i = 0; i < 3; i++) {
            once.g.beginCleanup();
            check(once.g.requestTaskClose(once.current, TASK, true, true, COMPONENT, NONCE,
                    () -> closes[0]++), "repeat cleanup while destruction pending");
        }
        check(closes[0] == 1 && once.g.snapshot().closeRequests == 1 && once.g.snapshot().destructions == 0,
                "failure cleanup plus repeated finally cleanup dispatch once, never fabricate destruction");
        once.g.transition(once.current); once.g.destroyed(once.current, false);
        check(once.g.requestTaskClose(once.current, TASK, true, true, COMPONENT, NONCE,
                () -> closes[0]++), "destroyed generation needs no repeat close");
        check(closes[0] == 1, "only one task close across destruction");

        Run throwing = new Run(); int[] attempts = {0};
        denied(() -> throwing.g.requestTaskClose(throwing.current, TASK, true, true, COMPONENT, NONCE,
                () -> { attempts[0]++; throw new IllegalStateException("unknown dispatch outcome"); }),
                throwing.g, "throwing close retains poison");
        check(throwing.g.requestTaskClose(throwing.current, TASK, true, true, COMPONENT, NONCE,
                () -> attempts[0]++), "unknown outcome cannot be retried");
        check(attempts[0] == 1 && throwing.g.snapshot().closeRequests == 1
                && !throwing.g.snapshot().closeDispatchReturned, "unknown outcome is retained, no retry");

        Run late = completeRun(); Object unknown = new Token(); int[] mutations = {0};
        denied(() -> late.g.resumed(unknown), late.g, "unknown resume after successful cleanup snapshot");
        check(!late.g.requestTaskClose(unknown, TASK, true, true, COMPONENT, NONCE,
                () -> mutations[0]++), "late unknown resume cannot authorize cleanup");
        check(mutations[0] == 0 && late.g.snapshot().closeRequests == 1
                && late.g.snapshot().unownedCleanupDebt == 1 && !late.g.snapshot().complete,
                "late resume invalidates success without unknown mutation or extra close");
    }

    private static void permutations(int[] order, int depth) {
        if (depth == order.length) {
            Run r = new Run(); Object old = r.current, next = new Token();
            boolean accepted = true;
            try {
                for (int operation : order) {
                    switch (operation) {
                        case 0: r.arm(); break;
                        case 1: r.g.transition(old); break;
                        case 2: r.g.destroyed(old, true); break;
                        case 3: r.create(next); r.current = next; break;
                        case 4: r.g.resumed(next); break;
                        case 5: if (!r.g.ready(next)) accepted = false; break;
                        default: throw new AssertionError();
                    }
                }
            } catch (IllegalStateException expected) { accepted = false; }
            boolean ordered = true;
            for (int i = 0; i < order.length; i++) ordered &= order[i] == i;
            check(accepted == ordered, "only arm/transition/destroy/create/resume/ready ordering accepted");
            if (accepted) {
                r.replace(); r.replace(); r.cleanup();
                check(r.g.snapshot().complete, "valid ordering remains completable");
            }
            traces++;
            return;
        }
        for (int i = depth; i < order.length; i++) {
            int t = order[depth]; order[depth] = order[i]; order[i] = t;
            permutations(order, depth + 1);
            t = order[depth]; order[depth] = order[i]; order[i] = t;
        }
    }
    public static void main(String[] args) {
        attacks(); identityAttacks(); cleanupControls(); permutations(new int[] {0, 1, 2, 3, 4, 5}, 0);
        System.out.println("PASS new recreation guard: " + checks + " checks, " + traces + " lifecycle orderings");
    }
}
