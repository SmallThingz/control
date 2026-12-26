package dev.aicore.app.phone.qa;

import android.Manifest;
import android.app.Instrumentation;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Process;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipFile;

/** Fail closed before allocating a display. Revision labels are operator claims; APK hashes are verified. */
final class ControlQaContract {
    static final String APP_PACKAGE = "app.smallthingz.control.uiqa.cloud";
    static final String TEST_PACKAGE = APP_PACKAGE + ".test";
    static final String ACTIVITY = "dev.aicore.app.phone.PhoneActivity";
    static final String CONTRACT = "control-normal-app-v1";
    private static final String PREFIX = "dev.aicore.app.phone.qa.";
    private static final Set<String> KEYS = new HashSet<>(Arrays.asList(
            "class", "controlqa_mode", "controlqa_contract", "controlqa_app_sha256", "controlqa_test_sha256",
            "controlqa_source_revision", "controlqa_library_revision", "disableAnalytics"));

    static Bundle verify(Instrumentation runner, Bundle args) throws Exception {
        require(args != null && args.keySet().equals(KEYS), "Exact QA argument set required; filters/shards/debug are not admitted");
        for (String key : KEYS) require(args.get(key) instanceof String, "QA arguments must be strings");
        String mode = args.getString("controlqa_mode");
        String selection = args.getString("class");
        require(("smoke".equals(mode) && (PREFIX + "ControlAdmissionSmokeTest").equals(selection)) ||
                ("normal".equals(mode) && (PREFIX + "ControlNormalAppFlowTest").equals(selection)) ||
                ("normal-resume".equals(mode) && (PREFIX + "ControlNormalAppResumeTest").equals(selection)) ||
                ("network".equals(mode) && (PREFIX + "ControlBrowserNetworkFlowTest").equals(selection)) ||
                ("offline".equals(mode) && (PREFIX + "ControlOfflineAppFlowTest").equals(selection)) ||
                ("offline-tab-undo".equals(mode) && (PREFIX + "ControlBrowserUndoLifecycleTest").equals(selection)) ||
                ("offline-existing-history".equals(mode) && (PREFIX + "ControlOfflineExistingHistoryFlowTest").equals(selection)) ||
                ("network-existing-history".equals(mode) && (PREFIX + "ControlBrowserNetworkExistingHistoryFlowTest").equals(selection)),
                "Only one exact reviewed whole test class is admitted");
        require(CONTRACT.equals(args.getString("controlqa_contract")), "Wrong QA contract marker");
        require("true".equals(args.getString("disableAnalytics")), "Test analytics must be disabled");
        for (String key : Arrays.asList("controlqa_app_sha256", "controlqa_test_sha256"))
            require(args.getString(key).matches("[0-9a-f]{64}"), "Full lowercase APK SHA-256 required");
        for (String key : Arrays.asList("controlqa_source_revision", "controlqa_library_revision"))
            require(args.getString(key).matches("[0-9a-f]{40}"), "Full source revision markers required");

        Context target = runner.getTargetContext();
        Context tests = runner.getContext();
        require(APP_PACKAGE.equals(target.getPackageName()) && TEST_PACKAGE.equals(tests.getPackageName()),
                "Wrong target/test package");
        PackageManager packages = target.getPackageManager();
        require(APP_PACKAGE.equals(packages.getInstrumentationInfo(runner.getComponentName(), 0).targetPackage),
                "Wrong instrumentation target");
        ApplicationInfo app = target.getApplicationInfo();
        ApplicationInfo test = tests.getApplicationInfo();
        require(app.uid == Process.myUid(), "Runner must execute as the QA target UID");
        require((app.flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0, "QA target must be non-debuggable");
        require((app.splitSourceDirs == null || app.splitSourceDirs.length == 0) &&
                (test.splitSourceDirs == null || test.splitSourceDirs.length == 0), "This contract admits monolithic APKs only");
        String appHash = hash(app.sourceDir);
        String testHash = hash(test.sourceDir);
        require(appHash.equals(args.getString("controlqa_app_sha256")) && testHash.equals(args.getString("controlqa_test_sha256")),
                "Installed APK hashes do not match the operator's audited artifacts");
        String certificate = certificate(packages, APP_PACKAGE);
        require(certificate.equals(certificate(packages, TEST_PACKAGE)), "App/test signing certificates differ");
        try (ZipFile apk = new ZipFile(app.sourceDir)) {
            require(apk.getEntry("assets/control-mcp") == null && apk.getEntry("assets/control-chatgpt-tunnel") == null,
                    "Private bootstrap asset in QA target");
        }
        require(target.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
                "Root must pre-grant notifications to the QA package before launch");
        NotificationManager notifications = target.getSystemService(NotificationManager.class);
        require(notifications != null && notifications.areNotificationsEnabled(), "QA notifications are blocked");

        Bundle receipt = new Bundle();
        receipt.putString("qa_contract", CONTRACT);
        receipt.putString("qa_selection", selection);
        receipt.putString("qa_target_package", APP_PACKAGE);
        receipt.putString("qa_test_package", TEST_PACKAGE);
        receipt.putInt("qa_target_uid", app.uid);
        receipt.putString("verified_app_sha256", appHash);
        receipt.putString("verified_test_sha256", testHash);
        receipt.putString("verified_certificate_sha256", certificate);
        receipt.putString("operator_source_revision", args.getString("controlqa_source_revision"));
        receipt.putString("operator_library_revision", args.getString("controlqa_library_revision"));
        return receipt;
    }

    private static String certificate(PackageManager packages, String name) throws Exception {
        PackageInfo info = packages.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES);
        require(info.signingInfo != null && info.signingInfo.getApkContentsSigners().length == 1,
                "One current signing certificate required");
        return hex(MessageDigest.getInstance("SHA-256").digest(info.signingInfo.getApkContentsSigners()[0].toByteArray()));
    }

    private static String hash(String path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[65536];
        try (FileInputStream input = new FileInputStream(path)) {
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        return hex(digest.digest());
    }
    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder();
        for (byte value : bytes) result.append(Character.forDigit((value & 255) >>> 4, 16)).append(Character.forDigit(value & 15, 16));
        return result.toString();
    }
    private static void require(boolean value, String message) {
        if (!value) throw new IllegalStateException(message);
    }
}
