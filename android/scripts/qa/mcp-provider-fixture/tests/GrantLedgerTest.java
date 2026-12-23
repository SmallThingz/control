package app.smallthingz.control.qa.mcpprovider;

import java.util.List;

/** Synthetic checks for the provider's revision and consent rules. */
public final class GrantLedgerTest {
    private static final String A = "caller-install-A";
    private static final String B = "caller-install-B";
    private static final int EXPECTED_CASES = 11;

    public static void main(String[] args) {
        int passed = 0;
        for (Runnable test : List.<Runnable>of(
                GrantLedgerTest::legacyConsentRequiresCurrentRequest,
                GrantLedgerTest::legacyModesRestoreWithoutAuthority,
                GrantLedgerTest::revokeOnlyAffectsCaller,
                GrantLedgerTest::revokeInvalidatesLateConsent,
                GrantLedgerTest::oldRevokePreservesNewConsentAndGrant,
                GrantLedgerTest::staleConsentCannotDenyReplacement,
                GrantLedgerTest::legacyMigrationRequiresMatchingIdentity,
                GrantLedgerTest::restartPreservesGrantForMatchingCaller,
                GrantLedgerTest::restartPreservesRevocationAndDropsPendingConsent,
                GrantLedgerTest::restoreValidatesGrantRevision,
                GrantLedgerTest::revisionsUseCanonicalDecimal)) {
            test.run();
            passed++;
        }
        check(passed == EXPECTED_CASES, "Unexpected case count " + passed);
        System.out.println("GrantLedgerTest: " + passed + " cases passed");
    }

    private static GrantLedger empty() {
        return GrantLedger.restore(GrantLedger.CONSENT_REQUIRED, 0);
    }

    private static void legacyConsentRequiresCurrentRequest() {
        GrantLedger ledger = empty();
        check(ledger.access(null) == GrantLedger.DENIED, "Unauthenticated access denied");
        check(!ledger.decide(A, "forged", 1, true), "Allow requires a pending request");
        long revision = ledger.begin(A, "valid");
        check(ledger.access(A) == GrantLedger.CONSENT_REQUIRED, "Issuing consent does not grant access");
        check(!ledger.decide(A, "forged", revision, true), "Consent token must match");
        check(!empty().decide(A, "valid", revision, true), "Consent cannot authorize another service");
        long generation = ledger.generation;
        ledger.reset(GrantLedger.UNAVAILABLE);
        check(ledger.generation > generation, "Dashboard reset advances generation");
        check(!ledger.decide(A, "valid", revision, true), "Dashboard reset invalidates pending consent");
        check(ledger.access(A) == GrantLedger.UNAVAILABLE, "Unavailable remains a v1 access status");
    }

    private static void legacyModesRestoreWithoutAuthority() {
        check(GrantLedger.restore(GrantLedger.OK, 9).access(A) == GrantLedger.CONSENT_REQUIRED,
                "Legacy OK mode alone carries no grant");
        check(GrantLedger.restore(GrantLedger.DENIED, 9).access(A) == GrantLedger.DENIED,
                "Legacy denied mode survives restore");
        check(GrantLedger.restore(GrantLedger.UNAVAILABLE, 9).access(A) == GrantLedger.UNAVAILABLE,
                "Legacy unavailable mode survives restore");
        check(GrantLedger.restore(99, 9).access(A) == GrantLedger.CONSENT_REQUIRED,
                "Unknown legacy mode requires consent");
    }

