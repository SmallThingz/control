package dev.aicore.app.phone.qa;

import static android.view.WindowManager.LayoutParams.*;

/** Own-window lifecycle evidence. Framework constants are inlined for host-side regression tests. */
final class AdmissionRecord {
    final Object activity;
    final Object window;
    long preparedAt = -1;
    long resumedAt = -1;
    long attachedAt = -1;
    long inheritedAt = -1;
    long firstAttachedAt = -1;
    int generation;
    private AttachedWindow root;
    private long retiredAt = -1;
    private boolean transferPending;
    private boolean transferred;
    private boolean retired;
    private boolean detached;

    AdmissionRecord(Object activity, Object window) {
        require(activity != null && window != null, "Missing Activity/Window identity");
        this.activity = activity;
        this.window = window;
    }

    /** Immutable observations; identity is reference identity, never equals(), names or hashes. */
    static final class AttachedWindow {
        final Object decor, parent, windowToken, applicationToken;
        final int taskId, displayId, flags, softInputMode;

        AttachedWindow(Object decor, Object parent, Object windowToken, Object applicationToken,
                int taskId, int displayId, int flags, int softInputMode) {
            require(decor != null && parent != null && windowToken != null && applicationToken != null,
                    "Incomplete attached window identity");
            require(taskId >= 0 && displayId > 0, "Invalid private window task/display");
            this.decor = decor;
            this.parent = parent;
            this.windowToken = windowToken;
            this.applicationToken = applicationToken;
            this.taskId = taskId;
            this.displayId = displayId;
            this.flags = flags;
            this.softInputMode = softInputMode;
        }

        void requireSameIdentity(AttachedWindow other) {
            require(other != null && decor == other.decor && parent == other.parent
                    && windowToken == other.windowToken && applicationToken == other.applicationToken
                    && taskId == other.taskId && displayId == other.displayId,
                    "Attached window identity changed");
        }
    }

    static void requireIsolated(int flags, int softInputMode) {
        require((flags & FLAG_ALT_FOCUSABLE_IM) != 0, "Missing admission-time ALT_FOCUSABLE_IM");
        require((flags & FLAG_NOT_FOCUSABLE) == 0, "Fixture must retain ordinary view/window focus");
        require((softInputMode & SOFT_INPUT_MASK_STATE) == SOFT_INPUT_STATE_ALWAYS_HIDDEN,
                "Missing own-window hidden IME state");
    }

    void prepared(boolean attached, int flags, int softInputMode, long now) {
        require(!retired && !detached && preparedAt < 0 && now >= 0,
                "Window policy preparation is not repeatable");
        require(attached == (inheritedAt >= 0) && now >= inheritedAt,
                "An attached window requires inherited admission evidence");
        requireWrapperPolicy(flags, softInputMode);
        preparedAt = now;
    }

    void resumed(boolean attached, int flags, int softInputMode, long now) {
        require(!retired && !detached && preparedAt >= 0 && now >= preparedAt,
                "Resume without earlier IME policy");
        require(!attached || attachedAt >= 0 || inheritedAt >= 0,
                "First window attached before resume verification");
        require(inheritedAt < 0 || attached, "Preserved window lost its attachment");
        requireWrapperPolicy(flags, softInputMode);
        if (resumedAt < 0) resumedAt = now;
    }

    void attached(AttachedWindow observed, long now) {
        require(!retired && !detached && inheritedAt < 0 && attachedAt < 0
                && resumedAt >= 0 && now >= resumedAt, "First attachment lacks pre-admission evidence");
        requireIsolated(observed.flags, observed.softInputMode);
        root = observed;
        attachedAt = firstAttachedAt = now;
    }

    void requireOwner(Object activity, Object window) {
        require(!retired && !detached && this.activity == activity && this.window == window,
                "Activity/Window owner changed or retired");
    }

    void requireWrapperPolicy(int flags, int softInputMode) {
        requireIsolated(flags, softInputMode);
        require(root == null || (root.flags & FLAG_SECURE) == 0 || (flags & FLAG_SECURE) != 0,
                "Wrapper would clear the admitted window's secure flag");
    }

    void requireAttached(AttachedWindow observed) {
        require(!detached && root != null, "No live admitted attachment");
        root.requireSameIdentity(observed);
        requireIsolated(observed.flags, observed.softInputMode);
        require((root.flags & FLAG_SECURE) == 0 || (observed.flags & FLAG_SECURE) != 0,
                "Previously secure submitted window became insecure");
    }

    static void requireUnchangedSubmission(AttachedWindow before, AttachedWindow after) {
        before.requireSameIdentity(after);
        requireIsolated(before.flags, before.softInputMode);
        require(before.flags == after.flags && before.softInputMode == after.softInputMode,
                "Replacement preparation mutated submitted window parameters");
    }

    void retireForRecreation(AttachedWindow observed, boolean destroyed, boolean changingConfigurations,
            boolean finishing, long now) {
        require(complete() && destroyed && changingConfigurations && !finishing
                && now >= Math.max(resumedAt, Math.max(attachedAt, inheritedAt)),
                "Preservation requires a completed configuration-change destruction");
        requireAttached(observed);
        retired = transferPending = true;
        retiredAt = now;
    }

    static AdmissionRecord inherit(AdmissionRecord prior, Object activity, Object window,
            AttachedWindow observed, long now) {
        require(prior != null && prior.transferPending && !prior.transferred && !prior.detached
                && now >= prior.retiredAt, "No unused preserved-window admission");
        require(activity != prior.activity && window != prior.window,
                "Preservation requires a new Activity and new Window wrapper");
        prior.requireAttached(observed);
        AdmissionRecord next = new AdmissionRecord(activity, window);
        next.root = observed;
        next.firstAttachedAt = prior.firstAttachedAt;
        next.inheritedAt = now;
        next.generation = prior.generation + 1;
        prior.transferred = true;
        prior.transferPending = false;
        return next;
    }

    void retire() { retired = true; transferPending = false; }
    void detached() { detached = true; transferPending = false; }

    boolean complete() {
        return !retired && !detached && preparedAt >= 0 && resumedAt >= preparedAt
                && (attachedAt >= resumedAt || inheritedAt >= 0);
    }

    private static void require(boolean value, String message) {
        if (!value) throw new IllegalStateException(message);
    }
}
