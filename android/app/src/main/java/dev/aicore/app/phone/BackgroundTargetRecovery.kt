package dev.aicore.app.phone

/** Resume a missing session or offer newly revalidated targets to its existing owner. */
internal fun refreshBackgroundTargets(
    approved: Set<String>,
    liveTargets: Set<String>?,
    admitted: () -> Boolean,
    expectedShizukuUid: Int? = null,
    termux: ((Boolean) -> Unit) -> Unit,
    root: ((Boolean) -> Unit) -> Unit,
    shizukuUid: () -> Int?,
    complete: (Set<String>, Int?, Boolean) -> Unit,
) {
    val pending = approved - liveTargets.orEmpty()
    revalidateBackgroundTargets(pending, admitted, expectedShizukuUid, termux, root, shizukuUid) { verified, uid ->
        complete(verified, uid, liveTargets != null)
    }
}

/** Recheck only previously enabled targets. These callbacks are serialized on the service's main thread. */
internal fun revalidateBackgroundTargets(
    approved: Set<String>,
    admitted: () -> Boolean,
    expectedShizukuUid: Int? = null,
    termux: ((Boolean) -> Unit) -> Unit,
    root: ((Boolean) -> Unit) -> Unit,
    shizukuUid: () -> Int?,
    complete: (Set<String>, Int?) -> Unit,
) {
    if (!admitted()) return
    val eligible = approved.filterTo(linkedSetOf()) { it == "android" }
    fun finish() {
        if (!admitted()) return
        val shellUid = if ("shizuku" in approved && (expectedShizukuUid == ROOT_UID || expectedShizukuUid == ANDROID_SHELL_UID)) {
            shizukuUid()?.takeIf { it == expectedShizukuUid }
        } else null
        if (shellUid != null) eligible.add("shizuku")
        complete(eligible.toSet(), shellUid)
    }
    fun recheckRoot() {
        if (!admitted()) return
        if ("root" !in approved) { finish(); return }
        root { granted ->
            if (admitted()) {
                if (granted) eligible.add("root")
                finish()
            }
        }
    }
    if ("termux" !in approved) { recheckRoot(); return }
    termux { granted ->
        if (admitted()) {
            if (granted) eligible.add("termux")
            recheckRoot()
        }
    }
}


// Suppress repeated terminal unverified observations for the same actual
// executable. A cancelled or never-observed attempt cannot permanently
// consume the already approved target's ordinary restoration opportunity.
internal class BackgroundRootProbeAdmission {
    private var unverifiedExecutable: Pair<String,Long>? = null

    fun shouldCheck(executable: Pair<String,Long>?): Boolean {
        if (executable == null) unverifiedExecutable = null
        return executable != null && executable != unverifiedExecutable
    }

    fun observed(executable: Pair<String,Long>, verification: RootShell.Verification) {
        if (verification.identity == RootShell.Identity.UNVERIFIED && verification.consumesRestoreCheck()) {
            unverifiedExecutable = executable
        }
    }

    fun reset() { unverifiedExecutable = null }
}
