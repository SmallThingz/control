package app.smallthingz.control.qa.mcpprovider;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import java.security.MessageDigest;

final class CallerIdentity {
    static final String QA_PACKAGE = CallerPolicy.QA_PACKAGE;

    static String resolve(Context context, int uid) {
        try {
            PackageManager pm = context.getPackageManager();
            String[] names = pm.getPackagesForUid(uid);
            if (names == null || names.length != 1 || !QA_PACKAGE.equals(names[0])) return null;
            PackageInfo info = pm.getPackageInfo(QA_PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES);
            if (info.sharedUserId != null || info.applicationInfo == null || info.applicationInfo.uid != uid
                    || !info.applicationInfo.enabled || info.signingInfo == null) return null;
            Signature[] signers = info.signingInfo.getApkContentsSigners();
            if (signers == null || signers.length != 1) return null;
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(signers[0].toByteArray());
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            if (!CallerPolicy.accepts(names, info.sharedUserId, uid, info.applicationInfo.uid,
                    info.applicationInfo.enabled, hex.toString(), TrustedCaller.SHA256)) return null;
            return QA_PACKAGE + ":" + uid + ":" + info.firstInstallTime + ":" + hex;
        } catch (Exception rejected) { return null; }
    }

    static String current(Context context) {
        try { return resolve(context, context.getPackageManager().getApplicationInfo(QA_PACKAGE, 0).uid); }
        catch (PackageManager.NameNotFoundException absent) { return null; }
    }
}
