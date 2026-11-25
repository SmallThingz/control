import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Process;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import org.json.JSONObject;
import smallthingz.ui.components.NativeOutlineFloatingContract;
import static smallthingz.ui.components.NativeOutlineFloatingContract.*;

/** Operator-owned root-only fixture helper. No fallback, task reuse/resize, setting changes or retry. */
public final class NativeOutlineFloatingLaunch {
    public static void main(String[] args) throws Exception {
        require(Process.myUid() == 0, "CM root UID0 required; USB shell profile is not admitted");
        require(args.length > 0, "mode required");
        if ("admit".equals(args[0])) { admit(args); return; }
        require(args.length == 6 && ("probe".equals(args[0]) || "launch".equals(args[0])),
                "probe|launch nonce left top right bottom required");
        String nonce = hex(args[1], 32);
        Rect bounds = new Rect(coordinate(args[2]), coordinate(args[3]), coordinate(args[4]), coordinate(args[5]));
        require(bounds.width() == WIDTH && bounds.height() == HEIGHT, "exact1560x1220 logical bounds");
        ActivityOptions options = ActivityOptions.makeBasic().setLaunchDisplayId(DISPLAY).setLaunchBounds(bounds);
        Method mode = ActivityOptions.class.getDeclaredMethod("setLaunchWindowingMode", int.class);
        mode.invoke(options, 5);
        Class<?> manager = Class.forName("android.app.ActivityManager");
        Object service = manager.getDeclaredMethod("getService").invoke(null);
        Class<?> api = Class.forName("android.app.IActivityManager");
        Method collect = Intent.class.getDeclaredMethod("collectExtraIntentKeys");
        Method start = api.getMethod("startActivityAsUserWithFeature",
                Class.forName("android.app.IApplicationThread"), String.class, String.class, Intent.class,
                String.class, android.os.IBinder.class, String.class, int.class, int.class,
                Class.forName("android.app.ProfilerInfo"), Bundle.class, int.class);
        JSONObject receipt = common(args[0], nonce).put("bounds", bounds.flattenToString())
                .put("display", DISPLAY).put("windowing_mode", 5).put("target_package", PACKAGE)
                .put("target_activity", ACTIVITY).put("launch_method", start.toString());
        if ("launch".equals(args[0])) {
            Intent intent = new Intent().setComponent(new ComponentName(PACKAGE, ACTIVITY));
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            intent.putExtra(NONCE_EXTRA, nonce);
            collect.invoke(intent);
            Object result = start.invoke(service, null, "com.android.shell", null, intent,
                    null, null, null, 0, 0, null, options.toBundle(), 0);
            receipt.put("start_result", result);
        } else receipt.put("launched", false);
        System.out.println(receipt.toString());
    }

    /** Append to exactly the empty inode created by this runner. Complete CLOSE_WRITE releases its gate. */
    private static void admit(String[] args) throws Exception {
        require(args.length == 12, "admit nonce fixtureSha referenceSha task evidenceSha decision uid parentDev parentIno fileDev fileIno");
        String nonce = hex(args[1], 32), fixture = hex(args[2], 64), reference = hex(args[3], 64);
        require(args[4].matches("-1|0|[1-9][0-9]{0,9}"), "task integer");
        int task = Integer.parseInt(args[4]);
        String text = admission(args[6], nonce, fixture, reference, task, args[5]);
        int uid = Integer.parseInt(args[7]);
        require(uid >= 10000 && uid < 100000 && Integer.toString(uid).equals(args[7]), "fixture user0 UID");
        long parentDev = integer(args[8]), parentIno = integer(args[9]);
        long fileDev = integer(args[10]), fileIno = integer(args[11]);
        File directory = new File(DATA + "outline-floating-" + nonce);
        File file = new File(directory, "admission.txt");
        require(directory.getCanonicalPath().equals(directory.getPath()) && file.getCanonicalPath().equals(file.getPath()), "no path alias/symlink");
        validateParent(directory, uid, parentDev, parentIno);
        validateFile(Os.lstat(file.getPath()), uid, fileDev, fileIno, true);
        byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
        FileDescriptor fd = Os.open(file.getPath(), OsConstants.O_WRONLY | OsConstants.O_NOFOLLOW | OsConstants.O_APPEND, 0);
        try (FileOutputStream output = new FileOutputStream(fd)) {
            try (FileLock lock = output.getChannel().tryLock()) {
                require(lock != null, "another admission writer; no retry");
                validateParent(directory, uid, parentDev, parentIno);
                validateFile(Os.fstat(fd), uid, fileDev, fileIno, true);
                output.write(bytes);
                output.flush();
                Os.fsync(fd);
                validateFile(Os.fstat(fd), uid, fileDev, fileIno, false);
                require(Os.fstat(fd).st_size == bytes.length, "partial or competing admission write");
                validateParent(directory, uid, parentDev, parentIno);
                validateFile(Os.lstat(file.getPath()), uid, fileDev, fileIno, false);
            }
        } // No truncation/unlink/chown: app ownership0600 is retained. Unknown outcome must not be replayed.
        String sha = digest(bytes);
        System.out.println(common("admit", nonce).put("decision", args[6]).put("task_id", task)
                .put("fixture_sha256", fixture).put("reference_sha256", reference).put("evidence_sha256", args[5])
                .put("admission_path", file.getPath()).put("admission_sha256", sha).put("bytes", bytes.length)
                .put("fixture_uid", uid).put("parent_dev", parentDev).put("parent_ino", parentIno)
                .put("file_dev", fileDev).put("file_ino", fileIno).toString());
    }

    private static long integer(String value) {
        require(value.matches("0|[1-9][0-9]{0,18}"), "exact nonnegative inode/device integer");
        return Long.parseLong(value);
    }
    private static void validateParent(File directory, int uid, long dev, long ino) throws Exception {
        StructStat value = Os.lstat(directory.getPath());
        require(OsConstants.S_ISDIR(value.st_mode) && (value.st_mode & 07777) == 0700 && value.st_uid == uid
                && value.st_dev == dev && value.st_ino == ino, "private admission parent identity");
    }
    private static void validateFile(StructStat value, int uid, long dev, long ino, boolean empty) {
        require(OsConstants.S_ISREG(value.st_mode) && (value.st_mode & 07777) == 0600 && value.st_uid == uid
                && value.st_nlink == 1 && value.st_dev == dev && value.st_ino == ino
                && (!empty || value.st_size == 0), "new empty owned admission inode required");
    }
    private static JSONObject common(String mode, String nonce) throws Exception {
        return new JSONObject().put("schema", VERSION).put("mode", mode).put("uid", Process.myUid()).put("nonce", nonce);
    }
    private static String digest(byte[] data) throws Exception {
        StringBuilder value = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) value.append(String.format(Locale.ROOT, "%02x", b & 255));
        return value.toString();
    }
}
