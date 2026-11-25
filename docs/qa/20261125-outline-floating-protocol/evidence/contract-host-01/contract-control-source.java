package smallthingz.ui.components;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Direct real-class controls; synthetic strings only, no Android or filesystem APIs. */
class NativeOutlineFloatingContractControl {
    private static final String NONCE = "1".repeat(32), FIXTURE = "2".repeat(64);
    private static final String REFERENCE = "3".repeat(64), EVIDENCE = "4".repeat(64);
    private static final String TEST_REVISION = "5".repeat(40);
    private static final String TEST_CLASS = "smallthingz.ui.components.NativeButtonOutlineLayoutIntegrationTest";
    private static final String[] METHODS = {
        "customButtonAndContentProvidersRemainIndependentAndReturnToOwnedRefreshes",
        "failedReturnToOwnedProviderCannotReuseAPreviousLayoutKey",
        "intermediateExternalOutlineRefreshCannotReuseAnOlderLayoutKey",
        "ownedQueriesRepeatOnlyForChangedGeometryOrDensity",
        "privateFontAndRtlContextsKeepLayoutClippingActionsAndRole"
    };
    private static final String SELECTOR = String.join(",", Arrays.stream(METHODS)
            .map(method -> TEST_CLASS + "#" + method).toArray(String[]::new));
    private static int tests, passed;
    private interface Check { void run() throws Throwable; }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static void test(String name, Check test) {
        tests++;
        try {
            test.run(); passed++;
            System.out.println("{\"name\":\"" + name + "\",\"passed\":true}");
        } catch (Throwable failure) {
            System.out.println("{\"name\":\"" + name + "\",\"passed\":false}");
            System.err.println(name); failure.printStackTrace(System.err);
        }
    }
    private static void refuses(Check action) throws Throwable {
        try { action.run(); }
        catch (IllegalStateException | NumberFormatException expected) { return; }
        throw new AssertionError("Invalid input was accepted");
    }
    private static void sameFailure(Throwable expected, Check action) throws Throwable {
        try { action.run(); }
        catch (Throwable actual) { check(actual == expected, "Throwable identity changed"); return; }
        throw new AssertionError("Expected failure did not propagate");
    }
    private static Map<String, String> arguments() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("class", SELECTOR); map.put("disableAnalytics", "true");
        map.put("outline_contract", "nativeui-outline-floating-v1");
        map.put("outline_fixture_sha256", FIXTURE); map.put("outline_test_revision", TEST_REVISION);
        map.put("outline_production_revision", "40b5aaf710af213eee30a5b2da619ee18d1e5da7");
        map.put("outline_nonce", NONCE); map.put("outline_reference_sha256", REFERENCE);
        map.put("outline_left", "37"); map.put("outline_top", "59"); map.put("outline_scale", "0.7");
        return map;
    }
    private static NativeOutlineFloatingContract.Binding binding() {
        return new NativeOutlineFloatingContract.Binding(arguments());
    }
    private static void badArgument(String key, String value) throws Throwable {
        Map<String, String> map = arguments(); map.put(key, value);
        refuses(() -> new NativeOutlineFloatingContract.Binding(map));
    }
    private static String receipt(String decision, int task) {
        return NativeOutlineFloatingContract.admission(decision, NONCE, FIXTURE, REFERENCE, task, EVIDENCE);
    }
    private static String replaceLine(String raw, int index, String value) {
        String[] lines = raw.split("\n", -1); lines[index] = value;
        return String.join("\n", lines);
    }
    private static void bindings() {
        test("closed_valid_binding_and_nonce_scoped_paths", () -> {
            NativeOutlineFloatingContract.Binding b = binding();
            check(b.left == 37 && b.top == 59 && b.nonce.equals(NONCE), "Bound origin/nonce");
            check(b.fixtureSha.equals(FIXTURE) && b.referenceSha.equals(REFERENCE)
                    && b.testRevision.equals(TEST_REVISION), "Bound source identities");
            String directory = "/data/user/0/app.smallthingz.control.nativeui.tests/files/outline-floating-" + NONCE;
            check(b.directory().equals(directory) && b.admissionPath().equals(directory + "/admission.txt"), "Receipt paths");
            check(SELECTOR.equals(NativeOutlineFloatingContract.SELECTION), "Exact five-method selector");
        });
        test("every_missing_key_is_rejected", () -> {
            for (String key : arguments().keySet()) {
                Map<String, String> map = arguments(); map.remove(key);
                refuses(() -> new NativeOutlineFloatingContract.Binding(map));
            }
        });
        test("every_null_value_is_rejected", () -> {
            for (String key : arguments().keySet()) badArgument(key, null);
        });
        test("extra_argument_is_rejected", () -> badArgument("unreviewed_argument", "true"));
        test("class_only_selector_is_rejected", () -> badArgument("class", TEST_CLASS));
        test("missing_method_selector_is_rejected", () -> badArgument("class", SELECTOR.substring(0, SELECTOR.lastIndexOf(','))));
        test("extra_method_selector_is_rejected", () -> badArgument("class", SELECTOR + "," + TEST_CLASS + "#unselected"));
        test("duplicate_method_selector_is_rejected", () -> badArgument("class", SELECTOR.replace(METHODS[4], METHODS[0])));
        test("reordered_selector_is_rejected", () -> badArgument("class", SELECTOR.replace(METHODS[0], "TEMP").replace(METHODS[1], METHODS[0]).replace("TEMP", METHODS[1])));
        test("protocol_analytics_revision_scale_are_exact", () -> {
            badArgument("outline_contract", "nativeui-outline-floating-v2");
            badArgument("disableAnalytics", "false"); badArgument("disableAnalytics", "TRUE");
            badArgument("outline_production_revision", "0".repeat(40));
            badArgument("outline_scale", "0.70"); badArgument("outline_scale", "1.0");
        });
        test("every_hash_nonce_revision_requires_exact_lowercase_length", () -> {
            for (String key : List.of("outline_fixture_sha256", "outline_reference_sha256", "outline_nonce", "outline_test_revision")) {
                String value = arguments().get(key);
                for (String invalid : List.of("A".repeat(value.length()), value.substring(1), value + "0", " " + value))
                    badArgument(key, invalid);
            }
        });
        test("coordinate_boundaries_and_noncanonical_rejections", () -> {
            Map<String, String> map = arguments(); map.put("outline_left", "0"); map.put("outline_top", "999999");
            NativeOutlineFloatingContract.Binding b = new NativeOutlineFloatingContract.Binding(map);
            check(b.left == 0 && b.top == 999999, "Coordinate boundaries");
            for (String value : List.of("-1", "+1", "01", "1000000", "1.0", " 1", "1\n", "")) {
                badArgument("outline_left", value); badArgument("outline_top", value);
            }
        });
        test("binding_copies_values_from_input_map", () -> {
            Map<String, String> map = arguments(); NativeOutlineFloatingContract.Binding b = new NativeOutlineFloatingContract.Binding(map);
            map.put("outline_nonce", "9".repeat(32)); map.put("outline_left", "0"); map.clear();
            check(b.nonce.equals(NONCE) && b.left == 37 && b.fixtureSha.equals(FIXTURE), "Mutable input changed binding");
        });
    }

    private static void receipts() {
        test("canonical_proceed_receipt_exact_text_and_verification", () -> {
            String expected = "nativeui-outline-floating-v1\nproceed\n" + NONCE + "\n" + FIXTURE + "\n" + REFERENCE + "\n42\n" + EVIDENCE + "\n";
            check(receipt("proceed", 42).equals(expected), "Canonical text changed");
            check(NativeOutlineFloatingContract.verifyAdmission(expected, binding(), 42).equals("proceed"), "Proceed decision");
        });
        test("canonical_abort_for_known_and_unavailable_tasks", () -> {
            for (int task : new int[]{42, -1})
                check(NativeOutlineFloatingContract.verifyAdmission(receipt("abort", task), binding(), task).equals("abort"), "Abort decision");
        });
        test("receipt_generator_invalid_decision_task_or_hash_refused", () -> {
            refuses(() -> receipt("maybe", 42)); refuses(() -> receipt("proceed", -1)); refuses(() -> receipt("abort", -2));
            refuses(() -> NativeOutlineFloatingContract.admission("proceed", NONCE, FIXTURE, REFERENCE, 42, "bad-hash"));
        });
        for (int index : new int[]{2, 3, 4}) {
            test("receipt_binding_line_" + index + "_mismatch", () -> {
                String other = "9".repeat(index == 2 ? 32 : 64);
                refuses(() -> NativeOutlineFloatingContract.verifyAdmission(replaceLine(receipt("proceed", 42), index, other), binding(), 42));
            });
        }
        test("receipt_task_mismatch_refused", () -> refuses(() -> NativeOutlineFloatingContract.verifyAdmission(receipt("proceed", 42), binding(), 43)));
        test("receipt_wrong_version_refused", () -> refuses(() -> NativeOutlineFloatingContract.verifyAdmission(replaceLine(receipt("proceed", 42), 0, "nativeui-outline-floating-v2"), binding(), 42)));
        test("receipt_evidence_hash_exact_syntax", () -> {
            for (String bad : List.of("A".repeat(64), "0".repeat(63), "0".repeat(65), "not-a-hash"))
                refuses(() -> NativeOutlineFloatingContract.verifyAdmission(replaceLine(receipt("proceed", 42), 6, bad), binding(), 42));
        });
        test("receipt_partial_duplicate_trailing_crlf_null_and_size_refused", () -> {
            String good = receipt("proceed", 42);
            for (String bad : List.of(good.substring(0, good.length() - 1), good.substring(0, good.indexOf(FIXTURE)),
                    good + good, good + "trailing", good + "\n", good.replace("\n", "\r\n"), "x".repeat(513), ""))
                refuses(() -> NativeOutlineFloatingContract.verifyAdmission(bad, binding(), 42));
            refuses(() -> NativeOutlineFloatingContract.verifyAdmission(null, binding(), 42));
        });
        test("receipt_noncanonical_or_overflow_task_refused", () -> {
            for (String bad : List.of("042", "+42", " 42", "42 ", "-0", "-2", "2147483648", "9999999999"))
                refuses(() -> NativeOutlineFloatingContract.verifyAdmission(replaceLine(receipt("proceed", 42), 5, bad), binding(), 42));
        });
    }

    private static class Window {
        int left = 37, top = 59, width = 1560, height = 1220, density = 464, rotation = 0, display = 0;
        boolean valid = true, initialized = true, multi = true, pip = false, focus = true;
        boolean matches() {
            return NativeOutlineFloatingContract.matchesWindow(binding(), left, top, width, height,
                    density, rotation, display, valid, initialized, multi, pip, focus);
        }
    }
    private static void geometryAndAdmissions() {
        test("exact_origin_bounds_density_rotation_display_modes_focus_match", () -> check(new Window().matches(), "Exact geometry rejected"));
        Map<String, Consumer<Window>> changes = new LinkedHashMap<>();
        changes.put("left_origin", w -> w.left++); changes.put("top_origin", w -> w.top++);
        changes.put("width", w -> w.width--); changes.put("height", w -> w.height--);
        changes.put("density", w -> w.density++); changes.put("rotation", w -> w.rotation = 1);
        changes.put("display", w -> w.display = 1); changes.put("invalid_display", w -> w.valid = false);
        changes.put("multiwindow", w -> w.multi = false); changes.put("pip", w -> w.pip = true);
        changes.put("focus_flags", w -> w.focus = false);
        for (Map.Entry<String, Consumer<Window>> e : changes.entrySet())
            test("window_" + e.getKey() + "_mismatch_refused", () -> {
                Window w = new Window(); e.getValue().accept(w); check(!w.matches(), "Geometry mismatch accepted");
            });
        test("uninitialized_modes_are_provisional_but_geometry_still_exact", () -> {
            Window w = new Window(); w.initialized = false; w.multi = false; w.pip = true;
            check(w.matches(), "Pre-initialization mode exception changed");
            w.left++; check(!w.matches(), "Pre-initialization bypassed origin");
        });
        test("disposable_requires_new_nonnegative_root_task", () -> {
            Set<Integer> before = new HashSet<>(Set.of(7, 8));
            check(NativeOutlineFloatingContract.disposableTask(42, before, true), "New root task rejected");
            check(!NativeOutlineFloatingContract.disposableTask(7, before, true), "Existing task accepted");
            check(!NativeOutlineFloatingContract.disposableTask(-1, before, true), "Unavailable task accepted");
            check(!NativeOutlineFloatingContract.disposableTask(42, before, false), "Non-root task accepted");
            check(before.equals(Set.of(7, 8)), "Before-task set was mutated");
        });
        int flags = 0x10000000 | 0x08000000;
        test("armed_first_disposable_creation_with_nonce_and_both_flags", () -> {
            check(NativeOutlineFloatingContract.admissibleCreation(true, false, true, NONCE, NONCE, flags), "Valid admission rejected");
            check(NativeOutlineFloatingContract.admissibleCreation(true, false, true, NONCE, NONCE, flags | 0x04000000), "Required-bit semantics changed");
        });
        test("late_or_duplicate_creation_refused", () -> {
            check(!NativeOutlineFloatingContract.admissibleCreation(false, false, true, NONCE, NONCE, flags), "Late/unarmed creation admitted");
            check(!NativeOutlineFloatingContract.admissibleCreation(true, true, true, NONCE, NONCE, flags), "Duplicate owner admitted");
        });
        test("nondisposable_or_nonce_mismatch_refused", () -> {
            check(!NativeOutlineFloatingContract.admissibleCreation(true, false, false, NONCE, NONCE, flags), "Nondisposable creation admitted");
            check(!NativeOutlineFloatingContract.admissibleCreation(true, false, true, NONCE, "9".repeat(32), flags), "Wrong nonce admitted");
            check(!NativeOutlineFloatingContract.admissibleCreation(true, false, true, NONCE, null, flags), "Missing supplied nonce admitted");
            check(!NativeOutlineFloatingContract.admissibleCreation(true, false, true, null, NONCE, flags), "Missing expected nonce admitted");
        });
        test("both_new_task_flags_required", () -> {
            for (int incomplete : new int[]{0, 0x10000000, 0x08000000})
                check(!NativeOutlineFloatingContract.admissibleCreation(true, false, true, NONCE, NONCE, incomplete), "Incomplete flags admitted");
        });
    }

    private static class Guard {
        final List<String> events = new ArrayList<>();
        final List<Throwable> rejected = new ArrayList<>();
        final Map<String, Throwable> failures = new HashMap<>();
        int hides;
        void step(String name) {
            events.add(name);
            Throwable failure = failures.get(name);
            if (failure instanceof Error) throw (Error) failure;
            if (failure != null) throw (RuntimeException) failure;
        }
        void run() {
            NativeOutlineFloatingContract.guardedCreate(() -> step("hide" + ++hides), () -> step("before"),
                    () -> step("create"), () -> step("after"), () -> step("reveal"), failure -> {
                        rejected.add(failure); step("reject");
                    });
        }
        void order(String... expected) { check(events.equals(Arrays.asList(expected)), "Order: " + events); }
    }
    private static void guards() {
        test("guard_exact_success_order", () -> {
            Guard g = new Guard(); g.run(); g.order("hide1", "before", "create", "hide2", "after", "reveal");
            check(g.rejected.isEmpty(), "Valid create rejected");
        });
        test("guard_before_error_still_creates_validates_then_rejects_without_reveal", () -> {
            Guard g = new Guard(); Throwable first = new AssertionError("synthetic admission"); g.failures.put("before", first);
            g.run(); g.order("hide1", "before", "create", "hide2", "after", "reject");
            check(g.rejected.equals(List.of(first)), "Admission throwable changed");
        });
        test("guard_after_error_rejects_without_reveal", () -> {
            Guard g = new Guard(); Throwable failure = new AssertionError("synthetic postcondition"); g.failures.put("after", failure);
            g.run(); g.order("hide1", "before", "create", "hide2", "after", "reject");
            check(g.rejected.equals(List.of(failure)), "Postcondition throwable changed");
        });
        test("guard_first_admission_failure_preserved_second_suppressed", () -> {
            Guard g = new Guard(); Throwable first = new IllegalStateException("before"), second = new AssertionError("after");
            g.failures.put("before", first); g.failures.put("after", second); g.run();
            check(g.rejected.equals(List.of(first)), "First failure not primary");
            check(Arrays.equals(first.getSuppressed(), new Throwable[]{second}), "Second failure not suppressed");
            g.order("hide1", "before", "create", "hide2", "after", "reject");
        });
        test("guard_shared_admission_throwable_not_self_suppressed", () -> {
            Guard g = new Guard(); Throwable same = new IllegalStateException("shared");
            g.failures.put("before", same); g.failures.put("after", same); g.run();
            check(g.rejected.equals(List.of(same)) && same.getSuppressed().length == 0, "Self suppression");
        });
        test("guard_create_error_propagates_after_hide_no_postwork", () -> {
            Guard g = new Guard(); Throwable failure = new AssertionError("app"); g.failures.put("create", failure);
            sameFailure(failure, g::run); g.order("hide1", "before", "create", "hide2");
            check(g.rejected.isEmpty(), "App failure routed to rejection");
        });
        test("guard_app_failure_primary_over_prior_admission_failure", () -> {
            Guard g = new Guard(); Throwable app = new IllegalStateException("app");
            g.failures.put("before", new AssertionError("admission")); g.failures.put("create", app);
            sameFailure(app, g::run); g.order("hide1", "before", "create", "hide2");
            check(g.rejected.isEmpty() && app.getSuppressed().length == 0, "App failure semantics changed");
        });
        test("guard_create_failure_preserves_existing_and_cleanup_suppression", () -> {
            Guard g = new Guard(); Throwable app = new IllegalStateException("app"), existing = new AssertionError("existing"), hide = new AssertionError("hide");
            app.addSuppressed(existing); g.failures.put("create", app); g.failures.put("hide2", hide);
            sameFailure(app, g::run); g.order("hide1", "before", "create", "hide2");
            check(Arrays.equals(app.getSuppressed(), new Throwable[]{existing, hide}), "Suppression preservation/order");
        });
        test("guard_same_app_and_cleanup_failure_not_self_suppressed", () -> {
            Guard g = new Guard(); Throwable same = new IllegalStateException("shared");
            g.failures.put("create", same); g.failures.put("hide2", same); sameFailure(same, g::run);
            check(same.getSuppressed().length == 0 && g.rejected.isEmpty(), "Self suppression");
        });
        test("guard_initial_hide_failure_stops_all_creation", () -> {
            Guard g = new Guard(); Throwable failure = new AssertionError("initial hide"); g.failures.put("hide1", failure);
            sameFailure(failure, g::run); g.order("hide1"); check(g.rejected.isEmpty(), "Unexpected rejection");
        });
        test("guard_postcreate_hide_failure_stops_validation_and_reveal", () -> {
            Guard g = new Guard(); Throwable failure = new AssertionError("second hide"); g.failures.put("hide2", failure);
            sameFailure(failure, g::run); g.order("hide1", "before", "create", "hide2"); check(g.rejected.isEmpty(), "Unexpected rejection");
        });
        test("guard_reveal_failure_rejected_once", () -> {
            Guard g = new Guard(); Throwable failure = new AssertionError("reveal"); g.failures.put("reveal", failure); g.run();
            g.order("hide1", "before", "create", "hide2", "after", "reveal", "reject");
            check(g.rejected.equals(List.of(failure)), "Reveal failure changed/repeated");
        });
        test("guard_reject_failure_propagates_without_replay", () -> {
            Guard g = new Guard(); Throwable admission = new AssertionError("before"), rejection = new IllegalStateException("reject");
            g.failures.put("before", admission); g.failures.put("reject", rejection); sameFailure(rejection, g::run);
            g.order("hide1", "before", "create", "hide2", "after", "reject");
            check(g.rejected.equals(List.of(admission)), "Rejection repeated or original lost");
        });
    }
    public static void main(String[] ignored) {
        bindings(); receipts(); geometryAndAdmissions(); guards();
        System.out.println("{\"summary\":true,\"tests\":" + tests + ",\"passed\":" + passed + "}");
        if (passed != tests) System.exit(1);
    }
}
