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
    // BrowserPanel, BrowserChrome and AppChoice remain excluded: each shows an
    // interruptor Dialog without pre-show IME exclusion. Popup policy cannot cover it.
    private static boolean isReviewedSemanticClass(String selection) {
        return "smallthingz.ui.components.ReverbApplicationWidgetsIntegrationTest".equals(selection)
                || "smallthingz.ui.reverb.ReverbInformationIntegrationTest".equals(selection)
                || "smallthingz.ui.components.ReverbCommandRecordIntegrationTest".equals(selection)
                || "smallthingz.ui.reverb.ReverbControlScreenIntegrationTest".equals(selection);
    }

    static void requireAllowed(String selection, String mode, String excludePermissionIme, String excludeSensitiveIme) {
        if ((mode == null || "probe".equals(mode)) && PROBE.equals(selection)) return;
        if ((mode == null || "wrappers".equals(mode)) && WRAPPERS.equals(selection)) return;
        if ("permission_focus".equals(mode) && PERMISSION_FOCUS.equals(selection)
                && "true".equals(excludePermissionIme)) return;
        if ("sensitive_modal".equals(mode) && SENSITIVE_MODAL.equals(selection)
                && "true".equals(excludeSensitiveIme)) return;
        if ("semantic".equals(mode) && isReviewedSemanticClass(selection)) return;
        throw new IllegalArgumentException("Exact reviewed selection and fixture IME opt-in required");
    }
}
