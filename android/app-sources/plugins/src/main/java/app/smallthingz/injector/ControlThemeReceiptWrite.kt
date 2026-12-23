package app.smallthingz.injector

/** Called under the provider journal lock. A failed preference write may already alter memory. */
internal class ControlThemeReceiptWrite {
    private val uncertain = mutableMapOf<String, String>()

    fun read(key: String, stored: () -> String?): String? = uncertain[key] ?: stored()

    fun save(key: String, original: String, updated: String, write: (String) -> Boolean): Boolean {
        if (runCatching { write(updated) }.getOrDefault(false)) {
            uncertain.remove(key)
            return true
        }
        // Publish the prior unknown before attempting repair. Even a throwing repair must not
        // expose an unconfirmed terminal result from SharedPreferences' in-memory map.
        uncertain[key] = original
        if (runCatching { write(original) }.getOrDefault(false)) uncertain.remove(key)
        return false
    }
}
