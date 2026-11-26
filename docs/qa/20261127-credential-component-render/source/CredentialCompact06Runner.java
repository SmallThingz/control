import org.junit.internal.TextListener;
import org.junit.runner.JUnitCore;
import org.junit.runner.Request;
import org.junit.runner.Result;

/** Root-owned entry point: exactly the two compact cases, with all fixture assertions intact. */
public final class CredentialCompact06Runner {
    public static void main(String[] args) {
        if (args.length != 0) throw new IllegalArgumentException("No test selection arguments accepted");
        JUnitCore core = new JUnitCore();
        core.addListener(new TextListener(System.out));
        int count = 0;
        int ignored = 0;
        int failures = 0;
        boolean passed = true;
        for (String method : new String[] {"lightCompactFont2", "darkCompactFont2"}) {
            System.out.println("Selected CredentialRenderTest." + method);
            Result result = core.run(Request.method(CredentialRenderTest.class, method));
            count += result.getRunCount();
            ignored += result.getIgnoreCount();
            failures += result.getFailureCount();
            passed &= result.wasSuccessful() && result.getRunCount() == 1 && result.getIgnoreCount() == 0;
        }
        System.out.println("Compact06 tests=" + count + " ignored=" + ignored + " failures=" + failures);
        System.exit(passed && count == 2 && ignored == 0 && failures == 0 ? 0 : 1);
    }
}
