package app.smallthingz.control.qa.mcpprovider;

/** JVM-only fixture authority checks; no Android, real grants, or runtime evidence. */
public final class GrantLedgerTest {
    private static int checks;
    private static void check(boolean value) { checks++; if (!value) throw new AssertionError("check " + checks); }
    private static GrantLedger empty() { return new GrantLedger(GrantLedger.CONSENT_REQUIRED, 0, null); }

    public static void main(String[] args) {
        GrantLedger grant = empty();
        check(grant.access("caller-install-A") == GrantLedger.CONSENT_REQUIRED);
        check(grant.access(null) == GrantLedger.DENIED);
        check(!grant.decide("forged", "caller-install-A", true));
        check(grant.begin("caller-install-A", "nonce-A"));
        check(grant.access("caller-install-A") == GrantLedger.CONSENT_REQUIRED); // merely requesting is not a grant
        check(!grant.decide("wrong-token", "caller-install-A", true));
        check(grant.decide("nonce-A", "caller-install-A", true));
        check(grant.access("caller-install-A") == GrantLedger.OK);
        check(!grant.decide("nonce-A", "caller-install-A", true)); // one shot
        check(grant.access("caller-install-B") == GrantLedger.CONSENT_REQUIRED);
        check(grant.access("caller-install-A") == GrantLedger.CONSENT_REQUIRED); // old install cannot regain access

        GrantLedger denied = empty();
        check(denied.begin("A", "one"));
        check(denied.decide("one", "A", false));
        check(denied.access("A") == GrantLedger.DENIED);
        check(!denied.begin("A", "two"));
        denied.reset(GrantLedger.CONSENT_REQUIRED);
        check(denied.begin("A", "two"));
        denied.reset(GrantLedger.UNAVAILABLE);
        check(!denied.decide("two", "A", true));
        check(denied.access("A") == GrantLedger.UNAVAILABLE);

        GrantLedger revoked = empty();
        check(revoked.begin("A", "old"));
        revoked.reset(GrantLedger.CONSENT_REQUIRED);
        check(!revoked.decide("old", "A", true));
        check(revoked.begin("A", "new"));
        check(revoked.decide("new", "A", true));
        long generation = revoked.generation;
        revoked.reset(GrantLedger.CONSENT_REQUIRED);
        check(revoked.generation > generation && revoked.access("A") != GrantLedger.OK);

        GrantLedger replaced = empty();
        check(replaced.begin("A", "old"));
        check(replaced.begin("A", "new"));
        check(!replaced.decide("old", "A", false)); // stale denial cannot cancel the replacement
        check(replaced.decide("new", "A", true));

        GrantLedger changed = empty();
        check(changed.begin("A", "pending"));
        check(!changed.pending("pending", "B"));
        check(!changed.decide("pending", "A", true)); // observed identity change invalidates the token

        GrantLedger beforeDeath = empty();
        check(beforeDeath.begin("A", "pending"));
        GrantLedger afterDeath = new GrantLedger(beforeDeath.mode, beforeDeath.generation, beforeDeath.grantedIdentity);
        check(!afterDeath.decide("pending", "A", true)); // pending tokens are never restored
        check(new GrantLedger(GrantLedger.OK, 3, "A").access("A") == GrantLedger.OK);
        check(new GrantLedger(GrantLedger.OK, 3, null).access("A") == GrantLedger.CONSENT_REQUIRED);

        check(GrantLedger.restore(GrantLedger.OK, 9).access("A") == GrantLedger.CONSENT_REQUIRED);
        check(GrantLedger.restore(GrantLedger.DENIED, 9).access("A") == GrantLedger.DENIED);
        check(GrantLedger.restore(GrantLedger.UNAVAILABLE, 9).access("A") == GrantLedger.UNAVAILABLE);
        check(GrantLedger.restore(99, 9).access("A") == GrantLedger.CONSENT_REQUIRED);
        check(!GrantLedger.restore(GrantLedger.CONSENT_REQUIRED, 9).pending("pending", "A"));

        GrantLedger otherService = empty();
        check(!otherService.decide("new", "A", true)); // no cross-service grant
        System.out.println("GrantLedgerTest: " + checks + " checks passed (JVM synthetic only)");
    }
}
