package dev.aicore.app.phone.browser

/**
 * Move an existing tab to the target tab's current slot, preserving every tab object.
 * Forward moves land after the target; backward moves land before it. Keys are resolved
 * against the current order so stale callbacks for a closed tab cannot move another tab.
 */
internal fun <Tab : Any> moveBrowserTab(tabs: MutableList<Tab>, key: Tab, targetKey: Tab): Boolean {
    val from = tabs.indexOf(key)
    val to = tabs.indexOf(targetKey)
    if (from < 0 || to < 0 || from == to) return false
    tabs.add(to, tabs.removeAt(from))
    return true
}
