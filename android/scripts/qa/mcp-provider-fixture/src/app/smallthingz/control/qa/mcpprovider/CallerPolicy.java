package app.smallthingz.control.qa.mcpprovider;

/** Pure identity admission, shared by Binder resolution and host regression checks. */
final class CallerPolicy {
    static final String QA_PACKAGE = "app.smallthingz.control.uiqa.cloud";

    static boolean accepts(String[] names, String sharedUserId, int callingUid, int installedUid,
            boolean enabled, String signer, String pinnedSigner) {
        return names != null && names.length == 1 && QA_PACKAGE.equals(names[0])
                && sharedUserId == null && callingUid >= 10000 && callingUid == installedUid && enabled
                && pinnedSigner != null && pinnedSigner.matches("[0-9a-f]{64}")
                && !pinnedSigner.matches("0{64}") && pinnedSigner.equals(signer);
    }
}
