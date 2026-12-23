package app.smallthingz.injector.awake;

/** Testable resource transaction: validation failure never replaces or releases the old hold. */
final class AwakeHoldSlot {
    interface Handle {
        boolean isHeld();
        void release();
    }

    private Handle handle;
    private AwakeLeaseBook.Lease lease;

    AwakeLeaseBook.Lease lease() { return lease; }
    boolean isHeld() { return handle != null && handle.isHeld(); }

    void replace(AwakeLeaseBook.Lease next, Handle candidate, Runnable validate) {
        try {
            if (!candidate.isHeld()) throw new IllegalStateException("Screen-awake hold was not acquired.");
            validate.run();
            if (handle != null) handle.release();
        } catch (RuntimeException failure) {
            candidate.release();
            throw failure;
        }
        handle = candidate;
        lease = next;
    }

    boolean release(String id) {
        if (lease == null || !lease.id.equals(id)) return false;
        handle.release();
        handle = null;
        lease = null;
        return true;
    }
}
