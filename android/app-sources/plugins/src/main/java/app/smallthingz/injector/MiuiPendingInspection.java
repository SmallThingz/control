package app.smallthingz.injector;

import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class MiuiPendingInspection {
    private static final int LIMIT = 16 * 1024 * 1024;

    static List<String> list(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > in.available() / 4) throw new IOException("list count");
        List<String> result = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int n = in.readInt();
            if (n < -1 || n > in.available() / 2) throw new IOException("string length");
            if (n == -1) result.add(null);
            else {
                StringBuilder s = new StringBuilder(n);
                for (int j = 0; j < n; j++) s.append(in.readChar());
                result.add(s.toString());
            }
        }
        return result;
    }

    static String inspect(byte[] bytes, String boot, Reader reader) throws Exception {
        return inspect(bytes, boot, reader, false);
    }

    static String inspect(byte[] bytes, String boot, Reader reader, boolean summary) throws Exception {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        if (bytes.length > LIMIT || in.readInt() != 0x54584e33 || !in.readUTF().equals(boot))
            throw new IOException("identity");
        in.readUTF();
        List<List<String>> before = Arrays.asList(list(in), list(in));
        list(in);
        list(in);
        if (in.readUnsignedByte() != 1 || in.readUnsignedByte() != 1 || in.readUnsignedByte() != 1)
            throw new IOException("pending state");
        int direction = in.readUnsignedByte();
        int field = in.readUnsignedByte();
        if (direction != 1 || field > 1) throw new IOException("pending identity");
        List<List<String>> after = new ArrayList<>(before);
        after.set(field, list(in));
        list(in);
        if (in.available() != 0 || before.equals(after)) throw new IOException("afterimage");
        List<List<String>> observed = reader.pair();
        if (!observed.equals(reader.pair())) return "UNSTABLE";
        String observation = observed.equals(before) ? "PREIMAGE"
                : observed.equals(after) ? "AFTERIMAGE" : "DIVERGED";
        if (!summary) return observation;
        if (observed.size() != 2) throw new IOException("live pair shape");
        StringBuilder result = new StringBuilder(observation);
        result.append(" pending_field=").append(field == 0 ? "hide_self" : "show_hidden");
        for (int i = 0; i < 2; i++) {
            String name = i == 0 ? "hide_self" : "show_hidden";
            describe(result, name + ".before", before.get(i));
            describe(result, name + ".after", after.get(i));
            describe(result, name + ".live", observed.get(i));
            compare(result, name + ".before_to_after", before.get(i), after.get(i));
            compare(result, name + ".before_to_live", before.get(i), observed.get(i));
            compare(result, name + ".after_to_live", after.get(i), observed.get(i));
        }
        return result.toString();
    }

    private static Map<String, Integer> frequencies(List<String> values) {
        Map<String, Integer> counts = new HashMap<>();
        for (String value : values) counts.put(value, counts.getOrDefault(value, 0) + 1);
        return counts;
    }

    private static void describe(StringBuilder out, String label, List<String> values) throws Exception {
        Map<String, Integer> counts = frequencies(values);
        // Same ordered length-prefixed UTF-16 encoding as a journal list; null is distinct from "".
        java.security.MessageDigest hash = java.security.MessageDigest.getInstance("SHA-256");
        try (DataOutputStream encoded = new DataOutputStream(new java.security.DigestOutputStream(
                new OutputStream() {
                    @Override public void write(int ignored) {}
                    @Override public void write(byte[] ignored, int offset, int length) {}
                }, hash))) {
            encoded.writeInt(values.size());
            for (String value : values) {
                encoded.writeInt(value == null ? -1 : value.length());
                if (value != null) encoded.writeChars(value);
            }
        }
        StringBuilder digest = new StringBuilder(64);
        for (byte b : hash.digest()) digest.append(String.format(Locale.ROOT, "%02x", b & 255));
        out.append(' ').append(label).append("[count=").append(values.size())
                .append(",sha256=").append(digest)
                .append(",duplicates=").append(values.size() - counts.size())
                .append(",nulls=").append(counts.getOrDefault(null, 0)).append(']');
    }

    private static void compare(StringBuilder out, String label, List<String> from, List<String> to) {
        Map<String, Integer> left = frequencies(from);
        Map<String, Integer> right = frequencies(to);
        int removed = 0;
        int added = 0;
        for (Map.Entry<String, Integer> entry : left.entrySet())
            removed += Math.max(0, entry.getValue() - right.getOrDefault(entry.getKey(), 0));
        for (Map.Entry<String, Integer> entry : right.entrySet())
            added += Math.max(0, entry.getValue() - left.getOrDefault(entry.getKey(), 0));
        // Added/removed count occurrences, including nulls and duplicate multiplicity.
        // These comparisons are diagnostic only: none changes the ordered observation above.
        out.append(' ').append(label).append("[ordered=").append(from.equals(to))
                .append(",multiset=").append(left.equals(right))
                .append(",membership=").append(left.keySet().equals(right.keySet()))
                .append(",added=").append(added).append(",removed=").append(removed).append(']');
    }

    interface Reader { List<List<String>> pair() throws Exception; }

    private static List<String> get(Class<?> api, Object service, String name) throws Exception {
        List<String> copy = new ArrayList<>();
        for (Object item : (List<?>) api.getMethod(name).invoke(service)) copy.add((String) item);
        return copy;
    }

    public static void main(String[] args) throws Exception {
        Path journal = Paths.get("txn.journal");
        if ((args.length != 2 && (args.length != 3 || !"--summary".equals(args[2])))
                || !UUID.fromString(args[0]).toString().equals(args[0])
                || !Files.isRegularFile(journal, LinkOption.NOFOLLOW_LINKS) || Files.size(journal) > LIMIT)
            throw new IOException("invalid inputs");
        String boot = new String(Files.readAllBytes(Paths.get("/proc/sys/kernel/random/boot_id")), "US-ASCII").trim();
        if (!boot.equals(args[0])) throw new IOException("boot changed");
        byte[] bytes = Files.readAllBytes(journal);
        StringBuilder digest = new StringBuilder();
        for (byte b : java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
            digest.append(String.format(Locale.ROOT, "%02x", b & 255));
        if (!digest.toString().equals(args[1])) throw new IOException("journal changed");
        Object service = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        Class<?> api = Class.forName("android.app.IActivityManager");
        String observation = inspect(bytes, boot, () -> Arrays.asList(
                get(api, service, "getHideSelfIfNewFreeformTaskWhiteList"),
                get(api, service, "getShowHiddenTaskIfFinishedWhiteList")), args.length == 3);
        if (!Arrays.equals(bytes, Files.readAllBytes(journal))) throw new IOException("journal changed");
        System.out.println("MIUI_PENDING_OBSERVED " + boot + " " + digest + " " + observation);
    }
}
