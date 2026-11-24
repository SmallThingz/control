package dev.aicore.app.phone.qa;

import static android.view.WindowManager.LayoutParams.*;

/** Own-window lifecycle evidence. Framework constants are inlined for host-side regression tests. */
final class AdmissionRecord {
    long preparedAt = -1;
    long resumedAt = -1;
    long attachedAt = -1;

    static void requireIsolated(int flags, int softInputMode) {
        require((flags & FLAG_ALT_FOCUSABLE_IM) != 0, "Missing admission-time ALT_FOCUSABLE_IM");
        require((flags & FLAG_NOT_FOCUSABLE) == 0, "Fixture must retain ordinary view/window focus");
        require((softInputMode & SOFT_INPUT_MASK_STATE) == SOFT_INPUT_STATE_ALWAYS_HIDDEN,
                "Missing own-window hidden IME state");
    }

    void prepared(boolean attached, int flags, int softInputMode, long now) {
        require(!attached && preparedAt < 0, "IME policy must precede the first window admission");
        requireIsolated(flags, softInputMode);
        preparedAt = now;
    }

    void resumed(boolean attached, int flags, int softInputMode, long now) {
        require(preparedAt >= 0 && now >= preparedAt, "Resume without earlier IME policy");
        require(!attached || attachedAt >= 0, "First window attached before resume verification");
        requireIsolated(flags, softInputMode);
        if (resumedAt < 0) resumedAt = now;
    }

    void attached(int flags, int softInputMode, long now) {
        require(resumedAt >= 0 && now >= resumedAt, "First attachment lacks pre-admission evidence");
        requireIsolated(flags, softInputMode);
        if (attachedAt < 0) attachedAt = now;
    }

    boolean complete() { return preparedAt >= 0 && resumedAt >= preparedAt && attachedAt >= resumedAt; }

    private static void require(boolean value, String message) {
        if (!value) throw new IllegalStateException(message);
    }
}
