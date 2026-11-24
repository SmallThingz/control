package smallthingz.ui.cloudqa;

public final class QaTestSelectionTest {
    private static int checks;
    public static void main(String[] args) {
        allow(QaTestSelection.PROBE, null, null, null);
        allow(QaTestSelection.PROBE, "probe", null, null);
        allow(QaTestSelection.WRAPPERS, "wrappers", null, null);
        allow(QaTestSelection.PERMISSION_FOCUS, "permission_focus", "true", null);
        allow(QaTestSelection.SENSITIVE_MODAL, "sensitive_modal", null, "true");
        reject(null, null, null, null);
        reject(QaTestSelection.PERMISSION_FOCUS, null, "true", null);
        reject(QaTestSelection.PERMISSION_FOCUS, "permission_focus", null, null);
        reject(QaTestSelection.PERMISSION_FOCUS, "permission_focus", "false", null);
        reject(QaTestSelection.PERMISSION_FOCUS, "permission_focus", "TRUE", null);
        reject("smallthingz.ui.components.NativePermissionDialogIntegrationTest", "permission_focus", "true", null);
        reject(QaTestSelection.PERMISSION_FOCUS + ",unexpected.Test", "permission_focus", "true", null);
        reject(QaTestSelection.SENSITIVE_MODAL, "sensitive_modal", "true", null);
        reject(QaTestSelection.SENSITIVE_MODAL, "sensitive_modal", null, "false");
        reject(QaTestSelection.SENSITIVE_MODAL, null, null, "true");
        reject(QaTestSelection.SENSITIVE_MODAL + ",unexpected.Test", "sensitive_modal", null, "true");
        reject(QaTestSelection.PROBE, "permission_focus", "true", null);
        System.out.println("QaTestSelection: " + checks + " checks passed");
    }

    private static void allow(String selection, String mode, String permission, String sensitive) {
        checks++;
        QaTestSelection.requireAllowed(selection, mode, permission, sensitive);
    }

    private static void reject(String selection, String mode, String permission, String sensitive) {
        checks++;
        try { QaTestSelection.requireAllowed(selection, mode, permission, sensitive); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Unreviewed test selection admitted");
    }
}
