package app.smallthingz.mcp.provider;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Process;
import android.os.UserHandle;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The installed app authenticated from the original Binder UID, in this Android user. */
public final class McpCaller {
    public final int uid;
    public final String packageName;
    public final long firstInstallTime;
    public final List<String> signerSha256;

    private McpCaller(int uid, PackageInfo info, List<String> signers) {
        this.uid = uid;
        packageName = info.packageName;
        firstInstallTime = info.firstInstallTime;
        signerSha256 = Collections.unmodifiableList(signers);
    }

    static McpCaller resolve(Context context, int uid) {
        if (!Process.isApplicationUid(uid) || !UserHandle.getUserHandleForUid(uid).equals(Process.myUserHandle()))
            throw new SecurityException();
        PackageManager pm = context.getPackageManager();
        String[] names = pm.getPackagesForUid(uid);
        if (names == null || names.length != 1) throw new SecurityException();
        try {
            PackageInfo info = pm.getPackageInfo(names[0], PackageManager.GET_SIGNING_CERTIFICATES);
            if (!names[0].equals(info.packageName) || info.sharedUserId != null || info.applicationInfo == null
                    || info.applicationInfo.uid != uid || !info.applicationInfo.enabled || info.firstInstallTime <= 0
                    || info.signingInfo == null) throw new SecurityException();
            Signature[] certs = info.signingInfo.getApkContentsSigners();
            if (certs == null || certs.length == 0) throw new SecurityException();
            List<String> signers = new ArrayList<>(certs.length);
            for (Signature cert : certs) signers.add(digest(cert.toByteArray()));
            Collections.sort(signers);
            return new McpCaller(uid, info, signers);
        } catch (PackageManager.NameNotFoundException e) {
            throw new SecurityException();
        }
    }

    String key() {
        return uid + ":" + packageName + ":" + firstInstallTime + ":" + String.join(",", signerSha256);
    }

    static String digest(byte[] input) {
        byte[] bytes;
        try { bytes = MessageDigest.getInstance("SHA-256").digest(input); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        char[] digits = "0123456789abcdef".toCharArray();
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(digits[(b & 255) >>> 4]).append(digits[b & 15]);
        return out.toString();
    }
}
