package dev.aicore.app.phone.qa;

import android.os.Bundle;
import android.os.Process;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.Base64;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;

/** Failure-only transport of this test's new launcher files; no caller-selected file reader. */
final class ControlArtworkExport {
    private static final String VERSION = "launcher-artwork-base64-v1";
    private static final int CHUNK_BYTES = 8192;
    private static final String[] FILES = {
        "actual.native-pixels", "actual.argb", "actual.png",
        "expected.native-pixels", "expected.argb", "expected.png",
        "canonical.native-pixels", "canonical.argb", "canonical.png", "metadata.json"
    };
    private static final int[] LIMITS = {
        73728, 36864, 131072, 73728, 36864, 131072, 73728, 36864, 131072, 65536
    };
    private final ArrayList<Observation> observations = new ArrayList<>(2);

    // Only the collector calls this, immediately after its exclusive 0700 mkdir.
    Observation register(File directory) throws Exception {
        require(observations.size() < 2, "At most two new observations");
        require(directory.getName().matches("control-launcher-render-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"),
                "Collector directory name");
        require(directory.getCanonicalFile().equals(directory.getAbsoluteFile()), "Canonical collector directory");
        StructStat stat = Os.lstat(directory.getPath());
        require(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid()
                && (stat.st_mode & 0777) == 0700, "Private owned collector directory");
        Observation observation = new Observation(directory, stat.st_dev, stat.st_ino);
        observations.add(observation);
        return observation;
    }

    // Holds only a new private directory identity and primitive capture status, never UI/bitmap objects.
    static final class Observation {
        private final File directory;
        private final long device, inode;
        private boolean captureComplete, samplesUnchanged;
        private Observation(File directory, long device, long inode) {
            this.directory = directory; this.device = device; this.inode = inode;
        }
        void complete(boolean unchanged) { samplesUnchanged = unchanged; captureComplete = true; }
    }

    /** Called after cleanup attempt. Original assertion remains primary even on transport failure. */
    void export(ControlPhysicalRunner runner) throws IOException {
        IOException failure = null;
        for (int observationIndex = 0; observationIndex < observations.size(); observationIndex++) {
            Observation observation = observations.get(observationIndex);
            int completedFiles = 0;
            for (int fileIndex = 0; fileIndex < FILES.length; fileIndex++) {
                String stage = "read";
                try {
                    byte[] bytes = readOwned(observation, fileIndex);
                    String sha = hex(MessageDigest.getInstance("SHA-256").digest(bytes));
                    Bundle begin = fileRow(observationIndex, fileIndex);
                    begin.putString("artwork_encoding", "base64-chunks-v1");
                    begin.putLong("artwork_bytes", bytes.length); begin.putString("artwork_sha256", sha);
                    stage = "begin";
                    runner.phase("major_ui_artwork_file_begin", begin);
                    int chunks = 0;
                    stage = "chunk";
                    for (int offset = 0; offset < bytes.length; offset += CHUNK_BYTES) {
                        int count = Math.min(CHUNK_BYTES, bytes.length - offset);
                        Bundle chunk = fileRow(observationIndex, fileIndex);
                        chunk.putInt("artwork_chunk_index", chunks++);
                        chunk.putInt("artwork_chunk_bytes", count);
                        chunk.putString("artwork_base64", Base64.encodeToString(bytes, offset, count, Base64.NO_WRAP));
                        runner.phase("major_ui_artwork_file_chunk", chunk);
                    }
                    Bundle end = fileRow(observationIndex, fileIndex);
                    end.putLong("artwork_bytes", bytes.length); end.putString("artwork_sha256", sha);
                    end.putInt("artwork_chunks", chunks); end.putBoolean("artwork_file_complete", true);
                    stage = "end";
                    runner.phase("major_ui_artwork_file_end", end);
                    completedFiles++;
                } catch (Throwable problem) {
                    failure = retain(failure, problem);
                    try {
                        Bundle absent = fileRow(observationIndex, fileIndex);
                        absent.putBoolean("artwork_file_complete", false);
                        absent.putString("artwork_error_stage", stage);
                        absent.putString("artwork_error_class", problem.getClass().getName());
                        runner.phase("major_ui_artwork_file_unavailable", absent);
                    } catch (Throwable reportFailure) { failure = retain(failure, reportFailure); }
                }
            }
            try {
                Bundle end = observationRow(observationIndex);
                end.putInt("artwork_expected_files", FILES.length);
                end.putInt("artwork_exported_files", completedFiles);
                end.putBoolean("artwork_transfer_complete", completedFiles == FILES.length);
                runner.phase("major_ui_artwork_observation_end", end);
            } catch (Throwable reportFailure) { failure = retain(failure, reportFailure); }
        }
        if (failure != null) throw failure;
    }

