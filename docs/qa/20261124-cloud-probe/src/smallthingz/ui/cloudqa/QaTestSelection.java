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

    static void requireAllowed(String selection, String mode, String excludePermissionIme, String excludeSensitiveIme) {
        if ((mode == null || "probe".equals(mode)) && PROBE.equals(selection)) return;
        if ((mode == null || "wrappers".equals(mode)) && WRAPPERS.equals(selection)) return;
        if ("permission_focus".equals(mode) && PERMISSION_FOCUS.equals(selection)
                && "true".equals(excludePermissionIme)) return;
        if ("sensitive_modal".equals(mode) && SENSITIVE_MODAL.equals(selection)
                && "true".equals(excludeSensitiveIme)) return;
        throw new IllegalArgumentException("Exact reviewed selection and fixture IME opt-in required");
    }
}
