package smallthingz.ui.cloudqa;

/** Exact reviewed selections only. No arbitrary class/method or caller-supplied allowlist. */
final class QaTestSelection {
    static final String PROBE = "smallthingz.ui.cloudqa.CloudDisplayProbeTest";
    static final String WRAPPERS = "smallthingz.ui.common.CredentialFieldGroupIntegrationTest,"
            + "smallthingz.ui.components.ReverbLabeledSegmentedSelectorIntegrationTest";
    static final String SENSITIVE_MODAL = "smallthingz.ui.reverb.ReverbSensitiveModalIntegrationTest";
    private static final String PERMISSION = "smallthingz.ui.components.NativePermissionDialogIntegrationTest#";
    static final String PERMISSION_FOCUS = PERMISSION
            + "unfocusedPermissionWindowRejectsRetainedActionsAndFocusedActionRespondsOnce," + PERMISSION
            + "activationKeyCannotSurvivePermissionWindowFocusLossOrRestoration," + PERMISSION
            + "trackedEscapeCannotCrossPermissionWindowFocusAndFreshEscapeCancelsOnce";

    // Reviewed at kotlin-ui a8f1c7b86e6853b3a7c9abc4ba3adadd04f1fb98. Each selection is
    // one whole class, never a package, method subset or comma-separated expansion.
    // ApplicationWidgets is windowless; the other three use only the admitted Activity.
    private static boolean isReviewedSemanticClass(String selection) {
        return "smallthingz.ui.components.ReverbApplicationWidgetsIntegrationTest".equals(selection)
                || "smallthingz.ui.reverb.ReverbInformationIntegrationTest".equals(selection)
                || "smallthingz.ui.components.ReverbCommandRecordIntegrationTest".equals(selection)
                || "smallthingz.ui.reverb.ReverbControlScreenIntegrationTest".equals(selection);
    }

    // Requires the fixture revision documented in README: every interruptor Dialog
    // prepares/asserts its IME policy before show under the semantic opt-in.
    private static boolean isReviewedSemanticDialogClass(String selection) {
        return "smallthingz.ui.components.ReverbBrowserPanelIntegrationTest".equals(selection)
                || "smallthingz.ui.components.ReverbBrowserChromeIntegrationTest".equals(selection)
                || "smallthingz.ui.components.ReverbAppChoiceIntegrationTest".equals(selection);
    }

    static void requireAllowed(String selection, String mode, String excludePermissionIme,
            String excludeSensitiveIme, String excludeSemanticIme) {
        if ((mode == null || "probe".equals(mode)) && PROBE.equals(selection)) return;
        if ((mode == null || "wrappers".equals(mode)) && WRAPPERS.equals(selection)) return;
        if ("permission_focus".equals(mode) && PERMISSION_FOCUS.equals(selection)
                && "true".equals(excludePermissionIme)) return;
        if ("sensitive_modal".equals(mode) && SENSITIVE_MODAL.equals(selection)
                && "true".equals(excludeSensitiveIme)) return;
        if ("semantic".equals(mode) && isReviewedSemanticClass(selection)) return;
        if ("semantic".equals(mode) && isReviewedSemanticDialogClass(selection)
                && "true".equals(excludeSemanticIme)) return;
        throw new IllegalArgumentException("Exact reviewed selection and fixture IME opt-in required");
    }
}
