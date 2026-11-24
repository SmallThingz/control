package dev.aicore.app.phone.qa;

import android.content.Intent;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Synthetic ownership/parser/lifecycle checks only. No real Activity, task, window or input is created. */
@RunWith(AndroidJUnit4.class)
public final class ControlPhysicalFloatingContractTest {
    private static final int FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK;

    @Test public void onlyNewRootTaskCanBeRemovedAsTask() {
        HashSet<Integer> before = new HashSet<>(Arrays.asList(41));
        assertTrue(ControlPhysicalRunner.disposableTask(42, before, true));
        assertFalse(ControlPhysicalRunner.disposableTask(41, before, true));
        assertFalse(ControlPhysicalRunner.disposableTask(42, before, false));
        assertFalse(ControlPhysicalRunner.disposableTask(-1, before, true));
    }

    @Test public void validSingleTaggedArmedTaskIsAdmitted() {
        assertTrue(ControlPhysicalRunner.admissibleCreation(true, false, true, "tag", "tag", FLAGS));
    }

    @Test public void lateDuplicateMissingNonceAndWrongFlagsCannotEnterWorkload() {
        assertFalse(ControlPhysicalRunner.admissibleCreation(false, false, true, "tag", "tag", FLAGS));
        assertFalse(ControlPhysicalRunner.admissibleCreation(true, true, true, "tag", "tag", FLAGS));
        assertFalse(ControlPhysicalRunner.admissibleCreation(true, false, true, "tag", null, FLAGS));
        assertFalse(ControlPhysicalRunner.admissibleCreation(true, false, true, "tag", "other", FLAGS));
        assertFalse(ControlPhysicalRunner.admissibleCreation(true, false, false, "tag", "tag", FLAGS));
        assertFalse(ControlPhysicalRunner.admissibleCreation(true, false, true, "tag", "tag", Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    @Test public void lateAndDuplicateFreshTasksRemainDisposableDespiteRejection() {
        HashSet<Integer> before = new HashSet<>(Arrays.asList(41));
        assertFalse(ControlPhysicalRunner.admissibleCreation(false, false, true, "tag", "tag", FLAGS));
        assertTrue(ControlPhysicalRunner.disposableTask(42, before, true));
        assertFalse(ControlPhysicalRunner.admissibleCreation(true, true, true, "tag", "tag", FLAGS));
        assertTrue(ControlPhysicalRunner.disposableTask(43, before, true));
    }

    @Test public void preCreateRejectionDeliversCreateThenDisposesWithoutReveal() {
        List<String> calls = new ArrayList<>();
        ControlPhysicalRunner.guardedCreate(() -> calls.add("hide"),
                () -> { calls.add("validate"); throw new IllegalStateException("wrong layout"); },
                () -> calls.add("create"), () -> calls.add("reveal"), error -> calls.add("dispose"));
        assertEquals(Arrays.asList("hide", "validate", "create", "dispose"), calls);
    }

    @Test public void geometryChangedByCreateCannotReveal() {
        List<String> calls = new ArrayList<>(); int[] validations = {0};
        ControlPhysicalRunner.guardedCreate(() -> calls.add("hide"), () -> {
            calls.add("validate"); if (++validations[0] == 2) throw new IllegalStateException("changed");
        }, () -> calls.add("create"), () -> calls.add("reveal"), error -> calls.add("dispose"));
        assertEquals(Arrays.asList("hide", "validate", "create", "validate", "dispose"), calls);
    }

    @Test public void successfulCreateRevealsOnlyAfterBothValidations() {
        List<String> calls = new ArrayList<>();
        ControlPhysicalRunner.guardedCreate(() -> calls.add("hide"), () -> calls.add("validate"),
                () -> calls.add("create"), () -> calls.add("reveal"), error -> fail("Unexpected rejection"));
        assertEquals(Arrays.asList("hide", "validate", "create", "validate", "reveal"), calls);
    }

    @Test public void appCreateExceptionIsNotRelabelledAsGeometrySuccess() {
        try {
            ControlPhysicalRunner.guardedCreate(() -> {}, () -> {},
                    () -> { throw new IllegalStateException("app failed"); },
                    () -> fail("reveal"), error -> fail("app exception swallowed"));
            fail("app failure swallowed");
        } catch (IllegalStateException expected) { assertEquals("app failed", expected.getMessage()); }
    }

    private JSONObject reference() throws Exception {
        JSONObject o = new JSONObject();
        o.put("version", "external-floating-fresh-v1");
        o.put("nonce", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        o.put("reference_sha256", "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
        o.put("content_width_px", 1220); o.put("content_height_px", 1830);
        o.put("density_dpi", 464); o.put("rotation", 3); o.put("display_id", 0);
        return o;
    }

    @Test public void exactFixedReferenceParses() throws Exception {
        assertEquals("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                ControlPhysicalRunner.FloatingReference.parse(reference().toString()).nonce);
    }

    @Test public void differentGeometryAndCoercedNumbersCannotChangeContract() throws Exception {
        for (String key : Arrays.asList("content_width_px", "content_height_px", "density_dpi", "rotation", "display_id")) {
            for (Object invalid : Arrays.asList(1.5, "3", true, -1)) {
                try { ControlPhysicalRunner.FloatingReference.parse(reference().put(key, invalid).toString()); fail(key); }
                catch (IllegalArgumentException expected) { }
            }
        }
        try { ControlPhysicalRunner.FloatingReference.parse(reference().put("content_height_px", 1952).toString()); fail("portrait height"); }
        catch (IllegalArgumentException expected) { }
    }

    @Test public void unknownKeysAndInvalidTagsRejected() throws Exception {
        try { ControlPhysicalRunner.FloatingReference.parse(reference().put("extra", true).toString()); fail("extra key"); }
        catch (IllegalArgumentException expected) { }
        try { ControlPhysicalRunner.FloatingReference.parse(reference().put("nonce", "not-a-tag").toString()); fail("nonce"); }
        catch (IllegalArgumentException expected) { }
        try { ControlPhysicalRunner.FloatingReference.parse(null); fail("missing reference"); }
        catch (IllegalArgumentException expected) { }
    }
}
