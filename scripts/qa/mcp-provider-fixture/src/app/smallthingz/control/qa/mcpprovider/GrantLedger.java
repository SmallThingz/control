package app.smallthingz.control.qa.mcpprovider;

import java.util.LinkedHashMap;
import java.util.Map;

/** One revision stream per authenticated caller installation within a service. */
final class GrantLedger {
    static final int OK = 0, CONSENT_REQUIRED = 1, DENIED = 2, UNAVAILABLE = 3;

    static final class Caller {
        long revision;
        long revokedThrough;
        long grantedRevision;
        long pendingRevision;
        String pendingToken;
        boolean denied;

        void clearPending() {
            pendingToken = null;
            pendingRevision = 0;
        }
    }

    static final class AccessState {
        final long revision;
        final long revokedThrough;
        final boolean granted;

        AccessState(long revision, long revokedThrough, boolean granted) {
            this.revision = revision;
            this.revokedThrough = revokedThrough;
            this.granted = granted;
        }

        String message() {
            return "{\"revision\":\"" + revision + "\",\"revoked_through\":\""
                    + revokedThrough + "\",\"granted\":" + granted + "}";
        }
    }

    final Map<String, Caller> callers = new LinkedHashMap<>();
    int mode;
    long generation;

    static GrantLedger restore(int persistedMode, long generation) {
        if (generation < 0) throw new IllegalArgumentException("Invalid fixture generation");
        GrantLedger ledger = new GrantLedger();
        ledger.mode = persistedMode == DENIED || persistedMode == UNAVAILABLE
                ? persistedMode : CONSENT_REQUIRED;
        ledger.generation = generation;
        return ledger;
    }

    void restoreCaller(String identity, long revision, long revokedThrough, long grantedRevision,
            boolean denied) {
        if (identity.isEmpty() || revision < 0 || revokedThrough < 0 || revokedThrough > revision
                || grantedRevision < 0 || grantedRevision > revision) {
            throw new IllegalArgumentException("Invalid stored caller revisions");
        }
        Caller caller = new Caller();
        caller.revision = revision;
        caller.revokedThrough = revokedThrough;
        if (!denied && grantedRevision > revokedThrough) caller.grantedRevision = grantedRevision;
        caller.denied = denied;
        callers.put(identity, caller);
    }

    void migrateLegacyGrant(String approvedIdentity, String authenticatedIdentity) {
        if (mode != CONSENT_REQUIRED || approvedIdentity == null
                || !approvedIdentity.equals(authenticatedIdentity)
                || callers.containsKey(approvedIdentity)) {
            return;
        }
        restoreCaller(approvedIdentity, 1, 0, 1, false);
    }

    int access(String identity) {
        if (identity == null) return DENIED;
        if (mode != CONSENT_REQUIRED) return mode;
        Caller caller = callers.get(identity);
        if (caller == null) return CONSENT_REQUIRED;
        if (caller.grantedRevision > caller.revokedThrough) return OK;
        return caller.denied ? DENIED : CONSENT_REQUIRED;
    }

    AccessState accessState(String identity) {
        Caller caller = callers.get(identity);
        if (caller == null) return new AccessState(0, 0, false);
        return new AccessState(caller.revision, caller.revokedThrough, access(identity) == OK);
    }

    long begin(String identity, String token) {
        if (access(identity) != CONSENT_REQUIRED || token == null) {
            throw new IllegalStateException("Consent is not available");
        }
        Caller caller = callers.computeIfAbsent(identity, key -> new Caller());
        if (caller.revision == Long.MAX_VALUE) {
            throw new IllegalStateException("Caller revision exhausted");
        }
        caller.pendingRevision = ++caller.revision;
        caller.pendingToken = token;
        return caller.pendingRevision;
    }

    boolean hasPending(String identity) {
        Caller caller = callers.get(identity);
        return caller != null && caller.pendingToken != null;
    }

    boolean pending(String identity, String token, long revision) {
        Caller caller = callers.get(identity);
        return caller != null && access(identity) == CONSENT_REQUIRED
                && token != null && token.equals(caller.pendingToken)
                && revision == caller.pendingRevision && revision > caller.revokedThrough;
    }

    boolean decide(String identity, String token, long revision, boolean allow) {
        if (!pending(identity, token, revision)) return false;
        Caller caller = callers.get(identity);
        caller.clearPending();
        caller.grantedRevision = allow ? revision : 0;
        caller.denied = !allow;
        advanceGeneration();
        return true;
    }

    boolean revoke(String identity, long throughRevision) {
        if (identity == null || throughRevision < 0) return false;
        Caller caller = callers.get(identity);
        if (caller == null) return throughRevision == 0;
        if (throughRevision > caller.revision) return false;
        caller.revokedThrough = Math.max(caller.revokedThrough, throughRevision);
        if (caller.grantedRevision <= caller.revokedThrough) caller.grantedRevision = 0;
        if (caller.pendingRevision <= caller.revokedThrough) caller.clearPending();
        return true;
    }

    static long parseRevision(String value) {
        if (value == null || value.isEmpty() || value.length() > 19
                || (value.length() > 1 && value.charAt(0) == '0')) {
            throw new IllegalArgumentException("Invalid revision");
        }
        for (int i = 0; i < value.length(); i++) {
            char digit = value.charAt(i);
            if (digit < '0' || digit > '9') throw new IllegalArgumentException("Invalid revision");
        }
        return Long.parseLong(value);
    }

    void clearPending() {
        for (Caller caller : callers.values()) caller.clearPending();
    }

    void reset(int nextMode) {
        if (nextMode != CONSENT_REQUIRED && nextMode != DENIED && nextMode != UNAVAILABLE) {
            throw new IllegalArgumentException("Invalid dashboard mode");
        }
        advanceGeneration();
        for (Map.Entry<String, Caller> entry : callers.entrySet()) {
            Caller caller = entry.getValue();
            revoke(entry.getKey(), caller.revision);
            caller.denied = false;
        }
        mode = nextMode;
    }

    private void advanceGeneration() {
        if (generation < Long.MAX_VALUE) generation++;
    }
}
