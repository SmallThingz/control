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
                () -> calls.add("create"), () -> calls.add("observe_after"),
                () -> calls.add("reveal"), error -> {
                    assertEquals("wrong layout", error.getMessage()); calls.add("dispose");
                });
        assertEquals(Arrays.asList("hide", "validate", "create", "hide", "observe_after", "dispose"), calls);
    }

    @Test public void geometryChangedByCreateCannotReveal() throws Exception {
        ControlPhysicalRunner.FloatingReference ref = ControlPhysicalRunner.FloatingReference.parse(reference().toString());
        for (int[] observed : new int[][] {{1831, 1, 0}, {1830, 0, 0}, {1830, 1, 1}}) {
            List<String> calls = new ArrayList<>();
            ControlPhysicalRunner.guardedCreate(() -> calls.add("hide"), () -> {
                assertTrue(ref.matchesWindow(1220, 1830, 464, 3, false, false, false)); calls.add("validate_before");
            }, () -> calls.add("create"), () -> {
                calls.add("validate_after");
                if (!ref.matchesWindow(1220, observed[0], 464, 3, true, observed[1] == 1, observed[2] == 1))
                    throw new IllegalStateException("changed geometry or invalid initialized mode");
            }, () -> fail("reveal"), error -> calls.add("dispose"));
            assertEquals(Arrays.asList("hide", "validate_before", "create", "hide", "validate_after", "dispose"), calls);
        }
    }

    @Test public void successfulCreateRevealsOnlyAfterBothValidations() throws Exception {
        List<String> calls = new ArrayList<>();
        ControlPhysicalRunner.FloatingReference ref = ControlPhysicalRunner.FloatingReference.parse(reference().toString());
        boolean[] cachedMultiWindow = {false}; // AOSP initializes this inside performCreate, not before Instrumentation's hook.
        assertFalse(ref.matchesWindow(1220, 1830, 464, 3, true, cachedMultiWindow[0], false)); // v6's early gate rejects
        assertFalse(ref.matchesWindow(1220, 1831, 464, 3, false, false, false)); // pre-create size is still strict
        ControlPhysicalRunner.guardedCreate(() -> calls.add("hide"), () -> {
            assertTrue(ref.matchesWindow(1220, 1830, 464, 3, false, cachedMultiWindow[0], false)); calls.add("validate_before");
        }, () -> { calls.add("create"); cachedMultiWindow[0] = true; }, () -> {
            assertTrue(ref.matchesWindow(1220, 1830, 464, 3, true, cachedMultiWindow[0], false)); calls.add("validate_after");
        }, () -> calls.add("reveal"), error -> fail("Unexpected rejection"));
        assertEquals(Arrays.asList("hide", "validate_before", "create", "hide", "validate_after", "reveal"), calls);
    }

    @Test public void appCreateExceptionIsNotRelabelledAsGeometrySuccess() {
        for (int hideMode = 0; hideMode < 3; hideMode++) {
            IllegalStateException appFailure = new IllegalStateException("app failed");
            Throwable hideFailure = hideMode == 1 ? new AssertionError("post-create hide failed")
                    : hideMode == 2 ? appFailure : null;
            int[] hides = {0};
            try {
                ControlPhysicalRunner.guardedCreate(() -> {
                    if (++hides[0] == 2 && hideFailure != null) {
                        if (hideFailure instanceof Error) throw (Error) hideFailure;
                        throw (RuntimeException) hideFailure;
                    }
                }, () -> {}, () -> { throw appFailure; },
                        () -> fail("post-create validation after app exception"),
                        () -> fail("reveal"), error -> fail("app exception swallowed"));
                fail("app failure swallowed");
            } catch (IllegalStateException actual) {
                assertSame(appFailure, actual);
                assertEquals(2, hides[0]);
                assertEquals(hideMode == 1 ? 1 : 0, actual.getSuppressed().length);
                if (hideMode == 1) assertSame(hideFailure, actual.getSuppressed()[0]);
            }
        }
    }

    private JSONObject reference() throws Exception {
        JSONObject o = new JSONObject();
        o.put("version", "external-floating-fresh-v2");
        o.put("nonce", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        o.put("reference_sha256", "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
        o.put("content_width_px", 1220); o.put("content_height_px", 1830);
        o.put("density_dpi", 464); o.put("rotation", 3); o.put("display_id", 0);
        return o;
    }

    @Test public void exactFixedReferenceParses() throws Exception {
        ControlPhysicalRunner.FloatingReference landscape = ControlPhysicalRunner.FloatingReference.parse(reference().toString());
        ControlPhysicalRunner.FloatingReference portrait = ControlPhysicalRunner.FloatingReference.parse(
                reference().put("content_height_px", 1952).put("rotation", 0).toString());
        assertEquals("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", landscape.nonce);
        assertEquals(landscape.nonce, portrait.nonce);
        assertEquals("1220x1830@3", landscape.geometry());
        assertEquals("1220x1952@0", portrait.geometry());
        assertTrue(landscape.matchesGeometry(1220, 1830, 464, 3));
        assertTrue(portrait.matchesGeometry(1220, 1952, 464, 0));
        // The other allowed profile cannot replace the reference selected for this run.
        assertFalse(landscape.matchesGeometry(1220, 1952, 464, 0));
        assertFalse(portrait.matchesGeometry(1220, 1830, 464, 3));
        assertFalse(portrait.matchesGeometry(1221, 1952, 464, 0));
        assertFalse(portrait.matchesGeometry(1220, 1951, 464, 0));
        assertFalse(portrait.matchesGeometry(1220, 1952, 465, 0));
        assertFalse(portrait.matchesGeometry(1220, 1952, 464, 3));
    }

    @Test public void differentGeometryAndCoercedNumbersCannotChangeContract() throws Exception {
        for (String key : Arrays.asList("content_width_px", "content_height_px", "density_dpi", "rotation", "display_id")) {
            for (Object invalid : Arrays.asList(1.5, "3", true, -1, 4294967296L)) {
                try { ControlPhysicalRunner.FloatingReference.parse(reference().put(key, invalid).toString()); fail(key); }
                catch (IllegalArgumentException expected) { }
            }
        }
        for (int[] tuple : new int[][] {
                {1220, 1952, 464, 3}, {1220, 1830, 464, 0}, // mixed saved profiles
                {1220, 1952, 464, 1}, {1220, 1830, 464, 2}, // unsaved orientations
                {1221, 1952, 464, 0}, {1220, 1952, 465, 0}}) {
            JSONObject o = reference().put("content_width_px", tuple[0]).put("content_height_px", tuple[1])
                    .put("density_dpi", tuple[2]).put("rotation", tuple[3]);
            try { ControlPhysicalRunner.FloatingReference.parse(o.toString()); fail(Arrays.toString(tuple)); }
            catch (IllegalArgumentException expected) { }
        }
    }

    @Test public void unknownKeysAndInvalidTagsRejected() throws Exception {
        try { ControlPhysicalRunner.FloatingReference.parse(reference().put("version", "external-floating-fresh-v1").toString()); fail("old version"); }
        catch (IllegalArgumentException expected) { }
        try { ControlPhysicalRunner.FloatingReference.parse(reference().put("extra", true).toString()); fail("extra key"); }
        catch (IllegalArgumentException expected) { }
        try { ControlPhysicalRunner.FloatingReference.parse(reference().put("nonce", "not-a-tag").toString()); fail("nonce"); }
        catch (IllegalArgumentException expected) { }
        try { ControlPhysicalRunner.FloatingReference.parse(null); fail("missing reference"); }
        catch (IllegalArgumentException expected) { }
    }
}
