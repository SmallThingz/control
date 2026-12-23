package app.smallthingz.control.qa.mcpprovider;

public final class CallerPolicyTest {
    private static int checks;
    private static final String PIN = "ab".repeat(32);
    private static void check(boolean value) { checks++; if (!value) throw new AssertionError("check " + checks); }
    private static boolean accepts(String[] packages, String shared, int caller, int installed, boolean enabled, String signer) {
        return CallerPolicy.accepts(packages, shared, caller, installed, enabled, signer, PIN);
    }
    public static void main(String[] args) {
        String[] qa = {CallerPolicy.QA_PACKAGE};
        check(accepts(qa, null, 10123, 10123, true, PIN));
        check(!accepts(new String[]{"app.smallthingz.control"}, null, 10123, 10123, true, PIN));
        check(!accepts(new String[]{"app.smallthingz.control.uiqa.cloud.test"}, null, 10123, 10123, true, PIN));
        check(!accepts(new String[]{CallerPolicy.QA_PACKAGE, "other"}, null, 10123, 10123, true, PIN));
        check(!accepts(null, null, 10123, 10123, true, PIN));
        check(!accepts(qa, "legacy.shared", 10123, 10123, true, PIN));
        check(!accepts(qa, null, 10124, 10123, true, PIN));
        check(!accepts(qa, null, 2000, 2000, true, PIN));
        check(!accepts(qa, null, 10123, 10123, false, PIN));
        check(!accepts(qa, null, 10123, 10123, true, "cd".repeat(32)));
        check(!accepts(qa, null, 10123, 10123, true, null));
        check(!CallerPolicy.accepts(qa, null, 10123, 10123, true, "0".repeat(64), "0".repeat(64)));
        check(!CallerPolicy.accepts(qa, null, 10123, 10123, true, "abc", "abc"));
        System.out.println("CallerPolicyTest: " + checks + " checks passed (synthetic identity policy only)");
    }
}
