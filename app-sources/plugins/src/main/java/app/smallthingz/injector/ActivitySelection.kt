package app.smallthingz.injector

/** The hook consumes exact flattened component names. Package names alone lose launcher aliases. */
internal object ActivitySelection {
    private val packagePart = Regex("[A-Za-z][A-Za-z0-9_]*")
    private val classPart = Regex("[A-Za-z_$][A-Za-z0-9_$]*")
    private val separators = Regex("[,\\s]+")

    fun entries(value: String) = value.trim().split(separators).filter(String::isNotEmpty)
    fun valid(value: String): Boolean {
        if (value.isEmpty()) return true
        if (value.length > 8192) return false
        val ids = entries(value)
        return ids.isNotEmpty() && ids.all(::validComponent)
    }

    fun validComponent(id: String): Boolean {
        val pkg = id.substringBefore('/').split('.')
        val cls = id.substringAfter('/', "").split('.')
        return pkg.size >= 2 && pkg.all(packagePart::matches) && cls.size >= 2 &&
            (if (cls.first().isEmpty()) cls.drop(1) else cls).all(classPart::matches)
    }
    fun key(id: String): String {
        val (pkg, cls) = id.split('/', limit = 2)
        return if (cls.startsWith('.')) "$pkg/$pkg$cls" else id
    }

    fun countLabel(value: String): String = when (val count = entries(value).distinctBy(::key).size) {
        0 -> "None selected"
        1 -> "1 selected"
        else -> "$count selected"
    }

    // Keep saved spelling and order even after temporarily deselecting a saved launcher alias.
    fun encode(original: String, selected: Set<String>): String {
        val saved = entries(original).associateBy(::key)
        if (saved.keys == selected) return original
        return (saved.filterKeys(selected::contains).values + (selected - saved.keys)).joinToString(",")
    }
}
