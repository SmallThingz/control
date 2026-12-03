package app.smallthingz.injector

/** Package names, not activities: network and sensor restrictions are applied to Android UIDs. */
internal object ApplicationSelection {
    private val packageName = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")
    const val MAX_LENGTH = 8192
    fun entries(value: String): List<String> = if (value.isEmpty()) emptyList() else value.split(',')
    fun validPackage(value: String) = value.length in 1..255 && packageName.matches(value)
    fun valid(value: String): Boolean {
        if (value.length > MAX_LENGTH) return false
        val entries = entries(value)
        return entries.size <= 512 && entries.all(::validPackage) && entries.distinct().size == entries.size
    }
    fun encode(packages: Collection<String>) = packages.distinct().sorted().joinToString(",").also {
        require(valid(it)) { "Choose fewer applications." }
    }
    fun countLabel(value: String) = when (val count = entries(value).size) {
        0 -> "None selected"
        1 -> "1 selected"
        else -> "$count selected"
    }

    /** A shared UID cannot be split: selecting either member selects the visible UID group. */
    fun toggle(selected: Set<String>, members: Set<String>): Set<String> =
        if (members.any(selected::contains)) selected - members else selected + members
}
