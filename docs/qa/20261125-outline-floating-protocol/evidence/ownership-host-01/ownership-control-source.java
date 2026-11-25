package smallthingz.ui.components;

import java.util.Set;
import static smallthingz.ui.components.NativeOutlineFloatingContract.*;

/** Ownership predicates only; no runner lifecycle, Android task or cleanup calls. */
class NativeOutlineOwnershipControl {
    private static final String NONCE = "1".repeat(32);
    private static final int FLAGS = 0x10000000 | 0x08000000;
    private static int tests, passed;
    private static void check(String name, boolean actual, boolean expected) {
        tests++;
        boolean ok = actual == expected;
        if (ok) passed++;
        System.out.println("{\"name\":\"" + name + "\",\"passed\":" + ok
                + ",\"actual\":" + actual + ",\"expected\":" + expected + "}");
    }
    public static void main(String[] ignored) {
        check("exact_component_nonce_flags_new_root_owned",
                ownedCreation(true, disposableTask(42, Set.of(7, 8), true), NONCE, NONCE, FLAGS), true);
        check("existing_task_never_owned",
                ownedCreation(true, disposableTask(42, Set.of(42), true), NONCE, NONCE, FLAGS), false);
        check("nonroot_task_never_owned",
                ownedCreation(true, disposableTask(42, Set.of(7), false), NONCE, NONCE, FLAGS), false);
        check("negative_task_never_owned",
                ownedCreation(true, disposableTask(-1, Set.of(7), true), NONCE, NONCE, FLAGS), false);
        check("wrong_component_never_owned", ownedCreation(false, true, NONCE, NONCE, FLAGS), false);
        check("wrong_nonce_never_owned", ownedCreation(true, true, NONCE, "2".repeat(32), FLAGS), false);
        check("missing_both_flags_never_owned", ownedCreation(true, true, NONCE, NONCE, 0), false);
        check("missing_new_task_flag_never_owned", ownedCreation(true, true, NONCE, NONCE, 0x08000000), false);
        check("missing_multiple_task_flag_never_owned", ownedCreation(true, true, NONCE, NONCE, 0x10000000), false);
        check("null_expected_nonce_never_owned", ownedCreation(true, true, null, NONCE, FLAGS), false);
        check("null_supplied_nonce_never_owned", ownedCreation(true, true, NONCE, null, FLAGS), false);
        check("both_null_nonces_never_owned", ownedCreation(true, true, null, null, FLAGS), false);
        check("tracked_matching_root_task_may_close", canCloseOwnedTask(true, 42, 42, true), true);
        check("tracked_matching_zero_root_task_may_close", canCloseOwnedTask(true, 0, 0, true), true);
        check("untracked_task_cannot_close", canCloseOwnedTask(false, 42, 42, true), false);
        check("reparented_task_cannot_close", canCloseOwnedTask(true, 42, 43, true), false);
        check("nonroot_task_cannot_close", canCloseOwnedTask(true, 42, 42, false), false);
        check("negative_current_task_cannot_close", canCloseOwnedTask(true, 42, -1, true), false);
        check("negative_assigned_task_cannot_close", canCloseOwnedTask(true, -1, 42, true), false);
        check("matching_negative_tasks_cannot_close", canCloseOwnedTask(true, -1, -1, true), false);
        System.out.println("{\"summary\":true,\"tests\":" + tests + ",\"passed\":" + passed + "}");
        if (tests != passed) System.exit(1);
    }
}