    private static void revokeOnlyAffectsCaller() {
        GrantLedger ledger = empty();
        long a = ledger.begin(A, "a");
        long b = ledger.begin(B, "b");
        check(a == 1 && b == 1, "Caller streams start independently");
        check(ledger.decide(A, "a", a, true), "A approved");
        check(ledger.decide(B, "b", b, true), "B approved");
        check(!ledger.revoke(A, a + 1), "Future cutoff rejected");
        check(ledger.access(A) == GrantLedger.OK, "Invalid cutoff kept grant");
        check(ledger.revoke(A, a), "A revoked its own grant");
        check(ledger.access(A) == GrantLedger.CONSENT_REQUIRED, "A needs fresh consent");
        check(ledger.access(B) == GrantLedger.OK, "B kept its grant");
        state(ledger, A, 1, 1, false);
        state(ledger, B, 1, 0, true);
        check(!ledger.revoke(null, 0), "Unauthenticated caller rejected");
        long renewed = ledger.begin(A, "renewed");
        check(renewed == a + 1 && ledger.decide(A, "renewed", renewed, true), "A approved a fresh grant");
        check(ledger.revoke(A, a), "Old revoke replay after re-enable accepted");
        state(ledger, A, 2, 1, true);
        state(ledger, B, 1, 0, true);
    }

    private static void revokeInvalidatesLateConsent() {
        GrantLedger ledger = empty();
        long a = ledger.begin(A, "a");
        long b = ledger.begin(B, "b");
        check(!ledger.decide(B, "a", a, true), "Another installation cannot allow A's intent");
        check(!ledger.decide(A, "a", 0, true), "Legacy intent without revision rejected");
        check(ledger.revoke(A, a), "Caller can revoke before it has a grant");
        check(!ledger.pending(A, "a", a), "A's pending request cleared");
        check(!ledger.decide(A, "a", a, true), "Late allow rejected");
        check(ledger.decide(B, "b", b, true), "B's pending request survived");
        state(ledger, A, 1, 1, false);
    }

    private static void oldRevokePreservesNewConsentAndGrant() {
        GrantLedger ledger = empty();
        long old = ledger.begin(A, "old");
        long next = ledger.begin(A, "new");
        check(next == old + 1, "Re-enable issued a new revision");
        check(ledger.revoke(A, old), "Delayed old revoke accepted");
        check(!ledger.decide(A, "old", old, true), "Old token cannot grant");
        check(ledger.pending(A, "new", next), "Newer pending request survived old revoke");
        check(ledger.decide(A, "new", next, true), "New intent approved");
        check(!ledger.decide(A, "new", next, true), "Allow is one shot");
        check(ledger.revoke(A, old), "Old revoke repeat is idempotent");
        state(ledger, A, 2, 1, true);
        check(ledger.revoke(A, next), "Current grant can be revoked");
        check(ledger.revoke(A, old), "Earlier cutoff remains a valid request");
        state(ledger, A, 2, 2, false);
    }

    private static void staleConsentCannotDenyReplacement() {
        GrantLedger ledger = empty();
        long old = ledger.begin(A, "old");
        long next = ledger.begin(A, "new");
        check(!ledger.decide(A, "old", old, false), "Stale denial ignored");
        check(ledger.decide(A, "new", next, false), "Current provider denial accepted");
        check(ledger.access(A) == GrantLedger.DENIED, "A denied");
        check(restart(ledger).access(A) == GrantLedger.DENIED, "A's denial survives restart");
        check(ledger.access(B) == GrantLedger.CONSENT_REQUIRED, "B unaffected by A's denial");
        ledger.reset(GrantLedger.CONSENT_REQUIRED);
        check(ledger.begin(A, "after-reset") == next + 1, "Dashboard reset preserves issued revisions");
    }

    private static void legacyMigrationRequiresMatchingIdentity() {
        GrantLedger ledger = GrantLedger.restore(GrantLedger.OK, 9);
        ledger.migrateLegacyGrant(null, A);
        ledger.migrateLegacyGrant(A, B);
        state(ledger, A, 0, 0, false);
        state(ledger, B, 0, 0, false);
        ledger.migrateLegacyGrant(A, A);
        state(ledger, A, 1, 0, true);
        state(restart(ledger), A, 1, 0, true);
        check(!ledger.decide(A, "old-pending", 0, true), "Legacy pending intent invalid");
        check(ledger.revoke(A, 1), "Migrated grant revocable");
        ledger.migrateLegacyGrant(A, A);
        state(ledger, A, 1, 1, false);
    }

