package dev.aicore.app.phone

/** Recheck only previously enabled targets. These callbacks are serialized on the service's main thread. */
internal fun revalidateBackgroundTargets(
    approved: Set<String>,
    admitted: () -> Boolean,
    termux: ((Boolean) -> Unit) -> Unit,
    root: ((Boolean) -> Unit) -> Unit,
    shizukuUid: () -> Int?,
    complete: (Set<String>, Int?) -> Unit,
) {
    if (!admitted()) return
    val eligible = approved.filterTo(linkedSetOf()) { it == "android" }
    fun finish() {
        if (!admitted()) return
        val shellUid = if ("shizuku" in approved) shizukuUid()?.takeIf { it == ANDROID_SHELL_UID } else null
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