    private Bundle observationRow(int index) {
        Observation observation = observations.get(index);
        Bundle row = new Bundle();
        row.putString("artwork_wire_version", VERSION);
        row.putInt("artwork_observations", observations.size());
        row.putInt("artwork_observation", index + 1);
        row.putString("artwork_observation_id", observation.directory.getName());
        row.putBoolean("artwork_capture_complete", observation.captureComplete);
        row.putBoolean("artwork_samples_unchanged", observation.samplesUnchanged);
        return row;
    }

    private Bundle fileRow(int observationIndex, int fileIndex) {
        Bundle row = observationRow(observationIndex);
        row.putString("artwork_file", FILES[fileIndex]);
        return row;
    }

    private static void verifyDirectory(Observation observation) throws Exception {
        StructStat stat = Os.lstat(observation.directory.getPath());
        require(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid()
                && (stat.st_mode & 0777) == 0700 && stat.st_dev == observation.device
                && stat.st_ino == observation.inode
                && observation.directory.getCanonicalFile().equals(observation.directory), "Collector directory changed");
    }

    private static byte[] readOwned(Observation observation, int index) throws Exception {
        verifyDirectory(observation);
        File file = new File(observation.directory, FILES[index]);
        require(file.getCanonicalFile().getParentFile().equals(observation.directory), "Owned file parent");
        StructStat before = Os.lstat(file.getPath());
        require(OsConstants.S_ISREG(before.st_mode) && before.st_uid == Process.myUid()
                && (before.st_mode & 0777) == 0600 && before.st_nlink == 1
                && before.st_size >= 0 && before.st_size <= LIMITS[index], "Owned file identity or bound");
        if (observation.captureComplete) {
            require(before.st_size > 0, "Complete capture cannot contain empty file");
            if (index == 1 || index == 4 || index == 7) require(before.st_size == 36864, "Complete ARGB size");
        }
        FileDescriptor descriptor = Os.open(file.getPath(), OsConstants.O_RDONLY | OsConstants.O_NOFOLLOW | OsConstants.O_CLOEXEC, 0);
        Throwable readFailure = null;
        try (FileInputStream input = new FileInputStream(descriptor)) {
            require(sameFile(before, Os.fstat(descriptor)), "Opened file identity changed");
            byte[] bytes = new byte[(int) before.st_size];
            int offset = 0;
            while (offset < bytes.length) {
                int count = input.read(bytes, offset, bytes.length - offset);
                require(count > 0, "Owned file shortened");
                offset += count;
            }
            require(input.read() == -1 && sameFile(before, Os.fstat(descriptor))
                    && sameFile(before, Os.lstat(file.getPath())), "Owned file changed while reading");
            verifyDirectory(observation);
            return bytes;
        } catch (Exception | Error failure) {
            readFailure = failure;
            throw failure;
        } finally {
            // Android FileInputStream(FileDescriptor) borrows; this scope owns Os.open's FD.
            // Also runs if stream construction fails. Do not retry an uncertain close.
            try { Os.close(descriptor); }
            catch (Exception | Error closeFailure) {
                if (readFailure != null) {
                    if (closeFailure != readFailure) readFailure.addSuppressed(closeFailure);
                } else throw closeFailure;
            }
        }
    }

    private static boolean sameFile(StructStat first, StructStat second) {
        return first.st_dev == second.st_dev && first.st_ino == second.st_ino
                && first.st_mode == second.st_mode && first.st_uid == second.st_uid
                && first.st_nlink == second.st_nlink && first.st_size == second.st_size
                && first.st_mtime == second.st_mtime && first.st_ctime == second.st_ctime;
    }

    private static String hex(byte[] bytes) {
        String digits = "0123456789abcdef";
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte item : bytes) {
            int value = item & 255;
            result.append(digits.charAt(value >>> 4)).append(digits.charAt(value & 15));
        }
        return result.toString();
    }

    private static IOException retain(IOException primary, Throwable problem) {
        if (primary == null) return new IOException("Launcher artifact transport incomplete", problem);
        primary.addSuppressed(problem);
        return primary;
    }

    private static void require(boolean condition, String message) throws IOException {
        if (!condition) throw new IOException(message);
    }
}