    private static void restartPreservesGrantForMatchingCaller() {
        GrantLedger ledger = empty();
        check(ledger.revoke(A, ledger.begin(A, "initial")), "Initial consent revoked");
        long approved = ledger.begin(A, "approved");
        check(ledger.decide(A, "approved", approved, true), "Grant approved");

        GrantLedger restarted = restart(ledger);
        check(restarted.access(B) == GrantLedger.CONSENT_REQUIRED, "Changed installation cannot inherit grant");
        state(restarted, B, 0, 0, false);
        check(restarted.access(A) == GrantLedger.OK, "Matching installation retains access");
        state(restarted, A, 2, 1, true);
    }

    private static void restartPreservesRevocationAndDropsPendingConsent() {
        GrantLedger ledger = empty();
        long approved = ledger.begin(A, "approved");
        check(ledger.decide(A, "approved", approved, true), "Grant approved");
        check(ledger.revoke(A, approved), "Grant revoked");
        long pending = ledger.begin(A, "from-old-process");

        GrantLedger restarted = restart(ledger);
        state(restarted, A, 2, 1, false);
        check(restarted.access(A) == GrantLedger.CONSENT_REQUIRED, "Revoked grant stays revoked");
        check(!restarted.decide(A, "from-old-process", pending, true), "Pending consent expires on restart");
        check(restarted.begin(A, "fresh") == pending + 1, "Revision does not restart from zero");
        check(restarted.revoke(B, 0), "Authenticated caller with no grants can revoke zero");
    }

    private static GrantLedger restart(GrantLedger ledger) {
        GrantLedger restarted = GrantLedger.restore(ledger.mode, ledger.generation);
        ledger.callers.forEach((identity, caller) -> restarted.restoreCaller(identity, caller.revision,
                caller.revokedThrough, caller.grantedRevision, caller.denied));
        return restarted;
    }

    private static void restoreValidatesGrantRevision() {
        GrantLedger ledger = empty();
        ledger.restoreCaller(A, 4, 3, 3, false);
        state(ledger, A, 4, 3, false);
        for (long invalidGrant : new long[]{-1, 5}) {
            try {
                ledger.restoreCaller(A, 4, 3, invalidGrant, false);
                throw new AssertionError("Invalid stored grant revision accepted");
            } catch (IllegalArgumentException expected) {
                state(ledger, A, 4, 3, false);
            }
        }
    }

    private static void revisionsUseCanonicalDecimal() {
        check(GrantLedger.parseRevision("0") == 0, "Zero cutoff is valid");
        check(GrantLedger.parseRevision("9223372036854775807") == Long.MAX_VALUE, "Max cutoff is valid");
        for (String value : new String[]{null, "", "01", "+1", "-1", " 1", "1\n", "1.0", "\u0661",
                "9223372036854775808"}) {
            try {
                GrantLedger.parseRevision(value);
                throw new AssertionError("Noncanonical or out-of-range revision accepted");
            } catch (IllegalArgumentException expected) {
                // Malformed revisions are rejected before revocation.
            }
        }
        GrantLedger ledger = empty();
        ledger.restoreCaller(A, Long.MAX_VALUE, Long.MAX_VALUE - 1, 0, false);
        try {
            ledger.begin(A, "overflow");
            throw new AssertionError("Revision wrapped");
        } catch (IllegalStateException expected) {
            state(ledger, A, Long.MAX_VALUE, Long.MAX_VALUE - 1, false);
        }
    }

    private static void state(GrantLedger ledger, String caller, long revision, long revoked, boolean granted) {
        GrantLedger.AccessState access = ledger.accessState(caller);
        check(access.revision == revision && access.revokedThrough == revoked && access.granted == granted,
                "Unexpected access state");
        check(access.message().equals(String.format(java.util.Locale.ROOT,
                "{\"revision\":\"%d\",\"revoked_through\":\"%d\",\"granted\":%b}",
                revision, revoked, granted)), "AccessState wire shape");
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
