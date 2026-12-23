package app.smallthingz.injector;

import java.io.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class MiuiPendingInspectionTest {
    private static final String BOOT = "196994f6-1773-4dce-891e-3c363b7cd361";

    private static List<List<String>> pair(String first, String second) {
        return Arrays.asList(Collections.singletonList(first), Collections.singletonList(second));
    }

    private static void list(DataOutputStream out, String value) throws IOException {
        list(out, Collections.singletonList(value));
    }

    private static void list(DataOutputStream out, List<String> values) throws IOException {
        out.writeInt(values.size());
        for (String value : values) {
            out.writeInt(value == null ? -1 : value.length());
            if (value != null) out.writeChars(value);
        }
    }

    private static byte[] journal(int field, int direction) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(0x54584e33);
        out.writeUTF(BOOT);
        out.writeUTF("");
        list(out, "a.Before");
        list(out, "b.Before");
        out.writeInt(0);
        out.writeInt(0);
        out.write(new byte[]{1, 1, 1, (byte) direction, (byte) field});
        list(out, "c.After");
        out.writeInt(0);
        return bytes.toByteArray();
    }

    @Test public void observesBothFieldsWithOnlyReaderCalls() throws Exception {
        for (int field = 0; field < 2; field++) {
            byte[] bytes = journal(field, 1);
            List<List<String>> before = pair("a.Before", "b.Before");
            List<List<String>> after = field == 0 ? pair("c.After", "b.Before") : pair("a.Before", "c.After");
            assertEquals("PREIMAGE", MiuiPendingInspection.inspect(bytes, BOOT, () -> before));
            assertEquals("AFTERIMAGE", MiuiPendingInspection.inspect(bytes, BOOT, () -> after));
            assertEquals("DIVERGED", MiuiPendingInspection.inspect(bytes, BOOT, () -> pair("c.After", "c.After")));
            int[] reads = {0};
            assertEquals("UNSTABLE", MiuiPendingInspection.inspect(bytes, BOOT,
                    () -> ++reads[0] == 1 ? before : after));
            assertEquals(2, reads[0]);
        }
        assertEquals(1, MiuiPendingInspection.Reader.class.getDeclaredMethods().length);
        assertEquals("pair", MiuiPendingInspection.Reader.class.getDeclaredMethods()[0].getName());
    }

    private static void rejected(byte[] bytes, String boot) throws Exception {
        for (boolean summary : new boolean[]{false, true}) {
            try {
                MiuiPendingInspection.inspect(bytes, boot,
                        () -> { throw new AssertionError("Getter before validation"); }, summary);
                fail("Malformed journal accepted");
            } catch (IOException expected) { }
        }
    }

    @Test public void rejectsTruncationMalformedIdentityAndTrailingBytes() throws Exception {
        byte[] bytes = journal(0, 1);
        for (int length = 0; length < bytes.length; length++) rejected(Arrays.copyOf(bytes, length), BOOT);
        rejected(Arrays.copyOf(bytes, bytes.length + 1), BOOT);
        rejected(journal(2, 1), BOOT);
        rejected(journal(0, 2), BOOT);
        rejected(journal(0, 0), BOOT);
        byte[] disabled = journal(0, 1);
        // Header, boot UTF, empty update UTF, two lists and two empty ownership lists.
        int pendingOffset = 4 + 2 + BOOT.length() + 2 + 2 * (8 + 2 * "a.Before".length()) + 8;
        disabled[pendingOffset + 1] = 0;
        rejected(disabled, BOOT);
        rejected(bytes, "different-boot");
        bytes[0] = 0;
        rejected(bytes, BOOT);
    }

    private static byte[] journal(List<String> before, List<String> after) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(0x54584e33);
        out.writeUTF(BOOT);
        out.writeUTF("");
        list(out, before);
        list(out, "other.Field");
        out.writeInt(0);
        out.writeInt(0);
        out.write(new byte[]{1, 1, 1, 1, 0});
        list(out, after);
        out.writeInt(0);
        return bytes.toByteArray();
    }

    private static String summary(List<String> before, List<String> after, List<String> live) throws Exception {
        byte[] bytes = journal(before, after);
        byte[] original = bytes.clone();
        int[] reads = {0};
        String result = MiuiPendingInspection.inspect(bytes, BOOT, () -> {
            reads[0]++;
            return Arrays.asList(live, Collections.singletonList("other.Field"));
        }, true);
        assertEquals(2, reads[0]);
        assertArrayEquals(original, bytes);
        assertTrue("Bounded summary: " + result.length(), result.length() < 2500);
        return result;
    }

    @Test public void summaryPreservesOrderedObservationsForEitherPendingField() throws Exception {
        for (int field = 0; field < 2; field++) {
            byte[] bytes = journal(field, 1);
            List<List<String>> before = pair("a.Before", "b.Before");
            List<List<String>> after = field == 0 ? pair("c.After", "b.Before") : pair("a.Before", "c.After");
            String fieldName = field == 0 ? "hide_self" : "show_hidden";
            for (List<List<String>> live : Arrays.asList(before, after)) {
                String ordinary = MiuiPendingInspection.inspect(bytes, BOOT, () -> live);
                String detailed = MiuiPendingInspection.inspect(bytes, BOOT, () -> live, true);
                assertTrue(detailed.startsWith(ordinary + " pending_field=" + fieldName + " "));
                assertEquals(ordinary, MiuiPendingInspection.inspect(bytes, BOOT, () -> live, false));
                assertTrue(detailed.contains(fieldName + ".before_to_after[ordered=false,multiset=false,membership=false,added=1,removed=1]"));
                assertFalse(detailed.contains("a.Before"));
                assertFalse(detailed.contains("b.Before"));
                assertFalse(detailed.contains("c.After"));
            }
        }
    }

    @Test public void summaryDistinguishesReorderingFromMembershipChange() throws Exception {
        List<String> before = Arrays.asList("private.Alpha", "private.Beta");
        List<String> after = Arrays.asList("private.Alpha", "private.Beta", "private.Gamma");
        String reordered = summary(before, after, Arrays.asList("private.Gamma", "private.Beta", "private.Alpha"));
        assertTrue(reordered.startsWith("DIVERGED "));
        assertTrue(reordered.contains("hide_self.after_to_live[ordered=false,multiset=true,membership=true,added=0,removed=0]"));
        assertTrue(reordered.contains("hide_self.before_to_live[ordered=false,multiset=false,membership=false,added=1,removed=0]"));
        assertTrue(reordered.contains("show_hidden.after_to_live[ordered=true,multiset=true,membership=true,added=0,removed=0]"));
        assertFalse(reordered.contains("private."));
        String changed = summary(before, after, Arrays.asList("private.Alpha", "private.Beta", "private.Delta"));
        assertTrue(changed.startsWith("DIVERGED "));
        assertTrue(changed.contains("hide_self.after_to_live[ordered=false,multiset=false,membership=false,added=1,removed=1]"));
    }

    @Test public void summaryCountsNullAndDuplicateMultiplicityWithoutLosingMembership() throws Exception {
        List<String> before = Arrays.asList(null, "", "private.Alpha", "private.Alpha");
        List<String> after = Arrays.asList(null, "", "private.Alpha", "private.Alpha", "private.Beta");
        String result = summary(before, after, Arrays.asList("", null, "private.Alpha", "private.Beta", "private.Beta"));
        assertTrue(result.startsWith("DIVERGED "));
        assertTrue(result.contains("hide_self.before[count=4,sha256="));
        assertTrue(result.contains("hide_self.after[count=5,sha256="));
        assertTrue(result.contains("hide_self.live[count=5,sha256="));
        for (String label : Arrays.asList("hide_self.before", "hide_self.after", "hide_self.live"))
            assertTrue(result.contains("sha256=" + hash(result, label) + ",duplicates=1,nulls=1]"));
        assertTrue(result.contains("hide_self.after_to_live[ordered=false,multiset=false,membership=true,added=1,removed=1]"));
        assertFalse(result.contains("private."));
    }

    private static String hash(String summary, String label) {
        String start = summary.substring(summary.indexOf(label + "["));
        int offset = start.indexOf("sha256=") + "sha256=".length();
        return start.substring(offset, offset + 64);
    }

    @Test public void summaryHashesOrderedJournalEncodingIncludingNullAndEmpty() throws Exception {
        String result = summary(Collections.singletonList(null), Collections.singletonList(""), Collections.singletonList(""));
        assertTrue(result.startsWith("AFTERIMAGE "));
        // SHA-256 of 00000001 ffffffff and 00000001 00000000 respectively.
        assertEquals("102245a7156595b5282b6e88d1bb9545378aca8e0e067c14b48ca96992977b6e", hash(result, "hide_self.before"));
        assertEquals("cbbc48750debb8535093b3deaf88ac7f4cff87425576a58de2bac754acdb4616", hash(result, "hide_self.after"));
        assertEquals(hash(result, "hide_self.after"), hash(result, "hide_self.live"));
        assertTrue(result.contains("hide_self.before_to_live[ordered=false,multiset=false,membership=false,added=1,removed=1]"));
        String reordered = summary(Arrays.asList("a", "b"), Arrays.asList("a", "b", "c"), Arrays.asList("c", "b", "a"));
        assertNotEquals(hash(reordered, "hide_self.after"), hash(reordered, "hide_self.live"));
    }

    @Test public void unstableSummaryEmitsNoPartialCountsOrHashes() throws Exception {
        int[] reads = {0};
        String result = MiuiPendingInspection.inspect(journal(0, 1), BOOT,
                () -> ++reads[0] == 1 ? pair("a.Before", "b.Before") : pair("c.After", "b.Before"), true);
        assertEquals("UNSTABLE", result);
        assertEquals(2, reads[0]);
    }

    @Test public void summaryOutputDoesNotGrowWithClassNamesOrEntryCount() throws Exception {
        List<String> before = new ArrayList<>();
        for (int i = 0; i < 2000; i++) before.add("private.LongComponentName" + i);
        List<String> after = new ArrayList<>(before);
        after.add("private.NewComponent");
        String result = summary(before, after, after);
        assertTrue(result.startsWith("AFTERIMAGE "));
        assertTrue(result.contains("hide_self.live[count=2001,sha256="));
        assertTrue(result.contains("hide_self.before_to_live[ordered=false,multiset=false,membership=false,added=1,removed=0]"));
        assertFalse(result.contains("private."));
    }
}
