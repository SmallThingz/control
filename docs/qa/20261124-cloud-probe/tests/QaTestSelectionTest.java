package smallthingz.ui.cloudqa;

public final class QaTestSelectionTest {
    private static int checks;
    public static void main(String[] args) {
        allow(QaTestSelection.PROBE, null, null, null);
        allow(QaTestSelection.PROBE, "probe", null, null);
        allow(QaTestSelection.WRAPPERS, null, null, null);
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
        // The semantic opt-in must not satisfy either existing modal mode's contract.
        reject(QaTestSelection.PERMISSION_FOCUS, "permission_focus", null, null, "true");
        reject(QaTestSelection.SENSITIVE_MODAL, "sensitive_modal", null, null, "true");
        semanticSelections();
        System.out.println("QaTestSelection: " + checks + " checks passed");
    }

    private static void semanticSelections() {
        String[] reviewed = {
                "smallthingz.ui.components.ReverbApplicationWidgetsIntegrationTest",
                "smallthingz.ui.reverb.ReverbInformationIntegrationTest",
                "smallthingz.ui.components.ReverbCommandRecordIntegrationTest",
                "smallthingz.ui.reverb.ReverbControlScreenIntegrationTest"
        };
        for (String selection : reviewed) {
            allow(selection, "semantic", null, null);
            // Other modes' opt-ins neither broaden nor replace this exact selection.
            allow(selection, "semantic", "true", "true");
            allow(selection, "semantic", null, null, "true");
            allow(selection, "semantic", null, null, "false");
            for (String mode : new String[] {null, "", "probe", "wrappers", "permission_focus",
                    "sensitive_modal", "SEMANTIC", "semantic ", "semantic,probe"}) {
                reject(selection, mode, "true", "true");
            }
            for (String invalid : new String[] {selection + "#anyMethod", selection + "*",
                    selection + "$Nested", selection + "Extra", selection + ",", "," + selection,
                    " " + selection, selection + " ", selection + "\n", selection + "\u0000",
                    selection.substring(selection.lastIndexOf('.') + 1)}) {
                reject(invalid, "semantic", "true", "true");
            }
            for (String other : reviewed) {
                // Reject duplicates too: a single class is not a multi-class run.
                reject(selection + "," + other, "semantic", "true", "true");
            }
            reject(selection + "," + QaTestSelection.PROBE, "semantic", "true", "true");
            reject(QaTestSelection.PROBE + "," + selection, "semantic", "true", "true");
        }
        String[] requiringIme = {
                "smallthingz.ui.components.ReverbBrowserPanelIntegrationTest",
                "smallthingz.ui.components.ReverbBrowserChromeIntegrationTest",
                "smallthingz.ui.components.ReverbAppChoiceIntegrationTest"
        };
        for (String selection : requiringIme) {
            allow(selection, "semantic", null, null, "true");
            allow(selection, "semantic", "false", "false", "true");
            for (String optIn : new String[] {null, "false", "", "TRUE", "true ", " true", "1"}) {
                reject(selection, "semantic", "true", "true", optIn);
            }
            for (String mode : new String[] {null, "", "probe", "wrappers", "permission_focus",
                    "sensitive_modal", "SEMANTIC", "semantic ", "semantic,probe"}) {
                reject(selection, mode, "true", "true", "true");
            }
            for (String invalid : new String[] {selection + "#anyMethod", selection + "*",
                    selection + "$Nested", selection + "Extra", selection + ",", "," + selection,
                    " " + selection, selection + " ", selection + "\n", selection + "\u0000",
                    selection.substring(selection.lastIndexOf('.') + 1)}) {
                reject(invalid, "semantic", "true", "true", "true");
            }
            for (String other : requiringIme) {
                reject(selection + "," + other, "semantic", "true", "true", "true");
            }
            for (String other : reviewed) {
                reject(selection + "," + other, "semantic", "true", "true", "true");
                reject(other + "," + selection, "semantic", "true", "true", "true");
            }
            reject(selection + "," + QaTestSelection.PROBE, "semantic", "true", "true", "true");
            reject(QaTestSelection.PROBE + "," + selection, "semantic", "true", "true", "true");
        }
        for (String invalid : new String[] {null, "", "*", "smallthingz.ui.*",
                "smallthingz.ui.components", "smallthingz.ui.components.*", "smallthingz.ui.reverb.*",
                "smallthingz.ui.reverb.ReverbFutureIntegrationTest", String.join(",", reviewed),
                String.join(",", requiringIme),
                QaTestSelection.PROBE, QaTestSelection.WRAPPERS, QaTestSelection.PERMISSION_FOCUS,
                QaTestSelection.SENSITIVE_MODAL}) {
            reject(invalid, "semantic", "true", "true");
            reject(invalid, "semantic", "true", "true", "true");
        }
    }

    private static void allow(String selection, String mode, String permission, String sensitive) {
        allow(selection, mode, permission, sensitive, null);
    }

    private static void allow(String selection, String mode, String permission, String sensitive, String semantic) {
        checks++;
        QaTestSelection.requireAllowed(selection, mode, permission, sensitive, semantic);
    }

    private static void reject(String selection, String mode, String permission, String sensitive) {
        reject(selection, mode, permission, sensitive, null);
    }

    private static void reject(String selection, String mode, String permission, String sensitive, String semantic) {
        checks++;
        try { QaTestSelection.requireAllowed(selection, mode, permission, sensitive, semantic); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Unreviewed test selection admitted");
    }
}
