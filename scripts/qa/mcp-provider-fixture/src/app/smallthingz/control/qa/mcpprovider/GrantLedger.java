package app.smallthingz.control.qa.mcpprovider;

/** One caller and one pending consent per service. Caller identity is resolved by Android code. */
final class GrantLedger {
    static final int OK = 0, CONSENT_REQUIRED = 1, DENIED = 2, UNAVAILABLE = 3;
    int mode;
    long generation;
    String grantedIdentity;
    private String pendingToken, pendingIdentity;
    private long pendingGeneration;

    GrantLedger(int mode, long generation, String identity) {
        if (mode < 0 || mode > 3 || generation < 0) throw new IllegalArgumentException();
        this.mode = mode;
        this.generation = generation;
        this.grantedIdentity = identity;
        if (mode == OK && identity == null) this.mode = CONSENT_REQUIRED;
    }

    static GrantLedger restore(int persistedMode, long generation) {
        int mode = persistedMode == DENIED || persistedMode == UNAVAILABLE ? persistedMode : CONSENT_REQUIRED;
        return new GrantLedger(mode, generation, null);
    }

    int access(String currentIdentity) {
        if (currentIdentity == null) return DENIED;
        if (mode == OK && !currentIdentity.equals(grantedIdentity)) reset(CONSENT_REQUIRED);
        return mode;
    }

    boolean hasPending() { return pendingToken != null; }

    boolean begin(String identity, String token) {
        if (access(identity) != CONSENT_REQUIRED || token == null) return false;
        pendingToken = token;
        pendingIdentity = identity;
        pendingGeneration = generation;
        return true;
    }

    boolean pending(String token, String currentIdentity) {
        if (pendingIdentity != null && !pendingIdentity.equals(currentIdentity)) reset(CONSENT_REQUIRED);
        return mode == CONSENT_REQUIRED && token != null && token.equals(pendingToken)
                && currentIdentity != null && currentIdentity.equals(pendingIdentity)
                && pendingGeneration == generation;
    }

    boolean decide(String token, String currentIdentity, boolean allow) {
        if (!pending(token, currentIdentity)) return false;
        reset(allow ? OK : DENIED);
        grantedIdentity = allow ? currentIdentity : null;
        return true;
    }

    void reset(int nextMode) {
        if (nextMode < 0 || nextMode > 3) throw new IllegalArgumentException();
        if (generation == Long.MAX_VALUE) throw new IllegalStateException("Generation exhausted");
        generation++;
        mode = nextMode;
        grantedIdentity = null;
        pendingToken = pendingIdentity = null;
    }
}
